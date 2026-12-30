package com.doorking.gate.core.auth

import android.content.Context
import android.os.Trace
import androidx.datastore.core.DataStore
import androidx.datastore.core.IOException
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.doorking.gate.core.coroutines.runCatchingNonFatal
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.retryWhen
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

const val DEFAULT_SERVER_URL = ""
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
    val hardwareVideoDecoding: Boolean = true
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
    suspend fun saveSessionToken(token: String, expectedServerOrigin: String): Boolean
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

/** Returns canonical `scheme://host:port` origin for an [HttpUrl], bracketing IPv6 literals. */
fun originOf(url: HttpUrl): String {
    val hostPart = if (url.host.contains(':')) "[${url.host}]" else url.host
    return "${url.scheme}://$hostPart:${url.port}"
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
    return originOf(parsed)
}

fun resolveStoredServerUrl(storedServerUrl: String?, defaultServerUrl: String = DEFAULT_SERVER_URL): String =
    normalizeServerUrl(
        storedServerUrl?.takeUnless(String::isBlank) ?: defaultServerUrl,
        fallback = defaultServerUrl
    )

private val Context.authDataStore: DataStore<Preferences> by preferencesDataStore(name = "doorking_auth")

class EncryptedSessionStore internal constructor(
    private val dataStore: DataStore<Preferences>,
    private val cipher: TokenCipher = KeystoreTokenCipher(),
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    private val defaultServerUrl: String = DEFAULT_SERVER_URL,
    private val onSessionCleared: suspend () -> Unit = {}
) : SessionStorage {

    constructor(
        context: Context,
        cipher: TokenCipher = KeystoreTokenCipher(),
        scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
        defaultServerUrl: String = DEFAULT_SERVER_URL,
        onSessionCleared: suspend () -> Unit = {}
    ) : this(
        dataStore = context.applicationContext.authDataStore,
        cipher = cipher,
        scope = scope,
        defaultServerUrl = defaultServerUrl,
        onSessionCleared = onSessionCleared
    )

    private val _state = MutableStateFlow(
        StoredAuthState(serverUrl = normalizeServerUrl(defaultServerUrl, fallback = defaultServerUrl))
    )
    override val state: StateFlow<StoredAuthState> = _state.asStateFlow()

    // Tracks the highest DataStore revision observed and applied to _state so mutators can await visibility.
    private val appliedRevision = MutableStateFlow(-1L)

    @Volatile
    private var cachedDecryptedToken: Pair<String, String>? = null

    init {
        scope.launch {
            val traceCookie = loadTraceCookie.getAndIncrement()
            var tracingInitialLoad = true
            runCatchingNonFatal { Trace.beginAsyncSection("Doorking:SessionStore.initialLoad", traceCookie) }
            try {
                dataStore.data
                    .retryWhen { err, attempt ->
                        if (err !is IOException) return@retryWhen false
                        if (!_state.value.loaded) {
                            _state.value = _state.value.copy(loaded = true)
                            if (tracingInitialLoad) {
                                tracingInitialLoad = false
                                runCatchingNonFatal {
                                    Trace.endAsyncSection("Doorking:SessionStore.initialLoad", traceCookie)
                                }
                            }
                        }
                        delay((50L * (1L shl attempt.coerceAtMost(5).toInt())).coerceAtMost(1_000L))
                        true
                    }
                    .collect { prefs ->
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
                        val mode = prefs[KEY_THEME_MODE]?.let { name ->
                            ThemeMode.entries.firstOrNull { it.name == name }
                        } ?: ThemeMode.SYSTEM
                        _state.value = StoredAuthState(
                            serverUrl = resolveStoredServerUrl(prefs[KEY_SERVER_URL], defaultServerUrl),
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
                            hardwareVideoDecoding = prefs[KEY_HARDWARE_VIDEO_DECODING] ?: true
                        )
                        val revision = prefs[KEY_REVISION] ?: 0L
                        if (revision > appliedRevision.value) {
                            appliedRevision.value = revision
                        }
                        if (tracingInitialLoad) {
                            tracingInitialLoad = false
                            runCatchingNonFatal {
                                Trace.endAsyncSection(
                                    "Doorking:SessionStore.initialLoad",
                                    traceCookie
                                )
                            }
                        }
                    }
            } finally {
                if (tracingInitialLoad) {
                    runCatchingNonFatal { Trace.endAsyncSection("Doorking:SessionStore.initialLoad", traceCookie) }
                }
            }
        }
    }

    override fun currentServerUrl(): String = _state.value.serverUrl

    override fun currentSessionToken(): String? = _state.value.sessionToken

    override suspend fun awaitLoaded(): StoredAuthState = state.first { it.loaded }

    private suspend fun editAndAwaitRevision(transform: (MutablePreferences) -> Boolean): Boolean {
        var committedRevision = -1L
        dataStore.edit { prefs ->
            if (transform(prefs)) {
                val next = (prefs[KEY_REVISION] ?: 0L) + 1L
                prefs[KEY_REVISION] = next
                committedRevision = next
            }
        }
        if (committedRevision >= 0L) {
            appliedRevision.first { it >= committedRevision }
            return true
        }
        return false
    }

    override suspend fun saveSessionToken(token: String, expectedServerOrigin: String): Boolean {
        val normalizedExpected = serverOriginOf(expectedServerOrigin) ?: return false
        val encrypted = withContext(Dispatchers.IO) { cipher.encrypt(token) }
        val committed = editAndAwaitRevision { prefs ->
            val currentOrigin = serverOriginOf(resolveStoredServerUrl(prefs[KEY_SERVER_URL], defaultServerUrl))
            if (currentOrigin == null || !currentOrigin.equals(normalizedExpected, ignoreCase = true)) {
                return@editAndAwaitRevision false
            }
            prefs[KEY_SESSION_TOKEN] = encrypted
            prefs[KEY_TOKEN_SERVER_ORIGIN] = currentOrigin
            cachedDecryptedToken = encrypted to token
            true
        }
        return committed
    }

    override suspend fun clearSessionToken() {
        cachedDecryptedToken = null
        editAndAwaitRevision { prefs ->
            prefs.remove(KEY_SESSION_TOKEN)
            prefs.remove(KEY_TOKEN_SERVER_ORIGIN)
            prefs.remove(KEY_LAST_GATE)
            prefs.remove(KEY_BIOMETRIC_LOCK)
            prefs.remove(KEY_BIOMETRIC_KEY_ID)
            prefs.remove(KEY_CRASHLYTICS_ENABLED)
            prefs.remove(KEY_PUSH_OPT_IN)
            prefs.remove(KEY_FCM_TOKEN_ID)
            true
        }
        withContext(Dispatchers.IO) {
            runCatchingNonFatal { onSessionCleared() }
        }
    }

    override suspend fun setServerUrl(url: String) {
        val normalized = normalizeServerUrl(url, defaultServerUrl)
        editAndAwaitRevision { prefs ->
            prefs[KEY_SERVER_URL] = normalized
            true
        }
    }

    override suspend fun setLastGatePhone(phone: String?) {
        editAndAwaitRevision { prefs ->
            if (phone == null) prefs.remove(KEY_LAST_GATE) else prefs[KEY_LAST_GATE] = phone
            true
        }
    }

    override suspend fun setThemeMode(mode: ThemeMode) {
        editAndAwaitRevision { prefs ->
            prefs[KEY_THEME_MODE] = mode.name
            true
        }
    }

    override suspend fun setBiometricLockEnabled(enabled: Boolean) {
        editAndAwaitRevision { prefs ->
            prefs[KEY_BIOMETRIC_LOCK] = enabled
            true
        }
    }

    override suspend fun setBiometricKeyId(keyId: String?) {
        editAndAwaitRevision { prefs ->
            if (keyId.isNullOrBlank()) prefs.remove(KEY_BIOMETRIC_KEY_ID) else prefs[KEY_BIOMETRIC_KEY_ID] = keyId
            true
        }
    }

    override suspend fun setCrashlyticsEnabled(enabled: Boolean) {
        editAndAwaitRevision { prefs ->
            prefs[KEY_CRASHLYTICS_ENABLED] = enabled
            true
        }
    }

    override suspend fun setPushOptIn(enabled: Boolean) {
        editAndAwaitRevision { prefs ->
            prefs[KEY_PUSH_OPT_IN] = enabled
            true
        }
    }

    override suspend fun setFcmTokenId(id: String?) {
        editAndAwaitRevision { prefs ->
            if (id.isNullOrBlank()) prefs.remove(KEY_FCM_TOKEN_ID) else prefs[KEY_FCM_TOKEN_ID] = id
            true
        }
    }

    override suspend fun setHardwareVideoDecoding(enabled: Boolean) {
        editAndAwaitRevision { prefs ->
            prefs[KEY_HARDWARE_VIDEO_DECODING] = enabled
            true
        }
    }

    private companion object {
        val loadTraceCookie = AtomicInteger(1)
        val KEY_REVISION = longPreferencesKey("state_revision")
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
