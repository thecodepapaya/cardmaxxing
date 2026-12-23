package dev.thecodepapaya.cardmaxxing.ui.common

import kotlin.coroutines.cancellation.CancellationException

/**
 * Runs a ViewModel action, returning its result or the failure, so one failed write or network call shows a message
 * instead of crashing the app through viewModelScope. Cancellation is not a failure and is rethrown.
 */
inline fun <T> attempt(block: () -> T): Result<T> = try {
    Result.success(block())
} catch (e: CancellationException) {
    throw e
} catch (e: Exception) {
    Result.failure(e)
}
