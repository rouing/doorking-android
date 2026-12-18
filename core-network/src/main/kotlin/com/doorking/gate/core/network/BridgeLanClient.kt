package com.doorking.gate.core.network

import androidx.annotation.VisibleForTesting
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.security.MessageDigest
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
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

private fun bridgeErrorText(code: String, field: String?): String = when (code) {
    "field_not_allowed" -> if (field != null) "$field cannot be set this way." else "That setting cannot be changed this way."
    "invalid_target" -> "Enter a bridge IPv4 address on your local network or a .local hostname."
    "auth_required" -> "This bridge needs a local sign-in before it can be changed."
    "auth_locked_out" -> "Too many failed sign-in attempts. Wait a minute and try again."
    "sec2_session_expired" -> "The local sign-in session timed out. Start a new session."
    "sec2_auth_failed" -> "The local sign-in was refused. Check the username and password."
    "ota_busy" -> "Another firmware update is already in progress on this bridge."
    "variant_mismatch" -> "That firmware file is for a different bridge board model."
    "invalid_size" -> "The firmware file size is not valid for this bridge."
    "invalid_sha256" -> "The firmware file checksum is invalid."
    "sha256_mismatch" -> "The firmware file checksum did not match after upload."
    "ota_begin_failed" -> "The bridge could not prepare flash for the update."
    "ota_failed" -> "The bridge firmware update failed."
    "unauthorized" -> "The local OTA upload token was rejected by the bridge."
    else -> "The bridge reported an error ($code)."
}

@Serializable
data class BridgeProvisionNetwork(
    val link: String = "none",
    val ipv4Mode: String = "dhcp",
    val hostname: String = "",
)

@Serializable
data class BridgeProvisionServer(
    val url: String = "",
    val stage: String = "no_network",
    val state: String = "unknown",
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
    val server: BridgeProvisionServer? = null,
)

/** Progress snapshot emitted while streaming a firmware image over LAN HTTP (`POST /api/ota`). */
data class BridgeLanOtaProgress(
    val bytes: Long,
    val total: Long,
    val percent: Int,
    val kbps: Double,
)

private val LAN_IPV4 = Regex("^(25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]?\\d)(\\.(25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]?\\d)){3}$")
private val LAN_LABEL = "[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?"
private val LAN_MDNS = Regex("^$LAN_LABEL(?:\\.$LAN_LABEL)*\\.local$")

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

