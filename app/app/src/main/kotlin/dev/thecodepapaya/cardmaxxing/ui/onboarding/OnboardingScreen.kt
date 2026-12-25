package dev.thecodepapaya.cardmaxxing.ui.onboarding

import android.Manifest
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.activity.compose.PredictiveBackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.snap
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.togetherWith
import dev.thecodepapaya.cardmaxxing.ui.design.sharedAxisIn
import dev.thecodepapaya.cardmaxxing.ui.design.sharedAxisOut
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
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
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
import dev.thecodepapaya.cardmaxxing.ui.design.AnimatedMoneyText
import dev.thecodepapaya.cardmaxxing.ui.design.Banner
import dev.thecodepapaya.cardmaxxing.ui.design.CardGlyph
import dev.thecodepapaya.cardmaxxing.ui.design.CardGroup
import dev.thecodepapaya.cardmaxxing.ui.design.CcCard
import dev.thecodepapaya.cardmaxxing.ui.design.CcIcons
import dev.thecodepapaya.cardmaxxing.ui.design.CcPreviews
import dev.thecodepapaya.cardmaxxing.ui.design.ContentSwap
import dev.thecodepapaya.cardmaxxing.ui.design.PointRow
import dev.thecodepapaya.cardmaxxing.ui.design.ReadingProgress
import dev.thecodepapaya.cardmaxxing.ui.design.PreviewSurface
import dev.thecodepapaya.cardmaxxing.ui.design.PrimaryButton
import dev.thecodepapaya.cardmaxxing.ui.design.BrandMark
import dev.thecodepapaya.cardmaxxing.ui.design.GlyphRowInset
import dev.thecodepapaya.cardmaxxing.ui.design.ListRow
import dev.thecodepapaya.cardmaxxing.ui.design.HeroLabel
import dev.thecodepapaya.cardmaxxing.ui.design.ScreenScaffold
import dev.thecodepapaya.cardmaxxing.ui.design.SecondaryButton
import dev.thecodepapaya.cardmaxxing.ui.design.SkeletonLine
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
import dev.thecodepapaya.cardmaxxing.ui.common.PRIVACY_POLICY_FAILED
import dev.thecodepapaya.cardmaxxing.ui.common.PRIVACY_POLICY_LABEL
import dev.thecodepapaya.cardmaxxing.ui.common.answeredWithoutDialog
import dev.thecodepapaya.cardmaxxing.ui.common.appSettingsIntent
import dev.thecodepapaya.cardmaxxing.ui.common.findActivity
import dev.thecodepapaya.cardmaxxing.ui.common.openPrivacyPolicy
import dev.thecodepapaya.cardmaxxing.ui.source.LocalUiEnv
import dev.thecodepapaya.cardmaxxing.ui.source.envFactory
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.launch

private fun SmsPermissionState.toUi(): PermissionStatus = when (this) {
    SmsPermissionState.GRANTED -> PermissionStatus.GRANTED
    SmsPermissionState.RECEIVE_ONLY -> PermissionStatus.RECEIVE_ONLY
    SmsPermissionState.NOT_GRANTED -> PermissionStatus.NOT_GRANTED
    SmsPermissionState.PERMANENTLY_DENIED -> PermissionStatus.PERMANENTLY_DENIED
}

