package io.github.playertwo1.bookconverter.ui

import kotlinx.coroutines.CancellationException

/**
 * Runs [block] and wraps non-cancellation [Exception] failures in [Result.failure],
 * always rethrowing [CancellationException] to preserve structured concurrency.
 */
internal inline fun <T> runSuspendCatching(block: () -> T): Result<T> =
    try {
        Result.success(block())
    } catch (ce: CancellationException) {
        throw ce
    } catch (e: Exception) {
        Result.failure(e)
    }
