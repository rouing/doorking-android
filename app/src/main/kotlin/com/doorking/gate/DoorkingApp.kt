package com.doorking.gate

import android.app.Application
import android.content.Context
import android.net.Uri
import android.os.StrictMode
import androidx.core.os.trace
import androidx.work.Configuration
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.disk.DiskCache
import coil3.disk.directory
import coil3.memory.MemoryCache
import coil3.memoryCacheMaxSizePercentWhileInBackground
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import com.doorking.gate.core.auth.AndroidPasskeyManager
import com.doorking.gate.core.auth.BiometricKeyManager
import com.doorking.gate.core.auth.EncryptedSessionStore
import com.doorking.gate.core.auth.PasskeyAuthenticator
import com.doorking.gate.core.auth.SessionStorage
import com.doorking.gate.core.auth.SessionTerminator
import com.doorking.gate.core.auth.UNCONFIGURED_BASE_URL
import com.doorking.gate.core.auth.UiStepUpCoordinator
import com.doorking.gate.core.coroutines.runCatchingNonFatal
import com.doorking.gate.core.media.PdfShareHelper
import com.doorking.gate.core.network.ApiClientFactory
import com.doorking.gate.core.network.AuthEvent
import com.doorking.gate.core.network.AuthEventBus
import com.doorking.gate.core.network.BridgeAdminLockRegistry
import com.doorking.gate.core.network.DoorkingApi
import com.doorking.gate.core.network.DoorkingAuthInterceptor
import com.doorking.gate.core.network.GateSseClient
import com.doorking.gate.core.network.LogoutRequest
import com.doorking.gate.core.network.createDebugHttpLoggingInterceptor
import com.doorking.gate.core.push.FirebaseHelper
import com.doorking.gate.core.push.FirebasePerfInterceptor
import com.doorking.gate.core.telemetry.ScrubbingUncaughtExceptionHandler
import com.doorking.gate.core.telemetry.diagnosticsConsentChanges
import com.doorking.gate.tile.GateRelayTileManager
import com.doorking.gate.wear.WearPhoneSyncHelper
import com.doorking.gate.widget.GateWidgetSnapshot
import com.doorking.gate.widget.GateWidgetUpdater
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import okhttp3.Dispatcher
import okhttp3.OkHttpClient

/** Events emitted when an authenticated `doorking://social/callback` deep link finishes or fails. */
sealed interface SocialLinkEvent {
    data class Linked(val providerId: String, val message: String) : SocialLinkEvent
    data class Error(val message: String) : SocialLinkEvent
}

/**
 * Lightweight, test-friendly application container holding singletons shared across UI, Coil, and background workers.
 */