/** First launch: what the user gets, the SMS request, then their cards and spending turning up. */
@Composable
fun OnboardingRoute(onDone: () -> Unit) {
    val env = LocalUiEnv.current
    val vm: OnboardingViewModel = viewModel(factory = envFactory(env) { OnboardingViewModel(it) })
    val state by vm.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var asked by rememberSaveable { mutableStateOf(false) }
    var alertsAsked by rememberSaveable { mutableStateOf(false) }
    var canNotify by remember { mutableStateOf(SmsPermissions.canNotify(context)) }
    // One system request at a time: a second tap while the dialog is on its way is ignored.
    var requesting by remember { mutableStateOf(false) }
    // What was true when the request was made, to tell a dismissed dialog from "don't ask again".
    var requestedAt by rememberSaveable { mutableLongStateOf(0L) }
    var rationaleBefore by rememberSaveable { mutableStateOf(false) }

    fun refresh() {
        val activity = context.findActivity() ?: return
        vm.onPermission(SmsPermissions.state(activity, asked).toUi())
    }

    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        requesting = false
        context.findActivity()?.let { activity ->
            // A dialog closed without an answer leaves no rationale either before or after, like "don't ask again";
            // only the latter may send the user to system settings.
            asked = asked || rationaleBefore || answeredWithoutDialog(requestedAt) || SmsPermissions.shouldShowRationale(activity)
        }
        refresh()
    }
    // Asked on its own from the setup page, not together with SMS: one request at a time, each with its reason.
    val alertsLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        requesting = false
        alertsAsked = true
        canNotify = SmsPermissions.canNotify(context)
        // Android no longer shows its dialog: the tap must still lead somewhere.
        if (!granted && answeredWithoutDialog(requestedAt)) {
            context.startActivity(
                Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName),
            )
        }
    }
    LaunchedEffect(Unit) { vm.startSync() }
    // Re-check on every resume, so a permission granted in system settings (after "Open settings") is picked
    // up when the user comes back. Before the user has been asked, only GRANTED is adopted; NOT_GRANTED stays UNKNOWN.
    LifecycleResumeEffect(Unit) {
        requesting = false
        canNotify = SmsPermissions.canNotify(context)
        context.findActivity()?.let { a ->
            val current = SmsPermissions.state(a, asked)
            if (asked || current == SmsPermissionState.GRANTED) vm.onPermission(current.toUi())
        }
        onPauseOrDispose { }
    }

    OnboardingScreen(
        state = state,
        onRequestPermission = {
            if (!requesting) {
                requesting = true
                rationaleBefore = context.findActivity()?.let { SmsPermissions.shouldShowRationale(it) } == true
                requestedAt = SystemClock.elapsedRealtime()
                launcher.launch(SmsPermissions.REQUIRED)
            }
        },
        onOpenSystemSettings = {
            context.startActivity(context.appSettingsIntent())
        },
        onOpenPrivacyPolicy = { context.openPrivacyPolicy() },
        onFinish = { vm.finish(onDone) },
        onRetry = vm::retry,
        offerAlerts = !canNotify && !alertsAsked,
        onAllowAlerts = {
            if (!requesting && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                requesting = true
                requestedAt = SystemClock.elapsedRealtime()
                alertsLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        },
    )
}

/**
 * First launch as a few calm pages, each with one idea and one thing to do:
 *
 * 1. **Welcome** (intro, step 0): what the user gets, with one bank SMS turning into a payment.
 * 2. **SMS access** (intro, step 1): what allowing it gives them, the promises about their messages, the request and
 *    the way on without it. Denied and blocked land here with their notice.
 * 3. **Without SMS** (intro, step 2, only if chosen): what still works, what stays empty, how to turn it on later.
 * 4. **Setup**: their own spending counting up and their cards appearing. They can start using the app at any point.
 *    When setup settles the title changes and the page plays again (a popped check); the figure counts on from the one
 *    already shown, so the user's money never seems to drop.
 *
 * Nothing about how the app gets there (downloads, message formats, the phone's AI model) is shown.
 *
 * Pages change with motion: forward and back between intro steps slide on the shared X axis; a setup title change
 * fades through with a slight scale. Each new page's items rise in through the scaffold's entrance. A predictive back
 * gesture pulls the current step aside before it is let go.
 */
