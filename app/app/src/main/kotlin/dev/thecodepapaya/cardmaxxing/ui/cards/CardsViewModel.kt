package dev.thecodepapaya.cardmaxxing.ui.cards

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.thecodepapaya.cardmaxxing.core.model.BalanceEstimate
import dev.thecodepapaya.cardmaxxing.core.model.BillingCycleEstimate
import dev.thecodepapaya.cardmaxxing.core.model.EntitlementState
import dev.thecodepapaya.cardmaxxing.core.model.Event
import dev.thecodepapaya.cardmaxxing.core.model.Instrument
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentId
import dev.thecodepapaya.cardmaxxing.core.model.catalog.CatalogSnapshot
import dev.thecodepapaya.cardmaxxing.ui.common.Names
import dev.thecodepapaya.cardmaxxing.ui.common.attempt
import dev.thecodepapaya.cardmaxxing.ui.source.AddCardResult
import dev.thecodepapaya.cardmaxxing.ui.source.AddCardSpec
import dev.thecodepapaya.cardmaxxing.ui.source.CardEvidence
import dev.thecodepapaya.cardmaxxing.ui.source.MergeNotAgreed
import dev.thecodepapaya.cardmaxxing.ui.source.UiEnv
import dev.thecodepapaya.cardmaxxing.ui.source.UiSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class CardsViewModel(private val env: UiEnv) : ViewModel() {
    private val s = env.source

    /** Bumped by [retry] to resubscribe to the source after a failure. */
    private val attempts = MutableStateFlow(0)
    private val message = MutableStateFlow<Message?>(null)
    private var messageCount = 0
    private val added = MutableStateFlow(Add())
    private val again = MutableStateFlow<AskAgain?>(null)
    /** Counts "Add a card" sheets, so a late answer to one that was closed does not land in the next. */
    private var addSheet = 0

    @OptIn(ExperimentalCoroutinesApi::class)
    val state: StateFlow<CardsUiState> = combine(attempts.flatMapLatest { n ->
        combine(s.catalog, s.instruments, s.balances, s.events, s.billingCycles, s.entitlements, s.cardEvidence) { a ->
            @Suppress("UNCHECKED_CAST")
            CardsPresenter.build(
                catalog = a[0] as CatalogSnapshot,
                instruments = a[1] as List<Instrument>,
                balances = a[2] as List<BalanceEstimate>,
                now = env.now(),
                today = env.today(),
                events = a[3] as List<Event>,
                cycles = a[4] as List<BillingCycleEstimate>,
                entitlements = a[5] as EntitlementState?,
                evidence = a[6] as Map<InstrumentId, CardEvidence>,
            )
        }
            // A retry shows the skeleton again rather than the stale error.
            .onStart { if (n > 0) emit(CardsUiState()) }
            .catch { e ->
                if (e is CancellationException) throw e
                emit(CardsUiState(loading = false, error = true))
            }
    }, message, added, again) { st, m, a, ask -> st.copy(askAgain = ask, added = a.outcome, adding = a.saving, addAttempt = a.attempt, message = m?.text, messageId = m?.id ?: 0, messageFailed = m?.failed == true) }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), CardsUiState())

    /** Adds a card picked from the list. */
    fun addCard(productId: String, last4: String) = addCard(AddCardSpec.Listed(productId, last4))

    /**
     * Adds a card the user described by hand, from the list or not; it needs no list of cards. How it went is in
     * [CardsUiState.added] until [addClosed].
     */
    fun addCard(spec: AddCardSpec) {
        val n = added.value.attempt + 1
        added.value = Add(n, saving = true)
        val sheet = addSheet
        viewModelScope.launch {
            val outcome = attempt { s.addCard(spec) }.fold(
                { result ->
                    when (result) {
                        is AddCardResult.Added -> AddOutcome.Added(result.id)
                        // The card that is there, which need not be the one just described.
                        is AddCardResult.AlreadyAdded -> AddOutcome.Already(result.card.id, nameOf(result.card), result.card.last4)
                    }
                },
                { AddOutcome.Refused("Couldn't add that card. Please try again.") },
            )
            when {
                sheet == addSheet -> added.value = Add(n, outcome = outcome)
                outcome is AddOutcome.Refused -> say(outcome.reason, failed = true)
                outcome is AddOutcome.Already -> say("You already have this card: ${outcome.name}.")
                else -> Unit
            }
        }
    }

    /** The "Add a card" sheet has gone; the next one starts fresh. */
    fun addClosed() {
        addSheet++
        added.value = Add(added.value.attempt)
    }

    private suspend fun nameOf(card: Instrument): String =
        Names.keepEnding(Names(s.catalog.first(), listOf(card)).withEnding(card))

    fun messageShown() { message.value = null }

    private val mergedInto = MutableStateFlow(emptyMap<InstrumentId, InstrumentId>())

    /** Cards an answer given here made one with another, each with the card that was kept, until [movesTold]. */
    val moves: StateFlow<Map<InstrumentId, InstrumentId>> = mergedInto.asStateFlow()

    fun movesTold(told: Map<InstrumentId, InstrumentId>) = mergedInto.update { it - told.keys }

    private fun movedTo(id: InstrumentId, kept: InstrumentId) {
        if (kept != id) mergedInto.update { it + (id to kept) }
    }

    /**
     * What the user said a card is: a card of the list, or another card of a bank. Where that makes it one with a card
     * already there, the sheet has asked first; when it could not know of that card yet, nothing is saved and it asks now
     * ([CardsUiState.askAgain]).
     */
    fun answer(id: InstrumentId, said: CardAnswer) {
        save {
            try {
                movedTo(id, s.save(id, said))
            } catch (_: MergeNotAgreed) {
                again.value = AskAgain(id, said)
            }
        }
    }

    /** The question of [CardsUiState.askAgain] is open again. */
    fun askedAgain() { again.value = null }

    fun rename(id: InstrumentId, nickname: String?) {
        save { s.renameInstrument(id, nickname?.trim()?.takeIf { it.isNotEmpty() }) }
    }

    fun setArchived(id: InstrumentId, archived: Boolean) {
        save { s.archiveInstrument(id, archived) }
    }

    /** In the app's scope: a choice made in a sheet is saved as the screen is left, when viewModelScope is going or gone. */
    private fun save(write: suspend () -> Unit) {
        env.appScope.launch(Dispatchers.Main.immediate) {
            attempt { write() }.onFailure { say("Couldn't save that. Please try again.", failed = true) }
        }
    }

    /** Each message has its own id, so the same words twice in a row are shown twice. */
    private fun say(text: String, failed: Boolean = false) {
        message.value = Message(++messageCount, text, failed)
    }

    /** One "Add card": being saved, or how it went. [attempt] counts them over the life of the screen. */
    private data class Add(val attempt: Int = 0, val saving: Boolean = false, val outcome: AddOutcome? = null)

    private data class Message(val id: Int, val text: String, val failed: Boolean)

    /** Load again after [CardsUiState.error]. */
    fun retry() {
        attempts.value += 1
    }
}

/** Stores [said] for card [id] and returns the id the card has afterwards; throws [MergeNotAgreed] as the two calls do. */
internal suspend fun UiSource.save(id: InstrumentId, said: CardAnswer): InstrumentId =
    if (said.productId != null) chooseProduct(id, said.productId, said.mergeWith) else markUnlisted(id, said.issuerId, said.kind, said.mergeWith)
