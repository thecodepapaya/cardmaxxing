package dev.thecodepapaya.cardmaxxing.ui.carddetail

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.thecodepapaya.cardmaxxing.ui.common.attempt
import dev.thecodepapaya.cardmaxxing.ui.source.BankRef
import dev.thecodepapaya.cardmaxxing.ui.source.CardDetails
import dev.thecodepapaya.cardmaxxing.ui.source.UiEnv
import dev.thecodepapaya.cardmaxxing.core.domain.CardReporter
import dev.thecodepapaya.cardmaxxing.core.model.BalanceEstimate
import dev.thecodepapaya.cardmaxxing.core.model.BenefitType
import dev.thecodepapaya.cardmaxxing.core.model.BillingCycleEstimate
import dev.thecodepapaya.cardmaxxing.core.model.EntitlementState
import dev.thecodepapaya.cardmaxxing.core.model.Event
import dev.thecodepapaya.cardmaxxing.core.model.Instrument
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentId
import dev.thecodepapaya.cardmaxxing.core.model.catalog.CatalogSnapshot
import dev.thecodepapaya.cardmaxxing.core.model.catalog.Network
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
    /** Benefit kinds whose use is being saved; further taps on one are ignored until it is done. */
    private val logging = MutableStateFlow(emptySet<BenefitType>())
    private val attempts = MutableStateFlow(0)
    /** The retry whose skeleton has been shown, so following a merged card does not show it again. */
    private var skeletonShownFor = 0
    /** Writes started from this screen that have not finished. */
    private val writing = MutableStateFlow(0)
    /** The last card content shown, held while the card is being merged into another. */
    private var lastShown: CardDetailUiState? = null

    private fun content(id: InstrumentId): Flow<CardDetailUiState> = combine(
        s.catalog, s.instruments, s.events, s.balances, s.billingCycles, s.entitlements, s.cardReporters, s.statedNetworks,
    ) { a ->
        @Suppress("UNCHECKED_CAST")
        CardDetailPresenter.build(
            id = id,
            catalog = a[0] as CatalogSnapshot?,
            instruments = a[1] as List<Instrument>,
            events = a[2] as List<Event>,
            balances = a[3] as List<BalanceEstimate>,
            cycles = a[4] as List<BillingCycleEstimate>,
            entitlements = a[5] as EntitlementState?,
            now = env.now(),
            today = env.today(),
            reporters = (a[6] as Map<InstrumentId, List<CardReporter>>)[id].orEmpty(),
            network = (a[7] as Map<InstrumentId, Network>)[id],
        )
    }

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
        held.copy(message = m?.text, messageId = m?.id ?: 0, messageFailed = m?.failed == true, loggingUse = busy)
    }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), CardDetailUiState(id = instrumentId))

    /** Reads the card's data again after a failure. */
    fun retry() { attempts.value++ }

    /** One tap records one visit: taps while it is being saved, and just after, do nothing. */
    fun logUse(type: BenefitType) {
        if (type in logging.value) return
        logging.value += type
        val name = state.value.name
        viewModelScope.launch {
            attempt { s.logBenefitUse(current, type, env.now()) }.fold(
                { say("Marked one lounge visit as used" + if (name.isEmpty()) "" else " on $name") },
                { say("Couldn't save that. Please try again.", failed = true) },
            )
            // The write takes a few milliseconds, less than the gap between the taps of a double tap.
            delay(TAP_GUARD_MS)
            logging.value -= type
        }
    }

    /** The user said which card this is. The card may become one with another; the screen follows the one kept. */
    fun choose(productId: String) = save { follow(s.chooseProduct(current, productId)) }

    /**
     * "My card isn't listed", with the name on the card and, when it was asked, the bank. The prompts for this card
     * end; naming a listed bank can make it one card with another, which the screen then follows.
     */
    fun notListed(cardName: String? = null, bank: BankRef? = null) = save { follow(s.markUnlisted(current, cardName, bank)) }

    /**
     * The card was already said to be not listed, was looked for again ("Is it listed now?") and is none of
     * [productIds], the cards now offered for it: they are not offered for it again.
     */
    fun noneOfThese(productIds: List<String>) = save { s.declineProducts(current, productIds) }

    /** "Card details" saved: what the user typed about this card replaces what was there. */
    fun saveDetails(details: CardDetails) = save { follow(s.setCardDetails(current, details)) }

    /** The day of the month this card's bill comes; null goes back to the estimate. */
    fun setBillDay(day: Int?) = save { s.setStatementDayOverride(current, day) }

    /** "Pay by": the day of the month this card's bill is paid by; null clears it. */
    fun setPayBy(day: Int?) = save { s.setDueDayOverride(current, day) }

    /** "Count" or "Stop counting" beside a sender that reports on this card. */
    fun countSender(senderKey: String, counted: Boolean) = save { s.setSenderCounted(current, senderKey, counted) }

    /** "Not my card": it moves to the hidden cards. */
    fun hide() = save { s.archiveInstrument(current, true) }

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
    private fun say(text: String, failed: Boolean = false) {
        message.value = Message(++messageCount, text, failed)
    }

    private data class Message(val id: Int, val text: String, val failed: Boolean)

    private companion object {
        const val TAP_GUARD_MS = 1_000L
    }
}