@Composable
fun OnboardingScreen(
    state: OnboardingUiState,
    onRequestPermission: () -> Unit = {},
    onOpenSystemSettings: () -> Unit = {},
    onFinish: () -> Unit = {},
    onRetry: () -> Unit = {},
    startStep: Int = STEP_WELCOME,
    offerAlerts: Boolean = false,
    onAllowAlerts: () -> Unit = {},
    onOpenPrivacyPolicy: () -> Boolean = { true },
) {
    var step by rememberSaveable { mutableIntStateOf(startStep) }
    // The example's animation plays once, not again after a rotation or a step back.
    var examplePlayed by rememberSaveable { mutableStateOf(false) }
    // The page a back gesture is pulling aside, and how far (0 to 1).
    var pulledPage by remember { mutableIntStateOf(NO_PAGE) }
    val pull = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()
    // The setup page is rebuilt when its title changes; the spending it last showed carries over.
    val shownSpend = remember { arrayOfNulls<String>(1) }
    val dispatch: (OnboardingAction) -> Unit = { a ->
        when (a) {
            OnboardingAction.RequestPermission -> {
                // The answer is shown where the request belongs.
                if (step == STEP_WITHOUT) step = STEP_ASK
                onRequestPermission()
            }
            OnboardingAction.OpenSettings -> onOpenSystemSettings()
            OnboardingAction.Finish -> onFinish()
            OnboardingAction.Retry -> onRetry()
            OnboardingAction.Next -> {
                pulledPage = NO_PAGE
                step = STEP_ASK
            }
            OnboardingAction.WithoutSms -> {
                pulledPage = NO_PAGE
                step = STEP_WITHOUT
            }
        }
    }
    OutcomeHaptics(state)
    val page = when {
        state.phase == OnboardingPhase.Setup -> Page(PAGE_SETUP, state.title, state)
        step == STEP_WITHOUT -> Page(PAGE_WITHOUT, "", state)
        // A refused permission is answered where the request was made.
        state.notice != null || step == STEP_ASK -> Page(PAGE_PRIVACY, "", state)
        else -> Page(PAGE_EXAMPLE, "", state)
    }
    val reduce = LocalReduceMotion.current
    val previousStep = when {
        page.index == PAGE_PRIVACY && state.notice == null -> STEP_WELCOME
        page.index == PAGE_WITHOUT -> STEP_ASK
        else -> null
    }
    // Previews and screenshots have no back dispatcher.
    if (LocalOnBackPressedDispatcherOwner.current != null) {
        PredictiveBackHandler(enabled = previousStep != null) { events ->
            pull.snapTo(0f)
            pulledPage = page.index
            try {
                events.collect { if (!reduce) pull.snapTo(it.progress) }
                previousStep?.let { step = it }
            } catch (e: CancellationException) {
                scope.launch { pull.animateTo(0f, Motion.snappy()) }
                throw e
            }
        }
    }
    val currentPage by rememberUpdatedState(page.index)
    // Onboarding runs outside the shell, which is what gives other screens their content colour. Without this, amounts
    // and the back arrow fall back to black.
    CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onBackground) {
        AnimatedContent(
            targetState = page,
            modifier = Modifier.fillMaxSize(),
            contentKey = { it.index to it.sub },
            transitionSpec = { if (reduce) ContentTransform(EnterTransition.None, ExitTransition.None) else pageTransition(initialState, targetState) },
            label = "onboardingPage",
        ) { p ->
            // The page that is on its way out takes no more taps.
            val act: (OnboardingAction) -> Unit = { if (p.index == currentPage) dispatch(it) }
            Box(
                Modifier.fillMaxSize().graphicsLayer {
                    if (p.index == pulledPage) {
                        val x = pull.value
                        translationX = x * size.width / 8
                        scaleX = 1f - PULL_SHRINK * x
                        scaleY = 1f - PULL_SHRINK * x
                    }
                },
            ) {
                when (p.index) {
                    PAGE_EXAMPLE -> ExamplePage(p.state, act, examplePlayed) { examplePlayed = true }
                    PAGE_PRIVACY -> PrivacyPage(p.state, act, onOpenPrivacyPolicy, onBack = if (p.state.notice == null) ({ step = STEP_WELCOME }) else null)
                    PAGE_WITHOUT -> WithoutSmsPage(p.state, act, onBack = { step = STEP_ASK })
                    else -> SetupPage(p.state, act, offerAlerts, onAllowAlerts, shownSpend)
                }
            }
        }
    }
}

private const val NO_PAGE = -1

/** How much a page shrinks when a back gesture is pulled all the way, as detail screens do in the shell. */
private const val PULL_SHRINK = 0.06f

private const val PAGE_EXAMPLE = 0
private const val PAGE_PRIVACY = 1
private const val PAGE_WITHOUT = 2
private const val PAGE_SETUP = 3

