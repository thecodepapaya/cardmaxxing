package dev.thecodepapaya.cardmaxxing.ui.onboarding

import android.app.Activity
import dev.thecodepapaya.cardmaxxing.ui.design.TileRowInset
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.thecodepapaya.cardmaxxing.sms.SmsPermissionState
import dev.thecodepapaya.cardmaxxing.sms.SmsPermissions
import dev.thecodepapaya.cardmaxxing.theme.CcTheme
import dev.thecodepapaya.cardmaxxing.theme.Motion
import dev.thecodepapaya.cardmaxxing.theme.Spacing
import dev.thecodepapaya.cardmaxxing.ui.design.Banner
import dev.thecodepapaya.cardmaxxing.ui.design.CardGroup
import dev.thecodepapaya.cardmaxxing.ui.design.CcCard
import dev.thecodepapaya.cardmaxxing.ui.design.CcIcons
import dev.thecodepapaya.cardmaxxing.ui.design.CcPreviews
import dev.thecodepapaya.cardmaxxing.ui.design.AnimatedCount
import dev.thecodepapaya.cardmaxxing.ui.design.Monogram
import dev.thecodepapaya.cardmaxxing.ui.design.MoneyText
import dev.thecodepapaya.cardmaxxing.ui.design.PointRow
import dev.thecodepapaya.cardmaxxing.ui.design.PreviewSurface
import dev.thecodepapaya.cardmaxxing.ui.design.PrimaryButton
import dev.thecodepapaya.cardmaxxing.ui.design.ProgressBar
import dev.thecodepapaya.cardmaxxing.ui.design.ScreenScaffold
import dev.thecodepapaya.cardmaxxing.ui.design.SecondaryButton
import dev.thecodepapaya.cardmaxxing.ui.design.SkeletonLine
import dev.thecodepapaya.cardmaxxing.ui.design.SmsBubble
import dev.thecodepapaya.cardmaxxing.ui.design.StatusChip
import dev.thecodepapaya.cardmaxxing.ui.design.StatusGlyph
import dev.thecodepapaya.cardmaxxing.ui.design.StepStatus
import dev.thecodepapaya.cardmaxxing.ui.design.TextAction
import dev.thecodepapaya.cardmaxxing.ui.design.Tone
import dev.thecodepapaya.cardmaxxing.ui.design.gutter
import dev.thecodepapaya.cardmaxxing.ui.design.sectionHeader
import dev.thecodepapaya.cardmaxxing.ui.design.skeleton
import dev.thecodepapaya.cardmaxxing.ui.source.LocalUiEnv
import dev.thecodepapaya.cardmaxxing.ui.source.envFactory

private fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

private fun SmsPermissionState.toUi(): PermissionStatus = when (this) {
    SmsPermissionState.GRANTED -> PermissionStatus.GRANTED
    SmsPermissionState.RECEIVE_ONLY -> PermissionStatus.RECEIVE_ONLY
    SmsPermissionState.NOT_GRANTED -> PermissionStatus.NOT_GRANTED
    SmsPermissionState.PERMANENTLY_DENIED -> PermissionStatus.PERMANENTLY_DENIED
}

/** First launch: what the app does, the privacy promise, the SMS permission, then catalog, formats and backfill. */
@Composable
fun OnboardingRoute(onDone: () -> Unit) {
    val env = LocalUiEnv.current
    val vm: OnboardingViewModel = viewModel(factory = envFactory(env) { OnboardingViewModel(it) })
    val state by vm.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var asked by rememberSaveable { mutableStateOf(false) }

    fun refresh() {
        val activity = context.findActivity() ?: return
        vm.onPermission(SmsPermissions.state(activity, asked).toUi())
    }

    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        asked = true
        refresh()
    }
    LaunchedEffect(Unit) { vm.startSync() }
    // Re-check on every resume, so a permission granted in system settings (after "Open settings") is picked
    // up when the user comes back. Before the user has been asked, only GRANTED is adopted; NOT_GRANTED stays UNKNOWN.
    LifecycleResumeEffect(Unit) {
        context.findActivity()?.let { a ->
            val current = SmsPermissions.state(a, asked)
            if (asked || current == SmsPermissionState.GRANTED) vm.onPermission(current.toUi())
        }
        onPauseOrDispose { }
    }

    OnboardingScreen(
        state = state,
        onRequestPermission = { launcher.launch(SmsPermissions.toRequest()) },
        onOpenSystemSettings = {
            context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)))
        },
        onFinish = { vm.finish(onDone) },
        onRetry = vm::retry,
    )
}

/**
 * Two phases on one scaffold. Intro: a concrete example of what the app does, the privacy promise and the SMS
 * request in the sticky bottom bar. Setup: the inbox import as the headline figure, then what is getting ready on
 * the phone. Items are keyed, so moving between phases cross-fades rather than jumps.
 */
