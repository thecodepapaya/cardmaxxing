package dev.thecodepapaya.cardmaxxing.ui.settings

import dev.thecodepapaya.cardmaxxing.theme.TileShape
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings as AndroidSettings
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.core.app.NotificationManagerCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.thecodepapaya.cardmaxxing.BuildConfig
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentId
import dev.thecodepapaya.cardmaxxing.core.ports.LlmAvailability
import dev.thecodepapaya.cardmaxxing.shell.LocalShellNavigator
import dev.thecodepapaya.cardmaxxing.shell.TopLevelDestination
import dev.thecodepapaya.cardmaxxing.sms.SmsPermissions
import dev.thecodepapaya.cardmaxxing.theme.CcTheme
import dev.thecodepapaya.cardmaxxing.theme.LocalThemeController
import dev.thecodepapaya.cardmaxxing.theme.Motion
import dev.thecodepapaya.cardmaxxing.theme.Radii
import dev.thecodepapaya.cardmaxxing.theme.Sizes
import dev.thecodepapaya.cardmaxxing.theme.Spacing
import dev.thecodepapaya.cardmaxxing.theme.ThemeController
import dev.thecodepapaya.cardmaxxing.theme.ThemeMode
import dev.thecodepapaya.cardmaxxing.ui.common.isOnline
import dev.thecodepapaya.cardmaxxing.ui.common.PRIVACY_POLICY_FAILED
import dev.thecodepapaya.cardmaxxing.ui.common.PRIVACY_POLICY_LABEL
import dev.thecodepapaya.cardmaxxing.ui.common.openPrivacyPolicy
import dev.thecodepapaya.cardmaxxing.ui.design.ActionRow
import dev.thecodepapaya.cardmaxxing.ui.design.AnimatedReveal
import dev.thecodepapaya.cardmaxxing.ui.design.CardGlyph
import dev.thecodepapaya.cardmaxxing.ui.design.CardGroup
import dev.thecodepapaya.cardmaxxing.ui.design.CcBottomSheet
import dev.thecodepapaya.cardmaxxing.ui.design.CcCard
import dev.thecodepapaya.cardmaxxing.ui.design.DisclosureRow
import dev.thecodepapaya.cardmaxxing.ui.design.CcIcons
import dev.thecodepapaya.cardmaxxing.ui.design.ContentSwap
import dev.thecodepapaya.cardmaxxing.ui.design.GlyphRowInset
import dev.thecodepapaya.cardmaxxing.ui.design.Hairline
import dev.thecodepapaya.cardmaxxing.ui.design.IconTile
import dev.thecodepapaya.cardmaxxing.ui.design.InlineEmpty
import dev.thecodepapaya.cardmaxxing.ui.design.KeyValueRow
import dev.thecodepapaya.cardmaxxing.ui.design.ListRow
import dev.thecodepapaya.cardmaxxing.ui.design.LocalEntrance
import dev.thecodepapaya.cardmaxxing.ui.design.LocalSheetClose
import dev.thecodepapaya.cardmaxxing.ui.design.NoteRow
import dev.thecodepapaya.cardmaxxing.ui.design.PreviewSurface
import dev.thecodepapaya.cardmaxxing.ui.design.PrimaryButton
import dev.thecodepapaya.cardmaxxing.ui.design.ProgressBar
import dev.thecodepapaya.cardmaxxing.ui.design.RowPadding
import dev.thecodepapaya.cardmaxxing.ui.design.ScreenScaffold
import dev.thecodepapaya.cardmaxxing.ui.design.SecondaryButton
import dev.thecodepapaya.cardmaxxing.ui.design.SectionTitle
import dev.thecodepapaya.cardmaxxing.ui.design.BrandMark
import dev.thecodepapaya.cardmaxxing.ui.design.SegmentedControl
import dev.thecodepapaya.cardmaxxing.ui.design.SheetContent
import dev.thecodepapaya.cardmaxxing.ui.design.SkeletonLine
import dev.thecodepapaya.cardmaxxing.ui.design.ErrorState
import dev.thecodepapaya.cardmaxxing.ui.design.TileRowInset
import dev.thecodepapaya.cardmaxxing.ui.design.Tone
import dev.thecodepapaya.cardmaxxing.ui.design.entrance
import dev.thecodepapaya.cardmaxxing.ui.design.gap
import dev.thecodepapaya.cardmaxxing.ui.design.gutter
import dev.thecodepapaya.cardmaxxing.ui.design.rememberHaptics
import dev.thecodepapaya.cardmaxxing.ui.design.rememberSingleTap
import dev.thecodepapaya.cardmaxxing.ui.design.sectionHeader
import dev.thecodepapaya.cardmaxxing.ui.design.skeleton
import dev.thecodepapaya.cardmaxxing.ui.source.LocalUiEnv
import dev.thecodepapaya.cardmaxxing.ui.source.envFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * [onOpenReview] opens the messages the app could not read. [onBack] shows a back button; left null, one is shown only
 * when Settings is not a bottom-bar tab, using the shell's own back.
 */
