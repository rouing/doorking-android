package com.doorking.gate.feature.admin.bridge

import android.content.Context
import com.doorking.gate.core.coroutines.runCatchingNonFatal
import com.doorking.gate.core.network.BridgeBleException
import com.doorking.gate.core.network.BridgeLanClient
import com.doorking.gate.core.network.BridgeLanException
import com.doorking.gate.core.network.BridgeLanOtaProgress
import com.doorking.gate.core.network.BridgeProvisionInfo
import java.net.InetAddress
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import javax.net.SocketFactory
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull

/**
 * Target bridge for a LAN provisioning connection, optionally bound to the [android.net.Network]
 * returned by Android NSD discovery or the Android 17 per-service system picker.
 */
data class BridgeLanTarget(
    val host: String,
    val socketFactory: SocketFactory? = null,
    val addressResolver: ((String) -> Array<InetAddress>)? = null
)

data class BridgeProvisionSessionState(
    val connectedLanHost: String? = null,
    val info: BridgeProvisionInfo? = null,
    val sec2Unlocked: Boolean = false,
    val sec2User: String = "",
    val sec2Pass: String = "",
    val activeBusyOps: Int = 0,
    val feedback: BridgeFeedback? = null,
    val bleConnected: Boolean = false,
    val bleHasOtaCharacteristic: Boolean = false,
    val lastSavedPayloadHash: ByteArray? = null
) {
    val busy: Boolean
        get() = activeBusyOps > 0

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is BridgeProvisionSessionState) return false
        return connectedLanHost == other.connectedLanHost &&
            info == other.info &&
            sec2Unlocked == other.sec2Unlocked &&
            sec2User == other.sec2User &&
            sec2Pass == other.sec2Pass &&
            activeBusyOps == other.activeBusyOps &&
            feedback == other.feedback &&
            bleConnected == other.bleConnected &&
            bleHasOtaCharacteristic == other.bleHasOtaCharacteristic &&
            lastSavedPayloadHash.contentEquals(other.lastSavedPayloadHash)
    }

    override fun hashCode(): Int {
        var result = connectedLanHost?.hashCode() ?: 0
        result = 31 * result + (info?.hashCode() ?: 0)
        result = 31 * result + sec2Unlocked.hashCode()
        result = 31 * result + sec2User.hashCode()
        result = 31 * result + sec2Pass.hashCode()
        result = 31 * result + activeBusyOps
        result = 31 * result + (feedback?.hashCode() ?: 0)
        result = 31 * result + bleConnected.hashCode()
        result = 31 * result + bleHasOtaCharacteristic.hashCode()
        result = 31 * result + (lastSavedPayloadHash?.contentHashCode() ?: 0)
        return result
    }
}

/**
 * Lifecycle-aware controller for a LAN or BLE local provisioning session.
 *
 * Owns the active [BridgeLanClient.BridgeLanSec2Session] / [AndroidBridgeBleSession], derives
 * [BridgeProvisionSessionState.sec2Unlocked] from live session state, clears credentials on
 * unlock/disconnect, hashes the last saved payload with SHA-256, and serializes + awaits
 * `ota_abort` and `logout()` before any new session command or sheet dismissal.
 */