/** Where the intro is, for `startStep`. */
internal const val STEP_WELCOME = 0
internal const val STEP_ASK = 1
internal const val STEP_WITHOUT = 2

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
    val forward = to.index > from.index
    return sharedAxisIn(forward).togetherWith(sharedAxisOut(forward))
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
private fun ExamplePage(state: OnboardingUiState, dispatch: (OnboardingAction) -> Unit, played: Boolean, onPlayed: () -> Unit) {
    ScreenScaffold(
        title = state.title,
        subtitle = state.subtitle,
        bottomBar = { BottomActions(OnboardingPresenter.next, true, null, dispatch) },
        eyebrow = {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                BrandMark(height = Sizes.icon - Spacing.xxs)
                Spacer(Modifier.width(Spacing.sm))
                Text("CardMaxxing", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurface)
            }
        },
    ) {
        item(key = "example", contentType = "example") {
            // The one idea of the page sits in the middle of the space between the title and the button, not
            // pinned under the title with an empty half-screen below it. On short screens and at large font sizes
            // there is no spare space to share out, so it takes its own height and the page scrolls.
            val screenHeight = LocalConfiguration.current.screenHeightDp
            val roomy = screenHeight >= ROOMY_HEIGHT_DP && LocalDensity.current.fontScale <= LARGE_FONT
            val minHeight = if (roomy) (screenHeight * HERO_SHARE).dp else 0.dp
            Column(Modifier.animateItem().heightIn(min = minHeight), verticalArrangement = Arrangement.Center) {
                SmsTransform(
                    OnboardingPresenter.example,
                    OnboardingPresenter.EXAMPLE_CAPTION,
                    Modifier.gutter().padding(vertical = Spacing.lg),
                    played = played,
                    onPlayed = onPlayed,
                )
            }
        }
    }
}

/** Share of the window height the example page's hero area takes at least. */
private const val HERO_SHARE = 0.56f

private const val ROOMY_HEIGHT_DP = 640

/** Above this font scale layouts stop spending space on centring and indents. */
private const val LARGE_FONT = 1.3f

@Composable
private fun PrivacyPage(
    state: OnboardingUiState,
    dispatch: (OnboardingAction) -> Unit,
    onOpenPrivacyPolicy: () -> Boolean,
    onBack: (() -> Unit)?,
) {
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    ScreenScaffold(
        title = OnboardingPresenter.ASK_TITLE,
        subtitle = OnboardingPresenter.ASK_SUBTITLE,
        onBack = onBack,
        bottomBar = { BottomActions(state.primary, state.primaryEmphasis, state.secondary, dispatch) },
        snackbarHostState = snackbar,
    ) {
        noticeItem(state, dispatch)
        item(key = "privacy", contentType = "group") {
            CardGroup(
                OnboardingPresenter.privacyPoints,
                Modifier.animateItem().gutter().padding(top = Spacing.sm),
                dividerInset = TileRowInset,
            ) { p -> PointRow(p.icon.vector(), p.title, p.body) }
        }
        // After a refusal the notice above has the word; the page keeps to one screen.
        if (state.notice == null) {
            item(key = "permission-note", contentType = "footnote") {
                Footnote(CcIcons.Info, OnboardingPresenter.PERMISSION_NOTE, Modifier.animateItem())
            }
        }
        // Always beside the request, also after a refusal.
        item(key = "privacy-policy", contentType = "link") {
            // The label lines up with what is above it: the footnote's text, or the icon tiles in the card.
            val labelStart = if (state.notice == null) Spacing.xs + Sizes.iconSmall + Spacing.sm else Spacing.lg
            TextAction(
                PRIVACY_POLICY_LABEL,
                {
                    if (!onOpenPrivacyPolicy()) {
                        scope.launch {
                            snackbar.currentSnackbarData?.dismiss()
                            snackbar.showSnackbar(PRIVACY_POLICY_FAILED)
                        }
                    }
                },
                Modifier.animateItem().gutter().padding(start = labelStart - Spacing.md),
            )
        }
    }
}

/** After "Continue without SMS": an honest picture of the app without it, and the way back. */
@Composable
private fun WithoutSmsPage(state: OnboardingUiState, dispatch: (OnboardingAction) -> Unit, onBack: () -> Unit) {
    ScreenScaffold(
        title = OnboardingPresenter.WITHOUT_TITLE,
        subtitle = OnboardingPresenter.WITHOUT_SUBTITLE,
        onBack = onBack,
        // [state.primary] is "Allow SMS access", or "Open settings" once Android has stopped asking.
        bottomBar = { BottomActions(OnboardingPresenter.openApp, true, state.primary, dispatch) },
    ) {
        item(key = "without", contentType = "group") {
            CardGroup(
                OnboardingPresenter.withoutPoints,
                Modifier.animateItem().gutter().padding(top = Spacing.sm),
                dividerInset = TileRowInset,
            ) { p -> PointRow(p.icon.vector(), p.title, p.body, tone = Tone.Neutral) }
        }
    }
}

