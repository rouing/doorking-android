package com.doorking.gate.feature.admin.bridge

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.pm.PackageManager
import android.os.SystemClock
import androidx.core.content.ContextCompat
import com.doorking.gate.core.coroutines.runCatchingNonFatal
import com.doorking.gate.core.network.ApiClientFactory
import com.doorking.gate.core.network.BleNdjsonReassembler
import com.doorking.gate.core.network.BleOtaAck
import com.doorking.gate.core.network.BleOtaWindowTracker
import com.doorking.gate.core.network.BleSec2Frame
import com.doorking.gate.core.network.BleSec2FrameReassembler
import com.doorking.gate.core.network.BridgeBleException
import com.doorking.gate.core.network.BridgeBleProtocol
import com.doorking.gate.core.network.BridgeBoardVariants
import com.doorking.gate.core.network.BridgeLanClient
import com.doorking.gate.core.network.BridgeLanException
import com.doorking.gate.core.network.BridgeLanOtaProgress
import com.doorking.gate.core.network.BridgeProvisionInfo
import com.doorking.gate.core.network.BridgeSec2Client
import com.doorking.gate.core.network.Sec2Cipher
import com.doorking.gate.core.network.Sec2Exception
import com.doorking.gate.core.network.bleAttPayloadSize
import com.doorking.gate.core.network.bleOtaChunkSize
import com.doorking.gate.core.network.chunkBleBytes
import com.doorking.gate.core.network.chunkBlePlainWrite
import com.doorking.gate.core.network.encodeBleOtaPacket
import com.doorking.gate.core.network.encodeBleSec2Frame
import com.doorking.gate.core.network.parseBleOtaAck
import com.doorking.gate.core.network.requireBleOtaMtu
import com.doorking.gate.core.network.requireFirmwareSize
import java.security.MessageDigest
import java.util.HexFormat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject

/** Discovered BLE Serial Bridge (`DKS-Bridge-*`). */
data class DiscoveredBleBridge(val device: BluetoothDevice, val address: String, val name: String, val rssi: Int)

/** Runtime permissions required for BLE bridge scanning and GATT connections (`minSdk = 34`). */
fun requiredBridgeBlePermissions(): List<String> = listOf(
    Manifest.permission.BLUETOOTH_SCAN,
    Manifest.permission.BLUETOOTH_CONNECT
)

fun hasBridgeBlePermissions(context: Context): Boolean = requiredBridgeBlePermissions().all { perm ->
    ContextCompat.checkSelfPermission(context, perm) == PackageManager.PERMISSION_GRANTED
}

fun isBleHardwareSupported(context: Context): Boolean =
    context.packageManager.hasSystemFeature(PackageManager.FEATURE_BLUETOOTH_LE)

fun isBluetoothEnabled(context: Context): Boolean {
    val manager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
    return manager?.adapter?.isEnabled == true
}

/** Denial guidance covering Android's Nearby devices permission group (including Android 17 `NEARBY_DEVICES`). */
fun blePermissionDeniedGuidance(): String =
    "Nearby devices (Bluetooth) permission was denied. Allow Nearby devices access in Android app settings to scan for and connect to Serial Bridges over Bluetooth."

/**
 * Scans for nearby `DKS-Bridge-*` BLE advertisers until the collecting coroutine is cancelled.
 */
@SuppressLint("MissingPermission")
fun scanForBridgeDevices(context: Context): Flow<List<DiscoveredBleBridge>> = callbackFlow {
    if (!hasBridgeBlePermissions(context)) {
        close(BridgeBleException("permission_denied", blePermissionDeniedGuidance()))
        return@callbackFlow
    }
    if (!isBleHardwareSupported(context)) {
        close(BridgeBleException("ble_unsupported", "This Android device does not support Bluetooth Low Energy."))
        return@callbackFlow
    }
    val manager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
    val adapter = manager?.adapter
    if (adapter == null || !adapter.isEnabled) {
        close(BridgeBleException("bluetooth_disabled", "Turn on Bluetooth to scan for nearby Serial Bridges."))
        return@callbackFlow
    }
    val scanner = adapter.bluetoothLeScanner
    if (scanner == null) {
        close(BridgeBleException("ble_unavailable", "Bluetooth LE scanner is currently unavailable."))
        return@callbackFlow
    }

    val byAddress = LinkedHashMap<String, DiscoveredBleBridge>()
    val scanCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            val device = result.device ?: return
            val name = result.scanRecord?.deviceName?.takeIf { it.isNotBlank() }
                ?: runCatchingNonFatal { device.name }.getOrNull()?.takeIf { it.isNotBlank() }
                ?: return
            if (!name.startsWith(BridgeBleProtocol.BRIDGE_BLE_NAME_PREFIX)) return
            val address = device.address ?: return
            synchronized(byAddress) {
                byAddress[address] = DiscoveredBleBridge(
                    device = device,
                    address = address,
                    name = name,
                    rssi = result.rssi
                )
                trySend(byAddress.values.sortedByDescending { it.rssi })
            }
        }

        override fun onScanFailed(errorCode: Int) {
            close(BridgeBleException("scan_failed", "Bluetooth scan failed (code $errorCode)."))
        }
    }

    val settings = ScanSettings.Builder()
        .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
        .build()

    trySend(emptyList())
    try {
        scanner.startScan(null, settings, scanCallback)
    } catch (se: SecurityException) {
        close(BridgeBleException("permission_denied", blePermissionDeniedGuidance()))
        return@callbackFlow
    }

    awaitClose {
        runCatchingNonFatal { scanner.stopScan(scanCallback) }
    }
}