class AppContainer(
    context: Context,
    onSessionCleared: () -> Unit = {},
    val appScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    private val imageLoaderInitialized: AtomicBoolean = AtomicBoolean(false)
) {
    val appContext: Context = context.applicationContext
    val sessionStorage: SessionStorage = EncryptedSessionStore(
        context = context,
        defaultServerUrl = BuildConfig.DEFAULT_SERVER_URL,
        onSessionCleared = {
            runCatchingNonFatal { BiometricKeyManager.deleteLocalKey() }
            runCatchingNonFatal { GateWidgetUpdater.writeSnapshotToAll(appContext, GateWidgetSnapshot()) }
            runCatchingNonFatal { GateRelayTileManager.clearAll(appContext) }
            runCatchingNonFatal { PdfShareHelper.clearExports(appContext) }
            runCatchingNonFatal { WearPhoneSyncHelper.clearWatchSessions(appContext) }
            if (imageLoaderInitialized.get()) {
                runCatchingNonFatal {
                    val loader = SingletonImageLoader.get(appContext)
                    loader.memoryCache?.clear()
                    loader.diskCache?.clear()
                }
            }
            runCatchingNonFatal { onSessionCleared() }
        }
    )
    val authEvents = AuthEventBus()
    val ssoCallbacks = MutableSharedFlow<Uri>(replay = 1, extraBufferCapacity = 2)
    val socialCallbacks = MutableSharedFlow<Uri>(replay = 1, extraBufferCapacity = 2)
    val socialLinkEvents = MutableSharedFlow<SocialLinkEvent>(replay = 1, extraBufferCapacity = 4)
    val inviteLinks = MutableSharedFlow<Uri>(replay = 1, extraBufferCapacity = 2)
    val configureLinks = MutableSharedFlow<Uri>(replay = 1, extraBufferCapacity = 2)
    val consoleApproveLinks = MutableSharedFlow<String>(replay = 1, extraBufferCapacity = 2)
    val bridgeAdminLocks = BridgeAdminLockRegistry()
    val passkeyApprovalRequests = MutableSharedFlow<String>(replay = 1, extraBufferCapacity = 4)
    val gateSyncEvents = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val passkeyAuthenticator: PasskeyAuthenticator = AndroidPasskeyManager()
    val stepUpCoordinator = UiStepUpCoordinator()
    val authInterceptor = DoorkingAuthInterceptor(
        sessionStorage = sessionStorage,
        authEvents = authEvents,
        json = ApiClientFactory.json,
        stepUpCoordinator = stepUpCoordinator,
        scope = appScope
    )
    private val debugLoggingInterceptor by lazy {
        if (BuildConfig.DEBUG) createDebugHttpLoggingInterceptor() else null
    }

    private val perfInterceptor by lazy {
        FirebasePerfInterceptor(appContext) { sessionStorage.currentServerUrl() }
    }

    val okHttpClient: OkHttpClient by lazy {
        ApiClientFactory.createOkHttp(
            sessionStorage = sessionStorage,
            authEvents = authEvents,
            debugLoggingInterceptor = debugLoggingInterceptor,
            authInterceptor = authInterceptor,
            extraInterceptors = listOf(perfInterceptor),
            scope = appScope
        )
    }
    val api: DoorkingApi by lazy {
        ApiClientFactory.createApi(okHttpClient, baseUrl = UNCONFIGURED_BASE_URL)
    }

    val stepUpOkHttpClient: OkHttpClient by lazy {
        ApiClientFactory.createStepUpOkHttp(
            sessionStorage = sessionStorage,
            authEvents = authEvents,
            debugLoggingInterceptor = debugLoggingInterceptor,
            extraInterceptors = listOf(perfInterceptor),
            scope = appScope
        )
    }
    val stepUpApi: DoorkingApi by lazy {
        ApiClientFactory.createApi(stepUpOkHttpClient, baseUrl = UNCONFIGURED_BASE_URL)
    }

    val mediaOkHttpClient: OkHttpClient by lazy {
        ApiClientFactory.createMediaOkHttp(
            baseClient = okHttpClient,
            sessionStorage = sessionStorage,
            authEvents = authEvents,
            scope = appScope
        ).newBuilder()
            .dispatcher(Dispatcher().apply { maxRequestsPerHost = 12 })
            .build()
    }

    val gateSseClient: GateSseClient by lazy {
        GateSseClient(baseClient = mediaOkHttpClient, baseUrl = UNCONFIGURED_BASE_URL)
    }

    val cameraTestApi: DoorkingApi by lazy {
        ApiClientFactory.createApi(
            ApiClientFactory.createCameraTestOkHttp(okHttpClient),
            baseUrl = UNCONFIGURED_BASE_URL
        )
    }

    val sessionTerminator: SessionTerminator = SessionTerminator(
        scope = appScope,
        sessionStorage = sessionStorage,
        remoteSignOut = { snapshot ->
            runCatchingNonFatal {
                FirebaseHelper.unregisterCurrentDevice(appContext, api, sessionStorage)
            }
            val bioKeyId = snapshot.biometricKeyId?.takeIf { it.isNotBlank() }
            runCatchingNonFatal { api.signOut(LogoutRequest(bioKeyId)) }
        }
    )
}