@Composable
private fun SetupPage(
    state: OnboardingUiState,
    dispatch: (OnboardingAction) -> Unit,
    offerAlerts: Boolean,
    onAllowAlerts: () -> Unit,
    shownSpend: Array<String?>,
) {
    ScreenScaffold(
        title = state.title,
        subtitle = state.subtitle,
        bottomBar = { BottomActions(state.primary, state.primaryEmphasis, state.secondary, dispatch) },
    ) {
        noticeItem(state, dispatch)
        if (state.inbox.kind == InboxKind.Loading) {
            // One skeleton for the whole page, keyed "loading": when progress arrives the scaffold reopens its
            // entrance, so the figure counts up as the content rises in.
            item(key = "loading", contentType = "loading") { SetupSkeleton(Modifier.animateItem()) }
        } else {
            val inbox = state.inbox
            if (inbox.amount != null) {
                item(key = "spend", contentType = "spend") { SpendHero(inbox, inbox.amount, shownSpend, Modifier.animateItem().gutter()) }
            } else {
                item(key = "inbox-${inbox.kind}", contentType = "inbox-status") { InboxStatusCard(inbox, dispatch, Modifier.animateItem().gutter()) }
            }
            if (state.cards.isNotEmpty()) {
                sectionHeader("cards", OnboardingPresenter.CARDS_LABEL)
                item(key = "cards", contentType = "group") { FoundCards(state.cards, state.moreCards, Modifier.animateItem().gutter().padding(top = Spacing.sm)) }
            }
            if (offerAlerts) {
                item(key = "alerts", contentType = "alerts") { AlertsCard(onAllowAlerts, Modifier.animateItem().gutter().padding(top = Spacing.lg)) }
            }
            item(key = "footer", contentType = "footnote") { Footnote(CcIcons.Lock, OnboardingPresenter.FOOTER, Modifier.animateItem()) }
        }
    }
}

private fun LazyListScope.noticeItem(state: OnboardingUiState, dispatch: (OnboardingAction) -> Unit) {
    state.notice?.let { n ->
        item(key = "notice", contentType = "notice") {
            Banner(
                body = n.body,
                modifier = Modifier.animateItem().gutter().padding(bottom = Spacing.md),
                title = n.title,
                tone = n.tone,
                actionLabel = n.action?.label,
                onAction = n.action?.let { a -> { dispatch(a.action) } },
            )
        }
    }
}

// ----- Setup pieces ---------------------------------------------------------------------------------------------------

/**
 * The user's own spending as the page's hero, straight on the canvas: which month, the amount in hero type (counts from
 * the old value to the new one as more is found; counts up from zero only the first time any is [shown]), and the cards
 * and accounts it came from. A thin bar under it says how far reading is while more may turn up; a check by the label says everything is in.
 */
@Composable
private fun SpendHero(inbox: InboxUi, amount: String, shown: Array<String?>, modifier: Modifier = Modifier) {
    val done = inbox.kind == InboxKind.Done
    // On a rebuilt page the figure starts as the last one shown and only then moves on to the new one.
    val before = remember { shown[0] }
    var figure by remember { mutableStateOf(before ?: amount) }
    LaunchedEffect(amount) {
        figure = amount
        shown[0] = amount
    }
    Column(modifier.fillMaxWidth().padding(top = Spacing.sm).semantics(mergeDescendants = true) {}) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            HeroLabel(inbox.label.orEmpty(), Modifier.weight(1f))
            if (done) StatusGlyph(StepStatus.Done, Modifier.popIn())
        }
        Spacer(Modifier.height(Spacing.sm))
        AnimatedMoneyText(figure, style = CcTheme.numbers.hero, countUp = before == null)
        inbox.caption?.let { Text(it, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        inbox.body?.let {
            Spacer(Modifier.height(Spacing.xs))
            Text(it, style = MaterialTheme.typography.bodyMedium, color = CcTheme.colors.inkFaint)
        }
        if (!done) ReadingProgress(inbox.reading, Modifier.padding(top = Spacing.md))
        Spacer(Modifier.height(Spacing.sm))
    }
}

