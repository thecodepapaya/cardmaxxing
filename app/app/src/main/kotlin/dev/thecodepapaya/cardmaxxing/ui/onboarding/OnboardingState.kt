package dev.thecodepapaya.cardmaxxing.ui.onboarding

import androidx.compose.runtime.Immutable
import dev.thecodepapaya.cardmaxxing.ui.design.Tone
import dev.thecodepapaya.cardmaxxing.ui.format.Format
import dev.thecodepapaya.cardmaxxing.ui.source.BackfillProgress
import dev.thecodepapaya.cardmaxxing.ui.source.SetupProgress
import dev.thecodepapaya.cardmaxxing.core.ports.LlmAvailability

enum class PermissionStatus {
    /** Not checked yet. */
    UNKNOWN,
    NOT_GRANTED,

    /** RECEIVE_SMS and READ_SMS. */
    GRANTED,

    /** RECEIVE_SMS only: new messages work, history cannot be backfilled. */
    RECEIVE_ONLY,

    /** The system will not ask again; the user must open system settings. */
    PERMANENTLY_DENIED,
}

enum class StepState { TODO, RUNNING, DONE, FAILED, SKIPPED }

data class ProgressStep(val label: String, val state: StepState, val detail: String?, val fraction: Float?)

/**
 * The two halves of first launch. [Intro] explains the app and the privacy promise and asks for SMS access;
 * [Setup] shows the downloads, the inbox backfill and the on-device LLM once SMS access is settled.
 */
enum class OnboardingPhase { Intro, Setup }

/**
 * What a button on this screen does; the route maps each to a callback. [Next] moves the intro from the example to
 * the privacy promise; the screen handles it itself.
 */
enum class OnboardingAction { RequestPermission, OpenSettings, Finish, Retry, Next }

@Immutable
data class ActionUi(val label: String, val action: OnboardingAction)

/** Glyph of a privacy point; the screen maps it to a vector. */
enum class PointIcon { Lock, Message, Send, Shield, Catalog, Formats, Llm }

@Immutable
data class PrivacyPoint(val key: String, val icon: PointIcon, val title: String, val body: String)

/**
 * A synthetic bank SMS and what the app makes of it: shown on the intro so "what it does" is concrete. [marks] are the
 * character ranges of [sms] the app reads (amount, card digits, merchant, date), highlighted in that order.
 */
@Immutable
data class ExampleUi(
    val sms: String,
    val merchant: String,
    val detail: String,
    val amount: String,
    val sender: String = "NWBANK",
    val marks: List<IntRange> = emptyList(),
)

/** A notice above the setup content (sync failure) or on the intro (permission refused). */
@Immutable
data class NoticeUi(val title: String, val body: String, val tone: Tone, val action: ActionUi?)

/** How the inbox backfill card looks. */
enum class InboxKind {
    /** Setup progress not known yet: skeleton. */
    Loading,
    /** Permission granted, worker not started (it waits for an okay battery). */
    Waiting,
    Running,
    /** Finished with at least one transaction. */
    Done,
    /** Finished, no bank transactions in the inbox. */
    Empty,
    Failed,
    /** Inbox access not granted (RECEIVE_SMS only). */
    Skipped,
}

/**
 * The hero of the setup phase: past bank SMS. [count] is the big figure (Indian grouping), [countLabel] says what it
 * counts, [fraction] drives the bar when the total is known.
 */
@Immutable
data class InboxUi(
    val kind: InboxKind,
    val status: String,
    val statusTone: Tone,
    val count: String? = null,
    val countLabel: String? = null,
    val fraction: Float? = null,
    /** "32%" beside the bar while reading with a known total. */
    val percent: String? = null,
    val title: String? = null,
    val body: String? = null,
    val action: ActionUi? = null,
)

/** One row of the "On this phone" group: catalog, SMS formats, on-device LLM. */
@Immutable
data class SetupRowUi(val key: String, val icon: PointIcon, val title: String, val body: String, val state: StepState)

