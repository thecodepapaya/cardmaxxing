package dev.thecodepapaya.cardmaxxing.ui.review

import dev.thecodepapaya.cardmaxxing.ui.design.MeterMood
import dev.thecodepapaya.cardmaxxing.theme.TileShape
import dev.thecodepapaya.cardmaxxing.theme.ControlShape
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layout
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.thecodepapaya.cardmaxxing.core.model.RawSmsId
import dev.thecodepapaya.cardmaxxing.core.model.UnprovenAccount
import dev.thecodepapaya.cardmaxxing.ui.common.Names
import dev.thecodepapaya.cardmaxxing.ui.design.ChoiceRow
import dev.thecodepapaya.cardmaxxing.ui.design.showUsed
import dev.thecodepapaya.cardmaxxing.shell.LocalShellNavigator
import dev.thecodepapaya.cardmaxxing.theme.CcTheme
import dev.thecodepapaya.cardmaxxing.theme.Motion
import dev.thecodepapaya.cardmaxxing.theme.Radii
import dev.thecodepapaya.cardmaxxing.theme.Sizes
import dev.thecodepapaya.cardmaxxing.theme.Spacing
import dev.thecodepapaya.cardmaxxing.ui.design.CcBottomSheet
import dev.thecodepapaya.cardmaxxing.ui.design.CcCard
import dev.thecodepapaya.cardmaxxing.ui.design.CcIcons
import dev.thecodepapaya.cardmaxxing.ui.design.AnimatedReveal
import dev.thecodepapaya.cardmaxxing.ui.design.CheckedScrubbedText
import dev.thecodepapaya.cardmaxxing.ui.design.DisclosureRow
import dev.thecodepapaya.cardmaxxing.ui.design.ContentSwap
import dev.thecodepapaya.cardmaxxing.ui.design.EmptyState
import dev.thecodepapaya.cardmaxxing.ui.design.ErrorState
import dev.thecodepapaya.cardmaxxing.ui.design.IconTile
import dev.thecodepapaya.cardmaxxing.ui.design.rememberReopenedEntrance
import dev.thecodepapaya.cardmaxxing.ui.design.Monogram
import dev.thecodepapaya.cardmaxxing.ui.design.PreviewSurface
import dev.thecodepapaya.cardmaxxing.ui.design.PrimaryButton
import dev.thecodepapaya.cardmaxxing.ui.design.ScreenScaffold
import dev.thecodepapaya.cardmaxxing.ui.design.SecondaryButton
import dev.thecodepapaya.cardmaxxing.ui.design.SheetContent
import dev.thecodepapaya.cardmaxxing.ui.design.SheetPreview
import dev.thecodepapaya.cardmaxxing.ui.design.SkeletonLine
import dev.thecodepapaya.cardmaxxing.ui.design.StatusChip
import dev.thecodepapaya.cardmaxxing.ui.design.TextAction
import dev.thecodepapaya.cardmaxxing.ui.design.Tone
import dev.thecodepapaya.cardmaxxing.ui.design.colors
import dev.thecodepapaya.cardmaxxing.ui.design.entrance
import dev.thecodepapaya.cardmaxxing.ui.design.gutter
import dev.thecodepapaya.cardmaxxing.ui.design.popIn
import dev.thecodepapaya.cardmaxxing.ui.design.rememberHaptics
import dev.thecodepapaya.cardmaxxing.ui.design.sectionHeader
import dev.thecodepapaya.cardmaxxing.ui.design.skeleton
import dev.thecodepapaya.cardmaxxing.ui.preview.FakeData
import dev.thecodepapaya.cardmaxxing.ui.preview.ReviewFakeData
import dev.thecodepapaya.cardmaxxing.ui.source.LocalUiEnv
import dev.thecodepapaya.cardmaxxing.ui.source.envFactory

@Composable
fun ReviewRoute() {
    val env = LocalUiEnv.current
    val nav = LocalShellNavigator.current
    val vm: ReviewViewModel = viewModel(factory = envFactory(env) { ReviewViewModel(it) })
    val state by vm.state.collectAsStateWithLifecycle()
    ReviewScreen(
        state = state,
        onPreview = vm::openPreview,
        onDismiss = vm::dismiss,
        onApprove = vm::approve,
        onDecline = vm::decline,
        onClosePreview = vm::closePreview,
        onMessageShown = vm::messageShown,
        onRetry = vm::retry,
        onBack = nav.back,
        onAsk = vm::ask,
        onSkipQuestion = vm::skip,
        onAnswer = vm::answer,
        onCloseQuestion = vm::closeQuestion,
        onTakeBack = vm::takeBack,
    )
}

