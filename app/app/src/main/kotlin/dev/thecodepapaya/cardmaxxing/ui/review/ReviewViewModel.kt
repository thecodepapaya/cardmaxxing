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
import kotlinx.coroutines.launch

class ReviewViewModel(private val env: UiEnv) : ViewModel() {
    private val s = env.source
    private val preview = MutableStateFlow<ScrubPreview?>(null)
    private val message = MutableStateFlow<String?>(null)
    private val preparing = MutableStateFlow<RawSmsId?>(null)
    private val sending = MutableStateFlow(false)
    private val reload = MutableStateFlow(0)

    @OptIn(ExperimentalCoroutinesApi::class)
    val state: StateFlow<ReviewUiState> = reload.flatMapLatest {
        combine(s.reviewQueue, preview, message, preparing, sending) { q, p, m, prep, send ->
            ReviewUiState(
                loading = false,
                items = ReviewPresenter.build(q, env.today()),
                preview = p,
                message = m,
                preparingId = prep,
                sending = send,
            )
        }.catch { emit(ReviewUiState(loading = false, loadFailed = true)) }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), ReviewUiState())

    /** Reads the queue again after it failed to load. */
    fun retry() { reload.value++ }

    /** Scrubs on the phone and shows exactly what would be sent. Nothing leaves the phone here (D42). */
    fun openPreview(id: RawSmsId) {
        if (preparing.value != null) return
        preparing.value = id
        viewModelScope.launch {
            val body = state.value.items.firstOrNull { it.id == id }?.body.orEmpty()
            val r = attempt { s.scrubPreview(id) }.getOrNull()
            preview.value = if (r == null) {
                message.value = "Could not prepare a preview for this message"
                null
            } else {
                ScrubPreview(id, body, r.scrubbedText, r.spans.size, unsafe = !ReviewPresenter.isUploadSafe(r.scrubbedText))
            }
            preparing.value = null
        }
    }

    fun closePreview() { if (!sending.value) preview.value = null }

    /** Sends only the previewed scrubbed text; refused locally if digits survived scrubbing. */
    fun approve() {
        val p = preview.value ?: return
        if (p.unsafe) {
            message.value = "Not sent: the scrubbed text still contains a long number"
            return
        }
        if (sending.value) return
        sending.value = true
        viewModelScope.launch {
            val result = attempt { s.approveUpload(p.id) }
            sending.value = false
            preview.value = null
            message.value = result.fold(ReviewPresenter::uploadMessage) { "Could not send the scrubbed text; the message stays in review" }
        }
    }

    fun decline() {
        val p = preview.value ?: return
        viewModelScope.launch {
            attempt { s.declineUpload(p.id) }.onFailure { message.value = "Could not update the message; try again" }
            preview.value = null
        }
    }

    fun dismiss(id: RawSmsId) {
        viewModelScope.launch {
            attempt { s.dismissReview(id) }
                .onSuccess {
                    if (preview.value?.id == id) preview.value = null
                    message.value = "Dismissed. The message stays stored on this phone"
                }
                .onFailure { message.value = "Could not dismiss the message; try again" }
        }
    }

    fun messageShown() { message.value = null }
}