data class OnboardingUiState(
    val permission: PermissionStatus,
    val steps: List<ProgressStep>,
    /** True once the catalog and templates are in and backfill has finished or cannot run. */
    val canFinish: Boolean,
    val phase: OnboardingPhase = OnboardingPhase.Intro,
    val title: String = "",
    val subtitle: String = "",
    val notice: NoticeUi? = null,
    val inbox: InboxUi = InboxUi(InboxKind.Loading, "", Tone.Neutral),
    /** Catalog and formats, then the on-device LLM row (null while availability is being checked). */
    val setupRows: List<SetupRowUi> = emptyList(),
    val llmRow: SetupRowUi? = null,
    val primary: ActionUi = ActionUi("Continue", OnboardingAction.Finish),
    /** Whether [primary] is the filled button; false while setup still runs (continuing is allowed, not urged). */
    val primaryEmphasis: Boolean = true,
    val secondary: ActionUi? = null,
)

object OnboardingPresenter {

    /**
     * Why the app asks for SMS access and what it promises, on the second intro step, before the system dialog.
     * Each must stay true to how the app works: SMS is read and kept (encrypted) on the phone, only bank messages
     * are kept, and nothing is sent without consent, then only a scrubbed copy the user has seen.
     */
    val privacyPoints: List<PrivacyPoint> = listOf(
        PrivacyPoint(
            "kept", PointIcon.Lock, "Kept on this phone, encrypted",
            "Only bank messages are kept. OTPs, offers and personal messages are never stored.",
        ),
        PrivacyPoint(
            "scrubbed", PointIcon.Send, "Nothing is sent without your OK",
            "An unfamiliar bank format can be shared as a scrubbed copy: amounts, digits, names and dates are " +
                "replaced, and you see it before it goes.",
        ),
        PrivacyPoint(
            "account", PointIcon.Shield, "No account, no sign-in",
            "The server never receives your transactions or balances.",
        ),
    )

    private const val EXAMPLE_SMS = "INR 1,249.00 spent on NWB Card XX4821 at NORTHWIND CAFE on 21-Dec-26. Avl lmt INR 84,210.00"

    private fun mark(text: String, part: String): IntRange {
        val i = text.indexOf(part)
        require(i >= 0) { "$part not in the example" }
        return i until i + part.length
    }

    /** Synthetic example: fake bank, fake card digits, fake merchant. */
    val example = ExampleUi(
        sms = EXAMPLE_SMS,
        merchant = "Northwind Cafe",
        detail = "NWB x4821 · 21 Dec",
        amount = "₹1,249",
        marks = listOf("INR 1,249.00", "XX4821", "NORTHWIND CAFE", "21-Dec-26").map { mark(EXAMPLE_SMS, it) },
    )

    /** Under the example: where the work happens. */
    const val EXAMPLE_CAPTION = "Worked out on this phone"

    /** The intro's first step moves on to the privacy promise. */
    val next = ActionUi("Get started", OnboardingAction.Next)

    /** Second intro step: title and subtitle over [privacyPoints]. */
    const val PRIVACY_TITLE = "Private by design"
    const val PRIVACY_SUBTITLE = "Your SMS is read on this phone, not on a server."

    const val PERMISSION_NOTE =
        "Android asks next. Reading imports past bank SMS; receiving tracks new ones."

    /** Label over the inbox import figure. */
    const val INBOX_LABEL = "Past bank SMS"

    const val FOOTER =
        "Messages stay on this phone. Anything sent to learn a new format is scrubbed and shown to you first."