/**
 * Connected BLE GATT provisioning & OTA session for `p4-wifi6` / `p4-nano` Serial Bridges.
 */
class AndroidBridgeBleSession private constructor(
    private val gatt: BluetoothGatt,
    private val infoChar: BluetoothGattCharacteristic?,
    private val controlChar: BluetoothGattCharacteristic,
    private val otaChar: BluetoothGattCharacteristic?,
    private val gattQueue: GattIoCoordinator,
    private val channelState: BleChannelState,
    private val initialMtu: Int,
    initialInfo: BridgeProvisionInfo
) {
    // The MTU can still be raised after the connect-time wait gave up, so read the coordinator's latest value.
    val negotiatedMtu: Int
        get() = maxOf(initialMtu, gattQueue.lastMtu)

    var info: BridgeProvisionInfo = initialInfo
        private set

    val sec2Required: Boolean
        get() = info.sec2Required

    val hasOtaCharacteristic: Boolean
        get() = otaChar != null

    private val controlMutex = Mutex()

    @Volatile
    private var sec2Cipher: Sec2Cipher? = null

    val sec2Authenticated: Boolean
        get() = sec2Cipher != null

    @Volatile
    private var otaAbortRequested: Boolean = false

    suspend fun authenticateSec2(username: String, password: String) {
        controlMutex.withLock {
            ensureOpen()
            // SRP-3072 modular maths takes long enough to stall the UI thread, so it runs on Default.
            val sec2 = withContext(Dispatchers.Default) { BridgeSec2Client(username, password) }
            val resp0 = sendSec2FrameLocked(
                channel = BridgeBleProtocol.CHAN_SEC2_SESSION,
                payload = sec2.buildCmd0(),
                timeoutMs = BridgeBleProtocol.SRP_TIMEOUT_MS
            )
            val cmd1 = try {
                withContext(Dispatchers.Default) { sec2.processResp0(resp0) }
            } catch (e: Sec2Exception) {
                throw BridgeBleException("sec2_auth_failed", e.message)
            }
            val resp1 = sendSec2FrameLocked(
                channel = BridgeBleProtocol.CHAN_SEC2_SESSION,
                payload = cmd1,
                timeoutMs = BridgeBleProtocol.SRP_TIMEOUT_MS
            )
            val cipher = try {
                withContext(Dispatchers.Default) { sec2.processResp1(resp1) }
            } catch (e: Sec2Exception) {
                throw BridgeBleException("sec2_auth_failed", e.message)
            }
            sec2Cipher?.close()
            sec2Cipher = cipher
        }
    }

    suspend fun readInfo(): BridgeProvisionInfo {
        val activeCipher = sec2Cipher
        if (activeCipher != null) {
            val obj = sendControlJson(jsonText = """{"op":"info"}""")
            val parsed = BridgeLanClient.parseInfo(obj)
            info = parsed
            return parsed
        }
        val parsed =
            readInfoUnauthenticated(gattQueue, infoChar, controlChar, channelState, negotiatedMtu, controlMutex)
        info = parsed
        return parsed
    }

    suspend fun identify(seconds: Int? = null) {
        val cmd = if (seconds != null) {
            """{"op":"identify","seconds":$seconds}"""
        } else {
            """{"op":"identify"}"""
        }
        sendControlJson(jsonText = cmd)
    }

    suspend fun configure(payloadJson: String): JsonObject {
        val parsed = try {
            ApiClientFactory.json.parseToJsonElement(payloadJson).jsonObject
        } catch (_: IllegalArgumentException) {
            throw BridgeBleException("invalid_json")
        }
        val wifiAllowed = info.boardVariant != BridgeBoardVariants.P4_ETH && "wifi" in info.features
        BridgeLanClient.checkConfigureFields(
            parsed,
            wifiAllowed = wifiAllowed
        )
        val reply = sendControlJson(jsonText = payloadJson)
        val restarts = (reply["restart"] as? JsonPrimitive)?.booleanOrNull == true ||
            (reply["restarting"] as? JsonPrimitive)?.booleanOrNull == true
        if (restarts) {
            sec2Cipher?.close()
            sec2Cipher = null
        }
        return reply
    }

    suspend fun flashOta(bytes: ByteArray, boardVariant: String, onProgress: ((BridgeLanOtaProgress) -> Unit)? = null) {
        ensureOpen()
        val targetOtaChar = otaChar ?: throw BridgeBleException(
            "unknown_op",
            "This bridge firmware does not support Bluetooth OTA."
        )
        requireBleOtaMtu(negotiatedMtu)
        try {
            requireFirmwareSize(bytes.size.toLong())
        } catch (e: BridgeLanException) {
            throw BridgeBleException("invalid_size", e.message)
        }
        if (sec2Required && sec2Cipher == null) {
            throw BridgeBleException("auth_required", "Unlock Security 2 before starting Bluetooth OTA.")
        }

        otaAbortRequested = false
        channelState.clearOtaAcks()

        val sha256 = sha256Hex(bytes)
        var otaBegun = false
        var otaFinished = false

        try {
            val beginPayload = buildString {
                append("{\"op\":\"ota_begin\",\"boardVariant\":")
                append(JsonPrimitive(boardVariant).toString())
                append(",\"size\":")
                append(bytes.size)
                append(",\"sha256\":\"")
                append(sha256)
                append("\"}")
            }
            val beginReply = sendControlJson(
                jsonText = beginPayload,
                timeoutMs = BridgeBleProtocol.OTA_BEGIN_TIMEOUT_MS
            )
            otaBegun = true
            val maxChunkFromBridge = (beginReply["maxChunk"] as? JsonPrimitive)?.intOrNull
                ?: BridgeBleProtocol.OTA_MAX_CHUNK_BYTES
            val otaChunk = bleOtaChunkSize(negotiatedMtu, maxChunkFromBridge)

            val useNoResponse =
                (targetOtaChar.properties and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE) != 0
            var writeType = if (useNoResponse) {
                BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
            } else {
                BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
            }

            val tracker = BleOtaWindowTracker(bytes.size.toLong())
            val total = bytes.size.toLong()
            val startedNs = SystemClock.elapsedRealtimeNanos()
            var offset = 0

            while (offset < bytes.size) {
                ensureNotAborted()
                val chunkLen = minOf(otaChunk, bytes.size - offset)
                val packet = encodeBleOtaPacket(offset.toLong(), bytes.copyOfRange(offset, offset + chunkLen))

                try {
                    gattQueue.writeCharacteristic(gatt, targetOtaChar, packet, writeType)
                } catch (e: BridgeBleException) {
                    if (writeType == BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE &&
                        (e.code == "gatt_write_unsupported" || e.code == "gatt_write_failed")
                    ) {
                        writeType = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
                        gattQueue.writeCharacteristic(gatt, targetOtaChar, packet, writeType)
                    } else {
                        throw e
                    }
                }

                offset += chunkLen
                val elapsedSec = maxOf(0.001, (SystemClock.elapsedRealtimeNanos() - startedNs) / 1_000_000_000.0)
                val pct = ((offset.toLong() * 100L) / total).toInt().coerceIn(0, 100)
                onProgress?.invoke(
                    BridgeLanOtaProgress(
                        bytes = offset.toLong(),
                        total = total,
                        percent = pct,
                        kbps = (offset / 1024.0) / elapsedSec
                    )
                )

                if (tracker.shouldAwaitAck(offset.toLong())) {
                    ensureNotAborted()
                    val ackResult = withTimeoutOrNull(BridgeBleProtocol.OTA_ACK_TIMEOUT_MS) {
                        channelState.otaAckChannel.receive()
                    } ?: throw BridgeBleException(
                        "ota_timeout",
                        "Bluetooth OTA timed out waiting for bridge acknowledgement."
                    )
                    val ack = ackResult.getOrThrow()
                    if (!ack.ok) {
                        throw BridgeBleException(ack.error ?: "ota_failed")
                    }
                    tracker.onAckReceived(ack.offset ?: offset.toLong())
                }
            }

            ensureNotAborted()
            sendControlJson("""{"op":"ota_finish"}""", timeoutMs = BridgeBleProtocol.COMMAND_TIMEOUT_MS)
            otaFinished = true
            sec2Cipher?.close()
            sec2Cipher = null
        } catch (t: Throwable) {
            if (otaBegun && !otaFinished && !channelState.isClosed) {
                withContext(NonCancellable) {
                    try {
                        sendControlJson("""{"op":"ota_abort"}""", timeoutMs = BridgeBleProtocol.COMMAND_TIMEOUT_MS)
                    } catch (_: Throwable) {
                        // NonCancellable best-effort abort; preserve primary OTA error.
                    }
                }
            }
            throw t
        }
    }

    // Stops a running update: flashOta sees the flag, wakes from its ACK wait and sends the single ota_abort itself.
    fun abortOta() {
        otaAbortRequested = true
        channelState.otaAckChannel.trySend(
            Result.failure(CancellationException("Bluetooth OTA aborted."))
        )
    }

    @SuppressLint("MissingPermission")
    fun close() {
        val err = BridgeBleException("closed", "Bluetooth session closed.")
        gattQueue.onDisconnected(err)
        channelState.closeWith(err)
        sec2Cipher?.close()
        sec2Cipher = null
        runCatchingNonFatal { gatt.disconnect() }
        runCatchingNonFatal { gatt.close() }
    }

    private fun ensureOpen() {
        if (channelState.isClosed) {
            throw BridgeBleException("disconnected", "Bluetooth session is closed.")
        }
    }

    private fun ensureNotAborted() {
        if (otaAbortRequested) {
            throw CancellationException("Bluetooth OTA aborted.")
        }
        ensureOpen()
    }

    private suspend fun sendControlJson(
        jsonText: String,
        timeoutMs: Long = BridgeBleProtocol.COMMAND_TIMEOUT_MS
    ): JsonObject = controlMutex.withLock {
        ensureOpen()
        val cipher = sec2Cipher
        if (sec2Required && cipher == null) {
            throw BridgeBleException("auth_required", "Local Security 2 sign-in is required.")
        }
        val clean = jsonText.trimEnd('\n', '\r')
        if (cipher != null) {
            val sealed = try {
                cipher.encrypt(clean.toByteArray(Charsets.UTF_8))
            } catch (e: Sec2Exception) {
                sec2Cipher = null
                throw BridgeBleException("sec2_session_expired", e.message)
            }
            val replyCt = try {
                sendSec2FrameLocked(BridgeBleProtocol.CHAN_SEC2_CMD, sealed, timeoutMs)
            } catch (t: TimeoutCancellationException) {
                // The command may already have reached the bridge, so the cipher counters can no longer be trusted.
                cipher.close()
                sec2Cipher = null
                throw BridgeBleException(
                    "sec2_session_expired",
                    "The bridge did not reply in time. Unlock Security 2 again."
                )
            } catch (t: Throwable) {
                // Failure or cancel after the request was written leaves the same counter mismatch.
                cipher.close()
                sec2Cipher = null
                throw t
            }
            val plain = try {
                cipher.decrypt(replyCt)
            } catch (e: Sec2Exception) {
                cipher.close()
                sec2Cipher = null
                throw BridgeBleException("sec2_invalid_payload", e.message)
            }
            return parseBridgeReplyJson(String(plain, Charsets.UTF_8))
        }
        return sendPlainNdjsonLocked(gattQueue, controlChar, channelState, clean, negotiatedMtu, timeoutMs)
    }

    private suspend fun sendSec2FrameLocked(channel: Byte, payload: ByteArray, timeoutMs: Long): ByteArray {
        val frame = encodeBleSec2Frame(channel, payload)
        val attPayload = bleAttPayloadSize(negotiatedMtu)
        val chunks = chunkBleBytes(frame, attPayload)
        val waiter = channelState.expectSec2Frame(channel)
        try {
            for (chunk in chunks) {
                gattQueue.writeCharacteristic(
                    gatt = gatt,
                    characteristic = controlChar,
                    data = chunk,
                    writeType = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
                )
            }
            return withTimeout(timeoutMs) { waiter.await() }
        } catch (t: Throwable) {
            channelState.clearControlWaiters(t)
            throw t
        }
    }

    companion object {
        @SuppressLint("MissingPermission")
        suspend fun connect(context: Context, device: BluetoothDevice): AndroidBridgeBleSession {
            if (!hasBridgeBlePermissions(context)) {
                throw BridgeBleException("permission_denied", blePermissionDeniedGuidance())
            }
            if (!isBluetoothEnabled(context)) {
                throw BridgeBleException("bluetooth_disabled", "Turn on Bluetooth before connecting.")
            }

            val gattQueue = GattIoCoordinator()
            val channelState = BleChannelState()
            val callback = BridgeGattCallback(gattQueue, channelState)

            val gatt = try {
                device.connectGatt(context.applicationContext, false, callback, BluetoothDevice.TRANSPORT_LE)
            } catch (_: SecurityException) {
                throw BridgeBleException("permission_denied", blePermissionDeniedGuidance())
            } ?: throw BridgeBleException("connect_failed", "Could not start Bluetooth GATT connection.")

            try {
                withTimeout(CONNECT_TIMEOUT_MS) {
                    gattQueue.awaitConnected()
                }
                val mtu = gattQueue.requestMtu(gatt, 517)
                val services = withTimeout(DISCOVER_TIMEOUT_MS) {
                    gattQueue.discoverServices(gatt)
                }
                val service = services.firstOrNull { it.uuid == BridgeBleProtocol.SERVICE_UUID }
                    ?: throw BridgeBleException("service_missing", "Bridge GATT service not found on device.")
                val controlChar = service.getCharacteristic(BridgeBleProtocol.CONTROL_CHAR_UUID)
                    ?: throw BridgeBleException("char_missing", "Bridge Control characteristic not found.")
                val infoChar = service.getCharacteristic(BridgeBleProtocol.INFO_CHAR_UUID)
                val otaChar = service.getCharacteristic(BridgeBleProtocol.OTA_CHAR_UUID)

                enableNotifications(gatt, gattQueue, controlChar)
                if (otaChar != null) {
                    enableNotifications(gatt, gattQueue, otaChar)
                }

                val controlMutex = Mutex()
                val info = readInfoUnauthenticated(gattQueue, infoChar, controlChar, channelState, mtu, controlMutex)

                return AndroidBridgeBleSession(
                    gatt = gatt,
                    infoChar = infoChar,
                    controlChar = controlChar,
                    otaChar = otaChar,
                    gattQueue = gattQueue,
                    channelState = channelState,
                    initialMtu = mtu,
                    initialInfo = info
                )
            } catch (t: Throwable) {
                channelState.closeWith(t)
                runCatchingNonFatal { gatt.disconnect() }
                runCatchingNonFatal { gatt.close() }
                throw t
            }
        }

        @SuppressLint("MissingPermission")
        private suspend fun enableNotifications(
            gatt: BluetoothGatt,
            gattQueue: GattIoCoordinator,
            characteristic: BluetoothGattCharacteristic
        ) {
            if (!gatt.setCharacteristicNotification(characteristic, true)) {
                throw BridgeBleException("cccd_failed", "Could not enable Bluetooth notifications.")
            }
            val cccd = characteristic.getDescriptor(BridgeBleProtocol.CCCD_UUID) ?: return
            gattQueue.writeDescriptor(gatt, cccd, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)
        }

        private suspend fun readInfoUnauthenticated(
            gattQueue: GattIoCoordinator,
            infoChar: BluetoothGattCharacteristic?,
            controlChar: BluetoothGattCharacteristic,
            channelState: BleChannelState,
            mtu: Int,
            controlMutex: Mutex
        ): BridgeProvisionInfo {
            if (infoChar != null) {
                val readBytes = runCatchingNonFatal {
                    gattQueue.readCharacteristic(infoChar, gattQueue.currentGatt())
                }.getOrNull()
                if (readBytes != null && readBytes.isNotEmpty()) {
                    val parsed = runCatchingNonFatal {
                        BridgeLanClient.parseInfo(parseBridgeReplyJson(String(readBytes, Charsets.UTF_8)))
                    }.getOrNull()
                    if (parsed != null) return parsed
                }
            }
            val obj = controlMutex.withLock {
                sendPlainNdjsonLocked(
                    gattQueue = gattQueue,
                    controlChar = controlChar,
                    channelState = channelState,
                    jsonText = """{"op":"info"}""",
                    mtu = mtu,
                    timeoutMs = BridgeBleProtocol.COMMAND_TIMEOUT_MS
                )
            }
            return BridgeLanClient.parseInfo(obj)
        }

        private suspend fun sendPlainNdjsonLocked(
            gattQueue: GattIoCoordinator,
            controlChar: BluetoothGattCharacteristic,
            channelState: BleChannelState,
            jsonText: String,
            mtu: Int,
            timeoutMs: Long
        ): JsonObject {
            val gatt = gattQueue.currentGatt()
            val attPayload = bleAttPayloadSize(mtu)
            val chunks = chunkBlePlainWrite(jsonText, attPayload)
            val waiter = channelState.expectPlainLine()
            try {
                for (chunk in chunks) {
                    gattQueue.writeCharacteristic(
                        gatt = gatt,
                        characteristic = controlChar,
                        data = chunk,
                        writeType = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
                    )
                }
                val line = withTimeout(timeoutMs) { waiter.await() }
                return parseBridgeReplyJson(line)
            } catch (t: Throwable) {
                channelState.clearControlWaiters(t)
                throw t
            }
        }

        private fun parseBridgeReplyJson(raw: String): JsonObject {
            val obj = try {
                ApiClientFactory.json.parseToJsonElement(raw.trim()) as? JsonObject
            } catch (_: IllegalArgumentException) {
                null
            } ?: throw BridgeBleException("invalid_json")
            if ((obj["ok"] as? JsonPrimitive)?.booleanOrNull == false) {
                val code = (obj["error"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotEmpty() }
                    ?: "internal_error"
                throw BridgeBleException(code)
            }
            return obj
        }

        private fun sha256Hex(bytes: ByteArray): String =
            HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes))

        private const val CONNECT_TIMEOUT_MS = 12_000L
        private const val DISCOVER_TIMEOUT_MS = 10_000L
    }
}