class DoorkingApp :
    Application(),
    SingletonImageLoader.Factory,
    Configuration.Provider {

    val appScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val imageLoaderInitialized = AtomicBoolean(false)

    /** Process-scoped biometric unlock state so Activity recreation on screen rotation preserves unlock. */
    val biometricUnlocked = MutableStateFlow(false)

    @Volatile
    var backgroundedAtMs: Long = 0L

    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder().build()

    lateinit var container: AppContainer
        private set

    var startupCrash: String? = null
        private set

    override fun onCreate() {
        super.onCreate()
        if (BuildConfig.DEBUG) {
            StrictMode.setThreadPolicy(
                StrictMode.ThreadPolicy.Builder()
                    .detectAll()
                    .penaltyLog()
                    .build()
            )
            StrictMode.setVmPolicy(
                StrictMode.VmPolicy.Builder()
                    .detectAll()
                    .penaltyLog()
                    .build()
            )
        }
        ScrubbingUncaughtExceptionHandler.install()
        FirebaseHelper.primeOptInFromSdk(this)
        try {
            trace("Doorking:AppContainer") {
                container = AppContainer(
                    context = this,
                    onSessionCleared = {
                        biometricUnlocked.value = false
                        backgroundedAtMs = 0L
                        appScope.launch(NonCancellable) {
                            FirebaseHelper.disablePushOptIn(this@DoorkingApp, container.sessionStorage)
                        }
                    },
                    appScope = appScope,
                    imageLoaderInitialized = imageLoaderInitialized
                )
            }
            appScope.launch(Dispatchers.IO) {
                container.sessionStorage.state
                    .diagnosticsConsentChanges()
                    .collect { change ->
                        FirebaseHelper.setCrashlyticsOptIn(
                            context = this@DoorkingApp,
                            enabled = change.enabled,
                            clearDataWhenDisabled = change.clearData
                        )
                    }
            }
            appScope.launch(Dispatchers.IO) {
                container.sessionStorage.state
                    .filter { it.loaded }
                    .map { state ->
                        val signedIn = !state.sessionToken.isNullOrBlank()
                        (signedIn && state.crashlyticsEnabled) to if (signedIn) state.biometricLockEnabled else null
                    }
                    .distinctUntilChanged()
                    .collect { (diagnosticsOptIn, biometricLockEnabled) ->
                        runCatchingNonFatal {
                            WearPhoneSyncHelper.syncWatchPolicy(
                                context = this@DoorkingApp,
                                diagnosticsOptIn = diagnosticsOptIn,
                                biometricLockEnabled = biometricLockEnabled
                            )
                        }
                    }
            }
            appScope.launch(Dispatchers.IO) {
                FirebaseHelper.ensureNotificationChannel(this@DoorkingApp)
                val stored = container.sessionStorage.awaitLoaded()
                appScope.launch(Dispatchers.IO) {
                    runCatchingNonFatal {
                        WearPhoneSyncHelper.drainPendingRevocations(this@DoorkingApp)
                    }
                }
                runCatchingNonFatal {
                    GateRelayTileManager.reconcileSavedSlots(this@DoorkingApp)
                }
                if (!stored.sessionToken.isNullOrBlank()) {
                    runCatchingNonFatal {
                        GateWidgetUpdater.resetStuckBusyAndRefreshAll(
                            context = this@DoorkingApp,
                            forceClearBusy = false
                        )
                    }
                }
            }
        } catch (t: Throwable) {
            FirebaseHelper.recordNonFatal(this, t)
            startupCrash = CrashStore.format(Thread.currentThread().name, t)
        }
    }

    /** Shares the authenticated OkHttpClient with Coil 3 with bounded memory and disk caches. */
    override fun newImageLoader(context: Context): ImageLoader {
        imageLoaderInitialized.set(true)
        return ImageLoader.Builder(context)
            .memoryCache {
                MemoryCache.Builder()
                    .maxSizePercent(context, 0.15)
                    .build()
            }
            .memoryCacheMaxSizePercentWhileInBackground(0.0)
            .diskCache {
                DiskCache.Builder()
                    .directory(context.cacheDir.resolve("coil_cache"))
                    .maxSizeBytes(32L * 1024L * 1024L)
                    .build()
            }
            .components {
                if (::container.isInitialized) {
                    add(OkHttpNetworkFetcherFactory(callFactory = { container.mediaOkHttpClient }))
                }
            }
            .build()
    }
}
