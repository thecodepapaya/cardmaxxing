package dev.thecodepapaya.cardmaxxing.ui.source

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.dropWhile
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.shareIn

/** What one [attempt] at collecting the upstream gave: a value, or the error that ended it. */
private class Shared<T>(val attempt: Int, val result: Result<T>)

/**
 * `shareIn` with replay 1 for an upstream that can fail. A plain `shareIn` throws the failure in [scope], where no
 * collector sees it and the app crashes. Here it travels through the shared flow as a value and is rethrown in each
 * collector, so a screen's own `catch` shows "Try again". Whoever collects after a failure starts the upstream again
 * rather than getting the old failure.
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal fun <T> Flow<T>.shareWithFailures(scope: CoroutineScope, started: SharingStarted): Flow<T> {
    val upstream = this
    val attempts = MutableStateFlow(0)
    val failed = MutableStateFlow(-1)
    val shared = attempts.flatMapLatest { n ->
        upstream.map { Shared(n, Result.success(it)) }.catch { e ->
            failed.value = n
            emit(Shared(n, Result.failure(e)))
        }
    }.shareIn(scope, started, replay = 1)
    return flow {
        val last = failed.value
        // Only the first of several collectors that come back together starts a new attempt.
        if (last >= 0) attempts.compareAndSet(last, last + 1)
        val current = attempts.value
        shared.dropWhile { it.attempt < current }.collect { emit(it.result.getOrThrow()) }
    }
}