internal class BleChannelState {
    private val lock = Any()
    private val ndjsonReassembler = BleNdjsonReassembler()
    private val sec2Reassembler = BleSec2FrameReassembler()

    @Volatile
    var isClosed: Boolean = false
        private set

    private var closeCause: Throwable? = null
    private var plainWaiter: CompletableDeferred<String>? = null
    private var sec2Waiter: Pair<Byte, CompletableDeferred<ByteArray>>? = null

    val otaAckChannel = Channel<Result<BleOtaAck>>(Channel.UNLIMITED)

    fun expectPlainLine(): CompletableDeferred<String> = synchronized(lock) {
        if (isClosed) {
            val err = closeCause ?: BridgeBleException("closed", "Bluetooth channel is closed.")
            return@synchronized CompletableDeferred<String>().apply { completeExceptionally(err) }
        }
        sec2Waiter = null
        ndjsonReassembler.reset()
        CompletableDeferred<String>().also { plainWaiter = it }
    }

    fun expectSec2Frame(channel: Byte): CompletableDeferred<ByteArray> = synchronized(lock) {
        if (isClosed) {
            val err = closeCause ?: BridgeBleException("closed", "Bluetooth channel is closed.")
            return@synchronized CompletableDeferred<ByteArray>().apply { completeExceptionally(err) }
        }
        plainWaiter = null
        sec2Reassembler.reset()
        CompletableDeferred<ByteArray>().also { sec2Waiter = channel to it }
    }

