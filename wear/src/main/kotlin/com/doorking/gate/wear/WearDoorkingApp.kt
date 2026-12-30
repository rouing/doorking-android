package com.doorking.gate.wear

import android.app.Application
import androidx.work.Configuration
import com.doorking.gate.core.auth.EncryptedSessionStore
import com.doorking.gate.core.auth.SessionStorage
import com.doorking.gate.core.network.ApiClientFactory
import com.doorking.gate.core.network.AuthEventBus
import com.doorking.gate.core.network.DoorkingApi
import com.doorking.gate.core.network.DoorkingAuthInterceptor
import com.doorking.gate.core.network.StepUpCoordinator
import com.doorking.gate.core.telemetry.ScrubbingUncaughtExceptionHandler
import com.doorking.gate.core.telemetry.diagnosticsConsentChanges
import com.doorking.gate.wear.widget.updateWearWidgetSerialized
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient

interface WearSessionNotifier {
    val syncEvents: SharedFlow<Unit>
    val syncErrors: SharedFlow<String>
    fun refreshWearWidget()
    fun notifySessionUpdated()
}

internal suspend fun handleWearSessionCleared(repository: WearGateRepository, notifier: () -> Unit) {
    repository.clearCacheIfSignedOut()
    notifier()
}

class WearDoorkingApp :
    Application(),
    Configuration.Provider,
    WearSessionNotifier {

    val appScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder().build()

    private val _syncEvents = MutableSharedFlow<Unit>(extraBufferCapacity = 4)
    override val syncEvents: SharedFlow<Unit> = _syncEvents.asSharedFlow()

    private val _syncErrors = MutableSharedFlow<String>(extraBufferCapacity = 4)
    override val syncErrors: SharedFlow<String> = _syncErrors.asSharedFlow()

    lateinit var snapshotCache: WearSnapshotCache
        private set

    lateinit var sessionStorage: SessionStorage
        private set

    val authEvents = AuthEventBus()

    val okHttpClient: OkHttpClient by lazy {
        val interceptor = DoorkingAuthInterceptor(
            sessionStorage = sessionStorage,
            authEvents = authEvents,
            json = ApiClientFactory.json,
            stepUpCoordinator = StepUpCoordinator { false }
        )
        ApiClientFactory.createOkHttp(
            sessionStorage = sessionStorage,
            authEvents = authEvents,
            authInterceptor = interceptor,
            extraInterceptors = listOf(
                WearPerfInterceptor(
                    appContext = this,
                    allowedApiOriginProvider = { sessionStorage.currentServerUrl().takeIf { it.isNotBlank() } }
                )
            )
        )
    }

    val api: DoorkingApi by lazy {
        ApiClientFactory.createApi(okHttpClient)
    }

    val repository: WearGateRepository by lazy {
        WearGateRepository(
            sessionStorage = sessionStorage,
            api = api,
            cache = snapshotCache,
            traceStarter = { name -> WearFirebaseHelper.startTrace(this, name) },
            buzzLogger = { surface, result -> WearFirebaseHelper.logGateBuzz(this, surface, result) }
        )
    }

    override fun onCreate() {
        super.onCreate()
        ScrubbingUncaughtExceptionHandler.install()
        WearFirebaseHelper.primeOptInFromSdk(this)
        snapshotCache = SharedPreferencesWearSnapshotCache(this)
        sessionStorage = EncryptedSessionStore(
            context = this,
            defaultServerUrl = "",
            onSessionCleared = {
                appScope.launch(NonCancellable) {
                    handleWearSessionCleared(repository, ::notifySessionUpdated)
                }
            }
        )
        appScope.launch(Dispatchers.IO) {
            sessionStorage.state
                .diagnosticsConsentChanges()
                .collect { change ->
                    WearFirebaseHelper.setDiagnosticsOptIn(
                        context = this@WearDoorkingApp,
                        enabled = change.enabled,
                        clearDataWhenDisabled = change.clearData
                    )
                }
        }
    }

    /**
     * Pushes a Glance Wear widget refresh without emitting [_syncEvents], avoiding recursive
     * refresh loops when invoked from [com.doorking.gate.wear.ui.WearGateViewModel].
     */
    override fun refreshWearWidget() {
        appScope.launch {
            updateWearWidgetSerialized(this@WearDoorkingApp)
        }
    }

    /**
     * Notifies active UI observers that the linked session changed (phone sync / sign-out / 401)
     * and refreshes the Wear widget.
     */
    override fun notifySessionUpdated() {
        _syncEvents.tryEmit(Unit)
        refreshWearWidget()
    }

    fun notifySyncError(message: String) {
        _syncErrors.tryEmit(message)
    }
}
