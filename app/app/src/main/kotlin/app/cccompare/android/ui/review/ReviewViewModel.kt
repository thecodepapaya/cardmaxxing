package app.cccompare.android.ui.review

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.cccompare.android.ui.common.attempt
import app.cccompare.android.ui.source.UiEnv
import app.cccompare.core.model.RawSmsId
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class ReviewViewModel(private val env: UiEnv) : ViewModel() {
    private val s = env.source
    private val preview = MutableStateFlow<ScrubPreview?>(null)
    private val message = MutableStateFlow<String?>(null)

    val state: StateFlow<ReviewUiState> = combine(s.reviewQueue, preview, message) { q, p, m ->
        ReviewUiState(loading = false, items = ReviewPresenter.build(q, env.today()), preview = p, message = m)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), ReviewUiState())

    /** Scrubs on the phone and shows exactly what would be sent. Nothing leaves the phone here (D42). */
    fun openPreview(id: RawSmsId) {
        viewModelScope.launch {
            val body = state.value.items.firstOrNull { it.id == id }?.body.orEmpty()
            val r = attempt { s.scrubPreview(id) }.getOrNull()
            preview.value = if (r == null) {
                message.value = "Could not prepare a preview for this message"
                null
            } else {
                ScrubPreview(id, body, r.scrubbedText, r.spans.size, unsafe = !ReviewPresenter.isUploadSafe(r.scrubbedText))
            }
        }
    }

    fun closePreview() { preview.value = null }

    /** Sends only the previewed scrubbed text; refused locally if digits survived scrubbing. */
    fun approve() {
        val p = preview.value ?: return
        if (p.unsafe) {
            message.value = "Not sent: the scrubbed text still contains a long number"
            return
        }
        viewModelScope.launch {
            val result = attempt { s.approveUpload(p.id) }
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
                .onSuccess { if (preview.value?.id == id) preview.value = null }
                .onFailure { message.value = "Could not dismiss the message; try again" }
        }
    }

    fun messageShown() { message.value = null }
}