    fun clearControlWaiters(cause: Throwable? = null) {
        val err = cause ?: BridgeBleException("cancelled", "Bluetooth operation cancelled.")
        val plain: CompletableDeferred<String>?
        val sec2: CompletableDeferred<ByteArray>?
        synchronized(lock) {
            plain = plainWaiter
            plainWaiter = null
            sec2 = sec2Waiter?.second
            sec2Waiter = null
        }
        plain?.completeExceptionally(err)
        sec2?.completeExceptionally(err)
    }

    fun clearOtaAcks() {
        while (otaAckChannel.tryReceive().isSuccess) {
            // drain stale ACKs before starting a new transfer
        }
    }

    fun onControlNotification(bytes: ByteArray) {
        var failWaiter: CompletableDeferred<*>? = null
        var failError: Throwable? = null
        var completePlain: CompletableDeferred<String>? = null
        var plainLine: String? = null
        var completeSec2: CompletableDeferred<ByteArray>? = null
        var sec2Payload: ByteArray? = null

        synchronized(lock) {
            val sec2 = sec2Waiter
            if (sec2 != null) {
                val frames: List<BleSec2Frame> = try {
                    sec2Reassembler.push(bytes)
                } catch (t: Throwable) {
                    sec2Waiter = null
                    failWaiter = sec2.second
                    failError = t
                    return@synchronized
                }
                val match = frames.firstOrNull { it.channel == sec2.first }
                if (match != null) {
                    sec2Waiter = null
                    completeSec2 = sec2.second
                    sec2Payload = match.payload
                }
                return@synchronized
            }

            val plain = plainWaiter
            if (plain != null) {
                val lines = try {
                    ndjsonReassembler.push(bytes)
                } catch (t: Throwable) {
                    plainWaiter = null
                    failWaiter = plain
                    failError = t
                    return@synchronized
                }
                val first = lines.firstOrNull { it.isNotBlank() }
                if (first != null) {
                    plainWaiter = null
                    completePlain = plain
                    plainLine = first
                }
            }
        }

        if (failWaiter != null && failError != null) {
            failWaiter.completeExceptionally(failError)
        } else if (completeSec2 != null && sec2Payload != null) {
            completeSec2.complete(sec2Payload)
        } else if (completePlain != null && plainLine != null) {
            completePlain.complete(plainLine)
        }
    }

