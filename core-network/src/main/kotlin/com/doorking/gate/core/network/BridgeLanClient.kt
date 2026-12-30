package com.doorking.gate.core.network

import com.doorking.gate.core.coroutines.runCatchingNonFatal
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.ExecutorService
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadFactory
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import javax.net.SocketFactory
import kotlin.coroutines.cancellation.CancellationException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** Typed provisioning/LAN failure. [code] is a stable machine code (bridge `PC-15` codes or a local one). */
class BridgeLanException(val code: String, val field: String? = null, message: String? = null) :
    Exception(message ?: bridgeErrorText(code, field))

private val BRIDGE_HOST_CHARS = Regex("[A-Za-z0-9.-]+")

// DC-1 measures the bare ASCII host before stripping the optional trailing dot.
fun normalizeBridgeHost(authority: String): String? {
    val rawHost = authority.substringBefore(':')
    if (rawHost.length !in 1..127 || !BRIDGE_HOST_CHARS.matches(rawHost)) return null
    if (authority.length != rawHost.length && authority.substringAfter(':') != "443") return null
    val host = rawHost.removeSuffix(".")
    if (host.isEmpty() || host.first() in ".-" || host.last() in ".-" || ".." in host) return null
    return host.lowercase()
}

fun isValidBridgeHost(value: String): Boolean = normalizeBridgeHost(value) != null

private fun bridgeErrorText(code: String, field: String?): String = when (code) {
    "field_not_allowed" -> if (field !=
        null
    ) {
        "$field cannot be set this way."
    } else {
        "That setting cannot be changed this way."
    }

    "invalid_server_host" -> "Invalid server host. Enter a bare hostname like gate.example.com."

    "invalid_target" -> "Enter a bridge IPv4 address on your local network or a .local hostname."

    "auth_required" -> "This bridge needs a local sign-in before it can be changed."

    "auth_locked_out" -> "Too many failed sign-in attempts. Wait a minute and try again."

    "busy" -> "Another local setup session is active. Disconnect it or wait up to five minutes before trying again."

    "sec2_session_expired" -> "The local sign-in session timed out. Start a new session."

    "sec2_auth_failed" -> "The local sign-in was refused. Check the username and password."

    "ota_busy" -> "Another firmware update is already in progress on this bridge."

    "variant_mismatch" -> "That firmware file is for a different bridge board model."

    "invalid_size" -> "The firmware file size is not valid for this bridge."

    "invalid_sha256" -> "The firmware file checksum is invalid."

    "sha256_mismatch" -> "The firmware file checksum did not match."

    "ota_begin_failed" -> "The bridge could not prepare flash for the update."

    "ota_failed" -> "The bridge firmware update failed."

    "unauthorized" -> "The local OTA upload token was rejected by the bridge."

    else -> "The bridge reported an error ($code)."
}

@Serializable
data class BridgeProvisionNetwork(val link: String = "none", val ipv4Mode: String = "dhcp", val hostname: String = "")

@Serializable
data class BridgeProvisionServer(
    val stage: String = "no_network",
    val state: String = "unknown",
    val host: String? = null
)

/** Parsed `GET /api/prov/info` reply (`PC-5`, `DC-27`). */
data class BridgeProvisionInfo(
    val deviceId: String,
    val firmware: String,
    val boardVariant: String,
    val chipRev: String,
    val keySource: String,
    val features: List<String>,
    val configured: Boolean,
    val linked: Boolean,
    val sec2Required: Boolean,
    val serialReady: Boolean,
    /** Normalized `XXXX-XXXX` claim code, only present while the bridge is unlinked. */
    val claimCode: String?,
    val identifying: Boolean? = null,
    val bleReason: String? = null,
    val network: BridgeProvisionNetwork? = null,
    val server: BridgeProvisionServer? = null
)

/** Progress snapshot emitted while streaming a firmware image over LAN HTTP (`POST /api/ota`). */
data class BridgeLanOtaProgress(val bytes: Long, val total: Long, val percent: Int, val kbps: Double)

private val LAN_IPV4 = Regex("^(25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]?\\d)(\\.(25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]?\\d)){3}$")
private val LAN_LABEL = "[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?"
private val LAN_MDNS = Regex("^$LAN_LABEL(?:\\.$LAN_LABEL)*\\.local$")

