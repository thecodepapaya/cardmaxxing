package dev.thecodepapaya.cardmaxxing.ui.benefits

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.thecodepapaya.cardmaxxing.ui.common.attempt
import dev.thecodepapaya.cardmaxxing.ui.source.UiEnv
import dev.thecodepapaya.cardmaxxing.core.model.BenefitType
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

@OptIn(ExperimentalCoroutinesApi::class)
class BenefitsViewModel(private val env: UiEnv) : ViewModel() {
    private val s = env.source
    private val query = MutableStateFlow("")
    /** Last log result. */
    private val message = MutableStateFlow<Message?>(null)
    private var messageCount = 0
    /** Visits being saved; further taps on one are ignored until it is done. */
    private val logging = MutableStateFlow(emptySet<Pair<InstrumentId, BenefitType>>())
    /** Bumped by [retry] to resubscribe to the source after a failure. */
    private val attempts = MutableStateFlow(0)

    private val content = attempts.flatMapLatest {
        combine(combine(s.catalog, s.lounges, ::Pair), s.instruments, s.entitlements, query, message) { (catalog, lounges), instruments, ents, q, msg ->
            BenefitsPresenter.build(catalog, lounges, instruments, ents, q, env.today())
                .copy(message = msg?.text, messageId = msg?.id ?: 0, messageFailed = msg?.failed == true)
        }.catch { e ->
            if (e is CancellationException) throw e
            emit(BenefitsUiState(loading = false, error = true, query = query.value))
        }
    }

    val state: StateFlow<BenefitsUiState> = combine(content, logging) { st, busy -> st.copy(loggingUse = busy) }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), BenefitsUiState())

    fun setQuery(q: String) { query.value = q }

    /** Reads the data again after a failure. */
    fun retry() { attempts.value++ }

    /** One-tap manual log of a lounge visit (D24). The engine then counts it as one use of the quota. */
    fun logVisit(id: InstrumentId, type: BenefitType, cardName: String) {
        val visit = id to type
        // One tap records one visit: taps while it is being saved, and just after, do nothing.
        if (visit in logging.value) return
        logging.value += visit
        viewModelScope.launch {
            message.value = attempt { s.logBenefitUse(id, type, env.now()) }.fold(
                { Message(++messageCount, "Marked one lounge visit as used on $cardName", failed = false) },
                { Message(++messageCount, "Couldn't save that. Please try again.", failed = true) },
            )
            // The write takes a few milliseconds, less than the gap between the taps of a double tap.
            delay(TAP_GUARD_MS)
            logging.value -= visit
        }
    }

    fun messageShown() { message.value = null }

    private data class Message(val id: Int, val text: String, val failed: Boolean)

    private companion object {
        const val TAP_GUARD_MS = 1_000L
    }
}
