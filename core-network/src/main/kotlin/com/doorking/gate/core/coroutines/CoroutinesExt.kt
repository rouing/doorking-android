package com.doorking.gate.core.coroutines

import kotlinx.coroutines.CancellationException

/**
 * Executes [block] and wraps non-cancellation failures into [Result.failure],
 * rethrowing [CancellationException] to preserve structured concurrency.
 */
inline fun <T> runCatchingNonFatal(block: () -> T): Result<T> = try {
    Result.success(block())
} catch (ce: CancellationException) {
    throw ce
} catch (t: Throwable) {
    Result.failure(t)
}