private val JsonObject.operation: String?
    get() = (this["op"] as? JsonPrimitive)?.contentOrNull

private fun JsonObject.restartsBridge(): Boolean = (this["restart"] as? JsonPrimitive)?.booleanOrNull == true ||
    (this["restarting"] as? JsonPrimitive)?.booleanOrNull == true

/**
 * Accepts only a private-LAN bridge target (`OP-12`): an RFC1918 or link-local (`169.254/16`) IPv4
 * literal, or a `.local` mDNS hostname. Returns the lower-cased host; throws [BridgeLanException]
 * (`invalid_target`) for public IPv4, IPv6, other domains, ports, credentials, paths or control characters.
 */
fun validateLanTarget(host: String): String {
    val h = host.trim().lowercase()
    if (h.isEmpty() || h.length > 253 || h.any { it.code <= 0x20 || it.code >= 0x7F }) {
        throw BridgeLanException("invalid_target")
    }
    if (h.all { it.isDigit() || it == '.' }) {
        if (!LAN_IPV4.matches(h)) throw BridgeLanException("invalid_target")
        val (a, b) = h.split('.').map(String::toInt)
        if (!isLanOctets(a, b) || h == METADATA_IPV4) throw BridgeLanException("invalid_target")
        return h
    }
    if (!LAN_MDNS.matches(h)) throw BridgeLanException("invalid_target")
    return h
}

private const val METADATA_IPV4 = "169.254.169.254"

private fun isLanOctets(a: Int, b: Int): Boolean =
    a == 10 || (a == 172 && b in 16..31) || (a == 192 && b == 168) || (a == 169 && b == 254)

/** True for an RFC1918 / `169.254/16` IPv4 address, excluding loopback, public and the cloud metadata address. */
internal fun isAllowedLanAddress(address: InetAddress): Boolean {
    if (address !is Inet4Address) return false
    val raw = address.address
    val a = raw[0].toInt() and 0xFF
    val b = raw[1].toInt() and 0xFF
    return isLanOctets(a, b) && address.hostAddress != METADATA_IPV4
}

fun isValidLanTarget(host: String): Boolean = runCatchingNonFatal { validateLanTarget(host) }.isSuccess

/**
 * Plain-HTTP/1.1 client for a bridge's Local Setup endpoints (`OP-12` Option A). It uses a dedicated
 * [Socket] so the shared HTTPS-only OkHttp clients in [ApiClientFactory] never see cleartext traffic.
 *
 * Every request sends `Host`, `X-DKS-Bridge: 1` and `Connection: close`, never an `Origin`, never follows
 * redirects, uses 5 s connect/read timeouts and caps responses at 64 KiB (`CP-9`).
 *
 * @param connectAddress test seam: socket address to dial instead of [host]; the `Host` header still uses [host].
 * Without it, [host] is resolved and the socket is pinned to a validated private IPv4 address.
 */
