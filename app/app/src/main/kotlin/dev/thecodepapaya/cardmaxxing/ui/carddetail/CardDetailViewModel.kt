package dev.thecodepapaya.cardmaxxing.ui.carddetail

import dev.thecodepapaya.cardmaxxing.ui.format.Format
import dev.thecodepapaya.cardmaxxing.ui.common.Names
import dev.thecodepapaya.cardmaxxing.ui.common.OwnMove
import dev.thecodepapaya.cardmaxxing.core.model.catalog.LoungeDirectory
import dev.thecodepapaya.cardmaxxing.core.model.EventId
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.thecodepapaya.cardmaxxing.ui.common.attempt
import dev.thecodepapaya.cardmaxxing.ui.cards.CardAnswer
import dev.thecodepapaya.cardmaxxing.ui.cards.save
import dev.thecodepapaya.cardmaxxing.ui.source.CardDetails
import dev.thecodepapaya.cardmaxxing.ui.source.CardEvidence
import dev.thecodepapaya.cardmaxxing.ui.source.MergeNotAgreed
import dev.thecodepapaya.cardmaxxing.ui.source.UiEnv
import dev.thecodepapaya.cardmaxxing.core.domain.CardReporter
import dev.thecodepapaya.cardmaxxing.core.model.BalanceEstimate
import dev.thecodepapaya.cardmaxxing.core.model.BillingCycleEstimate
import dev.thecodepapaya.cardmaxxing.core.model.EntitlementState
import dev.thecodepapaya.cardmaxxing.core.model.Event
import dev.thecodepapaya.cardmaxxing.core.model.Instrument
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentId
import dev.thecodepapaya.cardmaxxing.core.model.catalog.CatalogSnapshot
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * One card or account. [instrumentId] is the card the screen was opened for. Saying which card it is, or that it is not
 * listed, can make it one card with another the phone already has; the screen then follows the card that was kept
 * ([current]), so it never ends on "This card is no longer here" because of the user's own answer.
 */
class CardDetailViewModel(private val env: UiEnv, val instrumentId: InstrumentId) : ViewModel() {
    private val s = env.source

    private val shown = MutableStateFlow(instrumentId)

    /** The card on screen now: [instrumentId] until an answer merged it into another card. */
    val current: InstrumentId get() = shown.value

    /** [current] as it changes, for whoever opened this screen and holds [instrumentId]. */
    val shownId: StateFlow<InstrumentId> = shown.asStateFlow()

    private val message = MutableStateFlow<Message?>(null)
    private var messageCount = 0
    /** Benefits whose use is being saved, by series; further taps on one are ignored until it is done. */
    private val logging = MutableStateFlow(emptySet<String>())
    private val attempts = MutableStateFlow(0)
    /** The retry whose skeleton has been shown, so following a merged card does not show it again. */
    private var skeletonShownFor = 0
    /** Writes started from this screen that have not finished. */
    private val writing = MutableStateFlow(0)
    /** The last card content shown, held while the card is being merged into another. */
    private var lastShown: CardDetailUiState? = null

    private fun content(id: InstrumentId): Flow<CardDetailUiState> = combine(
        s.catalog, s.instruments, s.events, s.balances, s.billingCycles, s.entitlements, s.cardReporters, s.cardEvidence, s.lounges,
    ) { a ->
        @Suppress("UNCHECKED_CAST")
        CardDetailPresenter.build(
            id = id,
            catalog = a[0] as CatalogSnapshot,
            instruments = a[1] as List<Instrument>,
            events = a[2] as List<Event>,
            balances = a[3] as List<BalanceEstimate>,
            cycles = a[4] as List<BillingCycleEstimate>,
            entitlements = a[5] as EntitlementState?,
            now = env.now(),
            today = env.today(),
            reporters = (a[6] as Map<InstrumentId, List<CardReporter>>)[id].orEmpty(),
            evidence = (a[7] as Map<InstrumentId, CardEvidence>)[id],
            directory = a[8] as LoungeDirectory,
        )
    }.flowOn(env.work)