    fun onOtaNotification(bytes: ByteArray) {
        val text = String(bytes, Charsets.UTF_8).trim()
        if (text.isEmpty()) return
        try {
            otaAckChannel.trySend(Result.success(parseBleOtaAck(text)))
        } catch (t: Throwable) {
            otaAckChannel.trySend(Result.failure(t))
        }
    }

    fun closeWith(cause: Throwable) {
        synchronized(lock) {
            isClosed = true
            closeCause = cause
        }
        clearControlWaiters(cause)
        otaAckChannel.trySend(Result.failure(cause))
    }
}

private class GattIoCoordinator {
    private val opMutex = Mutex()

    @Volatile
    private var activeGatt: BluetoothGatt? = null

    @Volatile
    private var pendingConnect: CompletableDeferred<Unit>? = CompletableDeferred()

    @Volatile
    private var pendingMtu: CompletableDeferred<Int>? = null

    @Volatile
    private var pendingServices: CompletableDeferred<List<BluetoothGattService>>? = null

    @Volatile
    private var pendingRead: CompletableDeferred<ByteArray>? = null

    @Volatile
    private var pendingDescriptorWrite: CompletableDeferred<Int>? = null

    @Volatile
    private var pendingCharWrite: CompletableDeferred<Int>? = null

    fun currentGatt(): BluetoothGatt =
        activeGatt ?: throw BridgeBleException("disconnected", "Bluetooth GATT is not connected.")

