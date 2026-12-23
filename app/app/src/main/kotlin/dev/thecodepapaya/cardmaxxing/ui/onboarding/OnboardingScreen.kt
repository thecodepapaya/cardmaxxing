package dev.thecodepapaya.cardmaxxing.ui.onboarding

import dev.thecodepapaya.cardmaxxing.theme.TileShape
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.snap
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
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
import dev.thecodepapaya.cardmaxxing.theme.LocalReduceMotion
import dev.thecodepapaya.cardmaxxing.theme.Motion
import dev.thecodepapaya.cardmaxxing.theme.Sizes
import dev.thecodepapaya.cardmaxxing.theme.Spacing
import dev.thecodepapaya.cardmaxxing.ui.design.AnimatedCount
import dev.thecodepapaya.cardmaxxing.ui.design.Banner
import dev.thecodepapaya.cardmaxxing.ui.design.CardGroup
import dev.thecodepapaya.cardmaxxing.ui.design.CcCard
import dev.thecodepapaya.cardmaxxing.ui.design.CcIcons
import dev.thecodepapaya.cardmaxxing.ui.design.CcPreviews
import dev.thecodepapaya.cardmaxxing.ui.design.ContentSwap
import dev.thecodepapaya.cardmaxxing.ui.design.PointRow
import dev.thecodepapaya.cardmaxxing.ui.design.PreviewSurface
import dev.thecodepapaya.cardmaxxing.ui.design.PrimaryButton
import dev.thecodepapaya.cardmaxxing.ui.design.ProgressBar
import dev.thecodepapaya.cardmaxxing.ui.design.BrandMark
import dev.thecodepapaya.cardmaxxing.ui.design.LevelMeter
import dev.thecodepapaya.cardmaxxing.ui.design.HeroLabel
import dev.thecodepapaya.cardmaxxing.ui.design.ScreenScaffold
import dev.thecodepapaya.cardmaxxing.ui.design.SecondaryButton
import dev.thecodepapaya.cardmaxxing.ui.design.SkeletonLine
import dev.thecodepapaya.cardmaxxing.ui.design.StatusChip
import dev.thecodepapaya.cardmaxxing.ui.design.StatusGlyph
import dev.thecodepapaya.cardmaxxing.ui.design.StepStatus
import dev.thecodepapaya.cardmaxxing.ui.design.TextAction
import dev.thecodepapaya.cardmaxxing.ui.design.TileRowInset
import dev.thecodepapaya.cardmaxxing.ui.design.Tone
import dev.thecodepapaya.cardmaxxing.ui.design.gutter
import dev.thecodepapaya.cardmaxxing.ui.design.popIn
import dev.thecodepapaya.cardmaxxing.ui.design.rememberHaptics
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
 * First launch as a few calm pages, each with one idea, on one scaffold each:
 *
 * 1. **Example** (intro, step 0): what the app does, as the SMS → transaction transformation playing once.
 * 2. **Privacy** (intro, step 1): the three promises, the SMS request and the no-SMS path. Denied and blocked land
 *    here with their notice.
 * 3. **Setup**: the inbox import as the hero count with its progress, then what is getting ready on this phone. When
 *    setup settles the title changes and the page plays again (count-up, bar fill, a popped "Done").
 *
 * Pages change with motion: forward and back between intro steps slide on the shared X axis; a setup title change
 * fades through with a slight scale. Each new page's items rise in through the scaffold's entrance.
 */
@Composable
fun OnboardingScreen(
    state: OnboardingUiState,
    onRequestPermission: () -> Unit = {},
    onOpenSystemSettings: () -> Unit = {},
    onFinish: () -> Unit = {},
    onRetry: () -> Unit = {},
    startOnPrivacy: Boolean = false,
) {
    var step by rememberSaveable { mutableIntStateOf(if (startOnPrivacy) 1 else 0) }
    val dispatch: (OnboardingAction) -> Unit = { a ->
        when (a) {
            OnboardingAction.RequestPermission -> onRequestPermission()
            OnboardingAction.OpenSettings -> onOpenSystemSettings()
            OnboardingAction.Finish -> onFinish()
            OnboardingAction.Retry -> onRetry()
            OnboardingAction.Next -> step = 1
        }
    }
    OutcomeHaptics(state)
    val page = when {
        state.phase == OnboardingPhase.Setup -> Page(PAGE_SETUP, state.title, state)
        // A refused permission is answered where the request was made.
        state.notice != null || step == 1 -> Page(PAGE_PRIVACY, "", state)
        else -> Page(PAGE_EXAMPLE, "", state)
    }
    if (page.index == PAGE_PRIVACY && state.notice == null && LocalOnBackPressedDispatcherOwner.current != null) {
        BackHandler { step = 0 }
    }
    val reduce = LocalReduceMotion.current
    AnimatedContent(
        targetState = page,
        modifier = Modifier.fillMaxSize(),
        contentKey = { it.index to it.sub },
        transitionSpec = { if (reduce) ContentTransform(EnterTransition.None, ExitTransition.None) else pageTransition(initialState, targetState) },
        label = "onboardingPage",
    ) { p ->
        when (p.index) {
            PAGE_EXAMPLE -> ExamplePage(p.state, dispatch)
            PAGE_PRIVACY -> PrivacyPage(p.state, dispatch, onBack = if (p.state.notice == null) ({ step = 0 }) else null)
            else -> SetupPage(p.state, dispatch)
        }
    }
}

