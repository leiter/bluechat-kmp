package com.bluechat.data.ble

import com.bluechat.data.identity.LinkGate
import com.bluechat.data.protocol.Envelope
import com.bluechat.data.protocol.ProtocolCodec
import com.bluechat.domain.model.BleDevice
import com.bluechat.domain.model.ConnectionState
import com.bluechat.domain.model.PeerMessage
import com.bluechat.domain.identity.LocalIdentity
import com.bluechat.domain.repository.AppPreferences
import com.bluechat.domain.repository.BleController
import com.bluechat.domain.repository.BluetoothRadio
import com.juul.kable.Advertisement
import com.juul.kable.ExperimentalApi
import com.juul.kable.Peripheral
import com.juul.kable.Scanner
import com.juul.kable.State
import com.juul.kable.UnmetRequirementException
import com.juul.kable.UnmetRequirementReason
import com.juul.kable.WriteType
import com.juul.kable.characteristicOf
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.concurrent.Volatile
import kotlin.time.Clock

/**
 * The client side of the link, on kable.
 *
 * **Connection lifecycle (defect #16).** Every connection is a [Link]. [_connection] holds the
 * current one, and every piece of state that belongs to a connection checks it is still
 * current before it acts: a peripheral's late state events, a reconnect loop, a disconnect
 * that is still waiting for the radio. Before this, a slow disconnect could resume after the
 * user had already reconnected and wipe the new connection, and a second connect opened a
 * second GATT client beside the first. Both left a link that looked up and carried nothing.
 *
 * The rules that keep it straight:
 *  - [disconnect] detaches the link *before* it suspends, so cancelling the caller cannot
 *    skip the bookkeeping, and nothing that resumes later can touch a newer link;
 *  - [connect] closes any previous link before the new one connects: never two GATT clients;
 *  - every write has a deadline ([WRITE_TIMEOUT_MILLIS]). A write nobody acknowledges fails
 *    the message and drops the link, which hands it to the auto-reconnect.
 */
