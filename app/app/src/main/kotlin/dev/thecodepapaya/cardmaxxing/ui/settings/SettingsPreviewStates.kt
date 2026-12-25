package dev.thecodepapaya.cardmaxxing.ui.settings

import dev.thecodepapaya.cardmaxxing.ui.preview.FakeData
import dev.thecodepapaya.cardmaxxing.ui.preview.FakeUiSource
import dev.thecodepapaya.cardmaxxing.ui.source.SyncStatus
import dev.thecodepapaya.cardmaxxing.core.ports.LlmAvailability
import java.time.Instant

/**
 * Every state of the settings screen, built from [FakeData] through the real presenters, for previews and the
 * screenshot test. All synthetic.
 */
object SettingsPreviewStates {
    private val f = FakeData
    private val synced = SyncStatus(128, Instant.parse("2026-12-20T19:30:00Z"), 36, f.NOW.minusSeconds(4 * 3600), null, false)

    private fun sync(s: SyncStatus) = SettingsPresenter.syncRow(s, f.NOW, f.TODAY)

    private val cycles = SettingsPresenter.cycleRows(
        f.catalog,
        // One card with a manual override, one estimated well, one with no data: every confidence look at once.
        f.instruments.map { if (it.id == f.HARBOR) it.copy(statementDayOverride = 14) else it },
        f.cycles,
        f.TODAY,
    )

    /** Every card estimated: shows the low-confidence look. */
    private val estimatedCycles = SettingsPresenter.cycleRows(f.catalog, f.instruments, f.cycles, f.TODAY)

    val loading = SettingsUiState()

    val basic = SettingsUiState(
        loading = false,
        cycles = cycles,
        sync = sync(synced),
        llmAvailability = LlmAvailability.AVAILABLE,
        llmRow = SettingsPresenter.llmRow(LlmAvailability.AVAILABLE),
        reviewCount = 2,
        access = PhoneAccess(PhoneAccess.SmsAccess.On, notifications = true),
    )

    /** A debug build with diagnostics open. */
    val advanced = basic.copy(showDiagnostics = true, showAdvanced = true)

    /** First run without SMS access: never checked for new card details, no cards, nothing unread. */
    val firstRun = SettingsUiState(
        loading = false,
        cycles = emptyList(),
        sync = sync(SyncStatus(128, Instant.parse("2026-12-20T19:30:00Z"), 36, null, null, false)),
        llmAvailability = LlmAvailability.DOWNLOADABLE,
        llmRow = SettingsPresenter.llmRow(LlmAvailability.DOWNLOADABLE),
        reviewCount = 0,
        access = PhoneAccess(PhoneAccess.SmsAccess.Off, notifications = false),
    )

    val failed = basic.copy(sync = sync(synced.copy(lastError = "Couldn't download card details")), reviewCount = 0)

    /** The app's data could not be read. */
    val error = SettingsUiState(loading = false, error = true)

    /** Two past messages were given up. */
    val missed = basic.copy(missedCount = 2)

    val checking = basic.copy(
        sync = sync(synced.copy(running = true)),
        showDiagnostics = true,
        showAdvanced = true,
        cycles = estimatedCycles,
        llmAvailability = null,
        llmRow = SettingsPresenter.llmRow(null),
    )

    val unavailableModel = advanced.copy(
        llmAvailability = LlmAvailability.UNAVAILABLE,
        llmRow = SettingsPresenter.llmRow(LlmAvailability.UNAVAILABLE),
    )

    /** The estimated card, for the override sheet. */
    val estimatedCycle: CycleRow = cycles.first { it.instrumentId == f.AURORA }
    val overriddenCycle: CycleRow = cycles.first { it.instrumentId == f.HARBOR }

    /** Bill dates with cards the list does not have: one not listed, one found in messages from a bank nobody listed. */
    private val anyCardCycles = SettingsPresenter.cycleRows(
        f.catalog,
        f.instruments + FakeUiSource.unlistedCard + FakeUiSource.cardFromMessages,
        f.cycles,
        f.TODAY,
    )

    val anyCard = basic.copy(cycles = anyCardCycles)

    /** A card of a bank that is not on the list, with nothing set: the bill date sheet also asks "Pay by". */
    val payByCycle: CycleRow = anyCardCycles.first { it.instrumentId == FakeUiSource.FROM_MESSAGES }

    /** A card with a bill date and a pay-by day set by the user. */
    val payBySetCycle: CycleRow = anyCardCycles.first { it.instrumentId == FakeUiSource.UNLISTED }
}