    /**
     * @param llm on-device LLM availability, or null while it is being checked.
     * @param syncError the last first-launch sync error, if the sync is not running; downloads not yet installed are
     * then shown as failed with a retry.
     */
    fun build(
        permission: PermissionStatus,
        progress: SetupProgress?,
        llm: LlmAvailability? = null,
        syncError: String? = null,
    ): OnboardingUiState {
        val downloadFailed = syncError != null
        fun download(label: String, installed: Boolean?): ProgressStep = when {
            installed == null -> ProgressStep(label, StepState.TODO, null, null)
            installed -> ProgressStep(label, StepState.DONE, null, null)
            downloadFailed -> ProgressStep(label, StepState.FAILED, syncError, null)
            else -> ProgressStep(label, StepState.RUNNING, null, null)
        }
        val catalog = download("Download card catalog", progress?.catalogInstalled)
        val templates = download("Download SMS formats", progress?.templatesInstalled)
        val canBackfill = permission == PermissionStatus.GRANTED
        val backfill = when (val b = progress?.backfill) {
            null, BackfillProgress.NotStarted ->
                if (canBackfill || permission == PermissionStatus.UNKNOWN || permission == PermissionStatus.NOT_GRANTED) {
                    ProgressStep("Read past bank SMS", StepState.TODO, null, null)
                } else {
                    ProgressStep("Read past bank SMS", StepState.SKIPPED, "Needs permission to read the inbox", null)
                }
            is BackfillProgress.Running -> ProgressStep(
                "Read past bank SMS", StepState.RUNNING,
                b.total?.let { "${b.processed} of $it messages" } ?: "${b.processed} messages",
                b.total?.takeIf { it > 0 }?.let { (b.processed.toFloat() / it).coerceIn(0f, 1f) },
            )
            is BackfillProgress.Done -> ProgressStep(
                "Read past bank SMS", StepState.DONE,
                "${b.parsed} transactions found" + if (b.queued > 0) ", ${b.queued} to review" else "",
                1f,
            )
            is BackfillProgress.Failed -> ProgressStep("Read past bank SMS", StepState.FAILED, b.message, null)
        }
        val backfillSettled = backfill.state in setOf(StepState.DONE, StepState.FAILED, StepState.SKIPPED)
        val canFinish = catalog.state == StepState.DONE && templates.state == StepState.DONE && backfillSettled
        val steps = listOf(catalog, templates, backfill)

        val setup = permission == PermissionStatus.GRANTED || permission == PermissionStatus.RECEIVE_ONLY
        return if (setup) {
            setupState(permission, steps, canFinish, progress, llm, syncError)
        } else {
            introState(permission, steps, canFinish)
        }
    }

    private fun introState(permission: PermissionStatus, steps: List<ProgressStep>, canFinish: Boolean): OnboardingUiState {
        val notice = when (permission) {
            // Android can still show its dialog, so the primary button asks again; settings is the fallback for a
            // phone that has quietly stopped asking.
            PermissionStatus.NOT_GRANTED -> NoticeUi(
                "SMS access is off",
                "Cards are tracked only from bank SMS.",
                Tone.Warning, ActionUi("Open settings", OnboardingAction.OpenSettings),
            )
            // Android won't show its dialog again: the primary button opens settings, so the banner needs no action.
            PermissionStatus.PERMANENTLY_DENIED -> NoticeUi(
                "SMS access is turned off",
                "Android won't ask again. Turn on SMS in this app's permissions to start tracking.",
                Tone.Warning, null,
            )
            else -> null
        }
        val primary = if (permission == PermissionStatus.PERMANENTLY_DENIED) {
            ActionUi("Open settings", OnboardingAction.OpenSettings)
        } else {
            ActionUi("Allow SMS access", OnboardingAction.RequestPermission)
        }
        return OnboardingUiState(
            permission = permission,
            steps = steps,
            canFinish = canFinish,
            phase = OnboardingPhase.Intro,
            title = "Track every card",
            subtitle = "Spend, dues and benefits, worked out from the SMS your bank already sends.",
            notice = notice,
            primary = primary,
            primaryEmphasis = true,
            secondary = ActionUi("Continue without SMS access", OnboardingAction.Finish),
        )
    }

    private fun setupState(
        permission: PermissionStatus,
        steps: List<ProgressStep>,
        canFinish: Boolean,
        progress: SetupProgress?,
        llm: LlmAvailability?,
        syncError: String?,
    ): OnboardingUiState {
        val (catalog, templates, backfill) = steps
        val downloadsFailed = catalog.state == StepState.FAILED || templates.state == StepState.FAILED
        val notice = if (downloadsFailed) {
            NoticeUi(
                "Couldn't download card data",
                "Check your connection. Setup carries on by itself once you're back online.",
                Tone.Negative,
                ActionUi("Try again", OnboardingAction.Retry),
            )
        } else null
        fun downloadBody(s: StepState, done: String) = when (s) {
            StepState.DONE -> done
            StepState.RUNNING -> "Downloading…"
            StepState.FAILED -> "Not downloaded yet"
            StepState.TODO, StepState.SKIPPED -> "Waiting to start"
        }
        val rows = listOf(
            SetupRowUi("catalog", PointIcon.Catalog, "Card catalog", downloadBody(catalog.state, "Cards, benefits and their rules"), catalog.state),
            SetupRowUi("formats", PointIcon.Formats, "SMS formats", downloadBody(templates.state, "How each bank writes its SMS"), templates.state),
        )
        val llmRow = llm?.let {
            when (it) {
                LlmAvailability.AVAILABLE ->
                    SetupRowUi("llm", PointIcon.Llm, "On-device AI", "Ready. Reads unfamiliar messages without them leaving the phone.", StepState.DONE)
                LlmAvailability.DOWNLOADABLE ->
                    SetupRowUi("llm", PointIcon.Llm, "On-device AI", "Supported. The model downloads in the background.", StepState.RUNNING)
                LlmAvailability.UNAVAILABLE ->
                    SetupRowUi("llm", PointIcon.Llm, "On-device AI", "Not on this phone. Unfamiliar messages wait in Review.", StepState.SKIPPED)
            }
        }
        return OnboardingUiState(
            permission = permission,
            steps = steps,
            canFinish = canFinish,
            phase = OnboardingPhase.Setup,
            title = when {
                !canFinish -> "Setting up"
                backfill.state == StepState.FAILED -> "Almost set"
                else -> "You're all set"
            },
            subtitle = when {
                !canFinish -> "This runs in the background, so you can carry on whenever you like."
                backfill.state == StepState.FAILED -> "Past messages couldn't be read, but new bank SMS will still be tracked as they arrive."
                else -> "From here on, new bank SMS are tracked as they arrive."
            },
            notice = notice,
            inbox = inbox(permission, progress),
            setupRows = if (progress == null) emptyList() else rows,
            llmRow = llmRow,
            primary = ActionUi(if (canFinish) "Start tracking" else "Continue in the background", OnboardingAction.Finish),
            primaryEmphasis = canFinish,
            secondary = null,
        )
    }