class KableCentralController internal constructor(
    private val appPreferences: AppPreferences,
    private val identity: LocalIdentity,
    private val scope: CoroutineScope,
    peripheralFor: ((deviceId: String) -> Peripheral?)?,
    /** 0 turns RSSI polling off: tests, whose `advanceUntilIdle()` an endless poll would hang. */
    private val rssiPollIntervalMillis: Long = RSSI_POLL_INTERVAL_MILLIS,
    /** Tests hand in advertisements; the app collects the real kable [Scanner]. */
    private val advertisements: (() -> Flow<Advertisement>)? = null,
    /**
     * Where all scan bookkeeping runs. Defaults to a serial dispatcher of its own; tests pass
     * their scheduler's, so `advanceTimeBy` drives the scan's own delays too.
     */
    scanDispatcher: CoroutineContext? = null,
    /** Whether Bluetooth can be used at all; reconnects and scan retries wait for it. */
    private val radio: BluetoothRadio = FixedBluetoothRadio(),
) : BleController {

    constructor(appPreferences: AppPreferences, identity: LocalIdentity, radio: BluetoothRadio) : this(
        appPreferences = appPreferences,
        identity = identity,
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
        peripheralFor = null,
        advertisements = null,
        scanDispatcher = null,
        radio = radio,
    )

    /** One connection attempt to one device. Replaced, never reused, on every (re)connect. */
    private inner class Link(val deviceId: String, val peripheral: Peripheral) {
        /** Reached Connected at least once: only then is losing it a reason to reconnect. */
        @Volatile
        var wasConnected = false

        /** Who is at the other end (M3). Only the inbound decoder calls [LinkGate.admit]. */
        val gate = LinkGate(identity)

        /** Our Hello went out; our profile must follow it, or the server's gate refuses it. */
        val helloSent = CompletableDeferred<Unit>()

        /** The server has our profile. Its gate drops anything from us before that. */
        val profileSent = CompletableDeferred<Unit>()

        /**
         * We admitted the server's profile: on a sealed link (F1), only now are its keys
         * trusted. Nothing but the handshake goes out before.
         */
        val peerAdmitted = CompletableDeferred<Unit>()

        val handshakeDone: Boolean get() = profileSent.isCompleted && peerAdmitted.isCompleted
    }

    /** Tests hand in fake peripherals; the app builds them from the last advertisement seen. */
    private val newPeripheral: (String) -> Peripheral? =
        peripheralFor ?: { deviceId -> advertisementCache[deviceId]?.let { Peripheral(it) } }

    /** Serialises the short moments that install or detach a [Link]. Never held across radio work. */
    private val lifecycle = Mutex()

    private val codec = ProtocolCodec(nextMessageId = { nextMessageId++ })
    private var nextMessageId: Int = 0

    /**
     * Bytes we may put in one write, header included. Resolved from the negotiated MTU once
     * connected; until then assume the pessimistic ATT default of 23 (20 usable).
     */
    @Volatile
    private var maxFrameSize: Int = DEFAULT_MAX_FRAME_SIZE

    private val messageCharacteristic = characteristicOf(
        service = BleGattProfile.SERVICE_UUID,
        characteristic = BleGattProfile.CHARACTERISTIC_MESSAGE_UUID,
    )

    private val _scannedDevices = MutableStateFlow<List<BleDevice>>(emptyList())
    override val scannedDevices: StateFlow<List<BleDevice>> = _scannedDevices.asStateFlow()

    private val _connectionState = MutableStateFlow(ConnectionState.Disconnected)
    override val connectionState: StateFlow<ConnectionState> = _connectionState.asStateFlow()

    private val _lastError = MutableStateFlow<String?>(null)
    override val lastError: StateFlow<String?> = _lastError.asStateFlow()

    private val _reconnectAttempt = MutableStateFlow(0)
    override val reconnectAttempt: StateFlow<Int> = _reconnectAttempt.asStateFlow()

    private val _rssi = MutableStateFlow<Int?>(null)
    override val rssi: StateFlow<Int?> = _rssi.asStateFlow()

    /** The current link, or null. See the class comment: everything checks against this. */
    private val _connection = MutableStateFlow<Link?>(null)

    private val _connectedDeviceId = MutableStateFlow<String?>(null)
    override val connectedDeviceId: StateFlow<String?> = _connectedDeviceId.asStateFlow()

    private var scanJob: Job? = null
    private var stateObserverJob: Job? = null
    private var reconnectJob: Job? = null
    private var rssiPollingJob: Job? = null

    @Volatile
    private var autoReconnectEnabled = true

    private val advertisementCache = mutableMapOf<String, Advertisement>()

    // Lazy: building a kable Scanner touches the platform's Bluetooth classes, which the
    // lifecycle tests (no scanning) cannot provide on the JVM.
    private val scanner by lazy { Scanner {
        filters {
            match {
                services = listOf(BleGattProfile.SERVICE_UUID)
            }
        }
    } }

    /**
     * Follows whichever peripheral is currently connected. Collecting this before a connection
     * exists is safe: it simply produces nothing until one exists, then switches over. The
     * previous `get()`-based version captured a null peripheral once and stayed empty forever.
     *
     * Because it keys off [_connection], an auto-reconnect that swaps in a new peripheral also
     * re-subscribes here -- which is why the reconnect path must publish to [_connection].
     *
     * Decoded once and shared (see [inboundMessages]): the coordinator and an open chat screen
     * both collect this, and decoding per collector against the one shared reassembler lost
     * multi-frame messages.
     */
    override val incomingMessages: Flow<PeerMessage> = inboundMessages(
        connection = _connection.map { link ->
            link?.let {
                InboundConnection(it.deviceId, it.peripheral.observe(messageCharacteristic)) { envelope ->
                    admit(it, envelope)
                }
            }
        },
        codec = codec,
        scope = scope,
        onStreamError = { e -> _lastError.value = "Lost message stream: ${e.message}" },
    )

    override fun startScan() {
        _lastError.value = null
        setScanHold(SCAN_HOLDER_PICKER, true)
    }

    override fun stopScan() {
        setScanHold(SCAN_HOLDER_PICKER, false)
    }

    /**
     * All scan state is touched on this one serial dispatcher, so holders, the scan job and
     * the pending stop never race, without a lock.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    private val scanControl: CoroutineContext =
        scanDispatcher ?: Dispatchers.Default.limitedParallelism(1)
    private val scanHolders = mutableSetOf<String>()
    private var pendingScanStop: Job? = null

    override fun setScanHold(holder: String, active: Boolean) {
        scope.launch(scanControl) {
            if (active) scanHolders += holder else scanHolders -= holder

            if (scanHolders.isNotEmpty()) {
                pendingScanStop?.cancel()
                pendingScanStop = null
                // Also restarts a scan that died, e.g. on missing permission: the screen
                // re-acquires its hold when it resumes after the permission dialog.
                if (scanJob?.isActive != true) launchScan()
            } else if (scanJob?.isActive == true && pendingScanStop == null) {
                // Stop a little later, so moving between two screens that both hold the scan
                // does not restart it. Android silently stops delivering results to an app
                // that starts more than five scans in 30 seconds.
                pendingScanStop = scope.launch(scanControl) {
                    delay(SCAN_STOP_GRACE_MILLIS)
                    if (scanHolders.isEmpty()) {
                        scanJob?.cancel()
                        scanJob = null
                    }
                    pendingScanStop = null
                }
            }
        }
    }

    private fun launchScan() {
        scanJob = scope.launch {
            // Results age out instead of being cleared on every start (defect #12): a device
            // that stopped advertising leaves the list, one still in range stays.
            val pruning = launch {
                while (true) {
                    pruneStaleDevices()
                    delay(SCAN_PRUNE_INTERVAL_MILLIS)
                }
            }
            try {
                // Keep trying while somebody holds the scan (defect #21). A scan that dies
                // because Bluetooth or Location is off used to end the job and leave its
                // message on screen for good: nothing watches those switches, so turning one
                // back on could not clear the banner, and only pressing Start Scan again did.
                // Retrying is what notices the cause is fixed. The interval is well clear of
                // Android's limit of five scans in 30 seconds -- a tighter loop would get the
                // app silently degraded to an opportunistic scan, which is this defect with
                // no message at all.
                while (true) {
                    try {
                        collectAdvertisements()
                        return@launch
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        // Never swallow this: a failed scan is otherwise indistinguishable
                        // from "no devices nearby", which is extremely hard to diagnose.
                        // Logged raw as well: the message on screen is rewritten for the user,
                        // and a scan failure that left no trace cost time to diagnose twice.
                        log("scan failed: ${e::class.simpleName}: ${e.message}")
                        _lastError.value = describeScanFailure(e)
                        // With the radio off, retry the moment it is back rather than up to
                        // 10 s later; only then can the scan clear this message. One scan per
                        // switch-on stays well inside Android's five per 30 seconds.
                        if (radio.state.value.isProblem) {
                            radio.state.first { !it.isProblem }
                            // The cause is gone; don't leave it up for the retry's grace period.
                            _lastError.compareAndSet(BLUETOOTH_OFF_SCAN_MESSAGE, null)
                        } else {
                            delay(SCAN_RETRY_MILLIS)
                        }
                    }
                }
            } finally {
                // Ends the job, so the next hold starts a fresh scan.
                pruning.cancel()
            }
        }
    }

    /**
     * One attempt at scanning. Throws what the platform threw, so [launchScan] can retry.
     *
     * The error is cleared only once an attempt has survived [SCAN_OK_GRACE_MILLIS]: an
     * unmet requirement throws almost at once, so clearing it before the attempt would blink
     * the banner off and on at every retry, and clearing it on the first advertisement would
     * leave it up in a room with nobody else in it.
     */
    private suspend fun collectAdvertisements() = coroutineScope {
        // A child of this attempt, not of the controller's scope: a cancelled scan must take
        // it with it, or it would clear the error after the scan it belonged to is gone.
        val clearErrorIfItKeepsRunning = launch {
            delay(SCAN_OK_GRACE_MILLIS)
            _lastError.value = null
        }
        try {
            advertisementSource().collect { advertisement ->
                    val id = advertisement.identifier.toString()
                    advertisementCache[id] = advertisement
                    _scannedDevices.update { devices ->
                        val existing = devices.indexOfFirst { it.identifier == id }
                        val device = BleDevice(
                            identifier = id,
                            // `peripheralName` is what the device is broadcasting right now;
                            // `name` is the OS's cached name for that address, which can be stale
                            // for as long as the cache lives. Preferring the cache made a peer go
                            // on showing a name it had stopped advertising -- visible as soon as
                            // B4 stopped renaming the adapter, when a server advertising "Pixel 2"
                            // still listed as "Bluechat" on a phone that had seen the old build.
                            //
                            // Our own service data comes first (M1): the name a Bluechat server
                            // advertises for itself, the same on every scan. An iOS server sends
                            // it as its local name instead, which `peripheralName` reads.
                            name = AdvertisedName.decode(advertisement.serviceData(BleGattProfile.SERVICE_UUID))
                                ?: advertisement.peripheralName
                                ?: advertisement.name,
                            rssi = advertisement.rssi,
                            lastSeenAt = Clock.System.now().toEpochMilliseconds(),
                        )
                        if (existing >= 0) {
                            devices.toMutableList().apply { set(existing, device) }
                        } else {
                            devices + device
                        }
                    }
                }
        } finally {
            clearErrorIfItKeepsRunning.cancel()
        }
    }

    private fun advertisementSource(): Flow<Advertisement> =
        advertisements?.invoke() ?: scanner.advertisements

    private fun pruneStaleDevices() {
        val cutoff = Clock.System.now().toEpochMilliseconds() - BleDevice.NEARBY_WINDOW_MILLIS
        _scannedDevices.update { devices -> devices.filter { it.lastSeenAt >= cutoff } }
    }

    override fun clearError() {
        _lastError.value = null
    }

    override suspend fun connect(deviceId: String) {
        val peripheral = newPeripheral(deviceId)
        if (peripheral == null) {
            _lastError.value = "Device is no longer in range. Scan again."
            _connectionState.value = ConnectionState.Disconnected
            return
        }
        _lastError.value = null

        val link = Link(deviceId, peripheral)
        val previous = lifecycle.withLock {
            val old = detachLocked()
            _connection.value = link
            _connectedDeviceId.value = deviceId
            _connectionState.value = ConnectionState.Connecting
            old
        }
        log("connect $deviceId" + (previous?.let { " (closing the previous link to ${it.deviceId} first)" } ?: ""))
        // Never two GATT clients at once (#16): the old link goes before the new one connects.
        previous?.let { close(it) }
        observePeripheralState(link)

        val backoffDelays = longArrayOf(1000L, 2000L, 4000L)
        var lastException: Exception? = null
        for (attempt in backoffDelays.indices) {
            if (_connection.value !== link) {
                // Disconnected, or connected elsewhere, while we were trying.
                close(link)
                return
            }
            try {
                peripheral.connect()
                onConnected(link)
                return
            } catch (e: CancellationException) {
                abandon(link)
                throw e
            } catch (e: Exception) {
                lastException = e
                log("connect attempt ${attempt + 1} to $deviceId failed: ${e.message}")
                if (attempt < backoffDelays.lastIndex) delay(backoffDelays[attempt])
            }
        }

        if (abandon(link)) {
            _lastError.value = describeConnectFailure(lastException)
            throw lastException!!
        }
    }

    /**
     * Detaches [link] if it is still current, then closes it.
     * @return whether it was current, i.e. whether the failure is still this caller's to report.
     */
    private suspend fun abandon(link: Link): Boolean {
        val wasCurrent = lifecycle.withLock {
            (_connection.value === link).also { if (it) detachLocked() }
        }
        close(link)
        return wasCurrent
    }

    /**
     * Mirrors the current link's state, and turns an unexpected drop into a reconnect.
     * Events from any other link are stale and ignored: a disconnect the user asked for has
     * already detached its link, so its "Disconnected" never reaches this.
     */
    private fun observePeripheralState(link: Link) {
        stateObserverJob?.cancel()
        stateObserverJob = link.peripheral.state.onEach { state ->
            if (_connection.value !== link) return@onEach
            when (state) {
                is State.Connecting -> if (link.wasConnected) _connectionState.value = ConnectionState.Connecting

                is State.Connected -> {
                    link.wasConnected = true
                    _connectionState.value = ConnectionState.Connected
                    _reconnectAttempt.value = 0
                    // A link that is up retires whatever we last said was wrong with it. The
                    // alternative was watching a stale "Device is no longer in range" in the
                    // picker while the chat behind it was happily connected.
                    _lastError.value = null
                    startRssiPolling()
                }

                is State.Disconnecting -> if (link.wasConnected) {
                    _connectionState.value = ConnectionState.Disconnecting
                    stopRssiPolling()
                }

                is State.Disconnected -> {
                    // Before the first Connected this is a failed attempt, which [connect]'s
                    // own retries handle; reconnecting here as well would race them.
                    if (!link.wasConnected) return@onEach
                    stopRssiPolling()
                    _rssi.value = null
                    log("link to ${link.deviceId} dropped: ${state.status}")
                    if (autoReconnectEnabled) {
                        startAutoReconnect(link)
                    } else {
                        _connectionState.value = ConnectionState.Disconnected
                    }
                }
            }
        }.launchIn(scope)
    }

    @OptIn(ExperimentalApi::class)
    private fun startRssiPolling() {
        rssiPollingJob?.cancel()
        if (rssiPollIntervalMillis <= 0) return
        rssiPollingJob = scope.launch {
            while (true) {
                runCatching {
                    val p = _connection.value?.peripheral
                    if (p != null && _connectionState.value == ConnectionState.Connected) {
                        _rssi.value = p.rssi()
                    }
                }
                delay(rssiPollIntervalMillis)
            }
        }
    }

    private fun stopRssiPolling() {
        rssiPollingJob?.cancel()
        rssiPollingJob = null
    }

    /**
     * Walks an exponential backoff trying to get the same peer back, each attempt on a fresh
     * peripheral. Stops as soon as [lost] is no longer the link it is replacing: the user
     * disconnected or connected elsewhere meanwhile.
     *
     * Re-runs [onConnected] on success. A reconnect produces a *new* GATT connection with the
     * MTU back at the 23-byte default and a peer that has forgotten who we are, so skipping
     * that would silently drop every later message back to 20-byte frames.
     */
    private fun startAutoReconnect(lost: Link) {
        reconnectJob?.cancel()
        reconnectJob = scope.launch {
            val deviceId = lost.deviceId
            var current = lost
            var attempt = 0
            while (attempt < MAX_RECONNECT_ATTEMPTS) {
                if (_connection.value !== current) return@launch
                _connectionState.value = ConnectionState.Reconnecting
                if (radio.state.value.isProblem) {
                    // Off (or not allowed): every attempt would fail at once and use up the
                    // five, so an outage of more than ~2 minutes used to need a manual
                    // reconnect. Wait for the radio instead, however long, and count afresh.
                    log("waiting for Bluetooth to reconnect to $deviceId")
                    _reconnectAttempt.value = 0
                    radio.state.first { !it.isProblem }
                    attempt = 0
                    continue
                }
                _reconnectAttempt.value = attempt + 1

                var peripheral = newPeripheral(deviceId)
                if (peripheral == null) {
                    // Lost the advertisement; go looking for it again. Its own hold, so this
                    // neither stops nor is stopped by the picker's or the chat list's scan.
                    setScanHold(SCAN_HOLDER_RECONNECT, true)
                    delay(RECONNECT_SCAN_MILLIS)
                    setScanHold(SCAN_HOLDER_RECONNECT, false)
                    peripheral = newPeripheral(deviceId)
                }

                if (peripheral != null) {
                    val next = Link(deviceId, peripheral)
                    val installed = lifecycle.withLock {
                        (_connection.value === current).also { mine ->
                            if (mine) {
                                codec.forget(deviceId)
                                maxFrameSize = DEFAULT_MAX_FRAME_SIZE
                                // Publish before connecting, so incomingMessages re-subscribes
                                // to the new peripheral rather than the dead one.
                                _connection.value = next
                            }
                        }
                    }
                    if (!installed) {
                        close(next)
                        return@launch
                    }
                    close(current)
                    current = next
                    observePeripheralState(next)
                    log("reconnect attempt ${attempt + 1} to $deviceId")

                    val reconnected = try {
                        peripheral.connect()
                        onConnected(next)
                        true
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        log("reconnect attempt ${attempt + 1} failed: ${e.message}")
                        false
                    }
                    if (reconnected) {
                        _reconnectAttempt.value = 0
                        // As a manual connect does: "stopped responding. Reconnecting…" is no
                        // longer true, and the chat list's banner would otherwise keep it.
                        _lastError.value = null
                        return@launch
                    }
                }

                // The radio went off during this attempt: that is why it failed, so it does not
                // count. The loop waits for the radio at the top.
                if (radio.state.value.isProblem) continue
                if (attempt < MAX_RECONNECT_ATTEMPTS - 1) {
                    delay(RECONNECT_BACKOFF_MILLIS[attempt])
                }
                attempt++
            }

            // This job is reconnectJob: unregister it, or detaching would cancel it mid-way.
            reconnectJob = null
            if (abandon(current)) {
                _lastError.value = "Lost the connection and could not get it back."
            }
        }
    }

    /**
     * kable reports why a scan cannot run, but in its own words; the user needs to know what to
     * do. Off and location-off come typed; unauthorized and unsupported only as a message.
     */
    internal fun describeScanFailure(e: Throwable): String {
        if (e is UnmetRequirementException) {
            return when (e.reason) {
                UnmetRequirementReason.BluetoothDisabled -> BLUETOOTH_OFF_SCAN_MESSAGE
                UnmetRequirementReason.LocationServicesDisabled ->
                    "Location is off. This Android version needs it to scan for Bluetooth devices."
            }
        }
        val message = e.message.orEmpty()
        return when {
            "authorized" in message || "permission" in message.lowercase() ->
                "Bluechat is not allowed to use Bluetooth. Allow it in the system settings."
            "support" in message -> "This device does not support Bluetooth Low Energy."
            else -> "Scan failed: ${e.message ?: e::class.simpleName}"
        }
    }

    /**
     * A stale GATT service cache on a bonded device is by far the most common cause of a
     * "service not found" failure, and the raw exception gives the user no hint, so spell
     * the recovery out instead.
     */
    private fun describeConnectFailure(cause: Exception?): String {
        val serviceMissing = generateSequence(cause as Throwable?) { it.cause }
            .any { it.message?.contains("not found", ignoreCase = true) == true }
        return if (serviceMissing) {
            "Could not find the chat service on this device. If the two phones are paired, " +
                "Android may be serving a stale GATT cache - unpair them and try again."
        } else {
            val detail = cause?.message ?: cause?.let { it::class.simpleName } ?: "unknown error"
            "Connection failed after 3 attempts: $detail"
        }
    }

    /**
     * Detaches the link first and only then waits for the radio, so the bookkeeping cannot be
     * skipped by a caller that goes away (a screen's scope), and a disconnect still running
     * when the user reconnects cannot touch the new link (#16).
     */
    override suspend fun disconnect() {
        val link = lifecycle.withLock { detachLocked() } ?: return
        log("disconnect ${link.deviceId}")
        close(link)
    }

    override fun disconnectIntentionally() {
        scope.launch { runCatching { disconnect() } }
    }

    /**
     * Forgets the current link and resets everything that belonged to it. Must hold
     * [lifecycle]. The link is returned for the caller to [close] outside the lock.
     */
    private fun detachLocked(): Link? {
        reconnectJob?.cancel()
        reconnectJob = null
        stateObserverJob?.cancel()
        stateObserverJob = null
        stopRssiPolling()
        _rssi.value = null
        _reconnectAttempt.value = 0
        maxFrameSize = DEFAULT_MAX_FRAME_SIZE

        val link = _connection.value
        _connection.value = null
        _connectedDeviceId.value = null
        _connectionState.value = ConnectionState.Disconnected
        link?.let { codec.forget(it.deviceId) }
        return link
    }

    /**
     * Disconnects and releases a link that is no longer current. Not cancellable: a link that
     * is half torn down is exactly the zombie this class is trying not to leave behind.
     * kable's own teardown closes the GATT client.
     */
    private suspend fun close(link: Link) = withContext(NonCancellable) {
        withTimeoutOrNull(CLOSE_TIMEOUT_MILLIS) { runCatching { link.peripheral.disconnect() } }
            ?: log("disconnect from ${link.deviceId} timed out; releasing it anyway")
        runCatching { link.peripheral.close() }
    }

    override fun enableAutoReconnect(enabled: Boolean) {
        autoReconnectEnabled = enabled
        if (!enabled) {
            reconnectJob?.cancel()
            _reconnectAttempt.value = 0
        }
    }

    /**
     * Settles the per-write budget and tells the peer who we are. Until the profile arrives the
     * other side only knows our Bluetooth address, which is not an identity.
     */
    private suspend fun onConnected(link: Link) {
        val peripheral = link.peripheral
        // What the negotiation agreed, straight from its own result: reading kable's MTU
        // state here instead raced the callback that fills it, and framed whole links at 20
        // bytes (defect #18).
        val negotiatedMtu = peripheral.requestLargeMtu()
        val reportedMax = runCatching {
            peripheral.maximumWriteValueLengthForType(WriteType.WithResponse)
        }.getOrNull()
        val frameSize = frameSizeFrom(negotiatedMtu, reportedMax)
        if (_connection.value !== link) return
        maxFrameSize = frameSize
        log("connected to ${link.deviceId}, frame size $frameSize")

        // M3: the handshake starts with our Hello. Our profile follows once the server's Hello
        // (or, from an older build, its unsigned profile) arrives: see [admit].
        runCatching { writeEnvelope(link, link.gate.hello()) }
            .onFailure { log("hello to ${link.deviceId} failed: ${it.message}") }
        link.helloSent.complete(Unit)
    }

    /** Runs [link]'s gate over one inbound envelope; returns what may reach the app. */
    private fun admit(link: Link, envelope: Envelope): Envelope? {
        val admission = link.gate.admit(envelope)
        admission.refused?.let { log("refused from ${link.deviceId}: $it") }
        if (admission.identityFailure && _connection.value === link) {
            // Not only the log (M3): the user sees a server that says nothing, and should know why.
            _lastError.value = IDENTITY_FAILED_MESSAGE
        }
        if (admission.deliver is Envelope.Profile) {
            // The peer proved itself after all (or a later, clean handshake did).
            _lastError.compareAndSet(IDENTITY_FAILED_MESSAGE, null)
            link.peerAdmitted.complete(Unit)
        }
        if (admission.answerWithProfile) scope.launch { sendProfile(link) }
        return admission.deliver
    }

    private suspend fun sendProfile(link: Link) {
        withTimeoutOrNull(HANDSHAKE_TIMEOUT_MILLIS) { link.helloSent.await() } ?: return
        if (_connection.value !== link) return
        runCatching { writeEnvelope(link, link.gate.profile(appPreferences.displayName.first())) }
            .onSuccess {
                link.profileSent.complete(Unit)
                // A send that timed out waiting for this can be tried again now.
                _lastError.compareAndSet(HANDSHAKE_TIMEOUT_MESSAGE, null)
            }
            .onFailure { log("profile to ${link.deviceId} failed: ${it.message}") }
    }

    /**
     * The current link once both profiles are through, waiting up to
     * [HANDSHAKE_TIMEOUT_MILLIS] for a link that has just come up; `null` if it does not get
     * there. Sending earlier would be dropped by the server's gate, and on a sealed link we
     * would not yet trust its keys (F1).
     */
    private suspend fun handshakenLink(): Link? {
        val link = _connection.value ?: return null
        return withTimeoutOrNull(HANDSHAKE_TIMEOUT_MILLIS) {
            link.profileSent.await()
            link.peerAdmitted.await()
        }?.let { link }
    }

    override suspend fun send(messageId: String, body: String, conversationId: String?) {
        _connection.value ?: error("Not connected")
        val link = handshakenLink() ?: run {
            // The chat screen only marks the message Failed; this says why, until the handshake
            // completes (see sendProfile) or the next link comes up.
            _lastError.value = HANDSHAKE_TIMEOUT_MESSAGE
            error(HANDSHAKE_TIMEOUT_MESSAGE)
        }
        writeEnvelope(
            link,
            Envelope.Text(
                senderId = identity.peerId,
                messageId = messageId,
                sentAt = Clock.System.now().toEpochMilliseconds(),
                body = body,
                conversationId = conversationId,
            ),
        )
    }

    override suspend fun sendReadReceipt(messageId: String) {
        val link = handshakenLink() ?: return
        runCatching {
            writeEnvelope(
                link,
                Envelope.ReadReceipt(senderId = identity.peerId, messageId = messageId),
            )
        }
    }

    override suspend fun sendTypingIndicator(isTyping: Boolean) {
        // Best effort by design: a dropped typing signal is not worth surfacing to the user.
        // Not worth waiting for a handshake either.
        val link = _connection.value?.takeIf { it.handshakeDone } ?: return
        runCatching {
            writeEnvelope(
                link,
                Envelope.Typing(senderId = identity.peerId, isTyping = isTyping),
            )
        }
    }

    /**
     * Writes an envelope as one or more frames, each within the negotiated MTU.
     *
     * [WriteType.WithResponse] is required, not a preference: the characteristic only declares
     * PROPERTY_WRITE, so kable's default of WithoutResponse makes every send fail.
     *
     * Each frame has [WRITE_TIMEOUT_MILLIS] to be acknowledged. Without a deadline, a write
     * into a dead link waited forever and the message sat at "Sending" (#16). One that times
     * out fails the message and drops the link, so the auto-reconnect gets a fresh one.
     */
    private suspend fun writeEnvelope(link: Link, envelope: Envelope) {
        codec.encode(link.gate.seal(envelope), maxFrameSize).forEach { frame ->
            val acknowledged = withTimeoutOrNull(WRITE_TIMEOUT_MILLIS) {
                link.peripheral.write(messageCharacteristic, frame, WriteType.WithResponse)
                true
            }
            if (acknowledged == null) {
                onLinkUnresponsive(link)
                throw IllegalStateException(
                    "The other phone did not acknowledge a write within ${WRITE_TIMEOUT_MILLIS}ms"
                )
            }
        }
    }

    /** Drops a link that stopped answering. Its Disconnected state starts the auto-reconnect. */
    private fun onLinkUnresponsive(link: Link) {
        if (_connection.value !== link) return
        log("write to ${link.deviceId} was not acknowledged; dropping the link")
        _lastError.value = "The connection stopped responding. Reconnecting…"
        scope.launch { runCatching { link.peripheral.disconnect() } }
    }

    private fun log(message: String) = bleLog("Central", message)

    override fun release() {
        scanJob?.cancel()
        stopRssiPolling()
        reconnectJob?.cancel()
        stateObserverJob?.cancel()
        scope.cancel()
    }

    internal companion object {
        /** ATT default MTU of 23 minus the 3-byte ATT header. */
        const val DEFAULT_MAX_FRAME_SIZE = 20

        /** How long one frame may wait for the peer's write response. */
        const val WRITE_TIMEOUT_MILLIS = 5_000L

        /** How long a send waits for a link that has just come up to finish its handshake (M3). */
        const val HANDSHAKE_TIMEOUT_MILLIS = 5_000L

        internal const val BLUETOOTH_OFF_SCAN_MESSAGE = "Bluetooth is off. Turn it on to find people nearby."

        internal const val IDENTITY_FAILED_MESSAGE =
            "The other phone failed the identity check, so Bluechat ignores what it sends."
        internal const val HANDSHAKE_TIMEOUT_MESSAGE =
            "The other phone has not finished the identity check yet, so the message was not sent. " +
                "Try again in a moment."

        /** How long tearing down a link may take before it is released regardless. */
        const val CLOSE_TIMEOUT_MILLIS = 5_000L

        private const val MAX_RECONNECT_ATTEMPTS = 5
        const val RSSI_POLL_INTERVAL_MILLIS = 2000L
        private const val RECONNECT_SCAN_MILLIS = 2000L
        private const val SCAN_STOP_GRACE_MILLIS = 2000L
        private const val SCAN_PRUNE_INTERVAL_MILLIS = 5000L

        /** Well clear of Android's "five scans in 30 seconds" throttle. See [launchScan]. */
        private const val SCAN_RETRY_MILLIS = 10_000L

        /** How long an attempt must survive before it counts as a working scan. */
        private const val SCAN_OK_GRACE_MILLIS = 1500L
        private const val SCAN_HOLDER_PICKER = "picker"
        private const val SCAN_HOLDER_RECONNECT = "reconnect"
        private val RECONNECT_BACKOFF_MILLIS = longArrayOf(1000L, 2000L, 4000L, 8000L, 16000L)
    }
}