/**
 * Messages the app couldn't read (ui-design.md "Review", D42). Nothing here is a task: the screen says the messages are
 * not counted yet, shows each one, and offers two choices, "Skip" or "Help us read it". Helping prepares a copy on the
 * phone with personal details hidden and opens a sheet with that copy; tapping "Send copy" there is the consent (D80:
 * one action, no extra confirmation). First come messages about an account the phone has no proof is the user's (P105):
 * "Is this your account?", answered in a sheet. Messages the user chose not to send sit last and do not ask again. Why a message could not be read is never explained.
 */
@Composable
fun ReviewScreen(
    state: ReviewUiState,
    onPreview: (RawSmsId) -> Unit = {},
    onDismiss: (RawSmsId) -> Unit = {},
    onApprove: () -> Unit = {},
    onDecline: () -> Unit = {},
    onClosePreview: () -> Unit = {},
    onMessageShown: () -> Unit = {},
    onRetry: () -> Unit = {},
    onBack: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
    onAsk: (AccountQuestion) -> Unit = {},
    onSkipQuestion: (AccountQuestion) -> Unit = {},
    onAnswer: (AccountQuestion, Boolean) -> Unit = { _, _ -> },
    onCloseQuestion: () -> Unit = {},
    onTakeBack: (UnprovenAccount) -> Unit = {},
) {
    val snackbar = remember { SnackbarHostState() }
    val haptics = rememberHaptics()
    LaunchedEffect(state.messageId, state.message) {
        state.message?.let {
            if (state.messageFailed) haptics.reject() else haptics.confirm()
            val undo = state.undo
            if (snackbar.showUsed(it, undo != null)) undo?.let(onTakeBack)
            onMessageShown()
        }
    }
    val sendable = remember(state.items) { state.sendable }
    val others = remember(state.items) { state.others }
    val declined = remember(state.items) { state.declined }

    ScreenScaffold(
        title = "Messages not counted yet",
        subtitle = "They aren't in your spend or bills yet. It's fine to leave them.".takeIf { !state.caughtUp },
        onBack = onBack,
        snackbarHostState = snackbar,
        modifier = modifier,
    ) {
        when {
            state.loading -> item(key = "loading", contentType = "loading") { ReviewSkeleton(Modifier.animateItem()) }
            state.loadFailed -> item(key = "error", contentType = "error") {
                ErrorState(
                    title = "Couldn't open your messages",
                    body = "Wait a moment, then try again.",
                    onRetry = onRetry,
                    modifier = Modifier.animateItem().padding(top = Spacing.xxl),
                )
            }
            state.caughtUp -> item(key = "empty", contentType = "empty") {
                // A list emptied by the user's last action is a fresh moment: reopen the burst so the glyph pops in.
                rememberReopenedEntrance(Unit)
                EmptyState(
                    title = "All caught up",
                    body = "If we can't read a bank message, it shows up here.",
                    mood = MeterMood.Done,
                    modifier = Modifier.animateItem(fadeInSpec = Motion.enter(Motion.LONG, delay = 180)).padding(top = Spacing.xxl),
                )
            }
            else -> {
                item(key = "promise", contentType = "note") { PrivacyNote(Modifier.animateItem().gutter()) }
                questionSection(state.questions, state.skippingIds, state.answering, onAsk, onSkipQuestion)
                reviewSection(
                    "ready", "You can help with these",
                    "Send us a copy with your personal details hidden, and the app can learn to read messages like it.",
                    sendable, state.preparingId, state.skippingIds, onPreview, onDismiss,
                )
                reviewSection(
                    "others", "We'll keep trying",
                    "The app tries these again as it learns more kinds of messages.",
                    others, state.preparingId, state.skippingIds, onPreview, onDismiss,
                )
                reviewSection(
                    "declined", "You chose not to send",
                    "No need to do anything. You can still change your mind.",
                    declined, state.preparingId, state.skippingIds, onPreview, onDismiss,
                )
            }
        }
        if (!state.loading && !state.loadFailed) notMineSection(state.notMine, state.answering, onTakeBack)
    }

    CcBottomSheet(item = state.asking, onDismiss = onCloseQuestion) { question ->
        AccountQuestionSheet(question, onAnswer = { onAnswer(question, it) })
    }

    SendSheet(state, onApprove, onDecline, onClosePreview)
}

