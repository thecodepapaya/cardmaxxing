package dev.thecodepapaya.cardmaxxing.ui.benefits

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.thecodepapaya.cardmaxxing.ui.common.attempt
import dev.thecodepapaya.cardmaxxing.ui.source.UiEnv
import dev.thecodepapaya.cardmaxxing.core.model.EventId
import dev.thecodepapaya.cardmaxxing.ui.format.Format
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

@OptIn(ExperimentalCoroutinesApi::class)
class BenefitsViewModel(private val env: UiEnv) : ViewModel() {
    private val s = env.source
    /** Last log result. */
    private val message = MutableStateFlow<Message?>(null)
    private var messageCount = 0
    /** Uses being saved, by row; further taps on one are ignored until it is done. */
    private val logging = MutableStateFlow(emptySet<String>())
    /** Bumped by [retry] to resubscribe to the source after a failure. */
    private val attempts = MutableStateFlow(0)

    private val content = attempts.flatMapLatest {
        combine(combine(s.catalog, s.lounges, ::Pair), s.instruments, s.entitlements, s.events) { (catalog, lounges), instruments, ents, events ->
            BenefitsPresenter.build(catalog, lounges, instruments, ents, env.today(), events)
        }.flowOn(env.work).catch { e ->
            if (e is CancellationException) throw e
            emit(BenefitsUiState(loading = false, error = true))
        }
    }

    val state: StateFlow<BenefitsUiState> = combine(content, logging, message) { st, busy, m ->
        st.copy(loggingUse = busy, message = m?.text, messageId = m?.id ?: 0, messageFailed = m?.failed == true, undo = m?.undo)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), BenefitsUiState())

    /** Reads the data again after a failure. */
    fun retry() { attempts.value++ }

    /** Marks one use of the benefit in [row] (D24). The engine then counts it. */
    fun markUsed(row: CardBenefitRow) {
        // One tap records one use: taps while it is being saved, and just after, do nothing.
        if (row.key in logging.value) return
        logging.value += row.key
        viewModelScope.launch {
            message.value = attempt { s.logBenefitUse(row.instrumentId, row.benefit.series, row.type, env.now()) }.fold(
                { Message(++messageCount, "Marked one ${Format.useNoun(row.type)} used on ${row.cardLabel}", undo = it) },
                { failed() },
            )
            // The write takes a few milliseconds, less than the gap between the taps of a double tap.
            delay(TAP_GUARD_MS)
            logging.value -= row.key
        }
    }

    /** "Undo" on the message, or "Remove" beside a marked use. */
    fun removeUse(use: EventId) {
        viewModelScope.launch { attempt { s.removeBenefitUse(use) }.onFailure { message.value = failed() } }
    }

    private fun failed() = Message(++messageCount, "Couldn't save that. Please try again.", failed = true)

    fun messageShown() { message.value = null }

    private data class Message(val id: Int, val text: String, val failed: Boolean = false, val undo: EventId? = null)

    private companion object {
        const val TAP_GUARD_MS = 1_000L
    }
}
