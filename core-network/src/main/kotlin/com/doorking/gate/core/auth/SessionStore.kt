package com.doorking.gate.core.auth

import android.content.Context
import android.os.Trace
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.util.concurrent.atomic.AtomicInteger

const val DEFAULT_SERVER_URL = "https://doorking.ardoin.me"
const val UNCONFIGURED_BASE_URL = "https://unconfigured.invalid/"

enum class ThemeMode { SYSTEM, LIGHT, DARK }

data class StoredAuthState(
    val serverUrl: String = DEFAULT_SERVER_URL,
    val sessionToken: String? = null,
    val lastGatePhone: String? = null,
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    val biometricLockEnabled: Boolean = false,
    val biometricKeyId: String? = null,
    val loaded: Boolean = false,
    val tokenServerOrigin: String? = null,
    val crashlyticsEnabled: Boolean = false,
    val pushOptIn: Boolean = false,
    val fcmTokenId: String? = null,
    val hardwareVideoDecoding: Boolean = true,
)

/**
 * Abstraction for persisting server URL, encrypted `dks_` session token, and theme preference.
 * Tests supply a fast in-memory fake without needing AndroidKeyStore or DataStore.
 */
interface SessionStorage {
    val state: StateFlow<StoredAuthState>
    fun currentState(): StoredAuthState = state.value
    fun currentServerUrl(): String
    fun currentSessionToken(): String?
    suspend fun awaitLoaded(): StoredAuthState
    suspend fun saveSessionToken(token: String)
    suspend fun clearSessionToken()
    suspend fun setServerUrl(url: String)
    suspend fun setLastGatePhone(phone: String?)
    suspend fun setThemeMode(mode: ThemeMode)
    suspend fun setBiometricLockEnabled(enabled: Boolean)
    suspend fun setBiometricKeyId(keyId: String?)
    suspend fun setCrashlyticsEnabled(enabled: Boolean) {}
    suspend fun setPushOptIn(enabled: Boolean) {}
    suspend fun setFcmTokenId(id: String?) {}
    suspend fun setHardwareVideoDecoding(enabled: Boolean)
}

fun normalizeServerUrl(raw: String, fallback: String = DEFAULT_SERVER_URL): String {
    val trimmed = raw.trim().trimEnd('/')
    if (trimmed.isEmpty()) return fallback
    return if (trimmed.startsWith("https://", ignoreCase = true) || trimmed.startsWith("http://", ignoreCase = true)) {
        trimmed
    } else {
        "https://$trimmed"
    }
}

/**
 * Strips default ports (`:443` for `https://`, `:80` for `http://`) and trailing slashes from an
 * origin or server URL while preserving non-default ports (for example `:8443`).
 */
fun stripDefaultPort(origin: String): String {
    val trimmed = origin.trim().trimEnd('/')
    if (trimmed.isEmpty()) return ""
    val parsed = trimmed.toHttpUrlOrNull() ?: return trimmed
    val isDefaultPort = (parsed.isHttps && parsed.port == 443) || (!parsed.isHttps && parsed.port == 80)
    val hostPart = if (parsed.host.contains(':')) "[${parsed.host}]" else parsed.host
    val portPart = if (isDefaultPort) "" else ":${parsed.port}"
    return "${parsed.scheme}://$hostPart$portPart"
}

/** Returns canonical `scheme://host:port` origin for a server URL, or `null` if blank/unparseable. */
fun serverOriginOf(rawUrl: String): String? {
    val normalized = normalizeServerUrl(rawUrl, fallback = "")
    if (normalized.isEmpty()) return null
    val parsed = normalized.toHttpUrlOrNull() ?: return null
    val hostPart = if (parsed.host.contains(':')) "[${parsed.host}]" else parsed.host
    return "${parsed.scheme}://$hostPart:${parsed.port}"
}

fun resolveStoredServerUrl(
    storedServerUrl: String?,
    tokenServerOrigin: String?,
    defaultServerUrl: String = DEFAULT_SERVER_URL,
): String {
    val saved = storedServerUrl?.trim().orEmpty()
    if (saved.isNotEmpty()) {
        return normalizeServerUrl(saved, fallback = defaultServerUrl)
    }
    val origin = tokenServerOrigin?.trim().orEmpty()
    if (origin.isNotEmpty()) {
        val migrated = stripDefaultPort(origin)
        if (migrated.toHttpUrlOrNull() != null) {
            return migrated
        }
    }
    return normalizeServerUrl(defaultServerUrl, fallback = defaultServerUrl)
}

private val Context.authDataStore: DataStore<Preferences> by preferencesDataStore(name = "doorking_auth")