/** What the send sheet shows. */
private data class OpenSheet(val preview: ScrubPreview, val sending: Boolean, val outcome: SendOutcome?)

/**
 * The send sheet, open while the state holds a preview. Its actions only change the state: the sheet then slides away
 * with its last content. While sending it cannot be dismissed.
 */
@Composable
private fun SendSheet(state: ReviewUiState, onApprove: () -> Unit, onDecline: () -> Unit, onClosePreview: () -> Unit) {
    CcBottomSheet(
        item = state.preview?.let { OpenSheet(it, state.sending, state.outcome) },
        onDismiss = onClosePreview,
        busy = state.sending,
    ) { shown ->
        ScrubPreviewSheet(shown.preview, shown.sending, onApprove, onDecline, outcome = shown.outcome, onClose = onClosePreview)
    }
}

/** Placement springs so the list closes up softly when a card leaves; the card itself fades out faster than it came. */
private val ClosePlacement: FiniteAnimationSpec<IntOffset> = Motion.gentle()
private val LeaveFade: FiniteAnimationSpec<Float> = Motion.exit(Motion.SHORT)
private val ArriveFade: FiniteAnimationSpec<Float> = Motion.enter(Motion.MEDIUM)

private fun LazyListScope.reviewSection(
    key: String,
    title: String,
    intro: String,
    rows: List<ReviewRow>,
    preparingId: RawSmsId?,
    skippingIds: Set<RawSmsId>,
    onPreview: (RawSmsId) -> Unit,
    onDismiss: (RawSmsId) -> Unit,
) {
    if (rows.isEmpty()) return
    sectionHeader(key, title)
    item(key = "intro-$key", contentType = "section-intro") { SectionIntro(intro, Modifier.animateItem()) }
    items(rows, key = { it.id.value }, contentType = { "review-card" }) { row ->
        ReviewCard(
            row = row,
            preparing = preparingId == row.id,
            skipping = row.id in skippingIds,
            onPreview = { onPreview(row.id) },
            onDismiss = { onDismiss(row.id) },
            modifier = Modifier.animateItem(fadeInSpec = ArriveFade, placementSpec = ClosePlacement, fadeOutSpec = LeaveFade)
                .gutter().padding(bottom = Spacing.md),
        )
    }
}

/** "Is this your account?": one card per account, with the newest message about it. */
private fun LazyListScope.questionSection(
    questions: List<AccountQuestion>,
    skippingIds: Set<RawSmsId>,
    answering: Set<UnprovenAccount>,
    onAsk: (AccountQuestion) -> Unit,
    onSkip: (AccountQuestion) -> Unit,
) {
    if (questions.isEmpty()) return
    sectionHeader("accounts", if (questions.size == 1) "Is this your account?" else "Are these your accounts?")
    item(key = "intro-accounts", contentType = "section-intro") {
        SectionIntro(
            if (questions.size == 1) "We haven't seen you use this account. Tell us if it's yours, and we'll keep track of it."
            else "We haven't seen you use these accounts. Tell us which are yours, and we'll keep track of them.",
            Modifier.animateItem(),
        )
    }
    items(questions, key = { "account-${it.account.issuerId}-${it.account.ending}" }, contentType = { "account-card" }) { q ->
        val busy = q.account in answering
        val skipping = q.ids.any { it in skippingIds }
        MessageCard(
            monogram = q.bank ?: q.row.senderName, title = q.title, meta = q.row.meta, body = q.row.body, note = q.note,
            modifier = Modifier.animateItem(fadeInSpec = ArriveFade, placementSpec = ClosePlacement, fadeOutSpec = LeaveFade)
                .gutter().padding(bottom = Spacing.md),
        ) {
            CardActions(onSkip = { onSkip(q) }, skipEnabled = !busy && !skipping) {
                SecondaryButton("Answer", { onAsk(q) }, enabled = !skipping, loading = busy)
            }
        }
    }
}