@Composable
fun OnboardingScreen(
    state: OnboardingUiState,
    onRequestPermission: () -> Unit = {},
    onOpenSystemSettings: () -> Unit = {},
    onFinish: () -> Unit = {},
    onRetry: () -> Unit = {},
    listState: LazyListState = rememberLazyListState(),
) {
    val dispatch: (OnboardingAction) -> Unit = { a ->
        when (a) {
            OnboardingAction.RequestPermission -> onRequestPermission()
            OnboardingAction.OpenSettings -> onOpenSystemSettings()
            OnboardingAction.Finish -> onFinish()
            OnboardingAction.Retry -> onRetry()
        }
    }
    ScreenScaffold(
        title = state.title,
        subtitle = state.subtitle,
        listState = listState,
        bottomBar = { BottomActions(state.primary, state.primaryEmphasis, state.secondary, dispatch) },
    ) {
        state.notice?.let { n ->
            item(key = "notice", contentType = "notice") {
                Banner(
                    body = n.body,
                    title = n.title,
                    tone = n.tone,
                    actionLabel = n.action?.label,
                    onAction = n.action?.let { a -> { dispatch(a.action) } },
                    modifier = Modifier.animateItem().gutter().padding(bottom = Spacing.md),
                )
            }
        }
        when (state.phase) {
            OnboardingPhase.Intro -> introItems()
            OnboardingPhase.Setup -> setupItems(state, dispatch)
        }
    }
}

private fun LazyListScope.introItems() {
    item(key = "example", contentType = "example") { ExampleCard(OnboardingPresenter.example, Modifier.animateItem().gutter()) }
    sectionHeader("privacy", "Private by design")
    item(key = "privacy", contentType = "group") {
        CardGroup(
            OnboardingPresenter.privacyPoints,
            Modifier.animateItem().gutter().padding(top = Spacing.sm),
            dividerInset = PointDividerInset,
        ) { p -> PointRow(p.icon.vector(), p.title, p.body) }
    }
    item(key = "permission-note", contentType = "footnote") {
        Footnote(CcIcons.Info, OnboardingPresenter.PERMISSION_NOTE, Modifier.animateItem())
    }
}

private fun LazyListScope.setupItems(state: OnboardingUiState, dispatch: (OnboardingAction) -> Unit) {
    item(key = "inbox", contentType = "inbox") { InboxCard(state.inbox, dispatch, Modifier.animateItem().gutter()) }
    sectionHeader("phone", "On this phone")
    item(key = "phone", contentType = "group") {
        CardGroup(
            state.setupRows.ifEmpty { listOf(null, null) } + listOf(state.llmRow),
            Modifier.animateItem().gutter().padding(top = Spacing.sm),
            dividerInset = PointDividerInset,
        ) { row ->
            if (row == null) {
                SkeletonPointRow()
            } else {
                PointRow(row.icon.vector(), row.title, row.body, tone = Tone.Neutral, trailing = { StatusGlyph(row.state.toStatus()) })
            }
        }
    }
    item(key = "footer", contentType = "footnote") { Footnote(CcIcons.Lock, OnboardingPresenter.FOOTER, Modifier.animateItem()) }
}

/** Hairlines in point groups start under the text, past the 40dp tile. */
private val PointDividerInset = TileRowInset

@Composable
private fun ExampleCard(example: ExampleUi, modifier: Modifier = Modifier) {
    // Kept compact so the privacy promise below starts on the first screen, not hidden under the bottom bar.
    CcCard(modifier, spacing = Spacing.sm) {
        Text("For example", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        SmsBubble(sender = "NWBANK", text = example.sms)
        Box(Modifier.fillMaxWidth().clearAndSetSemantics { contentDescription = "becomes" }, contentAlignment = Alignment.Center) {
            Icon(CcIcons.ChevronDown, contentDescription = null, Modifier.size(16.dp), tint = CcTheme.colors.inkFaint)
        }
        Row(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}, verticalAlignment = Alignment.CenterVertically) {
            Monogram(example.merchant)
            Spacer(Modifier.width(Spacing.md))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(example.merchant, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface)
                Text(example.detail, style = MaterialTheme.typography.bodySmall, color = CcTheme.colors.inkFaint)
            }
            Spacer(Modifier.width(Spacing.md))
            MoneyText(example.amount)
        }
    }
}

