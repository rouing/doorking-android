package com.doorking.gate.wear

import android.app.Application
import com.doorking.gate.core.auth.EncryptedSessionStore
import com.doorking.gate.core.auth.SessionStorage
import com.doorking.gate.core.network.ApiClientFactory
import com.doorking.gate.core.network.AuthEventBus
import com.doorking.gate.core.network.DoorkingApi
import com.doorking.gate.core.network.DoorkingAuthInterceptor
import com.doorking.gate.core.network.StepUpCoordinator
import com.doorking.gate.wear.widget.DoorkingWearWidget
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient

class WearDoorkingApp : Application() {

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _syncEvents = MutableSharedFlow<Unit>(extraBufferCapacity = 4)
    val syncEvents: SharedFlow<Unit> = _syncEvents.asSharedFlow()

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
            onSessionCleared = {
                snapshotCache.clear()
                notifySessionUpdated()
            },
            stepUpCoordinator = StepUpCoordinator { false },
        )
        ApiClientFactory.createOkHttp(
            sessionStorage = sessionStorage,
            authEvents = authEvents,
            authInterceptor = interceptor,
            extraInterceptors = listOf(WearPerfInterceptor(this)),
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
            buzzLogger = { surface, result -> WearFirebaseHelper.logGateBuzz(this, surface, result) },
        )
    }

    override fun onCreate() {
        super.onCreate()
        snapshotCache = SharedPreferencesWearSnapshotCache(this)
        sessionStorage = EncryptedSessionStore(
            context = this,
            onSessionCleared = {
                snapshotCache.clear()
            },
        )
        WearFirebaseHelper.primeOptInFromSdk(this)
        appScope.launch {
            val stored = sessionStorage.awaitLoaded()
            WearFirebaseHelper.setDiagnosticsOptIn(this@WearDoorkingApp, stored.crashlyticsEnabled)
        }
    }

    fun notifySessionUpdated() {
        _syncEvents.tryEmit(Unit)
        appScope.launch {
            runCatching { DoorkingWearWidget().triggerUpdateAll(this@WearDoorkingApp) }
        }
    }
}