fun isValidLanTarget(host: String): Boolean = runCatching { validateLanTarget(host) }.isSuccess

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
class BridgeLanClient @VisibleForTesting internal constructor(
    host: String,
    private val port: Int,
    private val connectAddress: String?,
) {
    constructor(host: String, port: Int = DEFAULT_PORT) : this(host, port, null)

    val host: String = validateLanTarget(host)

    init {
        if (port !in 1..65535) throw BridgeLanException("invalid_target")
    }

    private var lastInfo: BridgeProvisionInfo? = null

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
        val reply = exchange("POST", "/api/prov/cmd", json.toByteArray(Charsets.UTF_8), "application/json", null)
        return parseJsonReply(reply)
    }

    /**
     * Linked write over a Security 2 session: `POST /api/prov/sec2/session` (Cmd0, Cmd1) then one
     * encrypted `POST /api/prov/sec2/cmd`, carrying the `session=<u32>` cookie between requests.
     * Wi-Fi fields are allowed only when the bridge reports the `wifi` feature and is not `p4-eth`.
     */
    suspend fun sendSec2Command(username: String, password: String, json: String): JsonObject {
        val payload = parseCommand(json)
        val info = lastInfo ?: getInfo()
        checkConfigureFields(payload, wifiAllowed = info.boardVariant != BridgeBoardVariants.P4_ETH && "wifi" in info.features)

        val (cookie, cipher) = openSec2Session(username, password)
        // A configure that did not end in a restart leaves the bridge's local session locked (5 min), so
        // end it explicitly with a best-effort `logout`.
        val isConfigure = payload["op"]?.jsonPrimitive?.contentOrNull == "configure"
        var needLogout = false
        try {
            val sealed = cipher.encrypt(json.toByteArray(Charsets.UTF_8))
            val reply = exchange("POST", SEC2_CMD_PATH, sealed, OCTET_STREAM, cookie)
            requireSuccess(reply)
            val plain = try {
                cipher.decrypt(reply.body)
            } catch (e: Sec2Exception) {
                throw BridgeLanException("sec2_session_expired", message = e.message)
            }
            val result = parseJsonReply(HttpReply(reply.status, reply.headers, plain))
            if (isConfigure && (result["restart"] as? JsonPrimitive)?.booleanOrNull != true) needLogout = true
            return result
        } catch (e: Exception) {
            if (isConfigure && e !is CancellationException) needLogout = true
            throw e
        } finally {
            if (needLogout) {
                withContext(NonCancellable) {
                    runCatching {
                        val bye = cipher.encrypt("{\"op\":\"logout\"}".toByteArray(Charsets.UTF_8))
                        exchange("POST", SEC2_CMD_PATH, bye, OCTET_STREAM, cookie)
                    }
                }
            }
            cipher.close()
        }
    }

    /**
     * Streams a local firmware `.bin` over LAN HTTP (`POST /api/ota`, `W14-2 = B`, `OP-12`).
     *
     * When the bridge requires Security 2, a single `(cookie, Sec2Cipher)` session is held across
     * `ota_begin` (`25 s` timeout) -> chunked `POST /api/ota` (`120 s` timeout, `X-DKS-OTA-Token`,
     * no `Origin`) -> best-effort `ota_abort` on cancel/failure when `otaBegun`. Best-effort
     * `{"op":"logout"}` runs in `finally` only when `POST /api/ota` did not return `200 {"ok":true,"restarting":true}`.
     */
    suspend fun flashLanOta(
        bytes: ByteArray,
        boardVariant: String,
        info: BridgeProvisionInfo? = null,
        username: String? = null,
        password: String? = null,
        onProgress: ((BridgeLanOtaProgress) -> Unit)? = null,
    ) {
        if (bytes.isEmpty()) {
            throw BridgeLanException("invalid_size", message = "Firmware image is empty.")
        }
        val resolvedInfo = info ?: getInfo()
        val sha256Hex = sha256Hex(bytes)

        var cookie: Long? = null
        var cipher: Sec2Cipher? = null
        if (resolvedInfo.sec2Required) {
            if (username.isNullOrEmpty() || password.isNullOrEmpty()) {
                throw BridgeLanException("auth_required")
            }
            val session = openSec2Session(username, password)
            cookie = session.first
            cipher = session.second
        }

        var otaBegun = false
        var otaFinished = false
        try {
            val beginPayload = buildString {
                append("{\"op\":\"ota_begin\",\"boardVariant\":")
                append(JsonPrimitive(boardVariant).toString())
                append(",\"size\":")
                append(bytes.size)
                append(",\"sha256\":\"")
                append(sha256Hex)
                append("\"}")
            }
            val beginJson = sendSessionOrPlainCommand(
                jsonText = beginPayload,
                cookie = cookie,
                cipher = cipher,
                timeoutMs = OTA_BEGIN_TIMEOUT_MS,
            )
            val uploadToken = (beginJson["uploadToken"] as? JsonPrimitive)
                ?.takeIf { it.isString }
                ?.content
                ?.takeIf { it.isNotEmpty() }
                ?: throw BridgeLanException("invalid_json")
            otaBegun = true

            val otaReply = exchange(
                method = "POST",
                path = LAN_OTA_PATH,
                body = bytes,
                contentType = OCTET_STREAM,
                cookie = null,
                timeoutMs = OTA_TRANSFER_TIMEOUT_MS,
                extraHeaders = listOf("X-DKS-OTA-Token" to uploadToken),
                onProgress = onProgress,
            )
            val postJson = parseJsonReply(otaReply)
            val restarting = (postJson["restarting"] as? JsonPrimitive)?.booleanOrNull == true
            if (!restarting) {
                throw BridgeLanException("ota_failed")
            }
            otaFinished = true
        } catch (t: Throwable) {
            if (otaBegun && !otaFinished) {
                withContext(NonCancellable) {
                    runCatching {
                        sendSessionOrPlainCommand(
                            jsonText = """{"op":"ota_abort"}""",
                            cookie = cookie,
                            cipher = cipher,
                            timeoutMs = TIMEOUT_MS,
                        )
                    }
                }
            }
            throw t
        } finally {
            if (cipher != null) {
                if (!otaFinished && cookie != null) {
                    withContext(NonCancellable) {
                        runCatching {
                            val bye = cipher.encrypt("""{"op":"logout"}""".toByteArray(Charsets.UTF_8))
                            exchange("POST", SEC2_CMD_PATH, bye, OCTET_STREAM, cookie)
                        }
                    }
                }
                cipher.close()
            }
        }
    }

    private suspend fun openSec2Session(username: String, password: String): Pair<Long, Sec2Cipher> {
        val sec2 = BridgeSec2Client(username, password)
        val first = exchange("POST", SESSION_PATH, sec2.buildCmd0(), OCTET_STREAM, null)
        requireSuccess(first)
        var cookie = sessionCookie(first) ?: throw BridgeLanException("sec2_session_expired")
        val cmd1 = try {
            sec2.processResp0(first.body)
        } catch (e: Sec2Exception) {
            throw BridgeLanException("sec2_auth_failed", message = e.message)
        }
        val second = exchange("POST", SESSION_PATH, cmd1, OCTET_STREAM, cookie)
        requireSuccess(second)
        cookie = sessionCookie(second) ?: cookie
        val cipher = try {
            sec2.processResp1(second.body)
        } catch (e: Sec2Exception) {
            throw BridgeLanException("sec2_auth_failed", message = e.message)
        }
        return cookie to cipher
    }

    private suspend fun sendSessionOrPlainCommand(
        jsonText: String,
        cookie: Long?,
        cipher: Sec2Cipher?,
        timeoutMs: Int,
    ): JsonObject {
        if (cipher != null && cookie != null) {
            val sealed = cipher.encrypt(jsonText.toByteArray(Charsets.UTF_8))
            val reply = exchange("POST", SEC2_CMD_PATH, sealed, OCTET_STREAM, cookie, timeoutMs)
            requireSuccess(reply)
            val plain = try {
                cipher.decrypt(reply.body)
            } catch (e: Sec2Exception) {
                throw BridgeLanException("sec2_session_expired", message = e.message)
            }
            return parseJsonReply(HttpReply(reply.status, reply.headers, plain))
        }
        val reply = exchange(
            method = "POST",
            path = PLAIN_CMD_PATH,
            body = jsonText.toByteArray(Charsets.UTF_8),
            contentType = "application/json",
            cookie = null,
            timeoutMs = timeoutMs,
        )
        return parseJsonReply(reply)
    }

    private class HttpReply(val status: Int, val headers: List<Pair<String, String>>, val body: ByteArray)

    private suspend fun exchange(
        method: String,
        path: String,
        body: ByteArray?,
        contentType: String?,
        cookie: Long?,
        timeoutMs: Int = TIMEOUT_MS,
        extraHeaders: List<Pair<String, String>> = emptyList(),
        onProgress: ((BridgeLanOtaProgress) -> Unit)? = null,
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
            InetSocketAddress(resolveLanAddress(host), port)
        }
        suspendCancellableCoroutine<HttpReply> { cont ->
            val socket = Socket()
            // Closing the socket is what unblocks a connect/read stuck on the IO thread when the caller cancels.
            cont.invokeOnCancellation { runCatching { socket.close() } }
            cont.resumeWith(
                runCatching {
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
                                                kbps = (offset / 1024.0) / elapsedSec,
                                            ),
                                        )
                                    }
                                }
                            }
                        }
                        out.flush()
                        readReply(BufferedInputStream(it.getInputStream()))
                    }
                },
            )
        }
    }

    /** Resolves [name] and pins the first private-LAN IPv4 result (never loopback, public, IPv6 or metadata). */
    private fun resolveLanAddress(name: String): InetAddress {
        val all = try {
            InetAddress.getAllByName(name)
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
        val headers = lines.drop(1).filter { ':' in it }.map { it.substringBefore(':').trim().lowercase() to it.substringAfter(':').trim() }
        if (status in 300..399) throw BridgeLanException("redirect_refused", message = "The bridge tried to redirect the request.")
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

    private fun sessionCookie(reply: HttpReply): Long? =
        reply.headers.filter { it.first == "set-cookie" }
            .firstNotNullOfOrNull { SESSION_COOKIE.find(it.second)?.groupValues?.get(1)?.toLongOrNull() }
            ?.takeIf { it in 1L..U32_MAX }

    private fun parseJsonReply(reply: HttpReply): JsonObject {
        val obj = try {
            ApiClientFactory.json.parseToJsonElement(reply.body.toString(Charsets.UTF_8)) as? JsonObject
        } catch (_: IllegalArgumentException) {
            null
        }
        if (obj == null) {
            throw BridgeLanException(if (reply.status in 200..299) "invalid_json" else "http_${reply.status}")
        }
        if ((obj["ok"] as? JsonPrimitive)?.booleanOrNull == false || reply.status !in 200..299) {
            val code = obj["error"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotEmpty() } ?: "http_${reply.status}"
            throw BridgeLanException(code, obj["field"]?.jsonPrimitive?.contentOrNull)
        }
        return obj
    }

    companion object {
        const val DEFAULT_PORT = 80
        private const val TIMEOUT_MS = 5_000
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
            onProgress: ((BridgeLanOtaProgress) -> Unit)? = null,
        ) {
            BridgeLanClient(hostOrIp).flashLanOta(
                bytes = bytes,
                boardVariant = boardVariant,
                info = info,
                username = username,
                password = password,
                onProgress = onProgress,
            )
        }

        private fun sha256Hex(bytes: ByteArray): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
            val sb = StringBuilder(digest.size * 2)
            for (b in digest) {
                val v = b.toInt() and 0xFF
                if (v < 16) sb.append('0')
                sb.append(v.toString(16))
            }
            return sb.toString()
        }

        private val BASE_FIELDS = setOf(
            "op", "serverUrl", "ethUseStatic", "ethIp", "ethNetmask", "ethGateway", "ethDns", "hostname",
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
            if (payload["op"]?.jsonPrimitive?.contentOrNull != "configure") return
            for (key in payload.keys) {
                val allowed = key in BASE_FIELDS || (wifiAllowed && key in WIFI_FIELDS)
                if (!allowed) throw BridgeLanException("field_not_allowed", key)
            }
        }

        fun parseInfo(obj: JsonObject): BridgeProvisionInfo {
            fun str(key: String) = (obj[key] as? JsonPrimitive)?.takeIf { it.isString }?.content.orEmpty()
            fun flag(key: String) = (obj[key] as? JsonPrimitive)?.booleanOrNull ?: false
            val deviceId = str("deviceId")
            val boardVariant = str("boardVariant")
            val keySource = str("keySource")
            if ((obj["ok"] as? JsonPrimitive)?.booleanOrNull != true || deviceId.isEmpty() || boardVariant.isEmpty() || keySource.isEmpty()) {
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
                    hostname = nStr("hostname", ""),
                )
            }
            val server = (obj["server"] as? JsonObject)?.let { srv ->
                fun sStr(key: String, default: String) =
                    (srv[key] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: default
                BridgeProvisionServer(
                    url = sStr("url", ""),
                    stage = sStr("stage", "no_network"),
                    state = sStr("state", "unknown"),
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
                server = server,
            )
        }
    }
}
