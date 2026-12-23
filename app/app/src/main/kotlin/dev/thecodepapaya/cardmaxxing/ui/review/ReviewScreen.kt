package dev.thecodepapaya.cardmaxxing.ui.review

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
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
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.thecodepapaya.cardmaxxing.shell.LocalShellNavigator
import dev.thecodepapaya.cardmaxxing.theme.CcTheme
import dev.thecodepapaya.cardmaxxing.theme.Radii
import dev.thecodepapaya.cardmaxxing.theme.Spacing
import dev.thecodepapaya.cardmaxxing.ui.design.Banner
import dev.thecodepapaya.cardmaxxing.ui.design.CcBottomSheet
import dev.thecodepapaya.cardmaxxing.ui.design.CcCard
import dev.thecodepapaya.cardmaxxing.ui.design.CcIcons
import dev.thecodepapaya.cardmaxxing.ui.design.CheckedScrubbedText
import dev.thecodepapaya.cardmaxxing.ui.design.colors
import dev.thecodepapaya.cardmaxxing.ui.design.EmptyState
import dev.thecodepapaya.cardmaxxing.ui.design.ErrorState
import dev.thecodepapaya.cardmaxxing.ui.design.Hairline
import dev.thecodepapaya.cardmaxxing.ui.design.Spinner
import dev.thecodepapaya.cardmaxxing.ui.design.PreviewSurface
import dev.thecodepapaya.cardmaxxing.ui.design.PrimaryButton
import dev.thecodepapaya.cardmaxxing.ui.design.ScreenScaffold
import dev.thecodepapaya.cardmaxxing.ui.design.SecondaryButton
import dev.thecodepapaya.cardmaxxing.ui.design.SheetContent
import dev.thecodepapaya.cardmaxxing.ui.design.SheetPreview
import dev.thecodepapaya.cardmaxxing.ui.design.SkeletonLine
import dev.thecodepapaya.cardmaxxing.ui.design.Tone
import dev.thecodepapaya.cardmaxxing.ui.design.gutter
import dev.thecodepapaya.cardmaxxing.ui.design.sectionHeader
import dev.thecodepapaya.cardmaxxing.ui.design.skeleton
import dev.thecodepapaya.cardmaxxing.ui.preview.FakeData
import dev.thecodepapaya.cardmaxxing.ui.preview.ReviewFakeData
import dev.thecodepapaya.cardmaxxing.ui.source.LocalUiEnv
import dev.thecodepapaya.cardmaxxing.ui.source.envFactory
import dev.thecodepapaya.cardmaxxing.core.model.RawSmsId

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

/**
 * The review queue (ui-design.md, D42): bank messages the app could not read on its own. Each card says what the
 * message looks like, shows it (it never leaves the phone), and why it is here. Sending is a two-step consent: "Check
 * and send" scrubs on the phone and opens a sheet with exactly the text that would leave it, placeholders marked.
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
    LaunchedEffect(state.message) { state.message?.let { snackbar.showSnackbar(it); onMessageShown() } }
    val sendable = remember(state.items) { state.sendable }
    val others = remember(state.items) { state.others }

    ScreenScaffold(
        title = "Review",
        subtitle = when {
            state.loading || state.loadFailed -> "Messages the app could not read on its own"
            else -> state.summary ?: "Messages the app could not read on its own"
        },
        onBack = onBack,
        snackbarHostState = snackbar,
        modifier = modifier,
    ) {
        when {
            state.loading -> item(key = "loading", contentType = "loading") { ReviewSkeleton() }
            state.loadFailed -> item(key = "error", contentType = "error") {
                ErrorState(
                    title = "Couldn't open the review queue",
                    body = "Your messages are safe on this phone. Nothing was sent or lost.",
                    onRetry = onRetry,
                    modifier = Modifier.animateItem().padding(top = Spacing.xxxl),
                )
            }
            state.items.isEmpty() -> item(key = "empty", contentType = "empty") {
                EmptyState(
                    title = "Nothing to review",
                    body = "When a bank message can't be read on its own, it shows up here for you to check. Nothing is sent without your OK.",
                    icon = CcIcons.CheckCircle,
                    modifier = Modifier.animateItem().padding(top = Spacing.xxxl),
                )
            }
            else -> {
                item(key = "privacy", contentType = "banner") {
                    Banner(
                        body = "Messages stay on this phone. Only a scrubbed copy is sent, after you check it.",
                        tone = Tone.Neutral,
                        icon = CcIcons.Lock,
                        modifier = Modifier.animateItem().gutter(),
                    )
                }
                reviewSection("ready", "Ready to send", sendable, state.preparingId, onPreview, onDismiss)
                reviewSection("others", "Other messages", others, state.preparingId, onPreview, onDismiss)
            }
        }
    }

    state.preview?.let { p ->
        CcBottomSheet(onDismiss = onClosePreview) {
            ScrubPreviewSheet(p, state.sending, onApprove, onDecline)
        }
    }
}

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
            modifier = Modifier.animateItem().gutter().padding(top = Spacing.sm, bottom = Spacing.xs),
        )
    }
}

/**
 * One queued message: what it looks like, the message itself, why it is here, and a footer of labelled actions.
 * Every card ends the same way: "Dismiss" at the start, and on messages that may be sent the send action at the end,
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
    CcCard(
        modifier,
        contentPadding = PaddingValues(start = Spacing.lg, end = Spacing.lg, top = Spacing.lg, bottom = Spacing.xs),
        spacing = Spacing.md,
    ) {
        Column(
            Modifier.fillMaxWidth().semantics(mergeDescendants = true) { heading() },
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(row.detected, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface)
            Text(row.meta, style = MaterialTheme.typography.bodySmall, color = CcTheme.colors.inkFaint)
        }
        MessageText(row.body)
        StatusLine(row)
        Hairline(Modifier.padding(top = Spacing.xxs))
        CardFooter(row, preparing, onPreview, onDismiss)
    }
}

/**
 * The card's actions on one 48dp line. Both are pulled into the card padding so their labels line up with the text
 * edges above while the ripple keeps its own inset. The send action wraps under "Dismiss" only if it cannot fit.
 */
