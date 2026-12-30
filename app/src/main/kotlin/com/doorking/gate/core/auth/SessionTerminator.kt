package com.doorking.gate.core.auth

import com.doorking.gate.core.coroutines.runCatchingNonFatal
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Single-flight, cancellation-safe session terminator running on [scope] with [NonCancellable].
 * Always clears local session state even if [remoteSignOut] hangs, fails, or the caller is
 * cancelled. Does not emit [com.doorking.gate.core.network.AuthEvent.SessionExpired].
 */
class SessionTerminator(
    private val scope: CoroutineScope,
    private val sessionStorage: SessionStorage,
    private val remoteSignOut: suspend (StoredAuthState) -> Unit,
    private val networkTimeoutMs: Long = DEFAULT_NETWORK_TIMEOUT_MS
) {
    private val lock = Any()
    private var inFlight: Job? = null

    fun endSession(notifyServer: Boolean = true): Job {
        val job = synchronized(lock) {
            val current = inFlight
            if (current != null && !current.isCompleted && !current.isCancelled) {
                current
            } else {
                val created = scope.launch(start = CoroutineStart.LAZY) {
                    withContext(NonCancellable) {
                        val snapshot = sessionStorage.state.value
                        if (notifyServer && !snapshot.sessionToken.isNullOrBlank()) {
                            withTimeoutOrNull(networkTimeoutMs) {
                                runCatchingNonFatal { remoteSignOut(snapshot) }
                            }
                        }
                        sessionStorage.clearSessionToken()
                    }
                }
                created.invokeOnCompletion {
                    synchronized(lock) {
                        if (inFlight === created) {
                            inFlight = null
                        }
                    }
                }
                inFlight = created
                created
            }
        }
        job.start()
        return job
    }

    companion object {
        const val DEFAULT_NETWORK_TIMEOUT_MS = 5_000L
    }
}