private const val PAGE_EXAMPLE = 0
private const val PAGE_PRIVACY = 1
private const val PAGE_SETUP = 2

/** One page of the flow; [sub] tells apart setup pages with a different title. Content keys on (index, sub). */
@Immutable
private data class Page(val index: Int, val sub: String, val state: OnboardingUiState)

/**
 * Intro steps move on the shared X axis (ui-design.md 7.3, "Into a detail screen"): in from 1/8 width with a fade,
 * out the other way and faster. A setup page whose title changed fades through, scaling up from 97%.
 */
private fun AnimatedContentTransitionScope<Page>.pageTransition(from: Page, to: Page): ContentTransform {
    if (from.index == to.index) {
        return (fadeIn(Motion.enter(Motion.MEDIUM, delay = 80)) + scaleIn(Motion.enter(Motion.LONG, delay = 80), initialScale = 0.97f))
            .togetherWith(fadeOut(Motion.exit(100)))
            .using(SizeTransform(clip = false) { _, _ -> snap() })
    }
    val dir = if (to.index > from.index) 1 else -1
    return (slideInHorizontally(Motion.enter(Motion.LONG)) { w -> dir * w / 8 } + fadeIn(Motion.enter(Motion.MEDIUM, delay = 60)))
        .togetherWith(slideOutHorizontally(Motion.exit(Motion.MEDIUM)) { w -> -dir * w / 8 } + fadeOut(Motion.exit(120)))
        .using(SizeTransform(clip = false) { _, _ -> snap() })
}

/**
 * Haptics for outcomes the user waited on: confirm when SMS access is granted and when setup finishes with a result,
 * reject when access is refused or reading stops. Only transitions seen in this session count, never the first state.
 */
@Composable
private fun OutcomeHaptics(state: OnboardingUiState) {
    val haptics = rememberHaptics()
    val last = remember { arrayOfNulls<Any>(2) }
    val permission = state.permission
    val settled = state.phase == OnboardingPhase.Setup && state.canFinish
    LaunchedEffect(permission) {
        val before = last[0] as PermissionStatus?
        last[0] = permission
        if (before == null || before == permission) return@LaunchedEffect
        when (permission) {
            PermissionStatus.GRANTED, PermissionStatus.RECEIVE_ONLY -> haptics.confirm()
            PermissionStatus.NOT_GRANTED, PermissionStatus.PERMANENTLY_DENIED -> haptics.reject()
            PermissionStatus.UNKNOWN -> Unit
        }
    }
    LaunchedEffect(settled) {
        val before = last[1] as Boolean?
        last[1] = settled
        if (before == false && settled) {
            if (state.inbox.kind == InboxKind.Failed) haptics.reject() else haptics.confirm()
        }
    }
}

// ----- Pages ----------------------------------------------------------------------------------------------------------

@Composable
private fun ExamplePage(state: OnboardingUiState, dispatch: (OnboardingAction) -> Unit) {
    ScreenScaffold(
        title = state.title,
        subtitle = state.subtitle,
        bottomBar = { BottomActions(OnboardingPresenter.next, true, null, dispatch) },
        eyebrow = {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                BrandMark(height = Sizes.icon - Spacing.xxs)
                Spacer(Modifier.width(Spacing.sm))
                Text("CardMaxxing", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurface)
                PageMeter(PAGE_EXAMPLE)
            }
        },
    ) {
        item(key = "example", contentType = "example") {
            // The one idea of the page sits in the middle of the space between the title and the button, not
            // pinned under the title with an empty half-screen below it. Taller content (font scale) just grows.
            val minHeight = (LocalConfiguration.current.screenHeightDp * HERO_SHARE).dp
            Column(Modifier.animateItem().heightIn(min = minHeight), verticalArrangement = Arrangement.Center) {
                SmsTransform(OnboardingPresenter.example, OnboardingPresenter.EXAMPLE_CAPTION, Modifier.gutter().padding(vertical = Spacing.lg))
            }
        }
    }
}

/**
 * Where the flow is, as the brand meter: one bar per page, lit up to this one (the top lit bar iris), with "1 of 3"
 * beside it. Lights bar by bar as a page enters. One TalkBack stop.
 */