    suspend fun awaitConnected() {
        val deferred = pendingConnect ?: return
        deferred.await()
    }

    fun onConnected(gatt: BluetoothGatt) {
        activeGatt = gatt
        pendingConnect?.complete(Unit)
        pendingConnect = null
    }

    fun onDisconnected(cause: Throwable) {
        pendingConnect?.completeExceptionally(cause)
        pendingConnect = null
        pendingMtu?.completeExceptionally(cause)
        pendingMtu = null
        pendingServices?.completeExceptionally(cause)
        pendingServices = null
        pendingRead?.completeExceptionally(cause)
        pendingRead = null
        pendingDescriptorWrite?.completeExceptionally(cause)
        pendingDescriptorWrite = null
        pendingCharWrite?.completeExceptionally(cause)
        pendingCharWrite = null
    }

    @SuppressLint("MissingPermission")
    suspend fun requestMtu(gatt: BluetoothGatt, targetMtu: Int): Int = opMutex.withLock {
        val deferred = CompletableDeferred<Int>()
        pendingMtu = deferred
        return try {
            if (!gatt.requestMtu(targetMtu)) {
                BridgeBleProtocol.DEFAULT_MTU
            } else {
                withTimeoutOrNull(MTU_TIMEOUT_MS) { deferred.await() } ?: BridgeBleProtocol.DEFAULT_MTU
            }
        } finally {
            pendingMtu = null
        }
    }