/** What the user said is not theirs, so that an answer can be changed long after its "Undo" has gone. */
private fun LazyListScope.notMineSection(rows: List<NotMyAccount>, answering: Set<UnprovenAccount>, onAskAgain: (UnprovenAccount) -> Unit) {
    if (rows.isEmpty()) return
    sectionHeader("not-mine", "Not your accounts")
    item(key = "intro-not-mine", contentType = "section-intro") {
        SectionIntro("You told us these aren't yours, so we leave their messages out.", Modifier.animateItem())
    }
    items(rows, key = { "not-mine-${it.account.issuerId}-${it.account.ending}" }, contentType = { "not-mine" }) { row ->
        Row(
            Modifier.animateItem(fadeInSpec = ArriveFade, placementSpec = ClosePlacement, fadeOutSpec = LeaveFade).gutter().fillMaxWidth().heightIn(min = Sizes.touch).padding(vertical = Spacing.xs),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(Names.keepEnding(row.title), Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface)
            Spacer(Modifier.width(Spacing.sm))
            TextAction(
                "Ask again", { onAskAgain(row.account) }, Modifier.pullEnd(Spacing.md).semantics { contentDescription = "Ask again about ${row.title}" },
                tone = Tone.Neutral, loading = row.account in answering,
            )
        }
    }
}

/**
 * "Is this your account?" (P105): the newest message, then the two answers. As in "Which card is this?", an answer is
 * saved with the button, never on first tap.
 */
@Composable
internal fun AccountQuestionSheet(question: AccountQuestion, onAnswer: (Boolean) -> Unit, initialAnswer: Boolean? = null) {
    var mine by rememberSaveable(question.account.issuerId, question.account.ending) { mutableStateOf(initialAnswer) }
    SheetContent(
        title = "Is this your account?",
        supporting = Names.keepEnding(question.title),
        actions = { PrimaryButton("Save", { mine?.let(onAnswer) }, Modifier.fillMaxWidth(), enabled = mine != null) },
    ) {
        MessageText(question.row.body)
        question.note?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        Column(Modifier.fillMaxWidth().selectableGroup(), verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
            ChoiceRow(Names.keepEnding(question.yes), selected = mine == true, onClick = { mine = true }, supporting = question.yesMeans)
            ChoiceRow("No, it's not mine", selected = mine == false, onClick = { mine = false }, supporting = "We won't ask about it again.")
        }
    }
}

