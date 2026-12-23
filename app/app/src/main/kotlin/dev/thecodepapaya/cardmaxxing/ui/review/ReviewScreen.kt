package dev.thecodepapaya.cardmaxxing.ui.review

import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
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
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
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
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.thecodepapaya.cardmaxxing.core.model.RawSmsId
import dev.thecodepapaya.cardmaxxing.shell.LocalShellNavigator
import dev.thecodepapaya.cardmaxxing.theme.CcTheme
import dev.thecodepapaya.cardmaxxing.theme.Motion
import dev.thecodepapaya.cardmaxxing.theme.Radii
import dev.thecodepapaya.cardmaxxing.theme.Sizes
import dev.thecodepapaya.cardmaxxing.theme.Spacing
import dev.thecodepapaya.cardmaxxing.ui.design.AnimatedCount
import dev.thecodepapaya.cardmaxxing.ui.design.Banner
import dev.thecodepapaya.cardmaxxing.ui.design.CcBottomSheet
import dev.thecodepapaya.cardmaxxing.ui.design.CcCard
import dev.thecodepapaya.cardmaxxing.ui.design.CcIcons
import dev.thecodepapaya.cardmaxxing.ui.design.CheckedScrubbedText
import dev.thecodepapaya.cardmaxxing.ui.design.ContentSwap
import dev.thecodepapaya.cardmaxxing.ui.design.EmptyState
import dev.thecodepapaya.cardmaxxing.ui.design.ErrorState
import dev.thecodepapaya.cardmaxxing.ui.design.IconTile
import dev.thecodepapaya.cardmaxxing.ui.design.LocalEntrance
import dev.thecodepapaya.cardmaxxing.ui.design.Monogram
import dev.thecodepapaya.cardmaxxing.ui.design.PreviewSurface
import dev.thecodepapaya.cardmaxxing.ui.design.PrimaryButton
import dev.thecodepapaya.cardmaxxing.ui.design.ScreenScaffold
import dev.thecodepapaya.cardmaxxing.ui.design.SecondaryButton
import dev.thecodepapaya.cardmaxxing.ui.design.SheetContent
import dev.thecodepapaya.cardmaxxing.ui.design.SheetPreview
import dev.thecodepapaya.cardmaxxing.ui.design.SkeletonLine
import dev.thecodepapaya.cardmaxxing.ui.design.Spinner
import dev.thecodepapaya.cardmaxxing.ui.design.StatusChip
import dev.thecodepapaya.cardmaxxing.ui.design.SwitchRow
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
    )
}

private const val SUBTITLE = "Bank messages the app couldn't read on its own"

/**
 * The review queue (ui-design.md, D42): bank messages the app could not read on its own. A hero says how many wait
 * for the user's OK and that messages stay on the phone; each card shows the message, why it is here and its actions.
 * Sending is a two-step consent: "Check and send" scrubs on the phone and opens a sheet with exactly the text that
 * would leave it, placeholders marked, and an explicit consent switch that starts off.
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
) {
    val snackbar = remember { SnackbarHostState() }
    val haptics = rememberHaptics()
    LaunchedEffect(state.message) {
        state.message?.let {
            if (state.messageFailed) haptics.reject() else haptics.confirm()
            snackbar.showSnackbar(it)
            onMessageShown()
        }
    }
    val sendable = remember(state.items) { state.sendable }
    val others = remember(state.items) { state.others }

    ScreenScaffold(
        title = "Review",
        subtitle = SUBTITLE,
        onBack = onBack,
        snackbarHostState = snackbar,
        modifier = modifier,
    ) {
        when {
            state.loading -> item(key = "loading", contentType = "loading") { ReviewSkeleton(Modifier.animateItem()) }
            state.loadFailed -> item(key = "error", contentType = "error") {
                ErrorState(
                    title = "Couldn't open the review queue",
                    body = "Your messages are safe on this phone. Nothing was sent or lost.",
                    onRetry = onRetry,
                    modifier = Modifier.animateItem().padding(top = Spacing.xxl),
                )
            }
            state.items.isEmpty() -> item(key = "empty", contentType = "empty") {
                // A queue emptied by the user's last action is a fresh moment: reopen the burst so the glyph pops in.
                val entrance = LocalEntrance.current
                remember { entrance?.reopen() }
                EmptyState(
                    title = "All caught up",
                    body = "Every bank message was read on this phone. If one can't be, it waits here, and nothing is sent without your OK.",
                    icon = CcIcons.CheckCircle,
                    modifier = Modifier.animateItem(fadeInSpec = Motion.enter(Motion.LONG, delay = 180)).padding(top = Spacing.xxl),
                )
            }
            else -> {
                item(key = "hero", contentType = "hero") {
                    QueueHero(state.heroCount, state.heroLabel, Modifier.animateItem().gutter())
                }
                reviewSection("ready", "Ready to send", sendable, state.preparingId, onPreview, onDismiss)
                reviewSection("others", "Can only be dismissed", others, state.preparingId, onPreview, onDismiss)
            }
        }
    }

    state.preview?.let { p ->
        CcBottomSheet(onDismiss = onClosePreview) {
            ScrubPreviewSheet(p, state.sending, onApprove, onDecline, outcome = state.outcome, onClose = onClosePreview)
        }
    }
}

/** Placement springs so the list closes up softly when a card leaves; the card itself fades out faster than it came. */
private val ClosePlacement: FiniteAnimationSpec<IntOffset> = Motion.gentle()
private val LeaveFade: FiniteAnimationSpec<Float> = Motion.exit(Motion.SHORT)
private val ArriveFade: FiniteAnimationSpec<Float> = Motion.enter(Motion.MEDIUM)