    @OptIn(ExperimentalCoroutinesApi::class)
    val state: StateFlow<CardDetailUiState> = combine(
        combine(attempts, shown, ::Pair).flatMapLatest { (n, id) ->
            content(id)
                // A retry shows the skeleton again; the first load already starts from it.
                .onStart {
                    if (n > skeletonShownFor) {
                        skeletonShownFor = n
                        emit(CardDetailUiState(id = id))
                    }
                }
                .catch { e ->
                    if (e is CancellationException) throw e
                    emit(CardDetailUiState(loading = false, error = true, id = id))
                }
        },
        message,
        logging,
        writing,
    ) { st, m, busy, writes ->
        // While an answer is being saved the card can go (merged into another) a moment before the screen is told
        // which card to follow: keep what was on screen instead of flashing "This card is no longer here".
        val passing = st.id != shown.value || (st.notFound && writes > 0)
        val held = lastShown?.takeIf { passing } ?: st
        if (!st.loading && !st.error && !st.notFound) lastShown = st
        held.copy(message = m?.text, messageId = m?.id ?: 0, messageFailed = m?.failed == true, undo = m?.undo, undoMove = m?.undoMove, undoHide = m?.undoHide, loggingUse = busy)
    }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), CardDetailUiState(id = instrumentId))

    /** Reads the card's data again after a failure. */
    fun retry() { attempts.value++ }

    /** One tap records one use of the benefit: taps while it is being saved, and just after, do nothing. */
    fun markUsed(row: BenefitRow) {
        if (row.series in logging.value) return
        logging.value += row.series
        val name = state.value.name
        viewModelScope.launch {
            attempt { s.logBenefitUse(current, row.series, row.type, env.now()) }.fold(
                { say("Marked one ${Format.useNoun(row.type)} used" + if (name.isEmpty()) "" else " on " + Names.keepEnding(name), undo = it) },
                { say("Couldn't save that. Please try again.", failed = true) },
            )
            // The write takes a few milliseconds, less than the gap between the taps of a double tap.
            delay(TAP_GUARD_MS)
            logging.value -= row.series
        }
    }

    /** "Undo" on the message, or "Remove" beside a marked use. */
    fun removeUse(use: EventId) {
        viewModelScope.launch { attempt { s.removeBenefitUse(use) }.onFailure { say("Couldn't save that. Please try again.", failed = true) } }
    }

    /**
     * What the user said this card is. It may become one with another, which the sheet has asked about; the screen follows
     * the one kept. When the sheet could not know of that other card yet, nothing is saved and it asks now ([askAgain]).
     */
    fun answer(said: CardAnswer) = save {
        try {
            follow(s.save(current, said))
        } catch (_: MergeNotAgreed) {
            again.value = said
        }
    }

    private val again = MutableStateFlow<CardAnswer?>(null)

    /** The answer that was not saved, until the question is open again. */
    val askAgain: StateFlow<CardAnswer?> = again.asStateFlow()

    fun askedAgain() { again.value = null }

    /** "Card details" saved: what the user typed about this card replaces what was there. */
    fun saveDetails(details: CardDetails) = save { s.setCardDetails(current, details) }

    /** The day of the month this card's bill comes; null goes back to the estimate. */
    fun setBillDay(day: Int?) = save { s.setStatementDayOverride(current, day) }

    /** "Pay by": the day of the month this card's bill is paid by; null clears it. */
    fun setPayBy(day: Int?) = save { s.setDueDayOverride(current, day) }

    /** "Count" or "Stop counting" beside a sender that reports on this card. */
    fun countSender(senderKey: String, counted: Boolean) = save { s.setSenderCounted(current, senderKey, counted) }

    /** The other answer about a payment that looks like money moved to the user's own: a spend, or a transfer after all (P98). */
    fun sayMove(move: OwnMove) = save {
        check(s.setSaidSpend(move.id, !move.saidSpend)) { "the payment is gone" }
        say(move.done, undoMove = move)
    }

    /** "Undo" on that message: back to what [move] was. */
    fun undoMove(move: OwnMove) = save { check(s.setSaidSpend(move.id, move.saidSpend)) { "the payment is gone" } }

    /** "Hide this card", and "Not my card": it moves to the hidden ones on Cards, and its money out of the totals. */
    fun hide() = setHidden(true)

    /** "Show again". */
    fun show() = setHidden(false)

    private fun setHidden(hidden: Boolean) = save {
        s.archiveInstrument(current, hidden)
        say(if (hidden) "Hidden. You can bring it back from\u00A0Cards." else "Back in Cards", undoHide = !hidden)
    }

    /** "Undo" on that message: back to what it was before. */
    fun undoHide(before: Boolean) = save { s.archiveInstrument(current, before) }

    /** "Count in my spending", on a card or account of another country. */
    fun countInSpend(counts: Boolean) = save { s.setCountsInSpend(current, counts) }

    /** Points the screen at [id], the card as it is called after a write that may have merged it into another. */
    private fun follow(id: InstrumentId) { shown.value = id }

    /** In the app's scope: a choice made in a sheet is saved as the screen is left, when viewModelScope is going or gone. */
    private fun save(write: suspend () -> Unit) {
        env.appScope.launch(Dispatchers.Main.immediate) {
            writing.value++
            try {
                attempt { write() }.onFailure { say("Couldn't save that. Please try again.", failed = true) }
            } finally {
                writing.value--
            }
        }
    }

    fun messageShown() { message.value = null }

    /** Each message has its own id, so the same words twice in a row are shown twice. */
    private fun say(text: String, failed: Boolean = false, undo: EventId? = null, undoMove: OwnMove? = null, undoHide: Boolean? = null) {
        message.value = Message(++messageCount, text, failed, undo, undoMove, undoHide)
    }

    private data class Message(val id: Int, val text: String, val failed: Boolean, val undo: EventId?, val undoMove: OwnMove?, val undoHide: Boolean?)

    private companion object {
        const val TAP_GUARD_MS = 1_000L
    }
}