class EncryptedSessionStore(
    context: Context,
    private val cipher: TokenCipher = KeystoreTokenCipher(),
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    private val defaultServerUrl: String = DEFAULT_SERVER_URL,
    private val onSessionCleared: suspend () -> Unit = {},
) : SessionStorage {

    private val appContext = context.applicationContext
    private val dataStore = appContext.authDataStore
    private val _state = MutableStateFlow(
        StoredAuthState(serverUrl = normalizeServerUrl(defaultServerUrl, fallback = defaultServerUrl)),
    )
    override val state: StateFlow<StoredAuthState> = _state.asStateFlow()

    @Volatile
    private var cachedDecryptedToken: Pair<String, String>? = null

    init {
        scope.launch {
            val traceCookie = loadTraceCookie.getAndIncrement()
            var tracingInitialLoad = true
            var backfilledServerUrl = false
            runCatching { Trace.beginAsyncSection("Doorking:SessionStore.initialLoad", traceCookie) }
            try {
                dataStore.data.collect { prefs ->
                    val encrypted = prefs[KEY_SESSION_TOKEN]
                    val decrypted = if (encrypted == null) {
                        cachedDecryptedToken = null
                        null
                    } else {
                        val cached = cachedDecryptedToken
                        if (cached != null && cached.first == encrypted) {
                            cached.second
                        } else {
                            cipher.decrypt(encrypted)?.also { plain ->
                                cachedDecryptedToken = encrypted to plain
                            }
                        }
                    }
                    val storedServerUrl = prefs[KEY_SERVER_URL]?.trim().orEmpty()
                    val tokenOrigin = prefs[KEY_TOKEN_SERVER_ORIGIN]?.trim().orEmpty()
                    val server = resolveStoredServerUrl(
                        storedServerUrl = storedServerUrl,
                        tokenServerOrigin = tokenOrigin,
                        defaultServerUrl = defaultServerUrl,
                    )
                    if (!backfilledServerUrl && storedServerUrl.isEmpty() && tokenOrigin.isNotEmpty()) {
                        val migrated = stripDefaultPort(tokenOrigin)
                        if (migrated.toHttpUrlOrNull() != null) {
                            backfilledServerUrl = true
                            scope.launch {
                                runCatching {
                                    dataStore.edit { mutable ->
                                        if (mutable[KEY_SERVER_URL].isNullOrBlank()) {
                                            mutable[KEY_SERVER_URL] = migrated
                                        }
                                    }
                                }
                            }
                        }
                    }
                    val mode = prefs[KEY_THEME_MODE]?.let { name ->
                        ThemeMode.entries.firstOrNull { it.name == name }
                    } ?: ThemeMode.SYSTEM
                    _state.value = StoredAuthState(
                        serverUrl = server,
                        sessionToken = decrypted,
                        lastGatePhone = prefs[KEY_LAST_GATE],
                        themeMode = mode,
                        biometricLockEnabled = prefs[KEY_BIOMETRIC_LOCK] == true,
                        biometricKeyId = prefs[KEY_BIOMETRIC_KEY_ID],
                        loaded = true,
                        tokenServerOrigin = prefs[KEY_TOKEN_SERVER_ORIGIN],
                        crashlyticsEnabled = prefs[KEY_CRASHLYTICS_ENABLED] == true,
                        pushOptIn = prefs[KEY_PUSH_OPT_IN] == true,
                        fcmTokenId = prefs[KEY_FCM_TOKEN_ID],
                        hardwareVideoDecoding = prefs[KEY_HARDWARE_VIDEO_DECODING] ?: true,
                    )
                    if (tracingInitialLoad) {
                        tracingInitialLoad = false
                        runCatching { Trace.endAsyncSection("Doorking:SessionStore.initialLoad", traceCookie) }
                    }
                }
            } finally {
                if (tracingInitialLoad) {
                    runCatching { Trace.endAsyncSection("Doorking:SessionStore.initialLoad", traceCookie) }
                }
            }
        }
    }

    override fun currentServerUrl(): String = _state.value.serverUrl

    override fun currentSessionToken(): String? = _state.value.sessionToken

    override suspend fun awaitLoaded(): StoredAuthState = state.first { it.loaded }

    override suspend fun saveSessionToken(token: String) {
        val encrypted = withContext(Dispatchers.IO) { cipher.encrypt(token) }
        cachedDecryptedToken = encrypted to token
        val origin = serverOriginOf(_state.value.serverUrl)
        dataStore.edit {
            it[KEY_SESSION_TOKEN] = encrypted
            if (origin != null) it[KEY_TOKEN_SERVER_ORIGIN] = origin else it.remove(KEY_TOKEN_SERVER_ORIGIN)
        }
        _state.value = _state.value.copy(
            sessionToken = token,
            tokenServerOrigin = origin,
            loaded = true,
        )
    }

    override suspend fun clearSessionToken() {
        cachedDecryptedToken = null
        dataStore.edit {
            it.remove(KEY_SESSION_TOKEN)
            it.remove(KEY_TOKEN_SERVER_ORIGIN)
            it.remove(KEY_LAST_GATE)
            it.remove(KEY_BIOMETRIC_LOCK)
            it.remove(KEY_BIOMETRIC_KEY_ID)
            it.remove(KEY_CRASHLYTICS_ENABLED)
            it.remove(KEY_PUSH_OPT_IN)
            it.remove(KEY_FCM_TOKEN_ID)
        }
        _state.value = _state.value.copy(
            sessionToken = null,
            tokenServerOrigin = null,
            lastGatePhone = null,
            biometricLockEnabled = false,
            biometricKeyId = null,
            crashlyticsEnabled = false,
            pushOptIn = false,
            fcmTokenId = null,
            loaded = true,
        )
        withContext(Dispatchers.IO) {
            runCatching { onSessionCleared() }
        }
    }

    override suspend fun setServerUrl(url: String) {
        val normalized = normalizeServerUrl(url, defaultServerUrl)
        dataStore.edit { it[KEY_SERVER_URL] = normalized }
        _state.value = _state.value.copy(serverUrl = normalized, loaded = true)
    }

    override suspend fun setLastGatePhone(phone: String?) {
        dataStore.edit {
            if (phone == null) it.remove(KEY_LAST_GATE) else it[KEY_LAST_GATE] = phone
        }
        _state.value = _state.value.copy(lastGatePhone = phone)
    }

    override suspend fun setThemeMode(mode: ThemeMode) {
        dataStore.edit { it[KEY_THEME_MODE] = mode.name }
        _state.value = _state.value.copy(themeMode = mode)
    }

    override suspend fun setBiometricLockEnabled(enabled: Boolean) {
        dataStore.edit { it[KEY_BIOMETRIC_LOCK] = enabled }
        _state.value = _state.value.copy(biometricLockEnabled = enabled)
    }

    override suspend fun setBiometricKeyId(keyId: String?) {
        dataStore.edit {
            if (keyId.isNullOrBlank()) it.remove(KEY_BIOMETRIC_KEY_ID) else it[KEY_BIOMETRIC_KEY_ID] = keyId
        }
        _state.value = _state.value.copy(biometricKeyId = keyId?.ifBlank { null })
    }

    override suspend fun setCrashlyticsEnabled(enabled: Boolean) {
        dataStore.edit { it[KEY_CRASHLYTICS_ENABLED] = enabled }
        _state.value = _state.value.copy(crashlyticsEnabled = enabled)
    }

    override suspend fun setPushOptIn(enabled: Boolean) {
        dataStore.edit { it[KEY_PUSH_OPT_IN] = enabled }
        _state.value = _state.value.copy(pushOptIn = enabled)
    }

    override suspend fun setFcmTokenId(id: String?) {
        dataStore.edit {
            if (id.isNullOrBlank()) it.remove(KEY_FCM_TOKEN_ID) else it[KEY_FCM_TOKEN_ID] = id
        }
        _state.value = _state.value.copy(fcmTokenId = id?.ifBlank { null })
    }

    override suspend fun setHardwareVideoDecoding(enabled: Boolean) {
        dataStore.edit { it[KEY_HARDWARE_VIDEO_DECODING] = enabled }
        _state.value = _state.value.copy(hardwareVideoDecoding = enabled)
    }

    private companion object {
        val loadTraceCookie = AtomicInteger(1)
        val KEY_SERVER_URL = stringPreferencesKey("server_url")
        val KEY_SESSION_TOKEN = stringPreferencesKey("session_token_enc")
        val KEY_TOKEN_SERVER_ORIGIN = stringPreferencesKey("token_server_origin")
        val KEY_LAST_GATE = stringPreferencesKey("last_gate_phone")
        val KEY_THEME_MODE = stringPreferencesKey("theme_mode")
        val KEY_BIOMETRIC_LOCK = booleanPreferencesKey("biometric_lock_enabled")
        val KEY_BIOMETRIC_KEY_ID = stringPreferencesKey("biometric_key_id")
        val KEY_CRASHLYTICS_ENABLED = booleanPreferencesKey("crashlytics_enabled")
        val KEY_PUSH_OPT_IN = booleanPreferencesKey("push_opt_in")
        val KEY_FCM_TOKEN_ID = stringPreferencesKey("fcm_token_id")
        val KEY_HARDWARE_VIDEO_DECODING = booleanPreferencesKey("hardware_video_decoding")
    }
}