/** When there is no figure to show: nothing found yet, no past payments, stopped, or older messages not allowed. */
@Composable
private fun InboxStatusCard(inbox: InboxUi, dispatch: (OnboardingAction) -> Unit, modifier: Modifier = Modifier) {
    CcCard(modifier.semantics(mergeDescendants = inbox.action == null) {}, contentPadding = PaddingValues(Spacing.lg), spacing = 0.dp) {
        inbox.title?.let {
            Text(it, Modifier.fillMaxWidth().semantics { heading() }, style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onSurface)
        }
        inbox.body?.let {
            Spacer(Modifier.height(Spacing.xs))
            Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        // The text above already says how long it may take; the line keeps its place.
        if (inbox.busy) ReadingProgress(inbox.reading, Modifier.padding(top = Spacing.lg), waiting = "")
        inbox.action?.let { a ->
            Spacer(Modifier.height(Spacing.lg))
            SecondaryButton(a.label, { dispatch(a.action) }, Modifier.fillMaxWidth(), icon = if (a.action == OnboardingAction.Retry) CcIcons.Refresh else null)
        }
    }
}

/** The cards found so far, each with the face it keeps everywhere in the app. */
@Composable
private fun FoundCards(cards: List<FoundCard>, more: String?, modifier: Modifier = Modifier) {
    Column(modifier.fillMaxWidth()) {
        CardGroup(cards, dividerInset = GlyphRowInset) { c ->
            ListRow(c.name, leading = { CardGlyph(c.last4, c.id) })
        }
        more?.let {
            Text(it, Modifier.padding(top = Spacing.sm, start = Spacing.xs), style = MaterialTheme.typography.bodySmall, color = CcTheme.colors.inkFaint)
        }
    }
}

/** The optional notification request, with its reason. Gone once answered. */
@Composable
private fun AlertsCard(onAllow: () -> Unit, modifier: Modifier = Modifier) {
    CcCard(modifier, contentPadding = PaddingValues(bottom = Spacing.sm), spacing = 0.dp) {
        PointRow(CcIcons.Cards, OnboardingPresenter.ALERTS_TITLE, OnboardingPresenter.ALERTS_BODY)
        // The label lines up with the text above, past the icon tile; at large font sizes it needs the whole width.
        val indent = if (LocalDensity.current.fontScale > LARGE_FONT) Spacing.xs else TileRowInset - Spacing.md
        TextAction(OnboardingPresenter.ALERTS_ACTION, onAllow, Modifier.padding(start = indent))
    }
}

/** Shapes of the setup page while its progress is not known: the hero figure, then the cards. */
@Composable
private fun SetupSkeleton(modifier: Modifier = Modifier) {
    // The same line boxes as [SpendHero], so nothing moves when the figure arrives.
    val figure = with(LocalDensity.current) { CcTheme.numbers.hero.lineHeight.toDp() }
    Column(modifier.fillMaxWidth().clearAndSetSemantics { contentDescription = "Loading" }) {
        Column(Modifier.gutter().padding(top = Spacing.sm)) {
            Box(Modifier.height(24.dp), contentAlignment = Alignment.CenterStart) { SkeletonLine(0.3f, height = 14.dp) }
            Spacer(Modifier.height(Spacing.sm))
            Box(Modifier.height(figure), contentAlignment = Alignment.CenterStart) { SkeletonLine(0.42f, height = 44.dp) }
            Box(Modifier.height(24.dp), contentAlignment = Alignment.CenterStart) { SkeletonLine(0.55f, height = 14.dp) }
        }
        Spacer(Modifier.height(Spacing.xxl + Spacing.lg))
        CardGroup(listOf(0, 1), Modifier.gutter(), dividerInset = GlyphRowInset) { SkeletonCardRow() }
    }
}

@Composable
private fun SkeletonCardRow() {
    Row(Modifier.fillMaxWidth().padding(horizontal = Spacing.lg, vertical = Spacing.md), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(width = Sizes.cardGlyph, height = 30.dp).skeleton())
        Spacer(Modifier.width(Spacing.md))
        SkeletonLine(0.6f, height = 14.dp)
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
 * The sticky actions. The primary button cross-fades when its label or weight changes ("Start now" →
 * "See my spending"); a secondary text action sits under it.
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
    PointIcon.Shield -> CcIcons.Shield
    PointIcon.Cards -> CcIcons.Cards
    PointIcon.Spend -> CcIcons.Spend
    PointIcon.Settings -> CcIcons.Settings
}

@CcPreviews
@Composable
private fun OnboardingIntroPreview() {
    PreviewSurface { OnboardingScreen(OnboardingSamples.intro) }
}

@CcPreviews
@Composable
private fun OnboardingPrivacyPreview() {
    PreviewSurface { OnboardingScreen(OnboardingSamples.intro, startStep = STEP_ASK) }
}

@CcPreviews
@Composable
private fun OnboardingSetupPreview() {
    PreviewSurface { OnboardingScreen(OnboardingSamples.running) }
}