class BridgeLanClient internal constructor(
    host: String,
    private val port: Int,
    private val connectAddress: String?,
    private val socketFactory: SocketFactory? = null,
    private val addressResolver: ((String) -> Array<InetAddress>)? = null
) {
    constructor(
        host: String,
        port: Int = DEFAULT_PORT,
        socketFactory: SocketFactory? = null,
        addressResolver: ((String) -> Array<InetAddress>)? = null
    ) : this(host, port, null, socketFactory, addressResolver)

    val host: String = validateLanTarget(host)

    init {
        if (port !in 1..65535) throw BridgeLanException("invalid_target")
    }

    @Volatile private var lastInfo: BridgeProvisionInfo? = null

    /** `GET /api/prov/info`. */
    suspend fun getInfo(): BridgeProvisionInfo {
        val reply = exchange("GET", "/api/prov/info", null, null, null)
        val info = parseInfo(parseJsonReply(reply))
        lastInfo = info
        return info
    }

    /**
     * Unlinked `POST /api/prov/cmd`. Wi-Fi fields are refused client-side (`CP-5`): they never travel
     * over plain LAN HTTP.
     */
    suspend fun sendCommand(json: String): JsonObject {
        val payload = parseCommand(json)
        checkConfigureFields(payload, wifiAllowed = false)
        return sendPlainCommand(json, TIMEOUT_MS)
    }

    // Flashes firmware on an unlinked bridge or uses a one-shot Security 2 session.
    suspend fun flashLanOta(
        bytes: ByteArray,
        boardVariant: String,
        info: BridgeProvisionInfo? = null,
        username: String? = null,
        password: String? = null,
        onProgress: ((BridgeLanOtaProgress) -> Unit)? = null
    ) {
        requireFirmwareSize(bytes.size.toLong())
        val resolvedInfo = info ?: getInfo()
        if (!resolvedInfo.sec2Required) {
            transferLanOta(bytes, boardVariant, onProgress, ::sendPlainCommand)
            return
        }
        if (username.isNullOrEmpty() || password.isNullOrEmpty()) throw BridgeLanException("auth_required")
        val session = openSec2Session(username, password)
        try {
            session.flashOta(bytes, boardVariant, onProgress)
        } finally {
            session.logout()
        }
    }

    // Authenticates once; keep this session for all operations in the local setup tab.
    suspend fun openSec2Session(username: String, password: String): BridgeLanSec2Session {
        var opened: BridgeLanSec2Session? = null
        try {
            return withContext(Dispatchers.Default) {
                val sec2 = BridgeSec2Client(username, password)
                val first = exchange("POST", SESSION_PATH, sec2.buildCmd0(), OCTET_STREAM, null)
                requireSuccess(first)
                val cookie = sessionCookie(first) ?: throw BridgeLanException("sec2_session_expired")
                val cmd1 = sec2.processResp0(first.body)
                ensureActive()
                // Once Cmd1 starts, finish reading the nonce so cancellation can still log out.
                val session = withContext(NonCancellable) {
                    val second = exchange("POST", SESSION_PATH, cmd1, OCTET_STREAM, cookie)
                    requireSuccess(second)
                    BridgeLanSec2Session(sessionCookie(second) ?: cookie, sec2.processResp1(second.body))
                        .also { opened = it }
                }
                ensureActive()
                session
            }
        } catch (e: Sec2Exception) {
            throw BridgeLanException("sec2_auth_failed")
        } catch (e: CancellationException) {
            opened?.logout()
            throw e
        }
    }

    // Owns the cookie and cipher until logout, transport failure, or a restart reply.
    inner class BridgeLanSec2Session internal constructor(private val cookie: Long, private val cipher: Sec2Cipher) :
        AutoCloseable {
        private val mutex = Mutex()

        @Volatile private var open = true
        val isOpen: Boolean get() = open

        // Sends one encrypted command. Configure uses the same field allow-list as one-shot calls.
        suspend fun command(json: String): JsonObject {
            requireOpen()
            val payload = parseCommand(json)
            checkSec2ConfigureFields(payload)
            return executeCommand(json, payload.operation)
        }

        internal suspend fun executeCommand(json: String, op: String?): JsonObject = mutex.withLock {
            sendEncryptedCommand(json, TIMEOUT_MS).also {
                if (op == "logout") close()
                currentCoroutineContext().ensureActive()
            }
        }

        // Holds the session through the OTA upload and any abort without logging out between operations.
        suspend fun flashOta(
            bytes: ByteArray,
            boardVariant: String,
            onProgress: ((BridgeLanOtaProgress) -> Unit)? = null
        ) {
            requireFirmwareSize(bytes.size.toLong())
            mutex.withLock {
                transferLanOta(bytes, boardVariant, onProgress, ::sendEncryptedCommand)
                close()
            }
        }

        // Releases the firmware's session even when the calling coroutine has been cancelled.
        suspend fun logout() {
            withContext(NonCancellable) {
                mutex.withLock {
                    if (!isOpen) return@withLock
                    try {
                        runCatchingNonFatal { sendEncryptedCommand("""{"op":"logout"}""", TIMEOUT_MS) }
                    } finally {
                        close()
                    }
                }
            }
        }

        // Wipes the local cipher without sending a network request.
        override fun close() {
            open = false
            cipher.close()
        }

        private fun requireOpen() {
            if (!isOpen) throw BridgeLanException("sec2_session_expired")
        }

        // Requires the caller to hold the mutex; an unknown nonce position makes the cipher unusable.
        private suspend fun sendEncryptedCommand(json: String, timeoutMs: Int): JsonObject {
            requireOpen()
            currentCoroutineContext().ensureActive()
            // Finish the nonce exchange before acting on cancellation so logout or OTA abort can still run.
            return withContext(NonCancellable) {
                val plain = try {
                    val sealed = cipher.encrypt(json.toByteArray(Charsets.UTF_8))
                    val reply = exchange("POST", SEC2_CMD_PATH, sealed, OCTET_STREAM, cookie, timeoutMs)
                    requireSuccess(reply)
                    cipher.decrypt(reply.body)
                } catch (_: Sec2Exception) {
                    close()
                    throw BridgeLanException("sec2_session_expired")
                } catch (e: Exception) {
                    close()
                    throw e
                }
                // Encrypted command errors still consume a nonce in both directions; the channel is in sync.
                parseJsonReply(200, plain).also {
                    if (it.restartsBridge()) close()
                }
            }
        }
    }

    // Runs the same OTA protocol for unlinked HTTP and encrypted Security 2 sessions.
    private suspend fun transferLanOta(
        bytes: ByteArray,
        boardVariant: String,
        onProgress: ((BridgeLanOtaProgress) -> Unit)?,
        command: suspend (String, Int) -> JsonObject
    ) {
        var otaBegun = false
        try {
            val beginPayload = buildString {
                append("{\"op\":\"ota_begin\",\"boardVariant\":")
                append(JsonPrimitive(boardVariant).toString())
                append(",\"size\":")
                append(bytes.size)
                append(",\"sha256\":\"")
                append(sha256Hex(bytes))
                append("\"}")
            }
            val beginJson = command(beginPayload, OTA_BEGIN_TIMEOUT_MS)
            otaBegun = true
            val uploadToken = (beginJson["uploadToken"] as? JsonPrimitive)
                ?.takeIf { it.isString }
                ?.content
                ?.takeIf { it.isNotEmpty() }
                ?: throw BridgeLanException("invalid_json")
            val otaReply = exchange(
                method = "POST",
                path = LAN_OTA_PATH,
                body = bytes,
                contentType = OCTET_STREAM,
                cookie = null,
                timeoutMs = OTA_TRANSFER_TIMEOUT_MS,
                extraHeaders = listOf("X-DKS-OTA-Token" to uploadToken),
                onProgress = onProgress
            )
            if (!parseJsonReply(otaReply).restartsBridge()) throw BridgeLanException("ota_failed")
        } catch (t: Throwable) {
            if (otaBegun) {
                withContext(NonCancellable) {
                    runCatchingNonFatal { command("""{"op":"ota_abort"}""", TIMEOUT_MS) }
                }
            }
            throw t
        }
    }

    private suspend fun checkSec2ConfigureFields(payload: JsonObject) {
        if (payload.operation != "configure") return
        val info = lastInfo ?: getInfo()
        checkConfigureFields(payload, wifiAllowed = "wifi" in info.features)
    }

    private suspend fun sendPlainCommand(json: String, timeoutMs: Int): JsonObject = parseJsonReply(
        exchange("POST", PLAIN_CMD_PATH, json.toByteArray(Charsets.UTF_8), "application/json", null, timeoutMs)
    )

    private class HttpReply(val status: Int, val headers: List<Pair<String, String>>, val body: ByteArray)

    private suspend fun exchange(
        method: String,
        path: String,
        body: ByteArray?,
        contentType: String?,
        cookie: Long?,
        timeoutMs: Int = TIMEOUT_MS,
        extraHeaders: List<Pair<String, String>> = emptyList(),
        onProgress: ((BridgeLanOtaProgress) -> Unit)? = null
    ): HttpReply = withContext(Dispatchers.IO) {
        val hostHeader = if (port == DEFAULT_PORT) host else "$host:$port"
        val head = buildString {
            append("$method $path HTTP/1.1\r\n")
            append("Host: $hostHeader\r\n")
            append("X-DKS-Bridge: 1\r\n")
            for ((name, value) in extraHeaders) {
                append("$name: $value\r\n")
            }
            append("Connection: close\r\n")
            append("Accept: */*\r\n")
            if (contentType != null) append("Content-Type: $contentType\r\n")
            if (cookie != null) append("Cookie: session=$cookie\r\n")
            if (body != null) append("Content-Length: ${body.size}\r\n")
            append("\r\n")
        }
        val target = if (connectAddress != null) {
            InetSocketAddress(connectAddress, port)
        } else {
            InetSocketAddress(resolveLanAddress(host, timeoutMs), port)
        }
        suspendCancellableCoroutine<HttpReply> { cont ->
            val socket = socketFactory?.createSocket() ?: Socket()
            // Closing the socket is what unblocks a connect/read stuck on the IO thread when the caller cancels.
            cont.invokeOnCancellation { runCatchingNonFatal { socket.close() } }
            cont.resumeWith(
                runCatchingNonFatal {
                    socket.use {
                        it.soTimeout = timeoutMs
                        it.connect(target, minOf(timeoutMs, TIMEOUT_MS))
                        val out = it.getOutputStream()
                        out.write(head.toByteArray(Charsets.US_ASCII))
                        if (body != null) {
                            if (onProgress == null && body.size <= OTA_CHUNK_BYTES) {
                                out.write(body)
                            } else {
                                val startedNs = System.nanoTime()
                                val total = body.size.toLong()
                                var offset = 0
                                while (offset < body.size) {
                                    cont.context.ensureActive()
                                    val chunkLen = minOf(OTA_CHUNK_BYTES, body.size - offset)
                                    out.write(body, offset, chunkLen)
                                    offset += chunkLen
                                    if (onProgress != null) {
                                        val elapsedSec = maxOf(0.001, (System.nanoTime() - startedNs) / 1_000_000_000.0)
                                        val pct = ((offset.toLong() * 100L) / total).toInt().coerceIn(0, 100)
                                        onProgress(
                                            BridgeLanOtaProgress(
                                                bytes = offset.toLong(),
                                                total = total,
                                                percent = pct,
                                                kbps = (offset / 1024.0) / elapsedSec
                                            )
                                        )
                                    }
                                }
                            }
                        }
                        out.flush()
                        readReply(BufferedInputStream(it.getInputStream()))
                    }
                }
            )
        }
    }

    /**
     * Resolves [name] on a bounded executor with cancellation/timeout support and pins the first
     * private-LAN IPv4 result (never loopback, public, IPv6 or metadata).
     */
    private suspend fun resolveLanAddress(name: String, timeoutMs: Int): InetAddress {
        val lookupMs = minOf(timeoutMs, TIMEOUT_MS).toLong().coerceAtLeast(1L)
        val all = try {
            withTimeout(lookupMs) {
                suspendCancellableCoroutine<Array<InetAddress>> { cont ->
                    val future = try {
                        dnsExecutor.submit {
                            try {
                                val resolved = addressResolver?.invoke(name) ?: InetAddress.getAllByName(name)
                                if (cont.isActive) cont.resume(resolved)
                            } catch (t: Throwable) {
                                if (cont.isActive) cont.resumeWithException(t)
                            }
                        }
                    } catch (_: RejectedExecutionException) {
                        cont.resumeWithException(
                            BridgeLanException("invalid_target", message = "Could not find \"$name\" on your network.")
                        )
                        return@suspendCancellableCoroutine
                    }
                    cont.invokeOnCancellation { future.cancel(true) }
                }
            }
        } catch (_: TimeoutCancellationException) {
            currentCoroutineContext().ensureActive()
            throw BridgeLanException("invalid_target", message = "Could not find \"$name\" on your network.")
        } catch (_: java.net.UnknownHostException) {
            throw BridgeLanException("invalid_target", message = "Could not find \"$name\" on your network.")
        }
        return all.firstOrNull(::isAllowedLanAddress) ?: throw BridgeLanException("invalid_target")
    }

    private fun readReply(input: InputStream): HttpReply {
        val headBytes = ByteArrayOutputStream()
        var tail = 0
        while (tail != END_OF_HEAD) {
            val b = input.read()
            if (b < 0) throw BridgeLanException("bad_response", message = "The bridge closed the connection early.")
            headBytes.write(b)
            tail = (tail shl 8) or b
            if (headBytes.size() > MAX_HEAD_BYTES) throw BridgeLanException("bad_response")
        }
        val lines = headBytes.toString(Charsets.ISO_8859_1).split("\r\n")
        val status = lines.first().split(' ').getOrNull(1)?.toIntOrNull() ?: throw BridgeLanException("bad_response")
        val headers = lines.drop(1).filter { ':' in it }.map {
            it.substringBefore(':').trim().lowercase() to
                it.substringAfter(':').trim()
        }
        if (status in
            300..399
        ) {
            throw BridgeLanException("redirect_refused", message = "The bridge tried to redirect the request.")
        }
        if (headers.any { it.first == "transfer-encoding" }) throw BridgeLanException("bad_response")

        val lengths = headers.filter { it.first == "content-length" }
        if (lengths.size > 1) throw BridgeLanException("bad_response")
        val declared = lengths.firstOrNull()?.second?.let { raw ->
            if (!DIGITS.matches(raw)) throw BridgeLanException("bad_response")
            raw.toLongOrNull() ?: throw BridgeLanException("bad_response")
        }
        if (declared != null && declared > MAX_BODY_BYTES) throw BridgeLanException("response_too_large")
        val body = ByteArrayOutputStream()
        val buffer = ByteArray(2048)
        var remaining = declared ?: Long.MAX_VALUE
        while (remaining > 0) {
            val n = input.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
            if (n < 0) break
            body.write(buffer, 0, n)
            remaining -= n
            if (body.size() > MAX_BODY_BYTES) throw BridgeLanException("response_too_large")
        }
        if (declared != null && remaining > 0) throw BridgeLanException("bad_response")
        return HttpReply(status, headers, body.toByteArray())
    }

    /** Surfaces the bridge's plain JSON error (lockout, expired session, ...) for a non-2xx reply. */
    private fun requireSuccess(reply: HttpReply) {
        if (reply.status !in 200..299) parseJsonReply(reply)
    }

    private fun sessionCookie(reply: HttpReply): Long? = reply.headers.filter { it.first == "set-cookie" }
        .firstNotNullOfOrNull { SESSION_COOKIE.find(it.second)?.groupValues?.get(1)?.toLongOrNull() }
        ?.takeIf { it in 1L..U32_MAX }

    private fun parseJsonReply(reply: HttpReply): JsonObject = parseJsonReply(reply.status, reply.body)

    private fun parseJsonReply(status: Int, body: ByteArray): JsonObject {
        val obj = try {
            ApiClientFactory.json.parseToJsonElement(body.toString(Charsets.UTF_8)) as? JsonObject
        } catch (_: IllegalArgumentException) {
            null
        }
        if (obj == null) {
            throw BridgeLanException(if (status in 200..299) "invalid_json" else "http_$status")
        }
        if ((obj["ok"] as? JsonPrimitive)?.booleanOrNull == false || status !in 200..299) {
            val code = obj["error"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotEmpty() } ?: "http_$status"
            throw BridgeLanException(code, obj["field"]?.jsonPrimitive?.contentOrNull)
        }
        return obj
    }

    companion object {
        const val DEFAULT_PORT = 80
        private const val TIMEOUT_MS = 5_000
        private const val DNS_MAX_THREADS = 4
        private const val DNS_QUEUE_CAPACITY = 16
        private val dnsExecutor: ExecutorService = ThreadPoolExecutor(
            DNS_MAX_THREADS,
            DNS_MAX_THREADS,
            30L,
            TimeUnit.SECONDS,
            LinkedBlockingQueue(DNS_QUEUE_CAPACITY),
            ThreadFactory { runnable ->
                Thread(runnable, "dks-bridge-dns").apply { isDaemon = true }
            }
        ).apply { allowCoreThreadTimeOut(true) }
        private const val OTA_BEGIN_TIMEOUT_MS = 25_000
        private const val OTA_TRANSFER_TIMEOUT_MS = 120_000
        private const val OTA_CHUNK_BYTES = 4096
        private const val MAX_BODY_BYTES = 64 * 1024
        private const val MAX_HEAD_BYTES = 16 * 1024
        private const val END_OF_HEAD = 0x0D0A0D0A
        private const val U32_MAX = 4_294_967_295L
        private const val PLAIN_CMD_PATH = "/api/prov/cmd"
        private const val SESSION_PATH = "/api/prov/sec2/session"
        private const val SEC2_CMD_PATH = "/api/prov/sec2/cmd"
        private const val LAN_OTA_PATH = "/api/ota"
        private val DIGITS = Regex("^\\d{1,18}$")
        private const val OCTET_STREAM = "application/octet-stream"
        private val SESSION_COOKIE = Regex("(?:^|[;\\s])session=(\\d{1,10})(?:;|$)")

        /** Convenience entry point for flashing a bridge over LAN HTTP from a target host or private IP. */
        suspend fun flashLanOta(
            hostOrIp: String,
            bytes: ByteArray,
            boardVariant: String,
            info: BridgeProvisionInfo? = null,
            username: String? = null,
            password: String? = null,
            onProgress: ((BridgeLanOtaProgress) -> Unit)? = null
        ) {
            BridgeLanClient(hostOrIp).flashLanOta(
                bytes = bytes,
                boardVariant = boardVariant,
                info = info,
                username = username,
                password = password,
                onProgress = onProgress
            )
        }

        private val BASE_FIELDS = setOf(
            "op",
            "serverHost",
            "ethUseStatic",
            "ethIp",
            "ethNetmask",
            "ethGateway",
            "ethDns",
            "hostname"
        )
        private val WIFI_FIELDS = setOf("wifiSsid", "wifiPass", "wifiClear")

        private fun parseCommand(json: String): JsonObject = try {
            ApiClientFactory.json.parseToJsonElement(json).jsonObject
        } catch (_: IllegalArgumentException) {
            throw BridgeLanException("invalid_json")
        }

        /**
         * `CP-5`: refuses `baudRate` always, Wi-Fi fields unless [wifiAllowed], and unknown fields, for
         * `configure` commands. Other ops pass through untouched.
         */
        fun checkConfigureFields(payload: JsonObject, wifiAllowed: Boolean) {
            if (payload.operation != "configure") return
            for (key in payload.keys) {
                val allowed = key in BASE_FIELDS || (wifiAllowed && key in WIFI_FIELDS)
                if (!allowed) throw BridgeLanException("field_not_allowed", key)
            }
            if ("serverHost" in payload) {
                val host = (payload["serverHost"] as? JsonPrimitive)?.takeIf { it.isString }?.content
                if (host == null || !isValidBridgeHost(host)) {
                    throw BridgeLanException("invalid_field", "serverHost")
                }
            }
        }

        fun parseInfo(obj: JsonObject): BridgeProvisionInfo {
            fun str(key: String) = (obj[key] as? JsonPrimitive)?.takeIf { it.isString }?.content.orEmpty()
            fun flag(key: String) = (obj[key] as? JsonPrimitive)?.booleanOrNull ?: false
            val deviceId = str("deviceId")
            val boardVariant = str("boardVariant")
            val keySource = str("keySource")
            if ((obj["ok"] as? JsonPrimitive)?.booleanOrNull != true || deviceId.isEmpty() || boardVariant.isEmpty() ||
                keySource.isEmpty()
            ) {
                throw BridgeLanException("invalid_json")
            }
            val linked = flag("linked")
            val rawClaim = str("claimCode").trim()
            val identifying = (obj["identifying"] as? JsonPrimitive)?.booleanOrNull
            val bleReason = (obj["bleReason"] as? JsonPrimitive)?.takeIf { it.isString }?.content
            val network = (obj["network"] as? JsonObject)?.let { net ->
                fun nStr(key: String, default: String) =
                    (net[key] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: default
                BridgeProvisionNetwork(
                    link = nStr("link", "none"),
                    ipv4Mode = nStr("ipv4Mode", "dhcp"),
                    hostname = nStr("hostname", "")
                )
            }
            val server = (obj["server"] as? JsonObject)?.let { srv ->
                fun sStr(key: String) = (srv[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
                BridgeProvisionServer(
                    stage = sStr("stage") ?: "no_network",
                    state = sStr("state") ?: "unknown",
                    host = sStr("host")
                )
            }
            return BridgeProvisionInfo(
                deviceId = deviceId,
                firmware = str("firmware"),
                boardVariant = boardVariant,
                chipRev = str("chipRev"),
                keySource = keySource,
                features = (obj["features"] as? JsonArray)
                    ?.mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content }
                    .orEmpty(),
                configured = flag("configured"),
                linked = linked,
                sec2Required = if (obj.containsKey("sec2Required")) flag("sec2Required") else linked,
                serialReady = flag("serialReady"),
                claimCode = if (!linked && rawClaim.isNotEmpty()) formatClaimCode(rawClaim) ?: rawClaim else null,
                identifying = identifying,
                bleReason = bleReason,
                network = network,
                server = server
            )
        }
    }
}
