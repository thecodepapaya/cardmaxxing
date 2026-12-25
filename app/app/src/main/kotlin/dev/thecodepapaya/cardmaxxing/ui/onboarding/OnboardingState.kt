package dev.thecodepapaya.cardmaxxing.ui.onboarding

import androidx.compose.runtime.Immutable
import dev.thecodepapaya.cardmaxxing.core.model.Event
import dev.thecodepapaya.cardmaxxing.core.model.Instrument
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentId
import dev.thecodepapaya.cardmaxxing.core.model.Spend
import dev.thecodepapaya.cardmaxxing.core.model.catalog.CatalogSnapshot
import dev.thecodepapaya.cardmaxxing.core.model.isUnconverted
import dev.thecodepapaya.cardmaxxing.core.model.serialization.indiaDate
import dev.thecodepapaya.cardmaxxing.ui.common.Ledger
import dev.thecodepapaya.cardmaxxing.ui.common.Names
import dev.thecodepapaya.cardmaxxing.ui.design.ReadingUi
import dev.thecodepapaya.cardmaxxing.ui.design.Tone
import dev.thecodepapaya.cardmaxxing.ui.format.Format
import dev.thecodepapaya.cardmaxxing.ui.source.BackfillProgress
import dev.thecodepapaya.cardmaxxing.ui.source.SetupProgress
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.util.Locale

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

/** One piece of background setup. Never shown: it decides when setup is finished and what "Try again" restarts. */
data class ProgressStep(val state: StepState)

/**
 * The two halves of first launch. [Intro] shows what the app gives the user and asks for SMS access; [Setup] shows
 * their cards and payments turning up once SMS access is settled.
 */
enum class OnboardingPhase { Intro, Setup }

/**
 * What a button on this screen does; the route maps each to a callback. [Next] moves the intro from the example to
 * the SMS request and [WithoutSms] on to what works without it; the screen handles those two itself.
 */
enum class OnboardingAction { RequestPermission, OpenSettings, Finish, Retry, Next, WithoutSms }

@Immutable
data class ActionUi(val label: String, val action: OnboardingAction)

/** Glyph of a privacy point; the screen maps it to a vector. */
enum class PointIcon { Lock, Message, Shield, Cards, Spend, Settings }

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

/** A notice above the setup content (no connection) or on the intro (permission refused). */
@Immutable
data class NoticeUi(val title: String, val body: String, val tone: Tone, val action: ActionUi?)

/** A card already found in the user's messages. */
@Immutable
data class FoundCard(val id: InstrumentId, val last4: String, val name: String)

/** The user's own spending in one month: "₹42,300", "Spent this month". */
@Immutable
data class FoundSpend(val amount: String, val label: String, val thisMonth: Boolean)

/** What has turned up in the user's messages so far: spending, cards (oldest first) and bank accounts. */
@Immutable
data class Found(val spend: FoundSpend? = null, val cards: List<FoundCard> = emptyList(), val accounts: Int = 0) {
    companion object {
        fun of(instruments: List<Instrument>, events: List<Event>, catalog: CatalogSnapshot?, today: LocalDate): Found {
            val shown = instruments.filterNot { it.archived }
            val names = Names(catalog, shown)
            return Found(
                spend = spend(Ledger.counted(events, instruments), today),
                // A steady order, so rows do not jump around while more messages are read.
                cards = shown.filter { it.isCard }
                    .sortedWith(compareBy({ it.discoveredAt }, { it.id.value }))
                    .map { FoundCard(it.id, it.last4, names.full(it)) },
                accounts = shown.count { !it.isCard },
            )
        }

        /**
         * This month's spending, or until some is found the latest month that has any (messages are read oldest first).
         * The page shows an earlier month only once reading has finished. Same totals as Home and Spend, so rupees only.
         */
        private fun spend(events: List<Event>, today: LocalDate): FoundSpend? {
            val latest = events.filterIsInstance<Spend>().filterNot { it.isUnconverted }.map { it.occurredAt.indiaDate() }.filterNot { it.isAfter(today) }.maxOrNull() ?: return null
            val total = Ledger.totals(events, null, Ledger.month(latest), today).net
            val thisMonth = YearMonth.from(latest) == YearMonth.from(today)
            val label = if (thisMonth) "Spent this month" else "Spent in " + latest.format(MONTH)
            return FoundSpend(Format.money(total), label, thisMonth)
        }

        private val MONTH = DateTimeFormatter.ofPattern("MMMM yyyy", Locale.ENGLISH)
    }
}