    // Latest MTU the bridge granted, including an answer that arrives after the connect-time wait timed out.
    @Volatile
    var lastMtu: Int = BridgeBleProtocol.DEFAULT_MTU
        private set

    fun onMtuChanged(mtu: Int, status: Int) {
        val resolved = if (status == BluetoothGatt.GATT_SUCCESS && mtu >= BridgeBleProtocol.DEFAULT_MTU) {
            mtu
        } else {
            BridgeBleProtocol.DEFAULT_MTU
        }
        lastMtu = resolved
        pendingMtu?.complete(resolved)
        pendingMtu = null
    }

    @SuppressLint("MissingPermission")
    suspend fun discoverServices(gatt: BluetoothGatt): List<BluetoothGattService> = opMutex.withLock {
        val deferred = CompletableDeferred<List<BluetoothGattService>>()
        pendingServices = deferred
        return try {
            if (!gatt.discoverServices()) {
                throw BridgeBleException("discover_failed", "Could not discover Bluetooth services.")
            }
            deferred.await()
        } finally {
            pendingServices = null
        }
    }

    fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
        val deferred = pendingServices ?: return
        pendingServices = null
        if (status == BluetoothGatt.GATT_SUCCESS) {
            deferred.complete(gatt.services.orEmpty())
        } else {
            deferred.completeExceptionally(
                BridgeBleException("discover_failed", "Service discovery failed (status $status).")
            )
        }
    }

    @SuppressLint("MissingPermission")
    suspend fun readCharacteristic(characteristic: BluetoothGattCharacteristic, gatt: BluetoothGatt): ByteArray =
        opMutex.withLock {
            val deferred = CompletableDeferred<ByteArray>()
            pendingRead = deferred
            return try {
                if (!gatt.readCharacteristic(characteristic)) {
                    throw BridgeBleException("gatt_read_failed", "Could not start characteristic read.")
                }
                withTimeout(BridgeBleProtocol.COMMAND_TIMEOUT_MS) { deferred.await() }
            } finally {
                pendingRead = null
            }
        }

    fun onCharacteristicRead(value: ByteArray, status: Int) {
        val deferred = pendingRead ?: return
        pendingRead = null
        if (status == BluetoothGatt.GATT_SUCCESS) {
            deferred.complete(value)
        } else {
            deferred.completeExceptionally(
                BridgeBleException("gatt_read_failed", "Bluetooth read failed (status $status).")
            )
        }
    }

    @SuppressLint("MissingPermission")
    suspend fun writeDescriptor(gatt: BluetoothGatt, descriptor: BluetoothGattDescriptor, value: ByteArray) =
        opMutex.withLock {
            var attempt = 0
            while (attempt < MAX_BUSY_RETRIES) {
                attempt += 1
                val deferred = CompletableDeferred<Int>()
                pendingDescriptorWrite = deferred
                val rc = gatt.writeDescriptor(descriptor, value)
                if (rc == BluetoothStatusCodes.ERROR_GATT_WRITE_REQUEST_BUSY) {
                    pendingDescriptorWrite = null
                    delay(BUSY_RETRY_DELAY_MS)
                    continue
                }
                if (rc != BluetoothStatusCodes.SUCCESS) {
                    pendingDescriptorWrite = null
                    throw BridgeBleException(
                        "cccd_failed",
                        "Could not subscribe to Bluetooth notifications (status $rc)."
                    )
                }
                val cbStatus = try {
                    withTimeout(BridgeBleProtocol.COMMAND_TIMEOUT_MS) { deferred.await() }
                } finally {
                    pendingDescriptorWrite = null
                }
                if (cbStatus == BluetoothGatt.GATT_SUCCESS) return@withLock
                if (cbStatus == BluetoothStatusCodes.ERROR_GATT_WRITE_REQUEST_BUSY) {
                    delay(BUSY_RETRY_DELAY_MS)
                    continue
                }
                throw BridgeBleException(
                    "cccd_failed",
                    "Bluetooth notification subscription rejected (status $cbStatus)."
                )
            }
            throw BridgeBleException("gatt_busy", "Bluetooth remained busy while enabling notifications.")
        }

    fun onDescriptorWrite(status: Int) {
        val deferred = pendingDescriptorWrite ?: return
        pendingDescriptorWrite = null
        deferred.complete(status)
    }

    /**
     * Strict single-in-flight characteristic write awaiting [BluetoothGattCallback.onCharacteristicWrite]
     * for BOTH `WRITE_TYPE_DEFAULT` and `WRITE_TYPE_NO_RESPONSE`, retrying `ERROR_GATT_WRITE_REQUEST_BUSY` (201).
     */
    @SuppressLint("MissingPermission")
    suspend fun writeCharacteristic(
        gatt: BluetoothGatt,
        characteristic: BluetoothGattCharacteristic,
        data: ByteArray,
        writeType: Int
    ) = opMutex.withLock {
        var attempt = 0
        while (attempt < MAX_BUSY_RETRIES) {
            coroutineContextEnsureActive()
            attempt += 1
            val deferred = CompletableDeferred<Int>()
            pendingCharWrite = deferred
            val rc = gatt.writeCharacteristic(characteristic, data, writeType)
            if (rc == BluetoothStatusCodes.ERROR_GATT_WRITE_REQUEST_BUSY) {
                pendingCharWrite = null
                delay(BUSY_RETRY_DELAY_MS)
                continue
            }
            if (rc == BluetoothStatusCodes.FEATURE_NOT_SUPPORTED ||
                rc == BluetoothStatusCodes.ERROR_GATT_WRITE_NOT_ALLOWED
            ) {
                pendingCharWrite = null
                throw BridgeBleException("gatt_write_unsupported", "Requested GATT write type is unsupported.")
            }
            if (rc != BluetoothStatusCodes.SUCCESS) {
                pendingCharWrite = null
                throw BridgeBleException("gatt_write_failed", "Bluetooth write failed (status $rc).")
            }
            val cbStatus = try {
                withTimeout(BridgeBleProtocol.COMMAND_TIMEOUT_MS) { deferred.await() }
            } finally {
                pendingCharWrite = null
            }
            if (cbStatus == BluetoothGatt.GATT_SUCCESS) return@withLock
            if (cbStatus == BluetoothStatusCodes.ERROR_GATT_WRITE_REQUEST_BUSY) {
                delay(BUSY_RETRY_DELAY_MS)
                continue
            }
            throw BridgeBleException("gatt_write_failed", "Bluetooth write rejected (GATT status $cbStatus).")
        }
        throw BridgeBleException("gatt_busy", "Bluetooth write queue remained busy.")
    }

    fun onCharacteristicWrite(status: Int) {
        val deferred = pendingCharWrite ?: return
        pendingCharWrite = null
        deferred.complete(status)
    }

    private suspend fun coroutineContextEnsureActive() {
        kotlin.coroutines.coroutineContext.ensureActive()
    }

    private companion object {
        const val MTU_TIMEOUT_MS = 5_000L
        const val MAX_BUSY_RETRIES = 25
        const val BUSY_RETRY_DELAY_MS = 15L
    }
}