@Composable
private fun CardFooter(row: ReviewRow, preparing: Boolean, onPreview: () -> Unit, onDismiss: () -> Unit) {
    val accent = MaterialTheme.colorScheme.primary
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
        FooterAction(
            onClick = onDismiss,
            onClickLabel = "Dismiss this message from review",
            enabled = !preparing,
            modifier = Modifier.offset(x = -Spacing.md),
        ) {
            Text("Dismiss", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (row.canSend) {
            FooterAction(
                onClick = onPreview,
                onClickLabel = "Check the scrubbed text before sending",
                enabled = !preparing,
                modifier = Modifier.weight(1f, fill = false).offset(x = Spacing.md),
            ) {
                if (preparing) Spinner(Modifier.size(18.dp), color = accent) else Icon(CcIcons.Send, null, Modifier.size(18.dp), tint = accent)
                Spacer(Modifier.width(Spacing.sm))
                Text(
                    if (preparing) "Scrubbing…" else row.sendLabel,
                    style = MaterialTheme.typography.labelLarge,
                    color = if (preparing) MaterialTheme.colorScheme.onSurfaceVariant else accent,
                )
            }
        }
    }
}

/** A quiet labelled action: pill ripple, 48dp tall, merged so TalkBack reads one button with its label. */
@Composable
private fun FooterAction(
    onClick: () -> Unit,
    onClickLabel: String,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    Row(
        modifier.heightIn(min = 48.dp).clip(RoundedCornerShape(percent = 50))
            .clickable(enabled = enabled, role = Role.Button, onClickLabel = onClickLabel, onClick = onClick)
            .semantics(mergeDescendants = true) {}
            .padding(horizontal = Spacing.md),
        verticalAlignment = Alignment.CenterVertically,
    ) { content() }
}

/** Why the message is here. The glyph carries the tone: accent when your OK would help, faint otherwise. */
@Composable
private fun StatusLine(row: ReviewRow) {
    val tint = when (row.statusTone) {
        Tone.Neutral -> CcTheme.colors.inkFaint
        else -> row.statusTone.colors().content
    }
    Row(Modifier.semantics(mergeDescendants = true) {}, verticalAlignment = Alignment.Top) {
        Icon(CcIcons.Info, contentDescription = row.status.ifBlank { null }, Modifier.padding(top = 1.dp).size(16.dp), tint = tint)
        Spacer(Modifier.width(Spacing.sm))
        Text(row.detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** The original message on a container, the way an SMS reads. Shown on the phone only. */
@Composable
private fun MessageText(body: String) {
    Text(
        body,
        Modifier.fillMaxWidth().clip(RoundedCornerShape(Radii.md)).background(MaterialTheme.colorScheme.surfaceContainer)
            .padding(horizontal = 14.dp, vertical = Spacing.md),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurface,
    )
}

/**
 * The consent sheet (D42): exactly the scrubbed text that would leave the phone, placeholders highlighted, then the
 * original for comparison, which stays. Send is disabled when a long number survived scrubbing.
 */
@Composable
internal fun ScrubPreviewSheet(p: ScrubPreview, sending: Boolean, onApprove: () -> Unit, onDecline: () -> Unit) {
    SheetContent(
        title = "Send a scrubbed copy?",
        supporting = "The server uses it to learn this message format. Your details are replaced before anything leaves the phone.",
        actions = {
            PrimaryButton(
                if (p.unsafe) "Can't send this copy" else "Send scrubbed copy",
                onApprove,
                Modifier.fillMaxWidth(),
                enabled = !p.unsafe,
                loading = sending,
                icon = if (p.unsafe) null else CcIcons.Send,
            )
            SecondaryButton("Don't send", onDecline, Modifier.fillMaxWidth(), enabled = !sending)
        },
    ) {
        SheetLabel("What will be sent")
        CheckedScrubbedText(p.text, ReviewPresenter.digitRun)
        Legend(p.replacedSummary)
        if (p.unsafe) {
            Banner(
                title = "A long number is still visible",
                body = "It could identify you, so this copy can't be sent. The message stays in review.",
                tone = Tone.Negative,
            )
        }
        Spacer(Modifier.height(Spacing.xs))
        SheetLabel("Stays on this phone")
        Text(p.original, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun SheetLabel(text: String) {
    Text(text, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun Legend(text: String) {
    Row(verticalAlignment = Alignment.Top) {
        // Drawn like a placeholder in the text above: container fill, plus an accent outline so the swatch keeps
        // well over 3:1 against the sheet in light mode (the pale fill alone does not).
        Box(
            Modifier.padding(top = 3.dp).size(width = 16.dp, height = 12.dp).clip(RoundedCornerShape(3.dp))
                .background(MaterialTheme.colorScheme.primaryContainer)
                .border(1.dp, MaterialTheme.colorScheme.primary, RoundedCornerShape(3.dp)),
        )
        Spacer(Modifier.width(Spacing.sm))
        Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** Loading: the banner and two review cards, shaped like the real ones so nothing jumps. */
@Composable
internal fun ReviewSkeleton() {
    Column(
        Modifier.fillMaxWidth().clearAndSetSemantics { contentDescription = "Loading" },
        verticalArrangement = Arrangement.spacedBy(Spacing.md),
    ) {
        Box(Modifier.gutter().fillMaxWidth().height(64.dp).skeleton(RoundedCornerShape(Radii.md + 4.dp)))
        SkeletonLine(0.35f, Modifier.gutter().padding(top = Spacing.lg, bottom = Spacing.xs), height = 14.dp)
        repeat(2) { i ->
            CcCard(Modifier.gutter()) {
                Column(Modifier.padding(top = Spacing.xs), verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                    SkeletonLine(if (i == 0) 0.3f else 0.42f, height = 16.dp)
                    SkeletonLine(0.5f, height = 10.dp)
                }
                Box(Modifier.fillMaxWidth().height(72.dp).skeleton(RoundedCornerShape(Radii.md)))
                SkeletonLine(0.7f, height = 10.dp)
                Hairline()
                Row(Modifier.fillMaxWidth().height(40.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(width = 56.dp, height = 14.dp).skeleton())
                    Spacer(Modifier.weight(1f))
                    Box(Modifier.size(width = 112.dp, height = 14.dp).skeleton())
                }
            }
        }
    }
}

// ----- Previews -----------------------------------------------------------------------------------------------------

@Preview(name = "Review", widthDp = 360, heightDp = 1400)
@Composable
private fun ReviewPreview() {
    PreviewSurface(darkTheme = false) {
        ReviewScreen(ReviewUiState(loading = false, items = ReviewPresenter.build(ReviewFakeData.queue, FakeData.TODAY)))
    }
}

@Preview(name = "Review, dark", widthDp = 360, heightDp = 900)
@Composable
private fun ReviewDarkPreview() {
    PreviewSurface(darkTheme = true) {
        ReviewScreen(ReviewUiState(loading = false, items = ReviewPresenter.build(FakeData.review, FakeData.TODAY)))
    }
}

@Preview(name = "Scrub sheet", widthDp = 360, heightDp = 800)
@Composable
private fun ReviewSheetPreview() {
    PreviewSurface(darkTheme = false) {
        val row = ReviewPresenter.build(FakeData.review, FakeData.TODAY).first()
        SheetPreview {
            ScrubPreviewSheet(ScrubPreview(row.id, row.body, ReviewFakeData.SCRUBBED, 5, unsafe = false), sending = false, onApprove = {}, onDecline = {})
        }
    }
}