@Composable
private fun PageMeter(page: Int) {
    val label = PAGE_LABELS[page]
    val spoken = PAGE_SPOKEN[page]
    Row(Modifier.clearAndSetSemantics { contentDescription = spoken }, verticalAlignment = Alignment.CenterVertically) {
        // Exact steps here (three bars, not the four-bar minimum): the steps are the point.
        LevelMeter(page + 1, PAGE_COUNT, height = Sizes.tick + Spacing.xs, minBars = PAGE_COUNT)
        Spacer(Modifier.width(Spacing.sm))
        Text(label, style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum, lnum"), color = CcTheme.colors.inkFaint, maxLines = 1)
    }
}

private const val PAGE_COUNT = 3
private val PAGE_LABELS = listOf("1 of 3", "2 of 3", "3 of 3")
private val PAGE_SPOKEN = listOf("Step 1 of 3", "Step 2 of 3", "Step 3 of 3")

/** Share of the window height the example page's hero area takes at least. */
private const val HERO_SHARE = 0.56f

@Composable
private fun PrivacyPage(state: OnboardingUiState, dispatch: (OnboardingAction) -> Unit, onBack: (() -> Unit)?) {
    ScreenScaffold(
        title = OnboardingPresenter.PRIVACY_TITLE,
        subtitle = OnboardingPresenter.PRIVACY_SUBTITLE,
        onBack = onBack,
        bottomBar = { BottomActions(state.primary, state.primaryEmphasis, state.secondary, dispatch) },
        eyebrow = { PageMeter(PAGE_PRIVACY) },
    ) {
        noticeItem(state, dispatch)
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
}

@Composable
private fun SetupPage(state: OnboardingUiState, dispatch: (OnboardingAction) -> Unit) {
    ScreenScaffold(
        title = state.title,
        subtitle = state.subtitle,
        bottomBar = { BottomActions(state.primary, state.primaryEmphasis, state.secondary, dispatch) },
        eyebrow = { PageMeter(PAGE_SETUP) },
    ) {
        noticeItem(state, dispatch)
        if (state.inbox.kind == InboxKind.Loading) {
            // One skeleton for the whole page, keyed "loading": when progress arrives the scaffold reopens its
            // entrance, so the figure counts up and the bar fills as the content rises in.
            item(key = "loading", contentType = "loading") { SetupSkeleton(Modifier.animateItem()) }
        } else {
            val inbox = state.inbox
            if (inbox.count != null) {
                item(key = "inbox-count", contentType = "inbox-count") { InboxHero(inbox, Modifier.animateItem().gutter()) }
            } else {
                item(key = "inbox-${inbox.kind}", contentType = "inbox-status") { InboxStatusCard(inbox, dispatch, Modifier.animateItem().gutter()) }
            }
            sectionHeader("phone", "On this phone")
            item(key = "phone", contentType = "group") {
                CardGroup(
                    state.setupRows + listOfNotNull(state.llmRow),
                    Modifier.animateItem().gutter().padding(top = Spacing.sm),
                    dividerInset = PointDividerInset,
                ) { row ->
                    PointRow(
                        row.icon.vector(), row.title, row.body, tone = Tone.Neutral,
                        trailing = { ContentSwap(row.state, label = "step-${row.key}") { s -> StatusGlyph(s.toStatus()) } },
                    )
                }
            }
            item(key = "footer", contentType = "footnote") { Footnote(CcIcons.Lock, OnboardingPresenter.FOOTER, Modifier.animateItem()) }
        }
    }
}

private fun LazyListScope.noticeItem(state: OnboardingUiState, dispatch: (OnboardingAction) -> Unit) {
    state.notice?.let { n ->
        item(key = "notice", contentType = "notice") {
            // The action sits under the banner, not beside it: beside it, at font scale 1.3 it squeezes the body
            // into a narrow column of one-word lines.
            Column(Modifier.animateItem().gutter().padding(bottom = Spacing.md)) {
                Banner(body = n.body, title = n.title, tone = n.tone)
                n.action?.let { a -> TextAction(a.label, { dispatch(a.action) }, Modifier.padding(start = Spacing.xxl + Spacing.xs), tone = n.tone) }
            }
        }
    }
}

/** Hairlines in point groups start under the text, past the 40dp tile. */
private val PointDividerInset = TileRowInset

// ----- Setup pieces ---------------------------------------------------------------------------------------------------

/**
 * The import as the page's hero, straight on the canvas: label and status, the figure in hero type (counts from the
 * old value to the new one as messages are read; counts up from zero when the page enters), what it counts, the bar
 * with its percentage, and a caption. When done the chip carries a check that pops in and the bar turns green.
 */
@Composable
private fun InboxHero(inbox: InboxUi, modifier: Modifier = Modifier) {
    val done = inbox.kind == InboxKind.Done
    Column(modifier.fillMaxWidth().padding(top = Spacing.sm).semantics(mergeDescendants = true) {}) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            HeroLabel(OnboardingPresenter.INBOX_LABEL, Modifier.weight(1f))
            StatusChip(inbox.status, Modifier.then(if (done) Modifier.popIn() else Modifier), tone = inbox.statusTone, icon = if (done) CcIcons.Check else null)
        }
        Spacer(Modifier.height(Spacing.sm))
        AnimatedCount(inbox.count.orEmpty(), style = CcTheme.numbers.hero, color = MaterialTheme.colorScheme.onSurface)
        inbox.countLabel?.let { Text(it, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        inbox.fraction?.let { f ->
            Spacer(Modifier.height(Spacing.xl))
            Row(verticalAlignment = Alignment.CenterVertically) {
                ProgressBar(f, Modifier.weight(1f), tone = if (done) Tone.Positive else Tone.Accent, segmented = true)
                inbox.percent?.let {
                    Spacer(Modifier.width(Spacing.md))
                    Text(it, style = CcTheme.numbers.small, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, softWrap = false)
                }
            }
        }
        inbox.body?.let {
            Spacer(Modifier.height(Spacing.md))
            Text(it, style = MaterialTheme.typography.bodySmall, color = CcTheme.colors.inkFaint)
        }
        Spacer(Modifier.height(Spacing.sm))
    }
}

/** The import when there is no figure to show: waiting, empty inbox, stopped, or inbox access not granted. */
@Composable
private fun InboxStatusCard(inbox: InboxUi, dispatch: (OnboardingAction) -> Unit, modifier: Modifier = Modifier) {
    CcCard(modifier.semantics(mergeDescendants = inbox.action == null) {}, contentPadding = PaddingValues(Spacing.gutter), spacing = 0.dp) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(OnboardingPresenter.INBOX_LABEL, Modifier.weight(1f), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            StatusChip(inbox.status, tone = inbox.statusTone)
        }
        inbox.title?.let {
            Spacer(Modifier.height(Spacing.md))
            Text(it, style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onSurface)
        }
        inbox.body?.let {
            Spacer(Modifier.height(Spacing.xs))
            Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        inbox.action?.let { a ->
            Spacer(Modifier.height(Spacing.lg))
            SecondaryButton(a.label, { dispatch(a.action) }, Modifier.fillMaxWidth(), icon = if (a.action == OnboardingAction.Retry) CcIcons.Refresh else null)
        }
    }
}

/** Shapes of the setup page while its progress is not known: the hero figure and bar, then the setup group. */
@Composable
private fun SetupSkeleton(modifier: Modifier = Modifier) {
    Column(modifier.fillMaxWidth().clearAndSetSemantics { contentDescription = "Loading" }) {
        Column(Modifier.gutter().padding(top = Spacing.sm)) {
            SkeletonLine(0.3f, height = 14.dp)
            Spacer(Modifier.height(Spacing.md))
            SkeletonLine(0.42f, height = 44.dp)
            Spacer(Modifier.height(Spacing.sm))
            SkeletonLine(0.55f, height = 14.dp)
            Spacer(Modifier.height(Spacing.xl + Spacing.xs))
            SkeletonLine(1f, height = Sizes.progress)
        }
        Spacer(Modifier.height(Spacing.xxl + Spacing.lg))
        CardGroup(listOf(0, 1, 2), Modifier.gutter(), dividerInset = PointDividerInset) { SkeletonPointRow() }
    }
}

@Composable
private fun SkeletonPointRow() {
    Row(Modifier.fillMaxWidth().padding(horizontal = Spacing.lg, vertical = Spacing.md), verticalAlignment = Alignment.Top) {
        Box(Modifier.size(Sizes.leading).skeleton(TileShape))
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
        Icon(icon, contentDescription = null, Modifier.padding(top = 1.dp).size(Sizes.iconSmall), tint = CcTheme.colors.inkFaint)
        Spacer(Modifier.width(Spacing.sm))
        Text(text, style = MaterialTheme.typography.bodySmall, color = CcTheme.colors.inkFaint)
    }
}

/**
 * The sticky actions. The primary button cross-fades when its label or weight changes ("Continue in the
 * background" → "Start tracking"); a secondary text action sits under it.
 */
@Composable
private fun BottomActions(primary: ActionUi, emphasis: Boolean, secondary: ActionUi?, dispatch: (OnboardingAction) -> Unit) {
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        ContentSwap(primary to emphasis, label = "primaryAction") { (action, filled) ->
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
private fun OnboardingPrivacyPreview() {
    PreviewSurface { OnboardingScreen(OnboardingSamples.intro, startOnPrivacy = true) }
}

@CcPreviews
@Composable
private fun OnboardingSetupPreview() {
    PreviewSurface { OnboardingScreen(OnboardingSamples.running) }
}
