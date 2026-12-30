package com.doorking.gate.core.wear

import com.doorking.gate.core.coroutines.runCatchingNonFatal
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

@Serializable
data class WearSessionSyncPayload(
    val serverUrl: String,
    val sessionToken: String,
    val lastGatePhone: String = "",
    val gateName: String = "",
    val syncedAtMs: Long = 0L,
    val diagnosticsOptIn: Boolean = false,
    val biometricLockEnabled: Boolean = false
)

object WearSyncProtocol {
    const val CAPABILITY_PHONE_APP = "doorking_phone_app"
    const val CAPABILITY_WEAR_APP = "doorking_wear_app"
    const val PATH_SESSION_SYNC = "/doorking/session_sync"
    const val PATH_REQUEST_SYNC = "/doorking/request_sync"
    const val PATH_SIGN_OUT = "/doorking/sign_out"
    const val PATH_SYNC_ERROR = "/doorking/sync_error"
    const val PATH_DIAGNOSTICS_OPT_IN = "/doorking/diagnostics_opt_in"
    const val KEY_DIAGNOSTICS_OPT_IN = "diagnosticsOptIn"
    const val KEY_BIOMETRIC_LOCK = "biometricLockEnabled"
    const val KEY_UPDATED_AT_MS = "updatedAtMs"
    private const val MAX_SYNC_ERROR_CHARS = 200

    private val json: Json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = false
    }

    fun encodeSyncPayload(payload: WearSessionSyncPayload): ByteArray =
        json.encodeToString(payload).toByteArray(Charsets.UTF_8)

    fun decodeSyncPayload(bytes: ByteArray): WearSessionSyncPayload? {
        if (bytes.isEmpty()) return null
        return runCatchingNonFatal {
            val raw = bytes.toString(Charsets.UTF_8)
            val parsed = json.decodeFromString<WearSessionSyncPayload>(raw)
            val trimmedUrl = parsed.serverUrl.trim()
            if (!trimmedUrl.startsWith("https://", ignoreCase = true) ||
                trimmedUrl.startsWith("https:///", ignoreCase = true)
            ) {
                return@runCatchingNonFatal null
            }
            val url = trimmedUrl.toHttpUrlOrNull() ?: return@runCatchingNonFatal null
            if (
                !url.isHttps ||
                url.host.isBlank() ||
                url.username.isNotEmpty() ||
                url.password.isNotEmpty() ||
                parsed.sessionToken.isBlank()
            ) {
                return@runCatchingNonFatal null
            }
            if (trimmedUrl == parsed.serverUrl) parsed else parsed.copy(serverUrl = trimmedUrl)
        }.getOrNull()
    }

    fun encodeSyncError(message: String): ByteArray =
        message.trim().take(MAX_SYNC_ERROR_CHARS).toByteArray(Charsets.UTF_8)

    fun decodeSyncError(bytes: ByteArray): String? {
        if (bytes.isEmpty()) return null
        val text = bytes.toString(Charsets.UTF_8).trim()
        if (text.isEmpty()) return null
        return text.take(MAX_SYNC_ERROR_CHARS)
    }

    fun encodeSignOutTimestamp(timestampMs: Long): ByteArray =
        timestampMs.coerceAtLeast(0L).toString().toByteArray(Charsets.UTF_8)

    fun decodeSignOutTimestamp(bytes: ByteArray): Long? {
        if (bytes.isEmpty()) return null
        return bytes.toString(Charsets.UTF_8).trim().toLongOrNull()?.takeIf { it >= 0L }
    }
}