private fun LazyListScope.reviewSection(
    key: String,
    title: String,
    rows: List<ReviewRow>,
    preparingId: RawSmsId?,
    onPreview: (RawSmsId) -> Unit,
    onDismiss: (RawSmsId) -> Unit,
) {
    if (rows.isEmpty()) return
    sectionHeader(key, title)
    items(rows, key = { it.id.value }, contentType = { "review-card" }) { row ->
        ReviewCard(
            row = row,
            preparing = preparingId == row.id,
            onPreview = { onPreview(row.id) },
            onDismiss = { onDismiss(row.id) },
            modifier = Modifier.animateItem(fadeInSpec = ArriveFade, placementSpec = ClosePlacement, fadeOutSpec = LeaveFade)
                .gutter().padding(bottom = Spacing.md),
        )
    }
}

/**
 * The one hero of the screen: how many messages wait for the user's OK (it counts when one is sent or dismissed),
 * and the promise that frames everything below it.
 */
@Composable
internal fun QueueHero(count: String, label: String, modifier: Modifier = Modifier) {
    Column(modifier.fillMaxWidth().padding(top = Spacing.xs, bottom = Spacing.sm), verticalArrangement = Arrangement.spacedBy(Spacing.md)) {
        Row(
            Modifier.semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
            verticalAlignment = Alignment.Bottom,
        ) {
            AnimatedCount(count, style = CcTheme.numbers.hero, color = MaterialTheme.colorScheme.onBackground)
            Spacer(Modifier.width(Spacing.md))
            Text(
                label,
                Modifier.weight(1f).padding(bottom = Spacing.sm),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Row(verticalAlignment = Alignment.Top) {
            Icon(CcIcons.Lock, contentDescription = null, Modifier.padding(top = Spacing.xxs).size(Sizes.iconSmall), tint = CcTheme.colors.inkFaint)
            Spacer(Modifier.width(Spacing.sm))
            Text(
                "Messages stay on this phone. Only a scrubbed copy leaves, and only after you check it.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/**
 * One queued message: sender monogram, what it looks like and when, the message itself, why it is here, then its
 * actions. "Dismiss" is always the quiet text action at the start; messages that may be sent end with the send button,
 * worded so it never contradicts the status line ("Send anyway" after the user declined).
 */
@Composable
internal fun ReviewCard(
    row: ReviewRow,
    preparing: Boolean,
    onPreview: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    CcCard(modifier, spacing = Spacing.md) {
        Row(Modifier.fillMaxWidth().semantics(mergeDescendants = true) { heading() }, verticalAlignment = Alignment.CenterVertically) {
            Monogram(row.senderName)
            Spacer(Modifier.width(Spacing.md))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Spacing.xxs)) {
                Text(row.detected, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface)
                Text(row.meta, style = MaterialTheme.typography.bodySmall, color = CcTheme.colors.inkFaint)
            }
        }
        MessageText(row.body)
        StatusLine(row)
        CardActions(row, preparing, onPreview, onDismiss)
    }
}

/**
 * "Dismiss" pulled into the card padding so its label lines up with the text above, the send button at the end. When
 * both cannot share a line (font scale 1.3 with the scrub spinner showing) the button takes its own full-width line
 * and "Dismiss" sits under it, so no label is ever cut.
 */
@Composable
private fun CardActions(row: ReviewRow, preparing: Boolean, onPreview: () -> Unit, onDismiss: () -> Unit) {
    val dismiss = @Composable { TextAction("Dismiss", onDismiss, Modifier.pullStart(Spacing.md), enabled = !preparing, tone = Tone.Neutral) }
    if (!row.canSend) {
        Box(Modifier.fillMaxWidth().padding(top = Spacing.xxs)) { dismiss() }
        return
    }
    val send = @Composable { SecondaryButton(row.sendLabel, onPreview, loading = preparing) }
    Layout(contents = listOf(dismiss, send), modifier = Modifier.fillMaxWidth().padding(top = Spacing.xxs)) { (d, b), c ->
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

/** Why the message is here. The glyph carries the tone: accent when your OK would help, faint otherwise. */
@Composable
private fun StatusLine(row: ReviewRow) {
    val tint = when (row.statusTone) {
        Tone.Neutral -> CcTheme.colors.inkFaint
        else -> row.statusTone.colors().content
    }
    Row(Modifier.semantics(mergeDescendants = true) {}, verticalAlignment = Alignment.Top) {
        Icon(CcIcons.Info, contentDescription = row.status.ifBlank { null }, Modifier.padding(top = Spacing.xxs / 2).size(Sizes.iconSmall), tint = tint)
        Spacer(Modifier.width(Spacing.sm))
        Text(row.detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** The original message on a container, the way an SMS reads. Shown on the phone only. */
@Composable
private fun MessageText(body: String, modifier: Modifier = Modifier) {
    Text(
        body,
        modifier.fillMaxWidth().clip(RoundedCornerShape(Radii.md)).background(MaterialTheme.colorScheme.surfaceContainer)
            .padding(horizontal = Spacing.lg - Spacing.xxs, vertical = Spacing.md),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurface,
    )
}

// ----- The consent sheet ------------------------------------------------------------------------------------------

private enum class SheetPhase { Preview, Result }

/**
 * The consent sheet (D42). Preview: exactly the scrubbed text that would leave the phone, placeholders highlighted,
 * the original for comparison, and a consent switch that starts off; Send works only once it is on. A copy the
 * shared scrub check refuses ([ScrubPreview.unsafe]) cannot be sent at all and says why. Sending keeps the preview in
 * place with the consent row turned into progress; the result then swaps in with a confirm or reject haptic.
 */
@Composable
internal fun ScrubPreviewSheet(
    p: ScrubPreview,
    sending: Boolean,
    onApprove: () -> Unit,
    onDecline: () -> Unit,
    outcome: SendOutcome? = null,
    onClose: () -> Unit = {},
    initiallyConsented: Boolean = false,
) {
    val phase = if (outcome != null) SheetPhase.Result else SheetPhase.Preview
    ContentSwap(phase, label = "scrubSheet") { ph ->
        when (ph) {
            SheetPhase.Preview -> PreviewContent(p, sending, onApprove, onDecline, onClose, initiallyConsented)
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
    initiallyConsented: Boolean,
) {
    var consent by rememberSaveable(p.id.value) { mutableStateOf(initiallyConsented) }
    SheetContent(
        title = if (p.unsafe) "This copy can't be sent" else "Send a scrubbed copy?",
        supporting = if (p.unsafe) {
            "The scrub check found something that could still identify you."
        } else {
            "It teaches the app to read messages like this one. Your details were replaced on the phone."
        },
        actions = {
            if (p.unsafe) {
                PrimaryButton("Keep in review", onClose, Modifier.fillMaxWidth())
            } else {
                PrimaryButton(
                    if (sending) "Sending…" else "Send scrubbed copy",
                    onApprove,
                    Modifier.fillMaxWidth(),
                    enabled = consent,
                    loading = sending,
                    icon = CcIcons.Send,
                )
                SecondaryButton("Don't send", onDecline, Modifier.fillMaxWidth(), enabled = !sending)
            }
        },
    ) {
        if (p.unsafe) {
            Banner(
                title = "A long number is still visible",
                body = "Runs of four or more digits, marked in red, could identify you, so nothing is sent. The message stays in review.",
                tone = Tone.Negative,
            )
        }
        PartLabel("What would be sent", trailing = {
            StatusChip(p.replacedChip, tone = if (p.unsafe) Tone.Negative else Tone.Accent)
        })
        // The chip says how many were replaced; TalkBack hears the full sentence with the text.
        CheckedScrubbedText(p.text, ReviewPresenter.digitRun, Modifier.semantics { stateDescription = p.replacedSummary })
        Spacer(Modifier.height(Spacing.xs))
        PartLabel("Original, stays on this phone", icon = CcIcons.Lock)
        Text(
            p.original,
            Modifier.fillMaxWidth(),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (!p.unsafe) {
            Spacer(Modifier.height(Spacing.xs))
            ContentSwap(sending, Modifier.fillMaxWidth(), label = "consent") { busy ->
                if (busy) SendingRow() else ConsentRow(consent) { consent = it }
            }
        }
    }
}

/** The explicit consent: off every time the sheet opens, on a container so it reads as a decision, not a setting. */
@Composable
private fun ConsentRow(checked: Boolean, onChange: (Boolean) -> Unit) {
    Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(Radii.md)).background(MaterialTheme.colorScheme.surfaceContainer)) {
        SwitchRow(
            title = "I checked this copy",
            supporting = "Nothing of mine is left",
            checked = checked,
            onCheckedChange = onChange,
        )
    }
}

/** What the consent row turns into while the copy is on its way. */
@Composable
private fun SendingRow() {
    Row(
        Modifier.fillMaxWidth().heightIn(min = Sizes.rowTwoLine).clip(RoundedCornerShape(Radii.md))
            .background(MaterialTheme.colorScheme.surfaceContainer)
            .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }
            .padding(horizontal = Spacing.lg, vertical = Spacing.md),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Spinner(Modifier.size(Sizes.icon))
        Spacer(Modifier.width(Spacing.md))
        Column(verticalArrangement = Arrangement.spacedBy(Spacing.xxs)) {
            Text("Sending the scrubbed copy", style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface)
            Text("Only the text above leaves the phone", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun PartLabel(text: String, icon: androidx.compose.ui.graphics.vector.ImageVector? = null, trailing: (@Composable () -> Unit)? = null) {
    Row(Modifier.fillMaxWidth().heightIn(min = Sizes.chip), verticalAlignment = Alignment.CenterVertically) {
        if (icon != null) {
            Icon(icon, contentDescription = null, Modifier.size(Sizes.iconSmall), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.width(Spacing.sm))
        }
        Text(text, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurface)
        trailing?.let { Spacer(Modifier.width(Spacing.sm)); it() }
    }
}

/**
 * After an approved send: a glyph that pops in, what happened in plain words, and one way out. A confirm haptic when
 * the copy reached the server, a reject haptic when it did not.
 */
@Composable
private fun ResultContent(outcome: SendOutcome, onClose: () -> Unit) {
    val haptics = rememberHaptics()
    LaunchedEffect(outcome) { if (outcome.sent) haptics.confirm() else haptics.reject() }
    // The result is a new moment in the open sheet: reopen its burst so the glyph pops and the text rises in.
    val entrance = LocalEntrance.current
    remember(outcome) { entrance?.reopen() }
    val icon = when (outcome.tone) {
        Tone.Positive -> CcIcons.CheckCircle
        Tone.Negative, Tone.Warning -> CcIcons.Alert
        else -> CcIcons.Info
    }
    Column(
        Modifier.fillMaxWidth().windowInsetsPadding(WindowInsets.navigationBars)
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

/** Loading: the hero and two review cards, shaped like the real ones so nothing jumps. */
@Composable
internal fun ReviewSkeleton(modifier: Modifier = Modifier) {
    Column(
        modifier.fillMaxWidth().clearAndSetSemantics { contentDescription = "Loading" },
        verticalArrangement = Arrangement.spacedBy(Spacing.md),
    ) {
        Column(Modifier.gutter().padding(top = Spacing.xs, bottom = Spacing.sm), verticalArrangement = Arrangement.spacedBy(Spacing.md)) {
            Row(verticalAlignment = Alignment.Bottom) {
                Box(Modifier.size(width = 40.dp, height = 44.dp).skeleton(RoundedCornerShape(Radii.sm)))
                Spacer(Modifier.width(Spacing.md))
                SkeletonLine(0.45f, Modifier.padding(bottom = Spacing.sm), height = 16.dp)
            }
            SkeletonLine(0.8f, height = 12.dp)
        }
        SkeletonLine(0.3f, Modifier.gutter().padding(top = Spacing.lg, bottom = Spacing.xs), height = 12.dp)
        repeat(2) { i ->
            CcCard(Modifier.gutter()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(Sizes.leading).skeleton(RoundedCornerShape(Radii.md)))
                    Spacer(Modifier.width(Spacing.md))
                    Column(verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                        SkeletonLine(if (i == 0) 0.3f else 0.42f, height = 16.dp)
                        SkeletonLine(0.5f, height = 10.dp)
                    }
                }
                Box(Modifier.fillMaxWidth().height(72.dp).skeleton(RoundedCornerShape(Radii.md)))
                SkeletonLine(0.7f, height = 10.dp)
                Row(Modifier.fillMaxWidth().height(Sizes.touch), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(width = 56.dp, height = 14.dp).skeleton())
                    Spacer(Modifier.weight(1f))
                    Box(Modifier.size(width = 140.dp, height = Sizes.touch).skeleton(RoundedCornerShape(percent = 50)))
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

@Preview(name = "Scrub sheet", widthDp = 360, heightDp = 900)
@Composable
private fun ReviewSheetPreview() {
    PreviewSurface(darkTheme = true) {
        val row = ReviewPresenter.build(FakeData.review, FakeData.TODAY).first()
        SheetPreview {
            ScrubPreviewSheet(ScrubPreview(row.id, row.body, ReviewFakeData.SCRUBBED, 5, unsafe = false), sending = false, onApprove = {}, onDecline = {})
        }
    }
}
