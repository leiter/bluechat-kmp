package com.bluechat.data.ble

import com.bluechat.domain.interaction.InteractionDraft
import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothGattServer
import android.bluetooth.BluetoothGattServerCallback
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothManager
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseCallback.ADVERTISE_FAILED_ALREADY_STARTED
import android.bluetooth.le.AdvertiseCallback.ADVERTISE_FAILED_DATA_TOO_LARGE
import android.bluetooth.le.AdvertiseCallback.ADVERTISE_FAILED_FEATURE_UNSUPPORTED
import android.bluetooth.le.AdvertiseCallback.ADVERTISE_FAILED_INTERNAL_ERROR
import android.bluetooth.le.AdvertiseCallback.ADVERTISE_FAILED_TOO_MANY_ADVERTISERS
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.bluetooth.le.BluetoothLeAdvertiser
import android.content.Context
import android.os.Build
import android.os.ParcelUuid
import android.util.Log
import com.bluechat.domain.model.ConnectedClient
import com.bluechat.domain.model.PeerMessage
import com.bluechat.domain.model.ServerState
import com.bluechat.domain.identity.LocalIdentity
import com.bluechat.domain.repository.AppPreferences
import com.bluechat.data.conversation.GroupRelayStore
import com.bluechat.domain.conversation.GroupAudience
import com.bluechat.domain.repository.BlePeripheralServer
import com.bluechat.domain.repository.BluetoothRadio
import com.bluechat.domain.model.RadioState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * GATT server on Android's `BluetoothGattServer` + `BluetoothLeAdvertiser`.
 *
 * Only the Bluetooth calls live here. Client tracking, decoding, profile announcements and
 * sending are [PeripheralServerCore], shared with iOS and covered by tests. Android delivers
 * GATT callbacks on binder threads, so the core is confined to a serial background dispatcher.
 *
 * **The adapter's state is watched here.** CoreBluetooth hands iOS a
 * `peripheralManagerDidUpdateState`; Android tells a GATT server nothing at all when the radio
 * is switched off, and delivers no `onConnectionStateChange` for the clients lost with it. The
 * server was therefore left advertising nothing, still listing a client, while its UI said
 * "Advertising" -- and it never came back when the radio did (defect #17). The adapter's state
 * from [BluetoothRadio] is the missing callback (it used to be a receiver of this class's own).
 */
@SuppressLint("MissingPermission")
@OptIn(ExperimentalCoroutinesApi::class)
class AndroidBlePeripheralServer(
    private val context: Context,
    appPreferences: AppPreferences,
    identity: LocalIdentity,
    private val radio: BluetoothRadio,
    private val groupAudience: GroupAudience,
    private val groupRelay: GroupRelayStore,
) : BlePeripheralServer {

    companion object {
        private const val TAG = "BlePeripheralServer"
        private const val DEFAULT_ATT_MTU = 23

        private const val ATT_HEADER_SIZE = 3

        /**
         * How long one notification may take to be acknowledged through
         * [BluetoothGattServerCallback.onNotificationSent] before the send is treated as
         * failed. Generous: a congested stack can take a connection interval or two.
         */
        private const val NOTIFY_ACK_TIMEOUT_MILLIS = 3_000L

        /** Attempts per frame while the stack reports itself busy. */
        private const val NOTIFY_MAX_ATTEMPTS = 5
        private const val NOTIFY_RETRY_BACKOFF_MILLIS = 20L

        // android.bluetooth.BluetoothStatusCodes, which is API 31+. Named here so the call
        // site reads the same on every API level; the values are part of the public API.
        private const val STATUS_SUCCESS = 0
        private const val STATUS_ERROR_GATT_WRITE_REQUEST_BUSY = 201
        private const val STATUS_ERROR_UNKNOWN = Int.MAX_VALUE
        private val CLIENT_CHARACTERISTIC_CONFIG_UUID: UUID =
            UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /**
     * Whether the last advertising attempt had to drop the name to fit.
     *
     * [AdvertisedName] is sized to fit the scan response exactly, so this should never be
     * needed. It stays as a safety net for a stack that counts differently: rather than refuse
     * to advertise, retry without the name -- a peer that connects learns who we are from the
     * profile exchange anyway, so the advertised name is only a hint for first contact.
     */
    @Volatile
    private var advertiseWithoutName: Boolean = false

    /** The display name to advertise (M1); kept current by the collector in `init`. */
    @Volatile
    private var advertisedName: String = ""

    private val bluetoothManager = context.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
    private val bluetoothAdapter = bluetoothManager.adapter
    private var advertiser: BluetoothLeAdvertiser? = null

    @Volatile
    private var gattServer: BluetoothGattServer? = null

    /**
     * Whether the server is *meant* to be running, as last asked through [startAdvertising] /
     * [stopAdvertising]. It is what tells the radio coming back on whether to re-advertise:
     * a server the user stopped must stay stopped.
     */
    @Volatile
    private var shouldAdvertise: Boolean = false

    /**
     * The adapter going off or on, for the server's whole life, not just while advertising: the
     * off event is precisely what we would otherwise miss. The first value is the current
     * state, which both handlers ignore when there is nothing to do.
     */
    private val adapterWatch = scope.launch(Dispatchers.Main) {
        radio.state.collect { state ->
            when (state) {
                RadioState.Off -> onAdapterOff()
                RadioState.On -> onAdapterOn()
                else -> Unit
            }
        }
    }

    /**
     * The radio is gone. The stack has already torn down the advertiser, the GATT server and
     * every connection, silently, so there is nothing to stop -- only state to tell the truth
     * about. [shouldAdvertise] is deliberately left alone: it records what the user asked for.
     */
    private fun onAdapterOff() {
        // Both TURNING_OFF and OFF arrive, and a server that was never up needs nothing: act
        // only while there is still something of ours on the radio.
        if (gattServer == null && _serverState.value != ServerState.Advertising) return
        Log.i(TAG, "Bluetooth turned off; releasing the server")
        releaseRadio()
        core.allClientsGone()
        // No message of its own: the radio's ("Bluetooth is off") is shown wherever this was.
        _lastError.value = null
        _serverState.value = if (shouldAdvertise) ServerState.WaitingForBluetooth else ServerState.Idle
    }

    /** The radio is back. Re-publish and re-advertise, but only if the server should be up. */
    private fun onAdapterOn() {
        if (!shouldAdvertise) return
        Log.i(TAG, "Bluetooth turned on; restarting the server")
        _lastError.value = null
        advertiseWithoutName = false
        startAdvertisingNow()
    }

    /**
     * Drops this process's handles on the radio. Every call is guarded: once the adapter has
     * gone, the binder on the other side is dead and `close()` throws `DeadObjectException`
     * (seen on a device while stopping a server after the radio was cycled).
     */
    private fun releaseRadio() {
        runCatching { advertiser?.stopAdvertising(advertiseCallback) }
        runCatching { gattServer?.close() }
        advertiser = null
        gattServer = null
        clientMtu.clear()
        clientDevices.clear()
        notificationAcks.keys.toList().forEach(::failPendingAck)
    }

    /**
     * Hangs up on every connected client (defect #23).
     *
     * `close()` releases *our* handle and says nothing to anyone: the client keeps a live ACL
     * link to a service that no longer exists, goes on reporting "Connected · Signal
     * excellent · Encrypted" for minutes, and only finds out when its first send fails with
     * `NoSuchElementException: Service ... not found`. Cancelling each connection first is what
     * makes the stack tell the other end.
     *
     * Only worth doing while the radio is still on -- with the adapter gone the stack has
     * already dropped every connection and the binder behind these calls is dead, which is
     * why [onAdapterOff] does not call this.
     */
    private fun dropClients() {
        val server = gattServer ?: return
        val devices = clientDevices.values.toList()
        if (devices.isEmpty()) return
        Log.i(TAG, "stopping: disconnecting ${devices.size} client(s)")
        devices.forEach { device -> runCatching { server.cancelConnection(device) } }
    }

    private val _lastError = MutableStateFlow<String?>(null)
    override val lastError: StateFlow<String?> = _lastError.asStateFlow()

    private val _serverState = MutableStateFlow(ServerState.Idle)
    override val serverState: StateFlow<ServerState> = _serverState.asStateFlow()

    /**
     * Negotiated ATT MTU per connected client.
     *
     * Two sources, because one is not dependable (defect #15). `BluetoothGattServerCallback`
     * **never delivered `onMtuChanged`** on Android 17, although the central's
     * `configureMTU(517)` returned success -- so a server that trusts only that callback keeps
     * framing at the 23-byte default and chops every notification into 10-byte payloads.
     *
     * The second source is the traffic itself: the client sizes its own writes to the MTU it
     * negotiated, so an inbound frame of *n* bytes proves the link carries at least
     * `n + ATT_HEADER_SIZE`. That is a lower bound observed to work in the other direction,
     * never a guess, so it is only ever allowed to raise the value. See [learnMtuFromWrite].
     *
     * Written on binder threads, read on the core's dispatcher.
     */
    private val clientMtu = ConcurrentHashMap<String, Int>()

    /**
     * The `BluetoothDevice` behind each connected client, so [dropClients] can hang up on them.
     * Kept here rather than read back from the core, whose client list lives behind its own
     * confined dispatcher and cannot be sampled synchronously while we are tearing down.
     */
    private val clientDevices = ConcurrentHashMap<String, BluetoothDevice>()

    /**
     * Raises this client's assumed MTU to whatever an inbound write has just demonstrated.
     * Only ever upwards: a short frame means the message ended, not that the link shrank.
     */
    private fun learnMtuFromWrite(address: String, frameSize: Int) {
        val demonstrated = frameSize + ATT_HEADER_SIZE
        val previous = clientMtu[address] ?: DEFAULT_ATT_MTU
        if (demonstrated > previous) {
            clientMtu[address] = demonstrated
            Log.i(TAG, "MTU for $address raised to $demonstrated by an inbound write")
        }
    }

    /**
     * Completes when the stack reports a notification as delivered. One entry per device,
     * written from a coroutine and completed on a binder thread, hence the concurrent map.
     */
    private val notificationAcks = ConcurrentHashMap<String, CompletableDeferred<Int>>()

    /** Frees a send that is waiting on a device which has just gone away. */
    private fun failPendingAck(address: String) {
        notificationAcks.remove(address)?.complete(STATUS_ERROR_UNKNOWN)
    }

    private val core = PeripheralServerCore(
        preferences = appPreferences,
        identity = identity,
        groupAudience = { conversationId, author -> groupAudience(conversationId, author) },
        spoolGroupMessage = { groupRelay.keep(it) },
        groupBacklog = { conversationId, requester, since -> groupRelay.backlogFor(conversationId, requester, since) },
        transport = object : PeripheralServerCore.Transport<BluetoothDevice> {
            // The core caps this at the 512-octet attribute limit; `mtu - 3` is 514 at the
            // 517 we negotiate, which the stack rejects (defect #22).
            override fun maxFrameSize(client: BluetoothDevice): Int =
                (clientMtu[client.address] ?: DEFAULT_ATT_MTU) - ATT_HEADER_SIZE

            /**
             * One notification, then wait for the stack to acknowledge it through
             * [BluetoothGattServerCallback.onNotificationSent]. A fixed pause instead of the
             * acknowledgement is a guess, and back-to-back notifications that outrun the
             * stack's buffers lose frames mid-message (defect #15). Throws if the frame could
             * not be handed over, so the core reports the send honestly.
             */
            override suspend fun send(client: BluetoothDevice, frame: ByteArray) {
                val server = gattServer ?: throw IOException("The GATT server is not running")
                val characteristic = server.getService(serviceUuid)?.getCharacteristic(messageCharUuid)
                    ?: throw IOException("The chat service is not published")
                notifyFrame(server, client, characteristic, frame)
            }
        },
        confined = Dispatchers.Default.limitedParallelism(1),
        scope = scope,
        reportError = { _lastError.value = it },
        retractError = { _lastError.compareAndSet(it, null) },
    )

    override val connectedClients: StateFlow<List<ConnectedClient>> = core.connectedClients
    override val incomingMessages: Flow<PeerMessage> = core.incomingMessages

    private fun kotlinUuidToJava(uuid: kotlin.uuid.Uuid): UUID =
        UUID.fromString(uuid.toString())

    private val serviceUuid = kotlinUuidToJava(BleGattProfile.SERVICE_UUID)
    private val messageCharUuid = kotlinUuidToJava(BleGattProfile.CHARACTERISTIC_MESSAGE_UUID)
    private val messageDescUuid = kotlinUuidToJava(BleGattProfile.DESCRIPTOR_MESSAGE_UUID)

    private val gattServerCallback = object : BluetoothGattServerCallback() {
        override fun onConnectionStateChange(device: BluetoothDevice, status: Int, newState: Int) {
            super.onConnectionStateChange(device, status, newState)
            Log.i(TAG, "onConnectionStateChange device=${device.address} status=$status newState=$newState")
            if (status == BluetoothGatt.GATT_SUCCESS) {
                if (newState == BluetoothGatt.STATE_CONNECTED) {
                    clientDevices[device.address] = device
                    core.clientConnected(device.address, device, device.name)
                } else if (newState == BluetoothGatt.STATE_DISCONNECTED) {
                    clientMtu.remove(device.address)
                    clientDevices.remove(device.address)
                    failPendingAck(device.address)
                    core.clientGone(device.address)
                }
            } else {
                Log.e(TAG, "Connection state change error: $status")
                clientMtu.remove(device.address)
                clientDevices.remove(device.address)
                failPendingAck(device.address)
                core.clientGone(device.address)
            }
        }

        // Not dependable: on Android 17 this never fired although the central negotiated 517.
        // Kept because it is the direct answer where it does arrive; [learnMtuFromWrite] is
        // the fallback that does not depend on it (defect #15).
        override fun onMtuChanged(device: BluetoothDevice, mtu: Int) {
            super.onMtuChanged(device, mtu)
            Log.i(TAG, "onMtuChanged device=${device.address} mtu=$mtu")
            clientMtu[device.address] = mtu
        }

        /**
         * The stack has finished with the last notification for this device. [notifyFrame]
         * waits for this before the next frame is sent, which is what keeps a multi-frame
         * message intact.
         */
        override fun onNotificationSent(device: BluetoothDevice, status: Int) {
            super.onNotificationSent(device, status)
            notificationAcks.remove(device.address)?.complete(status)
        }

        override fun onCharacteristicReadRequest(
            device: BluetoothDevice,
            requestId: Int,
            offset: Int,
            characteristic: BluetoothGattCharacteristic,
        ) {
            super.onCharacteristicReadRequest(device, requestId, offset, characteristic)
            Log.i(TAG, "onCharacteristicReadRequest ${characteristic.uuid}")
            gattServer?.sendResponse(
                device, requestId, BluetoothGatt.GATT_SUCCESS, offset, ByteArray(0)
            )
        }

        override fun onCharacteristicWriteRequest(
            device: BluetoothDevice,
            requestId: Int,
            characteristic: BluetoothGattCharacteristic,
            preparedWrite: Boolean,
            responseNeeded: Boolean,
            offset: Int,
            value: ByteArray,
        ) {
            super.onCharacteristicWriteRequest(device, requestId, characteristic, preparedWrite, responseNeeded, offset, value)
            Log.i(TAG, "onCharacteristicWriteRequest ${characteristic.uuid}")
            if (characteristic.uuid == messageCharUuid) {
                // What the client managed to write is proof of what this link carries.
                learnMtuFromWrite(device.address, value.size)
                // One write is one frame; a message may span several.
                core.frameReceived(device.address, device, value, device.name)
            }
            if (responseNeeded) {
                gattServer?.sendResponse(
                    device, requestId, BluetoothGatt.GATT_SUCCESS, offset, value
                )
            }
        }

        override fun onDescriptorWriteRequest(
            device: BluetoothDevice,
            requestId: Int,
            descriptor: BluetoothGattDescriptor,
            preparedWrite: Boolean,
            responseNeeded: Boolean,
            offset: Int,
            value: ByteArray,
        ) {
            if (responseNeeded) {
                gattServer?.sendResponse(
                    device, requestId, BluetoothGatt.GATT_SUCCESS, offset, value
                )
            }

            // Announce ourselves only once the client has enabled notifications. Doing it when
            // the ACL link came up was too early -- there was nothing subscribed yet, so the
            // notification was dropped and the peer never learned our identity.
            val isCccd = descriptor.uuid == CLIENT_CHARACTERISTIC_CONFIG_UUID
            val enablesNotifications =
                value.contentEquals(BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE) ||
                    value.contentEquals(BluetoothGattDescriptor.ENABLE_INDICATION_VALUE)

            if (isCccd && enablesNotifications) {
                core.clientSubscribed(device.address, device, device.name)
            }
        }
    }

    private val advertiseCallback = object : AdvertiseCallback() {
        override fun onStartSuccess(settingsInEffect: AdvertiseSettings) {
            Log.i(TAG, "Advertising started successfully")
            _lastError.value = null
            _serverState.value = ServerState.Advertising
        }

        override fun onStartFailure(errorCode: Int) {
            // The only thing of variable size in our payload is the advertised name. Retry
            // without it rather than failing to advertise; peers still learn who we are on
            // connect.
            if (errorCode == ADVERTISE_FAILED_DATA_TOO_LARGE && !advertiseWithoutName) {
                Log.w(TAG, "Advertisement too large with the name; retrying without it")
                advertiseWithoutName = true
                scope.launch { startAdvertisingNow() }
                return
            }

            val reason = when (errorCode) {
                ADVERTISE_FAILED_DATA_TOO_LARGE ->
                    "Advertisement payload too large."
                ADVERTISE_FAILED_TOO_MANY_ADVERTISERS ->
                    "Too many apps are advertising right now. Try again shortly."
                ADVERTISE_FAILED_ALREADY_STARTED -> "Already advertising."
                ADVERTISE_FAILED_INTERNAL_ERROR -> "Internal Bluetooth error."
                ADVERTISE_FAILED_FEATURE_UNSUPPORTED ->
                    "This device does not support BLE advertising."
                else -> "Advertising failed (code $errorCode)."
            }
            Log.e(TAG, "Advertising failed: $errorCode - $reason")
            _lastError.value = reason
            _serverState.value = ServerState.Error
        }
    }

    private fun initService() {
        gattServer = bluetoothManager.openGattServer(context, gattServerCallback)

        val service = BluetoothGattService(
            serviceUuid,
            BluetoothGattService.SERVICE_TYPE_PRIMARY,
        )

        val messageCharacteristic = BluetoothGattCharacteristic(
            messageCharUuid,
            BluetoothGattCharacteristic.PROPERTY_READ or
                BluetoothGattCharacteristic.PROPERTY_WRITE or
                BluetoothGattCharacteristic.PROPERTY_NOTIFY,
            BluetoothGattCharacteristic.PERMISSION_READ or
                BluetoothGattCharacteristic.PERMISSION_WRITE,
        )

        val messageDescriptor = BluetoothGattDescriptor(
            messageDescUuid,
            BluetoothGattDescriptor.PERMISSION_WRITE or BluetoothGattDescriptor.PERMISSION_READ,
        )
        messageCharacteristic.addDescriptor(messageDescriptor)

        // Standard Client Characteristic Configuration Descriptor (CCCD), required
        // by GATT clients (incl. kable) to enable notifications.
        messageCharacteristic.addDescriptor(
            BluetoothGattDescriptor(
                CLIENT_CHARACTERISTIC_CONFIG_UUID,
                BluetoothGattDescriptor.PERMISSION_READ or BluetoothGattDescriptor.PERMISSION_WRITE,
            )
        )

        service.addCharacteristic(messageCharacteristic)
        gattServer?.addService(service)
    }

    override fun startAdvertising() {
        // Recorded before the checks below: the user has asked for a server, so a radio that
        // comes back on later should bring it up, even if it cannot start right now.
        shouldAdvertise = true

        if (!bluetoothAdapter.isEnabled) {
            // Comes up by itself when the radio does (onAdapterOn); the radio says why.
            _lastError.value = null
            _serverState.value = ServerState.WaitingForBluetooth
            return
        }

        if (!bluetoothAdapter.isMultipleAdvertisementSupported) {
            Log.e(TAG, "BLE Peripheral mode not supported")
            _serverState.value = ServerState.Error
            return
        }

        // B4: the display name is no longer forced into the advertisement, so there is
        // nothing to wait for before advertising -- see applyDisplayName's removal note below.
        advertiseWithoutName = false
        startAdvertisingNow()
    }

    // REMOVED (B4, defect #7): applyDisplayName(), which set `bluetoothAdapter.name` -- the
    // phone's *system-wide* Bluetooth name, the one that shows up in car head units and every
    // other device's pairing list -- to this app's display name, and restored it on stop. If
    // the process died while advertising, it never got restored at all.
    //
    // It existed because the advertisement was the only place a peer could learn who we were.
    // That is no longer true: both roles exchange an Envelope.Profile as soon as a connection
    // is up, so identity now travels over GATT and the advertised name is just a hint for the
    // first encounter. The scan response still carries the phone's own name, unmodified.

    private fun startAdvertisingNow() {
        initService()
        advertise()
    }

    /** Starts the advertisement alone, the GATT service being up already. */
    private fun advertise() {
        advertiser = bluetoothAdapter.bluetoothLeAdvertiser

        val settings = AdvertiseSettings.Builder()
            .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_BALANCED)
            .setConnectable(true)
            .setTimeout(0)
            .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_MEDIUM)
            .build()

        // A 128-bit service UUID already eats 18 of the 31 advertisement bytes, so no name
        // fits alongside it. The scan response gets its own 31 bytes and carries our display
        // name as service data (M1, see AdvertisedName). The phone's own Bluetooth name is
        // not advertised at all any more: it is the user's, often "Pixel 7a", and said
        // nothing about who is chatting.
        val data = AdvertiseData.Builder()
            .setIncludeDeviceName(false)
            .addServiceUuid(ParcelUuid(serviceUuid))
            .build()

        val scanResponse = AdvertiseData.Builder()
            .setIncludeDeviceName(false)
            .apply {
                if (!advertiseWithoutName) {
                    addServiceData(ParcelUuid(serviceUuid), AdvertisedName.encode(advertisedName))
                }
            }
            .build()

        advertiser?.startAdvertising(settings, data, scanResponse, advertiseCallback)
    }

    override fun stopAdvertising() {
        shouldAdvertise = false
        // Before releasing the radio, not after: `cancelConnection` needs the server that
        // `releaseRadio` is about to close (defect #23).
        dropClients()
        releaseRadio()
        core.allClientsGone()
        _serverState.value = ServerState.Idle
        // Nothing to restore: the adapter name is no longer touched (B4, defect #7).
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

    /**
     * Sends one frame and waits for the stack to acknowledge it through [onNotificationSent],
     * retrying while the stack reports itself busy.
     */
    private suspend fun notifyFrame(
        server: BluetoothGattServer,
        device: BluetoothDevice,
        characteristic: BluetoothGattCharacteristic,
        frame: ByteArray,
    ) {
        repeat(NOTIFY_MAX_ATTEMPTS) { attempt ->
            val ack = CompletableDeferred<Int>()
            notificationAcks[device.address] = ack

            val posted = postNotification(server, device, characteristic, frame)
            if (posted == STATUS_ERROR_GATT_WRITE_REQUEST_BUSY) {
                notificationAcks.remove(device.address)
                Log.w(TAG, "Stack busy notifying ${device.address}, attempt ${attempt + 1}")
                delay(NOTIFY_RETRY_BACKOFF_MILLIS * (attempt + 1))
                return@repeat
            }
            if (posted != STATUS_SUCCESS) {
                notificationAcks.remove(device.address)
                throw IOException("notifyCharacteristicChanged returned $posted")
            }

            val sent = withTimeoutOrNull(NOTIFY_ACK_TIMEOUT_MILLIS) { ack.await() }
            notificationAcks.remove(device.address)
            when (sent) {
                STATUS_SUCCESS -> return
                null -> throw IOException(
                    "Notification to ${device.address} was not acknowledged within " +
                        "${NOTIFY_ACK_TIMEOUT_MILLIS}ms"
                )
                else -> throw IOException("Notification failed with status $sent")
            }
        }
        throw IOException("Stack stayed busy after $NOTIFY_MAX_ATTEMPTS attempts")
    }

    /**
     * The API 33+ call takes the value as an argument and returns a status, so a refused
     * notification is visible. Before 33 the value lives on the characteristic and the call
     * returns a bare boolean, which is why this used to fail silently.
     */
    @Suppress("DEPRECATION")
    private fun postNotification(
        server: BluetoothGattServer,
        device: BluetoothDevice,
        characteristic: BluetoothGattCharacteristic,
        frame: ByteArray,
    ): Int = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        server.notifyCharacteristicChanged(device, characteristic, false, frame)
    } else {
        characteristic.value = frame
        if (server.notifyCharacteristicChanged(device, characteristic, false)) {
            STATUS_SUCCESS
        } else {
            STATUS_ERROR_UNKNOWN
        }
    }

    override fun release() {
        adapterWatch.cancel()
        stopAdvertising()
        scope.cancel()
    }

    // Last in the class on purpose: the collector can run at once on another thread, and
    // everything it touches (`_serverState`, `advertiseCallback`) must be initialised first.
    init {
        // A rename in Settings reaches scanners at once, not at the next server start.
        scope.launch {
            appPreferences.displayName.collect { name ->
                if (name == advertisedName) return@collect
                advertisedName = name
                if (_serverState.value == ServerState.Advertising) {
                    runCatching { advertiser?.stopAdvertising(advertiseCallback) }
                    advertise()
                }
            }
        }
    }
}