@Composable
fun SettingsRoute(onOpenReview: () -> Unit = {}, onBack: (() -> Unit)? = null) {
    val env = LocalUiEnv.current
    val vm: SettingsViewModel = viewModel(factory = envFactory(env) { SettingsViewModel(it) })
    val state by vm.state.collectAsStateWithLifecycle()
    val nav = LocalShellNavigator.current
    val context = LocalContext.current
    val saveFailed by vm.saveFailed.collectAsStateWithLifecycle()
    // Read at once, so no row pops in after the first frame.
    var access by remember { mutableStateOf(phoneAccess(context)) }
    // Read again on every return, because the user changes these in Android's own settings.
    LifecycleResumeEffect(context) {
        access = phoneAccess(context)
        onPauseOrDispose {}
    }
    SettingsScreen(
        state = state.copy(access = access),
        onAdvanced = vm::setAdvanced,
        onOverride = vm::setOverride,
        onPayBy = vm::setPayBy,
        onSyncNow = vm::syncNow,
        onRefreshLlm = vm::refreshLlm,
        onOpenReview = onOpenReview,
        onOpenAppPermissions = { context.openAppPermissions() },
        onOpenNotifications = { context.openNotificationSettings() },
        onOpenPrivacyPolicy = { context.openPrivacyPolicy() },
        onBack = onBack ?: if (TopLevelDestination.SETTINGS.inBottomBar) null else nav.back,
        saveFailed = saveFailed,
        onSaveFailureShown = vm::saveFailureShown,
        onVersionTap = if (BuildConfig.DEBUG) vm::versionTapped else null,
        onRetry = vm::retry,
    )
}

private fun phoneAccess(context: Context) = PhoneAccess(
    sms = when {
        !SmsPermissions.canReceive(context) -> PhoneAccess.SmsAccess.Off
        !SmsPermissions.canReadInbox(context) -> PhoneAccess.SmsAccess.NewOnly
        else -> PhoneAccess.SmsAccess.On
    },
    notifications = NotificationManagerCompat.from(context).areNotificationsEnabled(),
)

/**
 * This app's page in Android's settings, where SMS access is turned on or off; Android's settings home on a phone
 * without that page. False when neither could be opened.
 */
private fun Context.openAppPermissions(): Boolean = tryStart(
    Intent(AndroidSettings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)),
) || tryStart(Intent(AndroidSettings.ACTION_SETTINGS))

