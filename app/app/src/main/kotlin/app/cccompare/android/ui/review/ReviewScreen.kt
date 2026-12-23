package app.cccompare.android.ui.review

import androidx.compose.foundation.background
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
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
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
import app.cccompare.android.shell.LocalShellNavigator
import app.cccompare.android.theme.CcTheme
import app.cccompare.android.theme.Radii
import app.cccompare.android.theme.Spacing
import app.cccompare.android.ui.design.Banner
import app.cccompare.android.ui.design.CardShape
import app.cccompare.android.ui.design.CcBottomSheet
import app.cccompare.android.ui.design.CcCard
import app.cccompare.android.ui.design.CcIcons
import app.cccompare.android.ui.design.CheckedScrubbedText
import app.cccompare.android.ui.design.IconAction
import app.cccompare.android.ui.design.colors
import app.cccompare.android.ui.design.EmptyState
import app.cccompare.android.ui.design.ErrorState
import app.cccompare.android.ui.design.Hairline
import app.cccompare.android.ui.design.Spinner
import app.cccompare.android.ui.design.PreviewSurface
import app.cccompare.android.ui.design.PrimaryButton
import app.cccompare.android.ui.design.ScreenScaffold
import app.cccompare.android.ui.design.SecondaryButton
import app.cccompare.android.ui.design.SheetContent
import app.cccompare.android.ui.design.SkeletonLine
import app.cccompare.android.ui.design.Tone
import app.cccompare.android.ui.design.gutter
import app.cccompare.android.ui.design.sectionHeader
import app.cccompare.android.ui.design.skeleton
import app.cccompare.android.ui.preview.FakeData
import app.cccompare.android.ui.preview.ReviewFakeData
import app.cccompare.android.ui.source.LocalUiEnv
import app.cccompare.android.ui.source.envFactory
import app.cccompare.core.model.RawSmsId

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

/** One queued message: what it looks like, the message itself, why it is here, and what the user can do. */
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
        contentPadding = PaddingValues(start = Spacing.lg, end = Spacing.lg, top = Spacing.lg, bottom = if (row.canSend) Spacing.xs else Spacing.lg),
        spacing = Spacing.md,
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
            Column(
                Modifier.weight(1f).padding(top = Spacing.xxs).semantics(mergeDescendants = true) { heading() },
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(row.detected, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface)
                Text(row.meta, style = MaterialTheme.typography.bodySmall, color = CcTheme.colors.inkFaint)
            }
            // Pulled into the card padding so the glyph lines up with the text edge; the 48dp target stays whole.
            CompositionLocalProvider(LocalContentColor provides CcTheme.colors.inkFaint) {
                IconAction(
                    CcIcons.Close,
                    "Dismiss message from ${row.senderName}",
                    onDismiss,
                    Modifier.offset(x = Spacing.md, y = -Spacing.md),
                )
            }
        }
        MessageText(row.body)
        StatusLine(row)
        if (row.canSend) {
            Hairline(Modifier.padding(top = Spacing.xxs))
            SendFooter(preparing, onPreview)
        }
    }
}

/**
 * The card's one action, as a quiet full-width footer: accent glyph and label, chevron at the end. Calmer than a
 * stack of outlined buttons when several messages are ready; the whole 52dp strip is the touch target.
 */
@Composable
private fun SendFooter(preparing: Boolean, onClick: () -> Unit) {
    val accent = MaterialTheme.colorScheme.primary
    Row(
        Modifier.fillMaxWidth().heightIn(min = 52.dp).clip(RoundedCornerShape(Radii.md))
            .clickable(enabled = !preparing, role = Role.Button, onClickLabel = "Check the scrubbed text", onClick = onClick)
            .semantics(mergeDescendants = true) {},
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (preparing) Spinner(Modifier.size(18.dp), color = accent) else Icon(CcIcons.Send, null, Modifier.size(18.dp), tint = accent)
        Spacer(Modifier.width(Spacing.md))
        Text(
            if (preparing) "Scrubbing on this phone…" else "Check and send",
            Modifier.weight(1f),
            style = MaterialTheme.typography.labelLarge,
            color = if (preparing) MaterialTheme.colorScheme.onSurfaceVariant else accent,
        )
        Icon(CcIcons.ChevronRight, null, Modifier.size(18.dp), tint = CcTheme.colors.inkFaint)
    }
}

/** Why the message is here. The glyph carries the tone (accent: your OK is needed; amber: setup needed). */
@Composable
private fun StatusLine(row: ReviewRow) {
    val tint = when (row.statusTone) {
        Tone.Neutral -> CcTheme.colors.inkFaint
        else -> row.statusTone.colors().content
    }
    val icon = when (row.statusTone) {
        Tone.Warning, Tone.Negative -> CcIcons.Alert
        else -> CcIcons.Info
    }
    Row(Modifier.semantics(mergeDescendants = true) {}, verticalAlignment = Alignment.Top) {
        Icon(icon, contentDescription = row.status.ifBlank { null }, Modifier.padding(top = 1.dp).size(16.dp), tint = tint)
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
        Box(
            Modifier.padding(top = 3.dp).size(width = 14.dp, height = 10.dp).clip(RoundedCornerShape(3.dp))
                .background(MaterialTheme.colorScheme.primaryContainer),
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
                SkeletonLine(0.38f, Modifier.padding(bottom = Spacing.xs), height = 14.dp)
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

@Preview(name = "Scrub sheet", widthDp = 360)
@Composable
private fun ReviewSheetPreview() {
    PreviewSurface(darkTheme = false) {
        val row = ReviewPresenter.build(FakeData.review, FakeData.TODAY).first()
        ScrubPreviewSheet(ScrubPreview(row.id, row.body, ReviewFakeData.SCRUBBED, 5, unsafe = false), sending = false, onApprove = {}, onDecline = {})
    }
}
