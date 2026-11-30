package com.doorking.gate.core.wear

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
data class WearSessionSyncPayload(
    val serverUrl: String,
    val sessionToken: String,
    val lastGatePhone: String = "",
    val gateName: String = "",
    val syncedAtMs: Long = 0L,
    val diagnosticsOptIn: Boolean = false,
)

object WearSyncProtocol {
    const val CAPABILITY_PHONE_APP = "doorking_phone_app"
    const val CAPABILITY_WEAR_APP = "doorking_wear_app"
    const val PATH_SESSION_SYNC = "/doorking/session_sync"
    const val PATH_REQUEST_SYNC = "/doorking/request_sync"
    const val PATH_SIGN_OUT = "/doorking/sign_out"

    private val json: Json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = false
    }

    fun encodeSyncPayload(payload: WearSessionSyncPayload): ByteArray =
        json.encodeToString(payload).toByteArray(Charsets.UTF_8)

    fun decodeSyncPayload(bytes: ByteArray): WearSessionSyncPayload? {
        if (bytes.isEmpty()) return null
        return runCatching {
            val raw = bytes.toString(Charsets.UTF_8)
            val parsed = json.decodeFromString<WearSessionSyncPayload>(raw)
            if (parsed.serverUrl.isBlank() || parsed.sessionToken.isBlank()) null else parsed
        }.getOrNull()
    }
}
