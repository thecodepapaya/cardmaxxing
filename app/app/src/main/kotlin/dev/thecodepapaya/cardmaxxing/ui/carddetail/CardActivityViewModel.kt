package dev.thecodepapaya.cardmaxxing.ui.carddetail

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentId
import dev.thecodepapaya.cardmaxxing.ui.common.OwnMove
import dev.thecodepapaya.cardmaxxing.ui.common.attempt
import dev.thecodepapaya.cardmaxxing.ui.source.UiEnv
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.launch

/** "All activity" of one card, account or wallet. When a message makes it one with another, the list is the kept card's. */
class CardActivityViewModel(private val env: UiEnv, private val instrumentId: InstrumentId) : ViewModel() {
    private val s = env.source
    private val attempts = MutableStateFlow(0)
    private val message = MutableStateFlow<Message?>(null)
    private var messageCount = 0

    @OptIn(ExperimentalCoroutinesApi::class)
    private fun content(): Flow<CardActivityUiState> =
        combine(s.catalog, s.instruments, s.events, s.movedCards) { catalog, instruments, events, moved ->
            CardActivityPresenter.build(moved[instrumentId] ?: instrumentId, catalog, instruments, events, env.today())
        }
            // A card that becomes one with another is gone a moment before the phone says which one it is now: the list
            // stays, and keeps its place, instead of flashing "This card is no longer here".
            .transformLatest { st ->
                if (st.notFound) delay(MERGE_MS)
                emit(st)
            }
            .flowOn(env.work)

    @OptIn(ExperimentalCoroutinesApi::class)
    val state: StateFlow<CardActivityUiState> = combine(
        attempts.flatMapLatest { n ->
            content()
                // A retry shows the skeleton again; the first load already starts from it.
                .onStart { if (n > 0) emit(CardActivityUiState()) }
                .catch { e ->
                    if (e is CancellationException) throw e
                    emit(CardActivityUiState(loading = false, error = true))
                }
        },
        message,
    ) { st, m -> st.copy(message = m?.text, messageId = m?.id ?: 0, messageFailed = m?.failed == true, undoMove = m?.undo) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), CardActivityUiState())

    fun retry() { attempts.value++ }

    /** The other answer about a payment that looks like money moved to the user's own (P98), as on Card detail. */
    fun sayMove(move: OwnMove) = save {
        check(s.setSaidSpend(move.id, !move.saidSpend)) { "the payment is gone" }
        say(move.done, undo = move)
    }

    /** "Undo" on that message: back to what [move] was. */
    fun undoMove(move: OwnMove) = save { check(s.setSaidSpend(move.id, move.saidSpend)) { "the payment is gone" } }

    fun messageShown() { message.value = null }

    /** In the app's scope: an answer given as the screen is left is still saved. */
    private fun save(write: suspend () -> Unit) {
        env.appScope.launch(Dispatchers.Main.immediate) {
            attempt { write() }.onFailure { say("Couldn't save that. Please try again.", failed = true) }
        }
    }

    private fun say(text: String, failed: Boolean = false, undo: OwnMove? = null) {
        message.value = Message(++messageCount, text, failed, undo)
    }

    private data class Message(val id: Int, val text: String, val failed: Boolean, val undo: OwnMove?)

    private companion object {
        const val MERGE_MS = 300L
    }
}