@Composable
private fun SectionIntro(text: String, modifier: Modifier = Modifier) {
    Text(
        text,
        modifier.gutter().padding(bottom = Spacing.md),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

/** The promise that frames everything below it. */
@Composable
private fun PrivacyNote(modifier: Modifier = Modifier) {
    Row(modifier.fillMaxWidth().padding(bottom = Spacing.sm), verticalAlignment = Alignment.Top) {
        Icon(CcIcons.Lock, contentDescription = null, Modifier.padding(top = Spacing.xxs).size(Sizes.iconSmall), tint = CcTheme.colors.inkFaint)
        Spacer(Modifier.width(Spacing.sm))
        Text(
            "Your messages stay on this phone unless you choose to send a copy.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/**
 * One message: sender monogram, what it looks like and when, the message itself, then its actions. "Skip" is always the
 * quiet text action at the start; messages where a copy could help end with "Help us read it" ("Send after all", as
 * quiet as Skip, once the user has said no), which only opens the copy and sends nothing.
 */
@Composable
internal fun ReviewCard(
    row: ReviewRow,
    preparing: Boolean,
    onPreview: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    skipping: Boolean = false,
) {
    MessageCard(row.senderName, row.headline, row.meta, row.body, row.note, modifier) {
        CardActions(
            onDismiss, skipEnabled = !preparing && !skipping,
            end = if (!row.canSend) null else {
                {
                    if (row.declined) TextAction("Send after all", onPreview, Modifier.pullEnd(Spacing.md), enabled = !skipping, tone = Tone.Neutral, loading = preparing)
                    else SecondaryButton("Help us read it", onPreview, enabled = !skipping, loading = preparing)
                }
            },
        )
    }
}

/** The card every message here sits on: who sent it, [title], when, the message, one plain line, then [actions]. */
@Composable
private fun MessageCard(monogram: String, title: String, meta: String, body: String, note: String?, modifier: Modifier = Modifier, actions: @Composable () -> Unit) {
    CcCard(modifier, spacing = Spacing.md) {
        Row(Modifier.fillMaxWidth().semantics(mergeDescendants = true) { heading() }, verticalAlignment = Alignment.CenterVertically) {
            Monogram(monogram)
            Spacer(Modifier.width(Spacing.md))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Spacing.xxs)) {
                Text(Names.keepEnding(title), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface)
                Text(meta, style = MaterialTheme.typography.bodySmall, color = CcTheme.colors.inkFaint)
            }
        }
        MessageText(body)
        note?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        actions()
    }
}

/**
 * "Skip" pulled into the card padding so its label lines up with the text above, the other action ([end]) at the end. When
 * both cannot share a line (font scale 1.3 with the spinner showing) the button takes its own full-width line
 * and "Skip" sits under it, so no label is ever cut.
 */
@Composable
private fun CardActions(onSkip: () -> Unit, skipEnabled: Boolean, end: (@Composable () -> Unit)?) {
    val dismiss = @Composable { TextAction("Skip", onSkip, Modifier.pullStart(Spacing.md), enabled = skipEnabled, tone = Tone.Neutral) }
    if (end == null) {
        Box(Modifier.fillMaxWidth().padding(top = Spacing.xxs)) { dismiss() }
        return
    }
    Layout(contents = listOf(dismiss, end), modifier = Modifier.fillMaxWidth().padding(top = Spacing.xxs)) { (d, b), c ->
        val dm = d.first()
        val bm = b.first()
        val gap = Spacing.sm.roundToPx()
        val dWidth = dm.maxIntrinsicWidth(c.maxHeight)
        val bWidth = bm.maxIntrinsicWidth(c.maxHeight)
        val loose = c.copy(minWidth = 0, minHeight = 0)
        if (dWidth + gap + bWidth <= c.maxWidth) {
            val dp = dm.measure(loose)
            val bp = bm.measure(loose)
            val h = maxOf(dp.height, bp.height)
            layout(c.maxWidth, h) {
                dp.placeRelative(0, (h - dp.height) / 2)
                bp.placeRelative(c.maxWidth - bp.width, (h - bp.height) / 2)
            }
        } else {
            val bp = bm.measure(loose.copy(minWidth = c.maxWidth))
            val dp = dm.measure(loose)
            val top = Spacing.xs.roundToPx()
            layout(c.maxWidth, bp.height + top + dp.height) {
                bp.placeRelative(0, 0)
                dp.placeRelative(0, bp.height + top)
            }
        }
    }
}

/**
 * Pulls content [by] into the start padding and gives that width back to the row, so the label lines up with the text
 * above and the send button keeps room for its label at font scale 1.3. Layout only, measured once.
 */
private fun Modifier.pullStart(by: androidx.compose.ui.unit.Dp): Modifier = layout { measurable, constraints ->
    val px = by.roundToPx()
    val p = measurable.measure(constraints)
    layout((p.width - px).coerceAtLeast(0), p.height) { p.placeRelative(-px, 0) }
}

/** [pullStart] for the last action of a row: its label lines up with the card's content on the end side. */
private fun Modifier.pullEnd(by: androidx.compose.ui.unit.Dp): Modifier = layout { measurable, constraints ->
    val p = measurable.measure(constraints)
    layout((p.width - by.roundToPx()).coerceAtLeast(0), p.height) { p.placeRelative(0, 0) }
}

/** Tallest a message gets on a card before it scrolls in place. */
private val MessageMaxHeight = 220.dp

/** The original message on a container, the way an SMS reads. Shown on the phone only. */
@Composable
private fun MessageText(body: String, modifier: Modifier = Modifier) {
    Text(
        body,
        modifier.fillMaxWidth().clip(RoundedCornerShape(Radii.md)).background(MaterialTheme.colorScheme.surfaceContainer)
            .heightIn(max = MessageMaxHeight).verticalScroll(rememberScrollState())
            .padding(horizontal = Spacing.lg - Spacing.xxs, vertical = Spacing.md),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurface,
    )
}

// ----- The send sheet ---------------------------------------------------------------------------------------------

private enum class SheetPhase { Preview, Result }

/**
 * The send sheet (D42, D80). The copy in readable form, with a word in place of each hidden detail; what else we would
 * see; exactly the text that would leave the phone, one tap away; and the original for comparison. Tapping "Send copy"
 * is the consent, one tap, no switch. A copy that could still identify the user ([ScrubPreview.unsafe]) cannot be sent
 * at all, and says so. While sending, the button shows its spinner; the result then swaps in with a confirm or reject haptic.
 */
@Composable
internal fun ScrubPreviewSheet(
    p: ScrubPreview,
    sending: Boolean,
    onApprove: () -> Unit,
    onDecline: () -> Unit,
    outcome: SendOutcome? = null,
    onClose: () -> Unit = {},
) {
    val phase = if (outcome != null) SheetPhase.Result else SheetPhase.Preview
    ContentSwap(phase, label = "scrubSheet") { ph ->
        when (ph) {
            SheetPhase.Preview -> PreviewContent(p, sending, onApprove, onDecline, onClose)
            SheetPhase.Result -> outcome?.let { ResultContent(it, onClose) }
        }
    }
}

@Composable
private fun PreviewContent(
    p: ScrubPreview,
    sending: Boolean,
    onApprove: () -> Unit,
    onDecline: () -> Unit,
    onClose: () -> Unit,
) {
    SheetContent(
        title = if (p.unsafe) "We can't send this one" else "Send this copy?",
        supporting = p.supporting,
        actions = {
            if (p.unsafe) {
                PrimaryButton("Close", onClose, Modifier.fillMaxWidth())
            } else {
                PrimaryButton(
                    if (sending) "Sending…" else "Send copy",
                    onApprove,
                    Modifier.fillMaxWidth(),
                    loading = sending,
                    icon = CcIcons.Send,
                )
                SecondaryButton("Not now", onDecline, Modifier.fillMaxWidth(), enabled = !sending)
            }
        },
    ) {
        PartLabel(if (p.unsafe) "The copy" else "What we'd get", trailing = {
            if (!p.unsafe) StatusChip(p.replacedChip, tone = Tone.Accent)
        })
        ReadableCopy(p.parts, Modifier.semantics { stateDescription = p.replacedSummary })
        if (!p.unsafe) {
            Text(p.alsoSent, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            ExactText(p)
        }
        Spacer(Modifier.height(Spacing.xs))
        PartLabel("Your message, stays on this phone", icon = CcIcons.Lock)
        Text(
            p.original,
            Modifier.fillMaxWidth(),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** The copy as people read it: a tinted word stands where each detail was hidden. Digits that should not be there are red. */
@Composable
private fun ReadableCopy(parts: List<CopyPart>, modifier: Modifier = Modifier) {
    val s = MaterialTheme.colorScheme
    val hidden = SpanStyle(background = s.primaryContainer, color = s.onPrimaryContainer, fontWeight = FontWeight.Medium)
    val flagged = SpanStyle(background = s.errorContainer, color = s.onErrorContainer, fontWeight = FontWeight.Medium, textDecoration = TextDecoration.Underline)
    val text = remember(parts, hidden, flagged) {
        buildAnnotatedString {
            parts.forEach { part ->
                if (part.hidden) {
                    // No-break spaces pad the tint and keep a two-word label on one line.
                    withStyle(hidden) { append("\u00A0" + part.text.replace(' ', '\u00A0') + "\u00A0") }
                    return@forEach
                }
                var i = 0
                ReviewPresenter.digitRun.findAll(part.text).forEach { m ->
                    append(part.text.substring(i, m.range.first))
                    withStyle(flagged) { append(m.value) }
                    i = m.range.last + 1
                }
                append(part.text.substring(i))
            }
        }
    }
    Text(
        text,
        modifier.fillMaxWidth().clip(RoundedCornerShape(Radii.md)).background(s.surfaceContainer).padding(Spacing.lg),
        style = MaterialTheme.typography.bodyMedium,
        color = s.onSurface,
    )
}

/** Exactly the text that would be sent, character for character and selectable, one tap away (D42). */
@Composable
private fun ExactText(p: ScrubPreview) {
    var open by rememberSaveable(p.id.value) { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth()) {
        DisclosureRow(
            label = "See the exact text",
            expanded = open,
            onToggle = { open = !open },
            expandLabel = "Show the exact text",
            collapseLabel = "Hide the exact text",
        )
        AnimatedReveal(open) { CheckedScrubbedText(p.text, ReviewPresenter.digitRun) }
    }
}

@Composable
private fun PartLabel(text: String, icon: androidx.compose.ui.graphics.vector.ImageVector? = null, trailing: (@Composable () -> Unit)? = null) {
    Row(Modifier.fillMaxWidth().heightIn(min = Sizes.chip), verticalAlignment = Alignment.CenterVertically) {
        if (icon != null) {
            Icon(icon, contentDescription = null, Modifier.size(Sizes.iconSmall), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.width(Spacing.sm))
        }
        Text(text, Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurface)
        trailing?.let { Spacer(Modifier.width(Spacing.sm)); it() }
    }
}

/**
 * After an approved send: a glyph that pops in, what happened in plain words, and one way out. A confirm haptic when
 * an answer came back, a reject haptic when none did, none when the message was already settled elsewhere.
 */
@Composable
private fun ResultContent(outcome: SendOutcome, onClose: () -> Unit) {
    val haptics = rememberHaptics()
    LaunchedEffect(outcome) {
        when {
            outcome.settled -> Unit
            outcome.sent -> haptics.confirm()
            else -> haptics.reject()
        }
    }
    // The result is a new moment in the open sheet: reopen its burst so the glyph pops and the text rises in.
    rememberReopenedEntrance(outcome)
    val icon = when (outcome.tone) {
        Tone.Positive -> CcIcons.CheckCircle
        Tone.Negative, Tone.Warning -> CcIcons.Alert
        else -> CcIcons.Info
    }
    Column(
        Modifier.fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = Spacing.xl).padding(top = Spacing.lg, bottom = Spacing.lg),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        IconTile(icon, Modifier.popIn(), tone = outcome.tone, size = 64.dp)
        Spacer(Modifier.height(Spacing.lg))
        Column(
            Modifier.entrance().fillMaxWidth().semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(Spacing.sm),
        ) {
            Text(outcome.title, Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineSmall, color = MaterialTheme.colorScheme.onSurface, textAlign = TextAlign.Center)
            Text(outcome.body, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
        }
        Spacer(Modifier.height(Spacing.xl))
        PrimaryButton("Done", onClose, Modifier.entrance().fillMaxWidth())
    }
}

/** Loading: the note and two message cards, shaped like the real ones so nothing jumps. */
@Composable
internal fun ReviewSkeleton(modifier: Modifier = Modifier) {
    Column(
        modifier.fillMaxWidth().clearAndSetSemantics { contentDescription = "Loading your messages" },
        verticalArrangement = Arrangement.spacedBy(Spacing.md),
    ) {
        Column(Modifier.gutter().padding(top = Spacing.xs, bottom = Spacing.sm), verticalArrangement = Arrangement.spacedBy(Spacing.md)) {
            SkeletonLine(0.8f, height = 12.dp)
        }
        SkeletonLine(0.3f, Modifier.gutter().padding(top = Spacing.lg, bottom = Spacing.xs), height = 12.dp)
        repeat(2) { i ->
            CcCard(Modifier.gutter()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(Sizes.leading).skeleton(TileShape))
                    Spacer(Modifier.width(Spacing.md))
                    Column(verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                        SkeletonLine(if (i == 0) 0.3f else 0.42f, height = 16.dp)
                        SkeletonLine(0.5f, height = 10.dp)
                    }
                }
                Box(Modifier.fillMaxWidth().height(72.dp).skeleton(TileShape))
                SkeletonLine(0.7f, height = 10.dp)
                Row(Modifier.fillMaxWidth().height(Sizes.touch), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(width = 56.dp, height = 14.dp).skeleton())
                    Spacer(Modifier.weight(1f))
                    Box(Modifier.size(width = 140.dp, height = Sizes.touch).skeleton(ControlShape))
                }
            }
        }
    }
}

// ----- Previews -----------------------------------------------------------------------------------------------------

@Preview(name = "Review, dark", widthDp = 360, heightDp = 1400)
@Composable
private fun ReviewPreview() {
    PreviewSurface(darkTheme = true) {
        ReviewScreen(ReviewUiState(loading = false, items = ReviewPresenter.build(ReviewFakeData.queue, FakeData.TODAY)))
    }
}

@Preview(name = "Review, light", widthDp = 360, heightDp = 900)
@Composable
private fun ReviewLightPreview() {
    PreviewSurface(darkTheme = false) {
        ReviewScreen(ReviewUiState(loading = false, items = ReviewPresenter.build(FakeData.review, FakeData.TODAY)))
    }
}

@Preview(name = "Send sheet", widthDp = 360, heightDp = 900)
@Composable
private fun ReviewSheetPreview() {
    PreviewSurface(darkTheme = true) {
        val row = ReviewPresenter.build(FakeData.review, FakeData.TODAY).first()
        SheetPreview {
            ScrubPreviewSheet(ScrubPreview(row.id, row.body, ReviewFakeData.SCRUBBED, 5, unsafe = false, senderName = row.senderName), sending = false, onApprove = {}, onDecline = {})
        }
    }
}