/** This app's notification settings; [openAppPermissions] on phones that do not have that screen. */
private fun Context.openNotificationSettings(): Boolean = tryStart(
    Intent(AndroidSettings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(AndroidSettings.EXTRA_APP_PACKAGE, packageName),
) || openAppPermissions()

private fun Context.tryStart(intent: Intent): Boolean = try {
    startActivity(intent)
    true
} catch (_: ActivityNotFoundException) {
    false
} catch (_: SecurityException) {
    false
}

/** Time for a finished check's error, if any, to reach the screen before the result is announced. */
private const val SyncResultSettleMillis = 150L

/** Parses the bill-date field: a day 1..31, or blank for "use the estimate". Anything else is invalid (Result.failure). */
fun parseOverride(text: String): Result<Int?> {
    val t = text.trim()
    if (t.isEmpty()) return Result.success(null)
    val n = t.toIntOrNull() ?: return Result.failure(IllegalArgumentException("Enter a date from 1 to 31"))
    return if (n in 1..31) Result.success(n) else Result.failure(IllegalArgumentException("Enter a date from 1 to 31"))
}

/**
 * Settings (ui-design.md "Settings"): the things a cardholder would change, in the order they matter. Your messages
 * (SMS access, what could not be read, the privacy promise), Bill dates, Notifications, Appearance, About. About
 * is the one quiet place for the version, the check for new card details, the privacy policy and the licences. In debug builds seven taps
 * on the version ([onVersionTap], true on the tap that turned it on) add a diagnostics group at the very bottom (cycle
 * confidence, D23, versions, the on-device model); users never see it.
 */
@Composable
fun SettingsScreen(
    state: SettingsUiState,
    onAdvanced: (Boolean) -> Unit = {},
    onOverride: (InstrumentId, Int?) -> Unit = { _, _ -> },
    /** "Pay by" from the bill date sheet: a day of the month, or null to clear it. */
    onPayBy: (InstrumentId, Int?) -> Unit = { _, _ -> },
    onSyncNow: () -> Unit = {},
    onRefreshLlm: () -> Unit = {},
    onOpenReview: () -> Unit = {},
    modifier: Modifier = Modifier,
    theme: ThemeController = LocalThemeController.current,
    onOpenAppPermissions: () -> Boolean = { true },
    onOpenNotifications: () -> Boolean = { true },
    onOpenPrivacyPolicy: () -> Boolean = { true },
    onBack: (() -> Unit)? = null,
    saveFailed: Boolean = false,
    onSaveFailureShown: () -> Unit = {},
    onVersionTap: (() -> Boolean)? = null,
    onRetry: () -> Unit = {},
) {
    var editingId by rememberSaveable { mutableStateOf<String?>(null) }
    var showLicences by rememberSaveable { mutableStateOf(false) }
    val haptics = rememberHaptics()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    fun say(text: String) {
        scope.launch {
            snackbar.currentSnackbarData?.dismiss()
            snackbar.showSnackbar(text)
        }
    }
    val openSettings: (() -> Boolean) -> Unit = { open -> if (!open()) say("Couldn't open your phone's settings.") }

    // A check the user asked for says how it ended; checks the app starts by itself stay quiet.
    var checkRequested by rememberSaveable { mutableStateOf(false) }
    val syncRunning = state.sync?.running
    val latestSync by rememberUpdatedState(state.sync)
    val wasRunning = remember { booleanArrayOf(false) }
    LaunchedEffect(syncRunning) {
        if (syncRunning == null) return@LaunchedEffect
        val finished = wasRunning[0] && !syncRunning
        wasRunning[0] = syncRunning
        if (finished && checkRequested) {
            // The error can arrive just after the running flag drops.
            delay(SyncResultSettleMillis)
            checkRequested = false
            if (latestSync?.health == SyncHealth.Failed) {
                haptics.reject()
                say("Couldn't check for updates. Check your internet and try again.")
            } else {
                haptics.confirm()
                say("Finished checking for updates.")
            }
        }
    }
    val checkForUpdates = {
        checkRequested = true
        if (!context.isOnline()) {
            haptics.reject()
            say("You're offline. We'll check when you're connected.")
        }
        onSyncNow()
    }
    LaunchedEffect(saveFailed) {
        if (saveFailed) {
            haptics.reject()
            onSaveFailureShown()
            say("Couldn't save the date. Try again.")
        }
    }

    ScreenScaffold(title = "Settings", onBack = onBack, modifier = modifier, snackbarHostState = snackbar) {
        if (state.loading) {
            item(key = "loading", contentType = "loading") { SettingsSkeleton(Modifier.animateItem()) }
            return@ScreenScaffold
        }
        if (state.error) {
            item(key = "error", contentType = "error") {
                ErrorState(
                    title = "Couldn't open your settings",
                    body = "Give it another try.",
                    onRetry = onRetry,
                    modifier = Modifier.animateItem().padding(top = Spacing.xxl),
                )
            }
            return@ScreenScaffold
        }

        sectionHeader("privacy", "Your messages")
        item(key = "privacy", contentType = "card") {
            MessagesCard(state.reviewCount, state.missedCount, state.access?.sms, onOpenReview, { openSettings(onOpenAppPermissions) }, Modifier.animateItem().gutter())
        }

        sectionHeader("cards", "Bill dates")
        item(key = "cards", contentType = "card") {
            CardsCard(state.cycles, onEdit = { editingId = it.instrumentId.value }, Modifier.animateItem().gutter())
        }

        state.access?.let { access ->
            sectionHeader("notifications", "Notifications")
            item(key = "notifications", contentType = "card") {
                NotificationsCard(access.notifications, { openSettings(onOpenNotifications) }, Modifier.animateItem().gutter())
            }
        }

        sectionHeader("appearance", "Appearance")
        item(key = "appearance", contentType = "card") { AppearanceCard(theme, Modifier.animateItem().gutter()) }

        sectionHeader("about", "About")
        item(key = "about", contentType = "card") {
            AboutCard(
                state.about, state.sync, checkForUpdates,
                onPrivacyPolicy = { if (!onOpenPrivacyPolicy()) say(PRIVACY_POLICY_FAILED) },
                onLicences = { showLicences = true },
                modifier = Modifier.animateItem().gutter(),
                onVersionTap = onVersionTap?.let { tap -> { if (tap()) say("Diagnostics on") } },
            )
        }

        if (state.showDiagnostics) {
            gap("diagnostics", Spacing.xl)
            item(key = "advanced", contentType = "advanced") {
                AdvancedSection(state, onAdvanced, onRefreshLlm, Modifier.animateItem())
            }
        }
    }

    // Both sheets stay composed and are opened by state, so they slide away after their own actions too.
    CcBottomSheet(
        item = editingId?.let { id -> state.cycles.firstOrNull { it.instrumentId.value == id } },
        onDismiss = { editingId = null },
    ) { row ->
        val save: (Int?) -> Unit = { day ->
            onOverride(row.instrumentId, day)
            haptics.confirm()
            editingId = null
        }
        StatementDaySheet(row = row, onSave = save, onUseEstimate = { save(null) }, onPayBy = { onPayBy(row.instrumentId, it) })
    }
    CcBottomSheet(visible = showLicences, onDismiss = { showLicences = false }) { LicencesSheet(SettingsPresenter.licences) }
}

// ----- Groups ----------------------------------------------------------------------------------------------------------

/** Theme: Dark (default), Light, System. The control's pill slides; the whole app cross-fades (ThemeCrossfade). */
@Composable
private fun AppearanceCard(theme: ThemeController, modifier: Modifier = Modifier) {
    val modes = ThemeMode.entries
    CcCard(modifier) {
        Text("Theme", style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface)
        SegmentedControl(
            options = modes.map { if (it == ThemeMode.System) "System" else it.label },
            selectedIndex = modes.indexOf(theme.mode),
            onSelect = { theme.setMode(modes[it]) },
        )
    }
}

/** SMS access, messages the app could not read, and the promise about what leaves the phone. */
@Composable
private fun MessagesCard(
    reviewCount: Int,
    missedCount: Int,
    sms: PhoneAccess.SmsAccess?,
    onOpenReview: () -> Unit,
    onOpenAppPermissions: () -> Unit,
    modifier: Modifier = Modifier,
) {
    CcCard(modifier, contentPadding = PaddingValues(vertical = Spacing.xs), spacing = 0.dp) {
        if (sms != null) {
            ListRow(
                headline = "SMS access",
                supporting = SettingsPresenter.smsAccessLine(sms),
                leading = { IconTile(CcIcons.Message, tone = if (sms == PhoneAccess.SmsAccess.Off) Tone.Warning else Tone.Neutral) },
                showChevron = true,
                onClick = onOpenAppPermissions,
                onClickLabel = "Open your phone's settings for this app",
            )
            Hairline(Modifier.padding(start = TileRowInset, end = Spacing.lg))
        }
        ListRow(
            headline = "Messages we couldn't read",
            supporting = reviewSupporting(reviewCount),
            leading = { IconTile(CcIcons.Review) },
            showChevron = true,
            onClick = onOpenReview,
            onClickLabel = "See these messages",
        )
        Hairline(Modifier.padding(start = TileRowInset, end = Spacing.lg))
        if (missedCount > 0) {
            NoteRow(
                title = SettingsPresenter.missedTitle(missedCount),
                body = SettingsPresenter.missedBody(missedCount),
                leading = { IconTile(CcIcons.Message) },
            )
            Hairline(Modifier.padding(start = TileRowInset, end = Spacing.lg))
        }
        NoteRow(
            title = "Your messages stay on this phone",
            body = "Unless you choose to send us a copy of one, with your personal details hidden.",
            leading = { IconTile(CcIcons.Lock) },
        )
    }
}

/** The count is only information: nothing breaks if the user never looks. */
internal fun reviewSupporting(count: Int): String = if (count == 0) "None waiting" else "$count waiting"

/** Whether the app may notify; the switch itself is in Android's settings. */
@Composable
private fun NotificationsCard(on: Boolean, onOpen: () -> Unit, modifier: Modifier = Modifier) {
    CcCard(modifier, contentPadding = PaddingValues(vertical = Spacing.xs), spacing = 0.dp) {
        ListRow(
            headline = "New cards",
            supporting = SettingsPresenter.notificationsLine(on),
            leading = { IconTile(CcIcons.Cards) },
            showChevron = true,
            onClick = onOpen,
            onClickLabel = "Open notification settings",
        )
    }
}

/**
 * One row that checks for new card details (names, benefits, lounges) and says when that was last done. It cross-fades
 * when its words change and shows a spinner while it runs; the screen announces how a requested check ended.
 */
@Composable
private fun UpdateRow(sync: SyncRow, onSyncNow: () -> Unit) {
    val haptics = rememberHaptics()
    val check = rememberSingleTap("sync") { haptics.tap(); onSyncNow() }
    // Swap on the whole row, and draw from the swapped value, so icon, words and spinner change together.
    ContentSwap(sync, label = "syncStatus") { shown ->
        val tone = if (shown.health == SyncHealth.Failed || shown.health == SyncHealth.NoCatalog) Tone.Warning else Tone.Neutral
        ListRow(
            headline = shown.headline,
            supporting = shown.detail,
            leading = { IconTile(CcIcons.Refresh, tone = tone) },
            showChevron = false,
            onClick = check,
            onClickLabel = "Check for updates",
            loading = shown.running,
        )
    }
}

/** Each credit card's bill date, in words; tap to set it. Estimates say so; confidence figures stay in diagnostics. */
@Composable
private fun CardsCard(cycles: List<CycleRow>, onEdit: (CycleRow) -> Unit, modifier: Modifier = Modifier) {
    Column(modifier) {
        if (cycles.isEmpty()) {
            InlineEmpty("Your credit cards show here once you add them or we find them in your bank SMS.")
            return@Column
        }
        CardGroup(cycles, dividerInset = GlyphRowInset) { c ->
            ListRow(
                headline = c.glyphName,
                supporting = c.summary,
                caption = c.datesLine,
                leading = { CardGlyph(c.last4, c.instrumentId) },
                showChevron = true,
                onClick = { onEdit(c) },
                onClickLabel = "Set bill date",
            )
        }
        Text(
            "Worked out from your bank SMS. Tap a card to correct it.",
            Modifier.padding(start = Spacing.lg, end = Spacing.lg, top = Spacing.sm),
            style = MaterialTheme.typography.bodySmall,
            color = CcTheme.colors.inkFaint,
        )
    }
}

/**
 * Diagnostics, in debug builds only: the disclosure and what it reveals. The body springs open ([AnimatedReveal]); opening also reopens the
 * screen's entrance burst, so the revealed sections rise in, staggered, and the confidence bars fill from empty.
 */
@Composable
private fun AdvancedSection(state: SettingsUiState, onAdvanced: (Boolean) -> Unit, onRefreshLlm: () -> Unit, modifier: Modifier = Modifier) {
    val entrance = LocalEntrance.current
    Column(modifier.fillMaxWidth()) {
        CcCard(Modifier.gutter(), contentPadding = PaddingValues(vertical = Spacing.xs), spacing = 0.dp) {
            DisclosureRow(
                label = "Diagnostics",
                supporting = "Debug builds only",
                expanded = state.showAdvanced,
                onToggle = {
                    if (!state.showAdvanced) entrance?.reopen()
                    onAdvanced(!state.showAdvanced)
                },
                expandLabel = "Show diagnostics",
                collapseLabel = "Hide diagnostics",
                contentPadding = RowPadding,
                shape = RectangleShape,
            )
        }
        AnimatedReveal(state.showAdvanced, joinEntrance = true) {
            Column {
                ConfidenceSection(state.cycles, Modifier.entrance())
                state.sync?.let { sync ->
                    Column(Modifier.entrance()) {
                        SectionTitle("Sync versions")
                        CcCard(Modifier.gutter()) {
                            KeyValueRow("SMS formats", sync.templates)
                            KeyValueRow("Card catalog", sync.catalog)
                        }
                    }
                }
                Column(Modifier.entrance()) {
                    SectionTitle("On-device model")
                    LlmCard(state.llmRow, onRefreshLlm, Modifier.gutter())
                }
            }
        }
    }
}

/** How sure the estimator is of each statement day (D23: the only place this appears). */
@Composable
private fun ConfidenceSection(cycles: List<CycleRow>, modifier: Modifier = Modifier) {
    Column(modifier) {
        SectionTitle("Billing-cycle confidence")
        Text(
            "How sure the app is of each bill date.",
            Modifier.gutter().padding(bottom = Spacing.md),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (cycles.isEmpty()) {
            InlineEmpty("Appears after a bill SMS.", Modifier.gutter())
        } else {
            CardGroup(cycles, Modifier.gutter(), dividerInset = GlyphRowInset) { ConfidenceRow(it) }
        }
    }
}

@Composable
private fun ConfidenceRow(c: CycleRow) {
    val showFigure = c.confidenceLevel in setOf(ConfidenceLevel.High, ConfidenceLevel.Medium, ConfidenceLevel.Low)
    val tone = when (c.confidenceLevel) {
        ConfidenceLevel.High -> Tone.Positive
        ConfidenceLevel.Medium -> Tone.Accent
        else -> Tone.Warning
    }
    Column(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}.heightIn(min = Sizes.rowTwoLine).padding(RowPadding)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            CardGlyph(c.last4, c.instrumentId)
            Spacer(Modifier.width(Spacing.md))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(c.glyphName, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface, maxLines = 2)
                Text(c.confidenceLabel, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (showFigure) {
                Spacer(Modifier.width(Spacing.md))
                Text(
                    c.confidence,
                    style = CcTheme.numbers.row,
                    color = if (c.confidenceLevel == ConfidenceLevel.Low) CcTheme.colors.warning else MaterialTheme.colorScheme.onSurface,
                    softWrap = false,
                )
            }
        }
        Column(Modifier.padding(start = Sizes.cardGlyph + Spacing.md, top = Spacing.sm), verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
            if (showFigure) ProgressBar(c.confidenceFraction, tone = tone, segmented = true)
            Text(c.evidenceLine, style = MaterialTheme.typography.bodySmall, color = CcTheme.colors.inkFaint)
        }
    }
}

@Composable
private fun LlmCard(llm: LlmRow, onRefresh: () -> Unit, modifier: Modifier = Modifier) {
    CcCard(modifier, contentPadding = PaddingValues(vertical = Spacing.xs), spacing = 0.dp) {
        ContentSwap(llm, label = "llmStatus") { shown ->
            val shownTone = if (shown.availability == LlmAvailability.AVAILABLE) Tone.Positive else Tone.Neutral
            NoteRow(title = shown.headline, body = shown.detail, leading = { IconTile(CcIcons.Sparkle, tone = shownTone) })
        }
        Hairline(Modifier.padding(start = TileRowInset, end = Spacing.lg))
        ContentSwap(llm.availability == null, label = "llmAction") { busy ->
            ActionRow("Check again", CcIcons.Refresh, onRefresh, busy = busy, busyLabel = "Checking…")
        }
    }
}

/** App name and version, the check for new card details, the privacy policy and the open-source licences. */
@Composable
private fun AboutCard(
    about: AboutRow,
    sync: SyncRow?,
    onSyncNow: () -> Unit,
    onPrivacyPolicy: () -> Unit,
    onLicences: () -> Unit,
    modifier: Modifier = Modifier,
    onVersionTap: (() -> Unit)? = null,
) {
    CcCard(modifier, contentPadding = PaddingValues(vertical = Spacing.xs), spacing = 0.dp) {
        ListRow(
            headline = about.appName,
            supporting = about.version,
            // The brand mark (D79) in the leading tile's place, the same width so the text lines up.
            leading = { Box(Modifier.size(Sizes.leading), contentAlignment = Alignment.Center) { BrandMark(height = 22.dp) } },
            showChevron = false,
            onClick = onVersionTap,
        )
        Hairline(Modifier.padding(start = TileRowInset, end = Spacing.lg))
        if (sync != null) {
            UpdateRow(sync, onSyncNow)
            Hairline(Modifier.padding(start = TileRowInset, end = Spacing.lg))
        }
        ListRow(
            headline = PRIVACY_POLICY_LABEL,
            supporting = "Opens in your browser",
            leading = { IconTile(CcIcons.Shield) },
            showChevron = true,
            onClick = onPrivacyPolicy,
            onClickLabel = "Open the privacy policy",
        )
        Hairline(Modifier.padding(start = TileRowInset, end = Spacing.lg))
        ListRow(
            headline = "Open-source licences",
            supporting = "Fonts used in the app",
            leading = { IconTile(CcIcons.Info) },
            showChevron = true,
            onClick = onLicences,
            onClickLabel = "Show licences",
        )
    }
}

// ----- Sheets ----------------------------------------------------------------------------------------------------------

/** Reads a licence text from the app's assets, off the main thread. */
private suspend fun readAsset(context: android.content.Context, path: String): String =
    withContext(Dispatchers.IO) { context.assets.open(path).bufferedReader().use { it.readText() } }

/**
 * The bundled fonts' licences: one disclosure row per font; opening one springs its full licence text open (read from
 * assets/licenses/fonts/ when first shown). [readText] is replaceable for screenshots.
 */
@Composable
internal fun LicencesSheet(
    licences: List<LicenceRow>,
    modifier: Modifier = Modifier,
    initiallyOpen: String? = null,
    readText: (suspend (String) -> String)? = null,
) {
    val context = LocalContext.current
    val read: suspend (String) -> String = readText ?: { readAsset(context, it) }
    var open by rememberSaveable { mutableStateOf(initiallyOpen) }
    SheetContent(
        title = "Open-source licences",
        supporting = "${SettingsPresenter.APP_NAME} uses these fonts under the SIL Open Font License 1.1.",
        modifier = modifier,
    ) {
        Column(Modifier.fillMaxWidth()) {
            licences.forEachIndexed { i, l ->
                if (i > 0) Hairline()
                DisclosureRow(
                    label = l.name,
                    supporting = l.summary,
                    expanded = open == l.id,
                    onToggle = { open = if (open == l.id) null else l.id },
                    expandLabel = "Show the ${l.name} licence",
                    collapseLabel = "Hide the ${l.name} licence",
                    contentPadding = PaddingValues(horizontal = Spacing.sm, vertical = Spacing.md),
                )
                AnimatedReveal(open == l.id) { LicenceText(l.assetPath, read) }
            }
        }
    }
}

@Composable
private fun LicenceText(path: String, read: suspend (String) -> String) {
    val text by produceState<String?>(null, path) { value = runCatching { read(path) }.getOrElse { "Couldn't open this licence." } }
    Box(
        Modifier.fillMaxWidth().padding(bottom = Spacing.md)
            .background(MaterialTheme.colorScheme.surfaceContainer, RoundedCornerShape(Radii.md))
            .padding(Spacing.md),
    ) {
        ContentSwap(text, label = "licence") { t ->
            if (t == null) {
                Column(verticalArrangement = Arrangement.spacedBy(Spacing.sm)) { repeat(4) { SkeletonLine(0.9f - it * 0.15f, height = 10.dp) } }
            } else {
                Text(t.trim(), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

/**
 * Sets a card's bill date, in a bottom sheet. Going back to the estimate is its own button, never a blank field.
 * For a card whose bank is not on the list ([CycleRow.asksPayBy]) there is a second, optional field, "Pay by": the day
 * of the month the bill is paid by, which gives an expected bill its date. A changed pay-by day goes to [onPayBy]
 * (null clears it) just before [onSave]; "Save" then also works with the bill date left as it is.
 */
@Composable
internal fun StatementDaySheet(
    row: CycleRow,
    onSave: (Int?) -> Unit,
    onUseEstimate: () -> Unit,
    modifier: Modifier = Modifier,
    onPayBy: (Int?) -> Unit = {},
) {
    var text by rememberSaveable(row.instrumentId.value) { mutableStateOf(row.overrideDay?.toString().orEmpty()) }
    var payByText by rememberSaveable(row.instrumentId.value) { mutableStateOf(row.payByDay?.toString().orEmpty()) }
    val parsed = remember(text) { parseOverride(text) }
    val day = parsed.getOrNull()
    val payByParsed = remember(payByText) { parseOverride(payByText) }
    val payBy = payByParsed.getOrNull()
    val payByChanged = row.asksPayBy && payByParsed.isSuccess && payBy != row.payByDay
    // The bill date may stay as it is (blank, with nothing set before) when only the pay-by day is being changed.
    val billDateKept = text.isBlank() && row.overrideDay == null && payByChanged
    val canSave = (day != null || billDateKept) && (!row.asksPayBy || payByParsed.isSuccess)
    val submit = {
        if (canSave) {
            if (payByChanged) onPayBy(payBy)
            onSave(day)
        }
    }
    // Focus the bill date once the sheet has arrived (not when drawn in place for previews).
    val focus = remember { FocusRequester() }
    val modal = LocalSheetClose.current != null
    LaunchedEffect(modal) {
        if (modal) {
            delay(Motion.LONG.toLong())
            focus.requestFocus()
        }
    }
    SheetContent(
        title = BILL_DAY_TITLE,
        supporting = row.cardName,
        modifier = modifier,
        actions = {
            PrimaryButton("Save", onClick = submit, Modifier.fillMaxWidth(), enabled = canSave)
            if (row.overrideDay != null) SecondaryButton("Go back to our estimate", onUseEstimate, Modifier.fillMaxWidth())
        },
    ) {
        if (row.confidenceLevel != ConfidenceLevel.NoData && row.overrideDay == null) {
            KeyValueRow("Our estimate", row.statementDayShort)
        }
        BillDayField(
            text,
            onText = { text = it },
            Modifier.focusRequester(focus),
            whereToFindIt = row.confidenceLevel == ConfidenceLevel.NoData,
            imeAction = if (row.asksPayBy) ImeAction.Next else ImeAction.Done,
            onDone = submit,
        )
        if (row.asksPayBy) {
            OutlinedTextField(
                value = payByText,
                onValueChange = { payByText = it.filter(Char::isDigit).take(2) },
                singleLine = true,
                label = { Text("Pay by") },
                placeholder = { Text("1 to 31") },
                isError = payByParsed.isFailure,
                supportingText = {
                    Text(
                        payByParsed.exceptionOrNull()?.message ?: when {
                            payBy != null && payBy == row.payByDay -> "Set by you"
                            else -> "Optional. The date of the month you pay this bill by."
                        },
                    )
                },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { submit() }),
                shape = MaterialTheme.shapes.medium,
                textStyle = CcTheme.numbers.row,
                modifier = Modifier.fillMaxWidth().testTag(PAY_BY_TAG),
            )
        }
    }
}

/** The question a card's bill date is asked with, wherever it is asked: Settings, Card detail and "Add a card". */
internal const val BILL_DAY_TITLE = "What day does this bill arrive?"

/**
 * The bill date field, the same one in every sheet that asks for it: a day of the month, checked as it is typed
 * ([parseOverride]). [whereToFindIt] adds "You'll find it on your last bill." while nothing better is to be said.
 */
@Composable
internal fun BillDayField(
    text: String,
    onText: (String) -> Unit,
    modifier: Modifier = Modifier,
    whereToFindIt: Boolean = false,
    imeAction: ImeAction = ImeAction.Done,
    onDone: () -> Unit = {},
) {
    val parsed = remember(text) { parseOverride(text) }
    val day = parsed.getOrNull()
    OutlinedTextField(
        value = text,
        onValueChange = { onText(it.filter(Char::isDigit).take(2)) },
        singleLine = true,
        label = { Text("Date of the month") },
        placeholder = { Text("1 to 31") },
        isError = parsed.isFailure,
        supportingText = {
            val hint = parsed.exceptionOrNull()?.message ?: when {
                day != null && day > 28 -> "In shorter months we use the last day."
                whereToFindIt -> "You'll find it on your last bill."
                else -> null
            }
            hint?.let { Text(it) }
        },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = imeAction),
        keyboardActions = KeyboardActions(onDone = { onDone() }),
        shape = MaterialTheme.shapes.medium,
        textStyle = CcTheme.numbers.row,
        modifier = modifier.fillMaxWidth(),
    )
}

/** Test tag of the bill date sheet's "Pay by" field. */
internal const val PAY_BY_TAG = "pay-by"

/** Loading: the same groups as the content, so nothing jumps when data arrives; it fades out as content rises in. */
@Composable
private fun SettingsSkeleton(modifier: Modifier = Modifier) {
    Column(
        modifier.fillMaxWidth().clearAndSetSemantics { contentDescription = "Loading settings" },
        verticalArrangement = Arrangement.spacedBy(Spacing.sm),
    ) {
        SkeletonLine(0.36f, Modifier.gutter().padding(top = Spacing.xl), height = 12.dp)
        CcCard(Modifier.gutter(), contentPadding = PaddingValues(vertical = Spacing.xs), spacing = 0.dp) {
            SkeletonSettingRow(0.35f, 0.7f)
            SkeletonSettingRow(0.55f, 0.35f)
            SkeletonSettingRow(0.6f, 0.9f)
        }
        SkeletonLine(0.3f, Modifier.gutter().padding(top = Spacing.xl), height = 12.dp)
        CcCard(Modifier.gutter(), contentPadding = PaddingValues(vertical = Spacing.xs), spacing = 0.dp) {
            SkeletonSettingRow(0.5f, 0.45f)
            SkeletonSettingRow(0.45f, 0.45f)
        }
        SkeletonLine(0.3f, Modifier.gutter().padding(top = Spacing.xl), height = 12.dp)
        CcCard(Modifier.gutter(), contentPadding = PaddingValues(vertical = Spacing.xs), spacing = 0.dp) {
            SkeletonSettingRow(0.25f, 0.6f)
        }
    }
}

/** Placeholder for a settings row: tile, title line, optional supporting line. */
@Composable
private fun SkeletonSettingRow(title: Float, supporting: Float?) {
    Row(Modifier.fillMaxWidth().heightIn(min = Sizes.rowTwoLine).padding(RowPadding), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(Sizes.leading).skeleton(TileShape))
        Spacer(Modifier.width(Spacing.md))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
            SkeletonLine(title, height = 14.dp)
            supporting?.let { SkeletonLine(it, height = 10.dp) }
        }
    }
}

@Preview(name = "Settings", widthDp = 360, heightDp = 2000)
@Composable
private fun SettingsPreview() {
    PreviewSurface { SettingsScreen(SettingsPreviewStates.advanced) }
}