/** How the top of the setup page looks. */
enum class InboxKind {
    /** Setup progress not known yet: skeleton. */
    Loading,
    /** Nothing to show yet: not started, or nothing found for this month so far. */
    Waiting,
    /** This month's spending is turning up. */
    Running,
    /** Finished, with spending found. */
    Done,
    /** Finished, no spending in past messages. */
    Empty,
    Failed,
    /** Inbox access not granted (RECEIVE_SMS only). */
    Skipped,
}

/**
 * The hero of the setup phase: the user's own spending turning up. [amount] is the big figure, [label] over it says
 * which month, [caption] under it that more is coming. Kinds without a figure show [title] and [body] in a card.
 */
@Immutable
data class InboxUi(
    val kind: InboxKind,
    val amount: String? = null,
    val label: String? = null,
    val caption: String? = null,
    val title: String? = null,
    val body: String? = null,
    val action: ActionUi? = null,
    /** Waiting, with work under way or about to start: shows a bar. */
    val busy: Boolean = false,
    /** How far reading is, under the bar; null until the messages are counted. */
    val reading: ReadingUi? = null,
)

data class OnboardingUiState(
    val permission: PermissionStatus,
    /** Card data, message formats, past messages, in that order. */
    val steps: List<ProgressStep>,
    /**
     * True once past messages are read (or cannot be) and no download is still on its way. A download that failed
     * does not hold it back: spending and bills need neither, only benefits wait for the list of cards.
     */
    val canFinish: Boolean,
    val phase: OnboardingPhase,
    val title: String,
    val subtitle: String,
    val primary: ActionUi,
    /** Whether [primary] is the filled button; false while setup still runs (continuing is allowed, not urged). */
    val primaryEmphasis: Boolean = true,
    val secondary: ActionUi? = null,
    val notice: NoticeUi? = null,
    val inbox: InboxUi = InboxUi(InboxKind.Loading),
    /** Cards found so far, at most [OnboardingPresenter.MAX_CARDS]; [moreCards] says how many are not listed. */
    val cards: List<FoundCard> = emptyList(),
    val moreCards: String? = null,
    /** The app's data could not be read; "Try again" reads it afresh. */
    val loadFailed: Boolean = false,
)

object OnboardingPresenter {

