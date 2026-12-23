package dev.thecodepapaya.cardmaxxing.ui.review

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.thecodepapaya.cardmaxxing.ui.common.attempt
import dev.thecodepapaya.cardmaxxing.ui.source.UiEnv
import dev.thecodepapaya.cardmaxxing.core.model.RawSmsId
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

class ReviewViewModel(private val env: UiEnv) : ViewModel() {
    private val s = env.source

    /** Everything the screen holds besides the queue itself. */
    private data class Local(
        val preview: ScrubPreview? = null,
        val message: String? = null,
        val messageFailed: Boolean = false,
        val preparing: RawSmsId? = null,
        val sending: Boolean = false,
        val outcome: SendOutcome? = null,
    )

    private val local = MutableStateFlow(Local())
    private val reload = MutableStateFlow(0)

    @OptIn(ExperimentalCoroutinesApi::class)
    val state: StateFlow<ReviewUiState> = reload.flatMapLatest {
        combine(s.reviewQueue, local) { q, l ->
            ReviewUiState(
                loading = false,
                items = ReviewPresenter.build(q, env.today()),
                preview = l.preview,
                message = l.message,
                preparingId = l.preparing,
                sending = l.sending,
                outcome = l.outcome,
                messageFailed = l.messageFailed,
            )
        }.catch { emit(ReviewUiState(loading = false, loadFailed = true)) }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), ReviewUiState())

    private fun say(text: String, failed: Boolean) = local.update { it.copy(message = text, messageFailed = failed) }

    /** Reads the queue again after it failed to load. */
    fun retry() { reload.value++ }

    /** Scrubs on the phone and shows exactly what would be sent. Nothing leaves the phone here (D42). */
    fun openPreview(id: RawSmsId) {
        if (local.value.preparing != null) return
        local.update { it.copy(preparing = id, outcome = null) }
        viewModelScope.launch {
            val body = state.value.items.firstOrNull { it.id == id }?.body.orEmpty()
            val r = attempt { s.scrubPreview(id) }.getOrNull()
            if (r == null) say("Could not prepare a preview for this message", failed = true)
            local.update {
                it.copy(
                    preparing = null,
                    preview = r?.let { res -> ScrubPreview(id, body, res.scrubbedText, res.spans.size, unsafe = !ReviewPresenter.isUploadSafe(res.scrubbedText)) },
                )
            }
        }
    }

    /** Closes the sheet (also after a result has been read). Ignored while sending. */
    fun closePreview() { local.update { if (it.sending) it else it.copy(preview = null, outcome = null) } }

    /**
     * Sends only the previewed scrubbed text; refused locally if digits survived scrubbing. The sheet stays open and
     * shows what happened ([ReviewUiState.outcome]) until the user closes it.
     */
    fun approve() {
        val l = local.value
        val p = l.preview ?: return
        if (p.unsafe) {
            say("Not sent: the scrubbed text still contains a long number", failed = true)
            return
        }
        if (l.sending || l.outcome != null) return
        local.update { it.copy(sending = true) }
        viewModelScope.launch {
            val result = attempt { s.approveUpload(p.id) }
            val outcome = result.fold(ReviewPresenter::outcome) { ReviewPresenter.sendFailed }
            local.update { it.copy(sending = false, outcome = outcome) }
        }
    }

    fun decline() {
        val p = local.value.preview ?: return
        viewModelScope.launch {
            attempt { s.declineUpload(p.id) }.onFailure { say("Could not update the message; try again", failed = true) }
            local.update { it.copy(preview = null, outcome = null) }
        }
    }

    fun dismiss(id: RawSmsId) {
        viewModelScope.launch {
            attempt { s.dismissReview(id) }
                .onSuccess {
                    local.update { if (it.preview?.id == id) it.copy(preview = null, outcome = null) else it }
                    say("Dismissed. The message stays stored on this phone", failed = false)
                }
                .onFailure { say("Could not dismiss the message; try again", failed = true) }
        }
    }

    fun messageShown() { local.update { it.copy(message = null, messageFailed = false) } }
}