@Composable
private fun InboxCard(inbox: InboxUi, dispatch: (OnboardingAction) -> Unit, modifier: Modifier = Modifier) {
    CcCard(modifier.semantics(mergeDescendants = inbox.action == null) {}, contentPadding = PaddingValues(Spacing.gutter), spacing = 0.dp) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("Past bank SMS", Modifier.weight(1f), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (inbox.kind == InboxKind.Loading) {
                Box(Modifier.width(64.dp).height(24.dp).skeleton(RoundedCornerShape(percent = 50)))
            } else {
                StatusChip(inbox.status, tone = inbox.statusTone)
            }
        }
        AnimatedContent(
            targetState = inbox,
            contentKey = { it.kind },
            transitionSpec = { fadeIn(Motion.enter(Motion.MEDIUM, delay = 60)) togetherWith fadeOut(Motion.exit(60)) },
            label = "inbox",
        ) { s ->
            Column(Modifier.fillMaxWidth()) {
                when (s.kind) {
                    InboxKind.Loading -> Column(Modifier.clearAndSetSemantics { contentDescription = "Loading" }) {
                        Spacer(Modifier.height(Spacing.md))
                        SkeletonLine(0.32f, height = 40.dp)
                        Spacer(Modifier.height(Spacing.sm))
                        SkeletonLine(0.55f, height = 14.dp)
                        Spacer(Modifier.height(Spacing.lg))
                        SkeletonLine(1f, height = 6.dp)
                    }
                    InboxKind.Running, InboxKind.Done -> {
                        Spacer(Modifier.height(Spacing.sm))
                        AnimatedCount(s.count.orEmpty(), style = CcTheme.numbers.hero, color = MaterialTheme.colorScheme.onSurface)
                        s.countLabel?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                        if (s.fraction != null) {
                            Spacer(Modifier.height(Spacing.lg))
                            ProgressBar(s.fraction, tone = if (s.kind == InboxKind.Done) Tone.Positive else Tone.Accent)
                        }
                        s.body?.let {
                            Spacer(Modifier.height(Spacing.md))
                            Text(it, style = MaterialTheme.typography.bodySmall, color = CcTheme.colors.inkFaint)
                        }
                    }
                    else -> {
                        Spacer(Modifier.height(Spacing.md))
                        s.title?.let { Text(it, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface) }
                        s.body?.let {
                            Spacer(Modifier.height(Spacing.xs))
                            Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        s.action?.let { a ->
                            Spacer(Modifier.height(Spacing.lg))
                            SecondaryButton(
                                a.label,
                                { dispatch(a.action) },
                                icon = if (a.action == OnboardingAction.Retry) CcIcons.Refresh else null,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SkeletonPointRow() {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = Spacing.lg, vertical = Spacing.md).clearAndSetSemantics { contentDescription = "Loading" },
        verticalAlignment = Alignment.Top,
    ) {
        Box(Modifier.size(40.dp).skeleton(RoundedCornerShape(12.dp)))
        Spacer(Modifier.width(Spacing.md))
        Column(Modifier.weight(1f).padding(top = 3.dp), verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
            SkeletonLine(0.4f, height = 14.dp)
            SkeletonLine(0.8f, height = 12.dp)
        }
    }
}

@Composable
private fun Footnote(icon: ImageVector, text: String, modifier: Modifier = Modifier) {
    Row(modifier.fillMaxWidth().gutter().padding(top = Spacing.lg, start = Spacing.xs, end = Spacing.xs).semantics(mergeDescendants = true) {}) {
        Icon(icon, contentDescription = null, Modifier.padding(top = 1.dp).size(16.dp), tint = CcTheme.colors.inkFaint)
        Spacer(Modifier.width(Spacing.sm))
        Text(text, style = MaterialTheme.typography.bodySmall, color = CcTheme.colors.inkFaint)
    }
}

@Composable
private fun BottomActions(primary: ActionUi, emphasis: Boolean, secondary: ActionUi?, dispatch: (OnboardingAction) -> Unit) {
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        AnimatedContent(
            targetState = primary to emphasis,
            transitionSpec = { fadeIn(Motion.enter(Motion.MEDIUM, delay = 60)) togetherWith fadeOut(Motion.exit(60)) },
            label = "primaryAction",
        ) { (action, filled) ->
            if (filled) {
                PrimaryButton(action.label, { dispatch(action.action) }, Modifier.fillMaxWidth(), icon = action.action.icon())
            } else {
                SecondaryButton(action.label, { dispatch(action.action) }, Modifier.fillMaxWidth())
            }
        }
        secondary?.let { s ->
            Spacer(Modifier.height(Spacing.xs))
            TextAction(s.label, { dispatch(s.action) }, tone = Tone.Neutral)
        }
    }
}

private fun OnboardingAction.icon(): ImageVector? = when (this) {
    OnboardingAction.RequestPermission -> CcIcons.Message
    else -> null
}

private fun PointIcon.vector(): ImageVector = when (this) {
    PointIcon.Lock -> CcIcons.Lock
    PointIcon.Message -> CcIcons.Message
    PointIcon.Send -> CcIcons.Send
    PointIcon.Shield -> CcIcons.Shield
    PointIcon.Catalog -> CcIcons.Cards
    PointIcon.Formats -> CcIcons.Review
    PointIcon.Llm -> CcIcons.Sparkle
}

private fun StepState.toStatus(): StepStatus = when (this) {
    StepState.TODO -> StepStatus.Todo
    StepState.RUNNING -> StepStatus.Running
    StepState.DONE -> StepStatus.Done
    StepState.FAILED -> StepStatus.Failed
    StepState.SKIPPED -> StepStatus.Skipped
}

@CcPreviews
@Composable
private fun OnboardingIntroPreview() {
    PreviewSurface { OnboardingScreen(OnboardingSamples.intro) }
}

@CcPreviews
@Composable
private fun OnboardingSetupPreview() {
    PreviewSurface { OnboardingScreen(OnboardingSamples.running) }
}