    /**
     * What the app promises before the system dialog. Each must stay true to how the app works: only bank messages
     * are kept (encrypted, on the phone), and nothing is sent without consent, then only a copy with personal details
     * hidden that the user has seen. Two points, consent first: it must be readable at large text without scrolling.
     */
    val privacyPoints: List<PrivacyPoint> = listOf(
        PrivacyPoint(
            "consent", PointIcon.Shield, "Nothing is shared unless you\u00A0say\u00A0so",
            "If we can't read a bank message, you can send a copy with your personal details hidden. You check it first.",
        ),
        PrivacyPoint(
            "stays", PointIcon.Lock, "Your messages stay on this phone",
            "Only bank messages are saved. OTPs and personal messages are skipped.",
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
        detail = "NWB\u00A0··4821 · 21\u00A0Dec",
        amount = "₹1,249",
        marks = listOf("INR 1,249.00", "XX4821", "NORTHWIND CAFE", "21-Dec-26").map { mark(EXAMPLE_SMS, it) },
    )

    /** Under the example: what the user does not have to do. */
    const val EXAMPLE_CAPTION = "No sign-up. No bank login."

    /** First intro page. */
    const val WELCOME_TITLE = "Your cards, in one\u00A0place"
    const val WELCOME_SUBTITLE = "See what you've spent, when bills are due and what each card gives you."

    /** The first intro page moves on to the SMS request. */
    val next = ActionUi("Get started", OnboardingAction.Next)

    /** Second intro page: title and subtitle over [privacyPoints]. */
    const val ASK_TITLE = "Your bank's texts do the\u00A0work"
    const val ASK_SUBTITLE = "Allow SMS access and your spending fills in on its own."

    const val PERMISSION_NOTE = "The app only reads messages. It can't send\u00A0any."

    const val CARDS_LABEL = "Your cards"

    const val FOOTER = "Your messages stay on this phone. Nothing is shared unless you say so."

    /** After "Continue without SMS": what still works, what does not, and how to change it later. */
    const val WITHOUT_TITLE = "Using the app without SMS"
    const val WITHOUT_SUBTITLE = "You can still add your cards yourself."
    val withoutPoints: List<PrivacyPoint> = listOf(
        // Any card can be added; benefits show only for the ones the list of cards has, so they are not promised.
        PrivacyPoint("cards", PointIcon.Cards, "Add your cards yourself", "Add them in the Cards tab to see the benefits we list for\u00A0them."),
        PrivacyPoint("spend", PointIcon.Spend, "Spending and bills stay empty", "The app finds these only in your bank messages."),
        PrivacyPoint(
            "later", PointIcon.Settings, "Change your mind any time",
            "Turn on SMS access from Home whenever you like.",
        ),
    )
    val openApp = ActionUi("Open the app", OnboardingAction.Finish)

    /** The optional notification request on the setup page. */
    const val ALERTS_TITLE = "Know when a new card shows up"
    const val ALERTS_BODY = "Get a notification when your messages mention a card for the first time."
    const val ALERTS_ACTION = "Turn on notifications"

    /** Rows in "Your cards" on the setup page. */
    const val MAX_CARDS = 4

    /**
     * @param syncError the last first-launch download error, if no download is running; what is not yet installed
     * then counts as failed, with a retry. Its text is never shown.
     * @param found what has turned up in the user's messages so far.
     * @param loadFailed the app's data could not be read, so [progress] and [found] are not known. The intro needs neither.
     */
    fun build(
        permission: PermissionStatus,
        progress: SetupProgress?,
        syncError: String? = null,
        found: Found = Found(),
        loadFailed: Boolean = false,
    ): OnboardingUiState {
        fun download(installed: Boolean?) = ProgressStep(
            when {
                installed == null -> StepState.TODO
                installed -> StepState.DONE
                syncError != null -> StepState.FAILED
                else -> StepState.RUNNING
            },
        )
        val catalog = download(progress?.catalogInstalled)
        val formats = download(progress?.templatesInstalled)
        val history = when (progress?.backfill) {
            null, BackfillProgress.NotStarted -> when (permission) {
                PermissionStatus.RECEIVE_ONLY, PermissionStatus.PERMANENTLY_DENIED -> ProgressStep(StepState.SKIPPED)
                else -> ProgressStep(StepState.TODO)
            }
            is BackfillProgress.Running -> ProgressStep(StepState.RUNNING)
            is BackfillProgress.Done -> ProgressStep(StepState.DONE)
            is BackfillProgress.Failed -> ProgressStep(StepState.FAILED)
        }
        val historySettled = history.state in setOf(StepState.DONE, StepState.FAILED, StepState.SKIPPED)
        // A failed download is not waited for: reading messages needs no list of cards, and the app keeps trying.
        val downloadsSettled = listOf(catalog, formats).all { it.state == StepState.DONE || it.state == StepState.FAILED }
        val canFinish = downloadsSettled && historySettled
        val steps = listOf(catalog, formats, history)

        val state = when (permission) {
            PermissionStatus.GRANTED, PermissionStatus.RECEIVE_ONLY -> setupState(permission, steps, canFinish, progress, found)
            else -> introState(permission, steps, canFinish)
        }
        return when {
            !loadFailed -> state
            state.phase == OnboardingPhase.Setup -> state.copy(title = "Almost there", inbox = loadError, loadFailed = true)
            else -> state.copy(loadFailed = true)
        }
    }

    private val loadError = InboxUi(
        InboxKind.Failed,
        title = "Couldn't open your spending",
        body = "Your messages are safe. Give it another try.",
        action = ActionUi("Try again", OnboardingAction.Retry),
    )

    private fun introState(permission: PermissionStatus, steps: List<ProgressStep>, canFinish: Boolean): OnboardingUiState {
        val notice = when (permission) {
            // Android can still show its dialog, so the primary button asks again and is the only way on. Should the
            // phone have quietly stopped asking, that tap turns this into the state below.
            PermissionStatus.NOT_GRANTED -> NoticeUi(
                "Your spending can't show up yet",
                "The app needs SMS access to find your cards and payments.",
                Tone.Warning, null,
            )
            // Android won't show its dialog again: the primary button opens settings, so the banner needs no action.
            PermissionStatus.PERMANENTLY_DENIED -> NoticeUi(
                "Your spending can't show up yet",
                "Open settings, tap Permissions, then SMS, and choose Allow.",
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
            title = WELCOME_TITLE,
            subtitle = WELCOME_SUBTITLE,
            primary = primary,
            secondary = ActionUi("Continue without SMS", OnboardingAction.WithoutSms),
            notice = notice,
        )
    }

    private fun setupState(
        permission: PermissionStatus,
        steps: List<ProgressStep>,
        canFinish: Boolean,
        progress: SetupProgress?,
        found: Found,
    ): OnboardingUiState {
        val offline = steps.take(2).any { it.state == StepState.FAILED }
        // Not an error: nothing the user sees on this page waits for the connection, only their cards' benefits.
        val notice = if (offline) {
            NoticeUi(
                "Can't connect right now",
                if (steps[0].state == StepState.FAILED) "Connect to the internet to see your cards' benefits. The app keeps trying on its own\u00A0too."
                else "Check your internet. The app keeps trying on its own\u00A0too.",
                Tone.Warning,
                ActionUi("Try again", OnboardingAction.Retry),
            )
        } else null
        val inbox = inbox(permission, progress, found)
        val missed = (progress?.backfill as? BackfillProgress.Done)?.missed ?: 0
        return OnboardingUiState(
            permission = permission,
            steps = steps,
            canFinish = canFinish,
            phase = OnboardingPhase.Setup,
            title = when {
                !canFinish -> "Finding your spending"
                inbox.kind == InboxKind.Failed -> "Almost there"
                else -> "You're all set"
            },
            subtitle = when {
                !canFinish -> "You can start now. The rest fills in on its own."
                missed > 0 -> "We couldn't read " + counted(missed, "past message") + ", so some spending may be missing."
                else -> "New spending shows up as your bank texts you."
            },
            primary = ActionUi(
                when {
                    !canFinish -> "Start now"
                    inbox.kind == InboxKind.Done -> "See my spending"
                    else -> "Open the app"
                },
                OnboardingAction.Finish,
            ),
            primaryEmphasis = canFinish,
            notice = notice,
            inbox = inbox,
            cards = found.cards.take(MAX_CARDS),
            moreCards = (found.cards.size - MAX_CARDS).takeIf { it > 0 }?.let { "and " + counted(it, "more card") },
        )
    }

    private fun counted(n: Int, noun: String): String = Format.indianGrouping(n.toLong()) + " " + noun + if (n == 1) "" else "s"

    /** "From 3 cards and 2 bank accounts", or null when neither is known yet. */
    private fun sources(found: Found): String? = listOfNotNull(
        found.cards.size.takeIf { it > 0 }?.let { counted(it, "card") },
        found.accounts.takeIf { it > 0 }?.let { counted(it, "bank account") },
    ).takeIf { it.isNotEmpty() }?.joinToString(" and ", prefix = "From ")

    private fun inbox(permission: PermissionStatus, progress: SetupProgress?, found: Found): InboxUi {
        val backfill = progress?.backfill ?: return InboxUi(InboxKind.Loading)
        fun spending(kind: InboxKind, spend: FoundSpend, caption: String?) =
            InboxUi(kind, amount = spend.amount, label = spend.label, caption = caption, body = sources(found))
        fun waiting(body: String) =
            InboxUi(InboxKind.Waiting, title = "Your spending will show up here", body = body, busy = true)
        val spend = found.spend
        return when (backfill) {
            BackfillProgress.NotStarted -> when {
                permission == PermissionStatus.RECEIVE_ONLY -> InboxUi(
                    InboxKind.Skipped,
                    title = "Only new spending for now",
                    body = "Allow access to older messages to see past spending too.",
                    action = ActionUi("Include past spending", OnboardingAction.RequestPermission),
                )
                else -> waiting(waitingBody(reading = false))
            }
            is BackfillProgress.Running ->
                // An earlier month's figure would read as this month's: words only until there is one for this month.
                (if (spend != null && spend.thisMonth) spending(InboxKind.Running, spend, "so far")
                else waiting(waitingBody(reading = true)))
                    .copy(reading = ReadingUi.of(backfill.processed, backfill.total))
            is BackfillProgress.Done ->
                if (spend != null) {
                    spending(InboxKind.Done, spend, null)
                } else {
                    InboxUi(
                        InboxKind.Empty,
                        title = "No spending found yet",
                        body = "Your next card or UPI payment shows up when your bank texts you.",
                    )
                }
            is BackfillProgress.Failed -> InboxUi(
                InboxKind.Failed,
                title = "Couldn't get all your past spending",
                body = "What's already found is safe.",
                action = ActionUi("Try again", OnboardingAction.Retry),
            )
        }
    }

    /**
     * What the wait is. Reading needs no connection and no list of cards (it works for any bank), so being offline is
     * never given as the reason. The same words before the first count as after it, so nothing moves when the count
     * arrives.
     */
    private fun waitingBody(reading: Boolean): String =
        if (reading) "Reading your bank messages. This can take a few minutes." else "This can take a few minutes."
}