class BridgeProvisionSessionController(
    initialUsername: String = "",
    initialPassword: String = "",
    private val lanClientFactory: (BridgeLanTarget) -> BridgeLanClient = { target ->
        BridgeLanClient(
            host = target.host,
            socketFactory = target.socketFactory,
            addressResolver = target.addressResolver
        )
    }
) {
    private val cleanupScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val opMutex = Mutex()

    @Volatile private var lanClient: BridgeLanClient? = null

    @Volatile private var lanSession: BridgeLanClient.BridgeLanSec2Session? = null

    @Volatile private var bleSession: AndroidBridgeBleSession? = null
    private val otaJob = AtomicReference<Job?>(null)

    @Volatile internal var cleanupJob: Job? = null
    private val disposed = AtomicBoolean(false)

    private val _state = MutableStateFlow(
        BridgeProvisionSessionState(
            sec2User = initialUsername,
            sec2Pass = initialPassword
        )
    )
    val state: StateFlow<BridgeProvisionSessionState> = _state.asStateFlow()

    fun applyPrefillCredentials(username: String, password: String) {
        if (disposed.get() || _state.value.sec2Unlocked) return
        if (username.isBlank() && password.isEmpty()) return
        _state.update { cur ->
            if (cur.sec2User.isNotEmpty() || cur.sec2Pass.isNotEmpty()) {
                cur
            } else {
                cur.copy(sec2User = username, sec2Pass = password)
            }
        }
    }

    fun setSec2User(user: String) {
        _state.update { it.copy(sec2User = user) }
    }

    fun setSec2Pass(pass: String) {
        _state.update { it.copy(sec2Pass = pass) }
    }

    suspend fun <T> runBusy(clearFeedback: Boolean = true, block: suspend () -> T): T {
        _state.update {
            it.copy(
                activeBusyOps = it.activeBusyOps + 1,
                feedback = if (clearFeedback) null else it.feedback
            )
        }
        try {
            return block()
        } finally {
            _state.update { it.copy(activeBusyOps = (it.activeBusyOps - 1).coerceAtLeast(0)) }
        }
    }

    fun setFeedback(feedback: BridgeFeedback?) {
        _state.update { it.copy(feedback = feedback) }
    }

    fun matchesLastSavedPayload(payloadJson: String): Boolean {
        val saved = _state.value.lastSavedPayloadHash ?: return false
        return sha256Payload(payloadJson).contentEquals(saved)
    }

    // --- LAN operations ---

    suspend fun connectLan(host: String) = connectLan(BridgeLanTarget(host))

    suspend fun connectLan(target: BridgeLanTarget) = runLocked(cancelOta = true) {
        val hadSession = lanSession != null || bleSession != null || _state.value.info != null
        logoutAndCloseLanLocked()
        lanClient = null
        if (hadSession) clearCredentialsLocked()
        _state.update {
            it.copy(
                connectedLanHost = null,
                info = null,
                lastSavedPayloadHash = null,
                sec2Unlocked = false
            )
        }
        val client = lanClientFactory(target)
        val loaded = client.getInfo()
        lanClient = client
        _state.update { it.copy(connectedLanHost = client.host, info = loaded) }
        null
    }

    suspend fun refreshLanInfo() = runLocked {
        val active = lanSession?.takeIf { it.isOpen }
        val loaded = if (active != null) {
            BridgeLanClient.parseInfo(active.command("""{"op":"info"}"""))
        } else {
            requireConnectedLanClientLocked().getInfo()
        }
        _state.update { it.copy(info = loaded) }
        null
    }

    suspend fun unlockLanSec2() {
        val user = _state.value.sec2User.trim()
        val pass = _state.value.sec2Pass
        if (user.isBlank() || pass.isEmpty()) return

        // Clear secrets from UI state immediately; keep only local parameters for the handshake.
        _state.update { it.copy(sec2User = "", sec2Pass = "") }
        runLocked(cancelOta = true) {
            logoutAndCloseLanLocked()
            try {
                val opened = requireConnectedLanClientLocked().openSec2Session(user, pass)
                lanSession = opened
                val parsed = BridgeLanClient.parseInfo(opened.command("""{"op":"info"}"""))
                _state.update { it.copy(info = parsed) }
                BridgeFeedback(BridgeFeedbackSeverity.SUCCESS, "Security 2 unlocked over LAN.")
            } catch (t: Throwable) {
                logoutAndCloseLanLocked()
                throw t
            }
        }
    }

    suspend fun blinkLan() = runLocked {
        val cmd = """{"op":"identify"}"""
        if (_state.value.info?.sec2Required == true) {
            requireLanSessionLocked().command(cmd)
        } else {
            requireConnectedLanClientLocked().sendCommand(cmd)
        }
        BridgeFeedback(BridgeFeedbackSeverity.SUCCESS, "Identify LED blink sent over LAN.")
    }

    suspend fun configureLan(payloadJson: String): Boolean = opMutex.withLock {
        val sec2Required = _state.value.info?.sec2Required == true
        try {
            val reply = if (sec2Required) {
                requireLanSessionLocked().command(payloadJson)
            } else {
                requireConnectedLanClientLocked().sendCommand(payloadJson)
            }
            val hash = sha256Payload(payloadJson)
            _state.update {
                it.copy(
                    lastSavedPayloadHash = hash,
                    sec2Unlocked = currentUnlockedLocked()
                )
            }
            reply.restartsBridge()
        } catch (t: Throwable) {
            _state.update { it.copy(sec2Unlocked = currentUnlockedLocked()) }
            throw t
        }
    }

    suspend fun flashLanOta(bytes: ByteArray, boardVariant: String, onProgress: (BridgeLanOtaProgress) -> Unit) {
        opMutex.withLock {
            val activeInfo = _state.value.info
            try {
                if (activeInfo?.sec2Required == true) {
                    requireLanSessionLocked().flashOta(bytes, boardVariant, onProgress)
                } else {
                    requireConnectedLanClientLocked().flashLanOta(
                        bytes = bytes,
                        boardVariant = boardVariant,
                        info = activeInfo,
                        onProgress = onProgress
                    )
                }
            } finally {
                _state.update { it.copy(sec2Unlocked = currentUnlockedLocked()) }
            }
        }
    }

    // --- BLE operations ---

    suspend fun connectBle(context: Context, device: android.bluetooth.BluetoothDevice) = runLocked(
        cancelOta = true,
        errorFallback = { it.message ?: "Bluetooth connection failed." }
    ) {
        val hadSession = lanSession != null || bleSession != null || _state.value.info != null
        closeBleLocked()
        if (hadSession) clearCredentialsLocked()
        _state.update {
            it.copy(
                info = null,
                bleConnected = false,
                bleHasOtaCharacteristic = false,
                lastSavedPayloadHash = null,
                sec2Unlocked = false
            )
        }
        val connected = AndroidBridgeBleSession.connect(context, device)
        bleSession = connected
        _state.update {
            it.copy(
                info = connected.info,
                bleConnected = true,
                bleHasOtaCharacteristic = connected.hasOtaCharacteristic
            )
        }
        null
    }

    suspend fun refreshBleInfo() = runLocked(
        errorFallback = { it.message ?: "Refresh failed." }
    ) {
        val next = bleSession?.readInfo()
        if (next != null) {
            _state.update { it.copy(info = next) }
        }
        null
    }

    suspend fun unlockBleSec2() {
        val user = _state.value.sec2User.trim()
        val pass = _state.value.sec2Pass
        if (user.isBlank() || pass.isEmpty()) return

        _state.update { it.copy(sec2User = "", sec2Pass = "") }
        runLocked(errorFallback = { it.message ?: "Security 2 sign-in failed." }) {
            val active = bleSession ?: return@runLocked null
            active.authenticateSec2(user, pass)
            val refreshed = active.readInfo()
            _state.update { it.copy(info = refreshed) }
            BridgeFeedback(BridgeFeedbackSeverity.SUCCESS, "Security 2 session unlocked over Bluetooth.")
        }
    }

    suspend fun blinkBle() = runLocked(
        errorFallback = { it.message ?: "Identify failed." }
    ) {
        bleSession?.identify()
        BridgeFeedback(BridgeFeedbackSeverity.SUCCESS, "Identify LED blink sent over Bluetooth.")
    }

    suspend fun configureBle(payloadJson: String): Boolean = opMutex.withLock {
        val active = bleSession ?: throw BridgeBleException("not_connected", "Bluetooth session is closed.")
        try {
            val reply = active.configure(payloadJson)
            val hash = sha256Payload(payloadJson)
            _state.update {
                it.copy(
                    lastSavedPayloadHash = hash,
                    sec2Unlocked = currentUnlockedLocked()
                )
            }
            reply.restartsBridge()
        } catch (t: Throwable) {
            _state.update { it.copy(sec2Unlocked = currentUnlockedLocked()) }
            throw t
        }
    }

    suspend fun flashBleOta(bytes: ByteArray, boardVariant: String, onProgress: (BridgeLanOtaProgress) -> Unit) {
        opMutex.withLock {
            val active = bleSession ?: throw BridgeBleException("not_connected", "Bluetooth session is closed.")
            try {
                active.flashOta(bytes, boardVariant, onProgress)
            } finally {
                _state.update { it.copy(sec2Unlocked = currentUnlockedLocked()) }
            }
        }
    }

    // --- Shared OTA job, disconnect, and lifecycle cleanup ---

    fun launchOtaJob(scope: CoroutineScope, block: suspend () -> Unit): Job {
        if (disposed.get()) return Job().apply { cancel() }
        _state.update { it.copy(activeBusyOps = it.activeBusyOps + 1, feedback = null) }
        val job = try {
            scope.launch(start = CoroutineStart.LAZY) { block() }
        } catch (t: Throwable) {
            _state.update { it.copy(activeBusyOps = (it.activeBusyOps - 1).coerceAtLeast(0)) }
            throw t
        }
        job.invokeOnCompletion {
            _state.update { it.copy(activeBusyOps = (it.activeBusyOps - 1).coerceAtLeast(0)) }
        }
        otaJob.getAndSet(job)?.cancel()
        if (disposed.get()) {
            otaJob.compareAndSet(job, null)
            job.cancel()
            return job
        }
        job.start()
        return job
    }

    fun abortOta() {
        bleSession?.abortOta()
        otaJob.get()?.cancel()
        _state.update {
            it.copy(feedback = BridgeFeedback(BridgeFeedbackSeverity.INFO, "Local firmware update aborted."))
        }
    }

    suspend fun disconnect() = runLocked(cancelOta = true) {
        logoutAndCloseLanLocked()
        lanClient = null
        closeBleLocked()
        clearCredentialsLocked()
        _state.update {
            it.copy(
                connectedLanHost = null,
                info = null,
                bleConnected = false,
                bleHasOtaCharacteristic = false,
                lastSavedPayloadHash = null
            )
        }
        null
    }

    fun dispose() {
        if (!disposed.compareAndSet(false, true)) return
        clearCredentialsLocked()
        cleanupJob = cleanupScope.launch {
            try {
                cancelOtaAndAwait()
                opMutex.withLock {
                    logoutAndCloseLanLocked()
                    lanClient = null
                    closeBleLocked()
                    clearCredentialsLocked()
                }
            } finally {
                cleanupScope.cancel()
            }
        }
    }

    private suspend fun runLocked(
        cancelOta: Boolean = false,
        errorFallback: (Throwable) -> String = ::formatBridgeAdminError,
        block: suspend () -> BridgeFeedback?
    ) {
        _state.update { it.copy(activeBusyOps = it.activeBusyOps + 1, feedback = null) }
        try {
            if (cancelOta) cancelOtaAndAwait()
            opMutex.withLock {
                try {
                    val feedback = block()
                    _state.update {
                        it.copy(
                            sec2Unlocked = currentUnlockedLocked(),
                            feedback = feedback
                        )
                    }
                } catch (t: Throwable) {
                    if (t is CancellationException) throw t
                    _state.update {
                        it.copy(
                            sec2Unlocked = currentUnlockedLocked(),
                            feedback = BridgeFeedback(BridgeFeedbackSeverity.ERROR, errorFallback(t))
                        )
                    }
                }
            }
        } finally {
            _state.update { it.copy(activeBusyOps = (it.activeBusyOps - 1).coerceAtLeast(0)) }
        }
    }

    private fun requireConnectedLanClientLocked(): BridgeLanClient =
        lanClient ?: throw BridgeLanException("not_connected", message = "Connect to a bridge first.")

    private fun JsonObject.restartsBridge(): Boolean = (this["restart"] as? JsonPrimitive)?.booleanOrNull == true ||
        (this["restarting"] as? JsonPrimitive)?.booleanOrNull == true

    private suspend fun cancelOtaAndAwait() {
        bleSession?.abortOta()
        val activeOta = otaJob.getAndSet(null)
        if (activeOta != null) {
            activeOta.cancel()
            runCatchingNonFatal { activeOta.join() }
        }
    }

    private suspend fun logoutAndCloseLanLocked() {
        val session = lanSession ?: return
        lanSession = null
        runCatchingNonFatal { session.logout() }
        runCatchingNonFatal { session.close() }
    }

    private fun closeBleLocked() {
        val session = bleSession ?: return
        bleSession = null
        runCatchingNonFatal { session.close() }
    }

    private fun clearCredentialsLocked() {
        _state.update { it.copy(sec2User = "", sec2Pass = "") }
    }

    private fun requireLanSessionLocked(): BridgeLanClient.BridgeLanSec2Session {
        val session = lanSession
        if (session == null || !session.isOpen) {
            lanSession = null
            throw BridgeLanException("auth_required")
        }
        return session
    }

    private fun currentUnlockedLocked(): Boolean {
        val ble = bleSession
        if (ble != null) return ble.sec2Authenticated
        val lan = lanSession
        return lan != null && lan.isOpen
    }

    companion object {
        internal fun sha256Payload(payloadJson: String): ByteArray {
            val bytes = payloadJson.toByteArray(Charsets.UTF_8)
            return try {
                MessageDigest.getInstance("SHA-256").digest(bytes)
            } finally {
                bytes.fill(0)
            }
        }
    }
}
