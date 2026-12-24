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
import dev.thecodepapaya.cardmaxxing.ui.source.UiEnv
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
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
    /** Counts "Add a card" sheets, so a late answer to one that was closed does not land in the next. */
    private var addSheet = 0

    @OptIn(ExperimentalCoroutinesApi::class)
    val state: StateFlow<CardsUiState> = combine(attempts.flatMapLatest { n ->
        combine(s.catalog, s.instruments, s.balances, s.events, s.billingCycles, s.entitlements) { a ->
            @Suppress("UNCHECKED_CAST")
            CardsPresenter.build(
                catalog = a[0] as CatalogSnapshot?,
                instruments = a[1] as List<Instrument>,
                balances = a[2] as List<BalanceEstimate>,
                now = env.now(),
                today = env.today(),
                events = a[3] as List<Event>,
                cycles = a[4] as List<BillingCycleEstimate>,
                entitlements = a[5] as EntitlementState?,
            )
        }
            // A retry shows the skeleton again rather than the stale error.
            .onStart { if (n > 0) emit(CardsUiState()) }
            .catch { e ->
                if (e is CancellationException) throw e
                emit(CardsUiState(loading = false, error = true))
            }
    }, message, added) { st, m, a -> st.copy(added = a.outcome, adding = a.saving, addAttempt = a.attempt, message = m?.text, messageId = m?.id ?: 0, messageFailed = m?.failed == true) }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), CardsUiState())

    /** Adds a card the user picked by hand. How it went is in [CardsUiState.added] until [addClosed]. */
    fun addCard(productId: String, last4: String) {
        val n = added.value.attempt + 1
        added.value = Add(n, saving = true)
        val sheet = addSheet
        viewModelScope.launch {
            val outcome = attempt { s.addCard(productId, last4) }.fold(
                { result ->
                    when (result) {
                        is AddCardResult.Added -> AddOutcome.Added(result.id)
                        // The card that is there, which need not be the one just picked.
                        is AddCardResult.AlreadyAdded -> AddOutcome.Refused("Already in your cards as ${nameOf(result.card)}.")
                    }
                },
                { AddOutcome.Refused("Couldn't add that card. Please try again.") },
            )
            if (sheet == addSheet) added.value = Add(n, outcome = outcome)
            else if (outcome is AddOutcome.Refused) say(outcome.reason, failed = true)
        }
    }

    /** The "Add a card" sheet has gone; the next one starts fresh. */
    fun addClosed() {
        addSheet++
        added.value = Add(added.value.attempt)
    }

    /** Without the catalog, when it cannot be read, the card is still named by its kind and digits. */
    private suspend fun nameOf(card: Instrument): String =
        keepEnding(Names(attempt { s.catalog.first() }.getOrNull(), listOf(card)).withEnding(card))

    fun messageShown() { message.value = null }

    /** Records which card this is; null forgets the choice. */
    fun map(id: InstrumentId, productId: String?) {
        save { s.mapInstrument(id, productId) }
    }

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