    private fun count(n: Int): String = Format.indianGrouping(n.coerceAtLeast(0).toLong())

    private fun plural(n: Int, one: String, many: String) = if (n == 1) one else many

    internal fun inbox(permission: PermissionStatus, progress: SetupProgress?): InboxUi {
        if (permission == PermissionStatus.RECEIVE_ONLY && (progress?.backfill == null || progress.backfill == BackfillProgress.NotStarted)) {
            return InboxUi(
                InboxKind.Skipped, "Not imported", Tone.Neutral,
                title = "Only new messages for now",
                body = "Allow inbox access to import the bank SMS already on this phone, so your history is counted too.",
                action = ActionUi("Allow inbox access", OnboardingAction.RequestPermission),
            )
        }
        return when (val b = progress?.backfill) {
            null -> InboxUi(InboxKind.Loading, "", Tone.Neutral)
            BackfillProgress.NotStarted -> InboxUi(
                InboxKind.Waiting, "Waiting", Tone.Neutral,
                title = "Starting shortly",
                body = "Reading begins in the background once the battery isn't low.",
            )
            is BackfillProgress.Running -> {
                val total = b.total?.takeIf { it > 0 }
                InboxUi(
                    InboxKind.Running, "Reading", Tone.Accent,
                    count = count(b.processed),
                    countLabel = if (total != null) "of ${count(total)} messages read" else plural(b.processed, "message read so far", "messages read so far"),
                    fraction = total?.let { (b.processed.toFloat() / it).coerceIn(0f, 1f) },
                    percent = total?.let { "${(b.processed.toLong() * 100 / it).coerceIn(0, 100)}%" },
                )
            }
            is BackfillProgress.Done ->
                if (b.parsed == 0) {
                    InboxUi(
                        InboxKind.Empty, "Done", Tone.Positive,
                        title = "No bank transactions yet",
                        body = "Read ${count(b.processed)} ${plural(b.processed, "message", "messages")}. New bank SMS will show up as they arrive." +
                            if (b.queued > 0) " ${count(b.queued)} ${plural(b.queued, "message waits", "messages wait")} in Review." else "",
                    )
                } else {
                    InboxUi(
                        InboxKind.Done, "Done", Tone.Positive,
                        count = count(b.parsed),
                        countLabel = plural(b.parsed, "transaction found", "transactions found"),
                        fraction = 1f,
                        // Messages waiting in Review are not mentioned here: onboarding cannot open Review, and the
                        // Review tab shows them once setup is done.
                        body = "From ${count(b.processed)} ${plural(b.processed, "message", "messages")} read.",
                    )
                }
            is BackfillProgress.Failed -> InboxUi(
                InboxKind.Failed, "Stopped", Tone.Negative,
                title = "Couldn't finish reading past messages",
                body = "${b.message.trimEnd('.')}. Nothing already read is lost.",
                action = ActionUi("Try again", OnboardingAction.Retry),
            )
        }
    }
}
