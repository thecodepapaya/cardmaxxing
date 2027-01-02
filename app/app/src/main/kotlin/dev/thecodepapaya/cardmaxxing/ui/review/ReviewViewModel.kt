package dev.thecodepapaya.cardmaxxing.ui.review

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.thecodepapaya.cardmaxxing.ui.common.attempt
import dev.thecodepapaya.cardmaxxing.ui.source.UiEnv
import dev.thecodepapaya.cardmaxxing.core.model.RawSmsId
import dev.thecodepapaya.cardmaxxing.core.model.UnprovenAccount
import dev.thecodepapaya.cardmaxxing.ui.common.Names
import dev.thecodepapaya.cardmaxxing.pack.CurrentPack
import kotlinx.coroutines.Dispatchers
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
        val messageId: Int = 0,
        /** Messages being skipped right now: a second tap on one is ignored. */
        val skipping: Set<RawSmsId> = emptySet(),
        val asking: AccountQuestion? = null,
        val answering: Set<UnprovenAccount> = emptySet(),
        val undo: UnprovenAccount? = null,
    )

    private var declining = false

    private val local = MutableStateFlow(Local())
    private val reload = MutableStateFlow(0)

    @OptIn(ExperimentalCoroutinesApi::class)
    val state: StateFlow<ReviewUiState> = reload.flatMapLatest {
        combine(s.reviewQueue, s.notMyAccounts, s.instruments, s.catalog, local) { q, notMine, instruments, catalog, l ->
            val names = Names(catalog, instruments)
            ReviewUiState(
                loading = false,
                items = ReviewPresenter.build(q, env.today()),
                preview = l.preview,
                message = l.message,
                preparingId = l.preparing,
                sending = l.sending,
                outcome = l.outcome,
                messageFailed = l.messageFailed,
                messageId = l.messageId,
                skippingIds = l.skipping,
                questions = ReviewPresenter.questions(q, notMine, instruments, names, env.today()),
                notMine = ReviewPresenter.notMine(notMine, instruments, names),
                asking = l.asking,
                answering = l.answering,
                undo = l.undo,
            )
        }.catch { emit(ReviewUiState(loading = false, loadFailed = true)) }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), ReviewUiState())

    init {
        // Reads the rule file off the main thread, so opening the first copy does not wait for it.
        viewModelScope.launch(Dispatchers.IO) { runCatching { CurrentPack.shared.pack.scrubRules } }
    }

    private fun say(text: String, failed: Boolean, undo: UnprovenAccount? = null) =
        local.update { it.copy(message = text, messageFailed = failed, messageId = it.messageId + 1, undo = undo) }

    /** Reads the queue again after it failed to load. */
    fun retry() { reload.value++ }

    /** Scrubs on the phone and shows exactly what would be sent. Nothing leaves the phone here (D42). */
    fun openPreview(id: RawSmsId) {
        if (local.value.preparing != null) return
        local.update { it.copy(preparing = id, outcome = null) }
        viewModelScope.launch {
            val row = state.value.items.firstOrNull { it.id == id }
            val r = attempt { s.scrubPreview(id) }.getOrNull()
            if (r == null) say("Couldn't open this message. Try again.", failed = true)
            local.update {
                it.copy(
                    preparing = null,
                    preview = r?.let { res ->
                        ScrubPreview(
                            id, row?.body.orEmpty(), res.scrubbedText, res.spans.size,
                            unsafe = !ReviewPresenter.isUploadSafe(res.scrubbedText),
                            senderName = row?.senderName.orEmpty(),
                        )
                    },
                )
            }
        }
    }

    /** Closes the sheet (also after a result has been read). Ignored while sending. */
    fun closePreview() { local.update { if (it.sending) it else it.copy(preview = null, outcome = null) } }

    /**
     * Sends only the previewed scrubbed text: the text on screen goes with the approval, and the source refuses when
     * the message would now give a different one. Refused here when the copy fails the shared check, and while
     * "Not now" is being saved. The sheet stays open and shows what happened ([ReviewUiState.outcome]) until the user
     * closes it.
     */
    fun approve() {
        val l = local.value
        val p = l.preview ?: return
        if (p.unsafe) {
            say(ReviewPresenter.CANNOT_SEND, failed = true)
            return
        }
        if (declining || l.sending || l.outcome != null) return
        local.update { it.copy(sending = true) }
        viewModelScope.launch {
            val result = attempt { s.approveUpload(p.id, p.text) }
            val outcome = result.fold(ReviewPresenter::outcome) { ReviewPresenter.sendFailed }
            local.update { it.copy(sending = false, outcome = outcome) }
        }
    }

    fun decline() {
        val p = local.value.preview ?: return
        if (declining || local.value.sending) return
        declining = true
        viewModelScope.launch {
            attempt { s.declineUpload(p.id) }.onFailure { say("Couldn't save that. Try again.", failed = true) }
            local.update { if (it.preview?.id == p.id) it.copy(preview = null, outcome = null) else it }
            declining = false
        }
    }

    fun dismiss(id: RawSmsId) = dismiss(listOf(id))

    /** "Skip" on an account question: every message that waits for it. The account is asked about again when a new one comes. */
    fun skip(question: AccountQuestion) = dismiss(question.ids)

    private fun dismiss(ids: List<RawSmsId>) {
        if (ids.any { it in local.value.skipping }) return
        local.update { it.copy(skipping = it.skipping + ids) }
        viewModelScope.launch {
            attempt { ids.forEach { s.dismissReview(it) } }
                .onSuccess {
                    local.update { if (it.preview?.id in ids) it.copy(preview = null, outcome = null) else it }
                    say(if (ids.size == 1) "Skipped. This message won't be counted." else "Skipped. These messages won't be counted.", failed = false)
                }
                .onFailure { say(if (ids.size == 1) "Couldn't skip this message. Try again." else "Couldn't skip these messages. Try again.", failed = true) }
            local.update { it.copy(skipping = it.skipping - ids.toSet()) }
        }
    }

    /** Opens "Is this your account?". */
    fun ask(question: AccountQuestion) { local.update { it.copy(asking = question) } }

    fun closeQuestion() { local.update { it.copy(asking = null) } }

    /** The sheet closes at once; the question's card shows that the answer is being saved, until it leaves. */
    fun answer(question: AccountQuestion, mine: Boolean) {
        closeQuestion()
        set(question.account, mine, failed = "Couldn't save that. Try again.") {
            when {
                !mine -> say("Got it. We won't ask about this account again.", failed = false, undo = question.account)
                question.existing != null -> say("Added to your ${question.existing}.", failed = false)
                else -> say("Added your ${if (question.bank == null) question.title.replaceFirstChar(Char::lowercase) else question.title}.", failed = false, undo = question.account.takeIf { question.canUndoYes })
            }
        }
    }

    /** "Undo", and "Ask again" on an account the user said is not theirs. */
    fun takeBack(account: UnprovenAccount) = set(account, null, failed = "Couldn't undo that. Try again.") {}

    private fun set(account: UnprovenAccount, mine: Boolean?, failed: String, done: () -> Unit) {
        if (account in local.value.answering) return
        local.update { it.copy(answering = it.answering + account) }
        viewModelScope.launch {
            attempt { s.answerAccount(account, mine) }.onSuccess { done() }.onFailure { say(failed, failed = true) }
            local.update { it.copy(answering = it.answering - account) }
        }
    }

    fun messageShown() { local.update { it.copy(message = null, messageFailed = false, undo = null) } }
}