private class BridgeGattCallback(private val gattQueue: GattIoCoordinator, private val channelState: BleChannelState) :
    BluetoothGattCallback() {
    @SuppressLint("MissingPermission")
    override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
        if (newState == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) {
            gattQueue.onConnected(gatt)
        } else if (newState == BluetoothProfile.STATE_DISCONNECTED || status != BluetoothGatt.GATT_SUCCESS) {
            val err = BridgeBleException(
                "disconnected",
                if (status !=
                    BluetoothGatt.GATT_SUCCESS
                ) {
                    "Bluetooth connection failed (GATT status $status)."
                } else {
                    "Bluetooth device disconnected."
                }
            )
            gattQueue.onDisconnected(err)
            channelState.closeWith(err)
            // A dropped link must release the GATT client or the bridge stays unreachable for the next connect.
            runCatchingNonFatal { gatt.close() }
        }
    }

    override fun onMtuChanged(gatt: BluetoothGatt, mtu: Int, status: Int) {
        gattQueue.onMtuChanged(mtu, status)
    }

    override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
        gattQueue.onServicesDiscovered(gatt, status)
    }

    override fun onCharacteristicRead(
        gatt: BluetoothGatt,
        characteristic: BluetoothGattCharacteristic,
        value: ByteArray,
        status: Int
    ) {
        gattQueue.onCharacteristicRead(value, status)
    }

    override fun onDescriptorWrite(gatt: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) {
        gattQueue.onDescriptorWrite(status)
    }

    override fun onCharacteristicWrite(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic, status: Int) {
        gattQueue.onCharacteristicWrite(status)
    }

    override fun onCharacteristicChanged(
        gatt: BluetoothGatt,
        characteristic: BluetoothGattCharacteristic,
        value: ByteArray
    ) {
        when (characteristic.uuid) {
            BridgeBleProtocol.CONTROL_CHAR_UUID -> channelState.onControlNotification(value)
            BridgeBleProtocol.OTA_CHAR_UUID -> channelState.onOtaNotification(value)
        }
    }
}
