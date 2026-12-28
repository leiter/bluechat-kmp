package com.bluechat.data.ble

import com.bluechat.domain.interaction.InteractionDraft
import com.bluechat.domain.model.ConnectedClient
import com.bluechat.domain.model.PeerMessage
import com.bluechat.domain.model.ServerState
import com.bluechat.domain.identity.LocalIdentity
import com.bluechat.domain.repository.AppPreferences
import com.bluechat.data.conversation.GroupRelayStore
import com.bluechat.domain.conversation.GroupAudience
import com.bluechat.domain.repository.BlePeripheralServer
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.ObjCSignatureOverride
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.allocArrayOf
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.usePinned
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withTimeoutOrNull
import platform.CoreBluetooth.CBATTErrorSuccess
import platform.CoreBluetooth.CBATTRequest
import platform.CoreBluetooth.CBCentral
import platform.CoreBluetooth.CBCharacteristic
import platform.CoreBluetooth.CBCharacteristicPropertyNotify
import platform.CoreBluetooth.CBCharacteristicPropertyRead
import platform.CoreBluetooth.CBCharacteristicPropertyWrite
import platform.CoreBluetooth.CBManagerState
import platform.CoreBluetooth.CBManagerStatePoweredOff
import platform.CoreBluetooth.CBManagerStatePoweredOn
import platform.CoreBluetooth.CBManagerStateUnauthorized
import platform.CoreBluetooth.CBManagerStateUnsupported
import platform.CoreBluetooth.CBMutableCharacteristic
import platform.CoreBluetooth.CBMutableService
import platform.CoreBluetooth.CBPeripheralManager
import platform.CoreBluetooth.CBPeripheralManagerDelegateProtocol
import platform.CoreBluetooth.CBPeripheralManagerOptionRestoreIdentifierKey
import platform.CoreBluetooth.CBPeripheralManagerRestoredStateServicesKey
import platform.CoreBluetooth.CBService
import platform.CoreBluetooth.CBUUID
import platform.Foundation.NSData
import platform.Foundation.NSError
import platform.Foundation.create
import platform.darwin.NSObject
import platform.posix.memcpy

/**
 * GATT server on CoreBluetooth.
 *
 * Only the CoreBluetooth calls live here. Client tracking, decoding, profile announcements and
 * sending are [PeripheralServerCore], shared with Android and covered by tests.
 *
 * **Threading:** the peripheral manager is created with `queue = null`, so CoreBluetooth calls
 * the delegate on the main queue. The core is confined to [Dispatchers.Main] as well, so all
 * CoreBluetooth access and all server state stay on one thread.
 */
@OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)
class IosBlePeripheralServer(
    appPreferences: AppPreferences,
    identity: LocalIdentity,
    private val groupAudience: GroupAudience,
    private val groupRelay: GroupRelayStore,
) : BlePeripheralServer {

    private val _serverState = MutableStateFlow(ServerState.Idle)
    override val serverState: StateFlow<ServerState> = _serverState.asStateFlow()

    private val _lastError = MutableStateFlow<String?>(null)
    override val lastError: StateFlow<String?> = _lastError.asStateFlow()

    // CoreBluetooth components
    private var peripheralManager: CBPeripheralManager? = null

    /**
     * Whether the user wants the server running. The manager outlives a stop, and CoreBluetooth
     * reports "powered on" again whenever Bluetooth comes back; without this, turning Bluetooth
     * off and on restarted a server the user had stopped.
     */
    private var wantAdvertising = false
    private var messageCharacteristic: CBMutableCharacteristic? = null

    /**
     * CoreBluetooth handed back our published service after a relaunch (state restoration).
     * It is still published, so it must not be added again; `false` once Bluetooth has gone off,
     * which unpublishes it.
     */
    private var serviceRestored = false

    private val linkMemory = IosLinkMemory()

    // UUIDs
    private val serviceUuid = BleGattProfile.SERVICE_UUID.toCBUUID()
    private val messageCharUuid = BleGattProfile.CHARACTERISTIC_MESSAGE_UUID.toCBUUID()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    /**
     * Signalled by `peripheralManagerIsReadyToUpdateSubscribers`. Conflated: the transport only
     * needs to know "there may be room now", not how many times it was said.
     */
    private val readyToSend = Channel<Unit>(Channel.CONFLATED)

    private val core = PeripheralServerCore(
        preferences = appPreferences,
        identity = identity,
        groupAudience = { conversationId, author -> groupAudience(conversationId, author) },
        spoolGroupMessage = { groupRelay.keep(it) },
        groupBacklog = { conversationId, requester, since -> groupRelay.backlogFor(conversationId, requester, since) },
        transport = object : PeripheralServerCore.Transport<CBCentral> {
            override fun maxFrameSize(client: CBCentral): Int =
                client.maximumUpdateValueLength.toInt().takeIf { it > 0 } ?: DEFAULT_MAX_FRAME_SIZE

            /**
             * `updateValue` returns `false` when CoreBluetooth's transmit queue is full, and the
             * frame is then simply not sent: that used to cut the tail off multi-frame
             * messages. Wait for the ready callback and try again. The wait is bounded, so a
             * central that vanished without a word cannot hang sending forever.
             */
            override suspend fun send(client: CBCentral, frame: ByteArray) {
                val data = frame.toNSData()
                repeat(MAX_READY_WAITS) {
                    val manager = peripheralManager ?: error("The server is not running")
                    val characteristic = messageCharacteristic ?: error("The chat service is not published")
                    if (manager.updateValue(data, characteristic, listOf(client))) return
                    withTimeoutOrNull(READY_WAIT_MILLIS) { readyToSend.receive() }
                }
                error("CoreBluetooth's transmit queue stayed full")
            }
        },
        confined = Dispatchers.Main,
        scope = scope,
        reportError = { _lastError.value = it },
        linkMemory = linkMemory,
        retractError = { _lastError.compareAndSet(it, null) },
    )

    override val connectedClients: StateFlow<List<ConnectedClient>> = core.connectedClients
    override val incomingMessages: Flow<PeerMessage> = core.incomingMessages

    private val peripheralManagerDelegate = PeripheralManagerDelegate()

    private inner class PeripheralManagerDelegate : NSObject(), CBPeripheralManagerDelegateProtocol {

        override fun peripheralManagerDidUpdateState(peripheral: CBPeripheralManager) {
            val state = peripheral.state
            if (state == CBManagerStatePoweredOn) {
                if (!wantAdvertising) return
                if (serviceRestored) resumeAdvertising(peripheral) else initService()
                return
            }
            // Every other state means CoreBluetooth has dropped every connection and published
            // service, so nobody is subscribed any more.
            serviceRestored = false
            core.allClientsGone()
            if (state == CBManagerStatePoweredOff) {
                // No message of its own: the radio's ("Bluetooth is off") is shown wherever
                // this was. Comes back by itself when CoreBluetooth reports powered on.
                _lastError.value = null
                _serverState.value = if (wantAdvertising) ServerState.WaitingForBluetooth else ServerState.Idle
                return
            }
            val problem = describeUnavailable(state)
            if (problem == null) {
                // Unknown or Resetting: passing states at start-up or while the stack restarts.
                // Wait for the next update instead of flashing an error.
                if (_serverState.value == ServerState.Advertising) _serverState.value = ServerState.Idle
                return
            }
            _lastError.value = problem
            _serverState.value = ServerState.Error
        }

        /**
         * The app was relaunched by the system for this server (state restoration), which kept
         * the published service, the advertisement and the subscribed centrals. Called before
         * any other event, so the links are taken up before their first write arrives.
         */
        override fun peripheralManager(peripheral: CBPeripheralManager, willRestoreState: Map<Any?, *>) {
            val characteristic = (willRestoreState[CBPeripheralManagerRestoredStateServicesKey] as? List<*>)
                .orEmpty()
                .filterIsInstance<CBMutableService>()
                .firstOrNull { it.UUID == serviceUuid }
                ?.characteristics.orEmpty()
                .filterIsInstance<CBMutableCharacteristic>()
                .firstOrNull { it.UUID == messageCharUuid }
            if (characteristic == null) {
                bleLog("Server", "restored without our service; nothing to resume")
                core.resumeClients(emptyMap())
                return
            }
            wantAdvertising = true
            serviceRestored = true
            messageCharacteristic = characteristic
            val centrals = characteristic.subscribedCentrals.orEmpty().filterIsInstance<CBCentral>()
            bleLog("Server", "restored with ${centrals.size} subscribed central(s)")
            core.resumeClients(centrals.associateBy { it.identifier.UUIDString })
        }

        override fun peripheralManager(peripheral: CBPeripheralManager, didAddService: CBService, error: NSError?) {
            if (error != null) {
                _lastError.value = "Could not publish the chat service: ${error.localizedDescription}"
                _serverState.value = ServerState.Error
                return
            }
            // Start advertising after service is added
            peripheral.startAdvertising(advertisementData())
        }

        override fun peripheralManagerDidStartAdvertising(peripheral: CBPeripheralManager, error: NSError?) {
            if (error != null) {
                _lastError.value = "Advertising failed: ${error.localizedDescription}"
                _serverState.value = ServerState.Error
                return
            }
            _lastError.value = null
            _serverState.value = ServerState.Advertising
        }

        override fun peripheralManager(peripheral: CBPeripheralManager, didReceiveWriteRequests: List<*>) {
            for (request in didReceiveWriteRequests) {
                val attRequest = request as? CBATTRequest ?: continue
                val data = attRequest.value ?: continue
                val central = attRequest.central

                // One write is one frame; a message may span several. A central that writes
                // before subscribing is added here: iOS has no connect callback.
                core.frameReceived(central.identifier.UUIDString, central, data.toByteArray())

                // Send success response
                peripheral.respondToRequest(attRequest, CBATTErrorSuccess.toLong())
            }
        }

        /** A central has enabled notifications: the core announces who we are. */
        @ObjCSignatureOverride
        override fun peripheralManager(
            peripheral: CBPeripheralManager,
            central: CBCentral,
            didSubscribeToCharacteristic: CBCharacteristic,
        ) {
            core.clientSubscribed(central.identifier.UUIDString, central)
        }

        /**
         * The central turned notifications off, which it does when it disconnects.
         * CoreBluetooth has no separate "central disconnected" callback for a peripheral, so
         * this is the only signal we get that a client has gone.
         */
        @ObjCSignatureOverride
        override fun peripheralManager(
            peripheral: CBPeripheralManager,
            central: CBCentral,
            didUnsubscribeFromCharacteristic: CBCharacteristic,
        ) {
            core.clientGone(central.identifier.UUIDString)
        }

        /** CoreBluetooth's transmit queue has room again. */
        override fun peripheralManagerIsReadyToUpdateSubscribers(peripheral: CBPeripheralManager) {
            readyToSend.trySend(Unit)
        }

        override fun peripheralManager(peripheral: CBPeripheralManager, didReceiveReadRequest: CBATTRequest) {
            // Respond with empty data for read requests
            didReceiveReadRequest.setValue(ByteArray(0).toNSData())
            peripheral.respondToRequest(didReceiveReadRequest, CBATTErrorSuccess.toLong())
        }
    }

    private fun initService() {
        val characteristic = CBMutableCharacteristic(
            type = messageCharUuid,
            properties = CBCharacteristicPropertyRead or CBCharacteristicPropertyWrite or CBCharacteristicPropertyNotify,
            value = null, // Dynamic value
            permissions = platform.CoreBluetooth.CBAttributePermissionsReadable or platform.CoreBluetooth.CBAttributePermissionsWriteable
        )
        messageCharacteristic = characteristic

        val service = CBMutableService(type = serviceUuid, primary = true)
        service.setCharacteristics(listOf(characteristic))

        peripheralManager?.addService(service)
    }

    /**
     * One manager for the life of this server. Creating a new one on every start leaked the
     * previous manager with its published service still attached.
     */
    override fun startAdvertising() {
        wantAdvertising = true
        _lastError.value = null
        val manager = peripheralManager
        if (manager == null) {
            // Calls peripheralManagerDidUpdateState once it knows the Bluetooth state.
            peripheralManager = newPeripheralManager()
            return
        }
        if (manager.state == CBManagerStatePoweredOn) {
            serviceRestored = false
            manager.stopAdvertising()
            manager.removeAllServices()
            initService()
        } else {
            // The delegate is not told the state again; report it now.
            peripheralManagerDelegate.peripheralManagerDidUpdateState(manager)
        }
    }

    /**
     * Called once at app launch, before anything else touches the server, with the restore
     * identifiers iOS lists in the launch options (`UIApplication.LaunchOptionsKey.bluetoothPeripherals`).
     *
     * If ours is among them, the system relaunched the app because a client of a server that
     * was running when iOS terminated the app wrote to it. The manager must be recreated under
     * the same identifier now, during launch, to receive the restored state and that write.
     * Otherwise this is an ordinary launch: no connection survived it, so whatever the link
     * memory holds is stale.
     */
    fun onAppLaunch(restoredManagerIds: List<String>) {
        if (RESTORE_IDENTIFIER !in restoredManagerIds) {
            linkMemory.forgetAll()
            return
        }
        bleLog("Server", "relaunched by the system to restore the server")
        wantAdvertising = true
        if (peripheralManager == null) peripheralManager = newPeripheralManager()
    }

    /**
     * Under a restore identifier, so iOS keeps the server's connections when it terminates the
     * app in the background and relaunches it for them (needs `bluetooth-peripheral` in
     * `UIBackgroundModes`). Calls `peripheralManagerDidUpdateState` once it knows the state.
     */
    private fun newPeripheralManager() = CBPeripheralManager(
        delegate = peripheralManagerDelegate,
        queue = null,
        options = mapOf<Any?, Any?>(CBPeripheralManagerOptionRestoreIdentifierKey to RESTORE_IDENTIFIER),
    )

    /** After a restoration the service is still published; only the advertisement may be gone. */
    private fun resumeAdvertising(peripheral: CBPeripheralManager) {
        if (peripheral.isAdvertising) {
            _lastError.value = null
            _serverState.value = ServerState.Advertising
        } else {
            peripheral.startAdvertising(advertisementData())
        }
    }

    override fun stopAdvertising() {
        wantAdvertising = false
        serviceRestored = false
        peripheralManager?.stopAdvertising()
        peripheralManager?.removeAllServices()
        core.allClientsGone()
        _serverState.value = ServerState.Idle
    }

    private companion object {
        /**
         * What to tell the user about a state in which the server cannot run, or null for the
         * passing states (Unknown, Resetting) that are not worth an error.
         */
        fun describeUnavailable(state: CBManagerState): String? = when (state) {
            CBManagerStateUnauthorized ->
                "Bluechat is not allowed to use Bluetooth. Allow it in Settings → Bluechat → Bluetooth."
            CBManagerStateUnsupported -> "This device does not support Bluetooth Low Energy."
            else -> null
        }

        /** Names our peripheral manager to CoreBluetooth across relaunches. Never change it. */
        const val RESTORE_IDENTIFIER = "com.bluechat.server"

        /** ATT default MTU of 23 minus the 3-byte ATT header. */
        const val DEFAULT_MAX_FRAME_SIZE = 20

        /** How long to wait for "ready" before simply trying again. */
        const val READY_WAIT_MILLIS = 250L

        /** Tries per frame before giving up: about five seconds of a queue that never drains. */
        const val MAX_READY_WAITS = 20
    }

    override suspend fun sendToAll(messageId: String, body: String) = core.sendToAll(messageId, body)

    override suspend fun sendTo(peerId: String, messageId: String, body: String, conversationId: String?) =
        core.sendTo(peerId, messageId, body, conversationId)

    override suspend fun sendToGroup(conversationId: String, messageId: String, body: String): Int =
        core.sendToGroup(conversationId, messageId, body)

    override suspend fun sendGroupRead(
        peerId: String,
        conversationId: String,
        messageId: String,
        readers: Int,
        members: Int,
    ) = core.sendGroupRead(peerId, conversationId, messageId, readers, members)

    override suspend fun sendInteractionToGroup(draft: InteractionDraft): Int =
        core.sendInteractionToGroup(draft)

    override suspend fun sendInteractionTo(peerId: String, draft: InteractionDraft) =
        core.sendInteractionTo(peerId, draft)

    override suspend fun sendConversationUpdate(peerId: String, conversationId: String, title: String?) =
        core.sendConversationUpdate(peerId, conversationId, title)

    override suspend fun announceDeparture(conversationId: String, memberId: String) =

        core.announceDeparture(conversationId, memberId)


    override suspend fun sendGroupInvite(
        peerId: String,
        conversationId: String,
        title: String?,
        members: List<String>,
    ) = core.sendGroupInvite(peerId, conversationId, title, members)

    override suspend fun sendReadReceipt(peerId: String, messageId: String, conversationId: String?) =
        core.sendReadReceipt(peerId, messageId, conversationId)

    override fun release() {
        stopAdvertising()
        scope.cancel()
        peripheralManager = null
        messageCharacteristic = null
    }

    // Helper extensions
    private fun kotlin.uuid.Uuid.toCBUUID(): CBUUID = CBUUID.UUIDWithString(this.toString())

    private fun ByteArray.toNSData(): NSData = memScoped {
        NSData.create(bytes = allocArrayOf(this@toNSData), length = this@toNSData.size.toULong())
    }

    private fun NSData.toByteArray(): ByteArray {
        val size = this.length.toInt()
        val bytes = ByteArray(size)
        if (size > 0) {
            bytes.usePinned { pinned ->
                memcpy(pinned.addressOf(0), this@toByteArray.bytes, this@toByteArray.length)
            }
        }
        return bytes
    }

    /** The display name to advertise (M1); kept current by the collector below. */
    private var advertisedName: String = ""

    /**
     * Our service and the display name as the local name (M1). CoreBluetooth cannot advertise
     * service data, so this is how an iOS server tells a scanner who it is (see
     * [AdvertisedName]). iOS fits the name into the scan response, shortening it if it must,
     * and advertises it only while the app is in the foreground.
     */
    private fun advertisementData(): Map<Any?, Any?> = buildMap {
        put(platform.CoreBluetooth.CBAdvertisementDataServiceUUIDsKey, listOf(serviceUuid))
        advertisedName.trim().takeIf { it.isNotEmpty() }?.let {
            put(platform.CoreBluetooth.CBAdvertisementDataLocalNameKey, it)
        }
    }

    // Last in the class, so everything the collector touches is initialised. `scope` runs on
    // the main queue, as do the peripheral manager's callbacks, so no state is shared across
    // threads.
    init {
        // A rename in Settings reaches scanners at once, not at the next server start.
        scope.launch {
            appPreferences.displayName.collect { name ->
                if (name == advertisedName) return@collect
                advertisedName = name
                val manager = peripheralManager
                if (manager != null && _serverState.value == ServerState.Advertising) {
                    manager.stopAdvertising()
                    manager.startAdvertising(advertisementData())
                }
            }
        }
    }
}
