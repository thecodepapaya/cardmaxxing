package app.cccompare.android.ui.onboarding

import app.cccompare.android.ui.source.BackfillProgress
import app.cccompare.android.ui.source.SetupProgress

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

data class ProgressStep(val label: String, val state: StepState, val detail: String?, val fraction: Float?)

data class OnboardingUiState(
    val permission: PermissionStatus,
    val steps: List<ProgressStep>,
    /** True once the catalog and templates are in and backfill has finished or cannot run. */
    val canFinish: Boolean,
)

object OnboardingPresenter {

    /** Why the app asks for SMS access. Shown before the system dialog. */
    val permissionExplanation: List<String> = listOf(
        "Messages are read on this phone. Only messages from known bank senders are kept, encrypted.",
        "OTPs, offers and messages from anyone else are ignored and never stored.",
        "If a bank message matches no known format, the app can send a scrubbed copy to get a new format. " +
            "Amounts, card and account digits, names, references and dates are replaced first, and you see the text before it is sent.",
        "No account, no sign-in. The server never receives your transactions or balances.",
    )

    fun build(permission: PermissionStatus, progress: SetupProgress?): OnboardingUiState {
        val catalog = when {
            progress == null -> ProgressStep("Download card catalog", StepState.TODO, null, null)
            progress.catalogInstalled -> ProgressStep("Download card catalog", StepState.DONE, null, null)
            else -> ProgressStep("Download card catalog", StepState.RUNNING, null, null)
        }
        val templates = when {
            progress == null -> ProgressStep("Download SMS formats", StepState.TODO, null, null)
            progress.templatesInstalled -> ProgressStep("Download SMS formats", StepState.DONE, null, null)
            else -> ProgressStep("Download SMS formats", StepState.RUNNING, null, null)
        }
        val canBackfill = permission == PermissionStatus.GRANTED
        val backfill = when (val b = progress?.backfill) {
            null, BackfillProgress.NotStarted ->
                if (canBackfill || permission == PermissionStatus.UNKNOWN || permission == PermissionStatus.NOT_GRANTED) {
                    ProgressStep("Read past bank SMS", StepState.TODO, null, null)
                } else {
                    ProgressStep("Read past bank SMS", StepState.SKIPPED, "Needs permission to read the inbox", null)
                }
            is BackfillProgress.Running -> ProgressStep(
                "Read past bank SMS", StepState.RUNNING,
                b.total?.let { "${b.processed} of $it messages" } ?: "${b.processed} messages",
                b.total?.takeIf { it > 0 }?.let { (b.processed.toFloat() / it).coerceIn(0f, 1f) },
            )
            is BackfillProgress.Done -> ProgressStep(
                "Read past bank SMS", StepState.DONE,
                "${b.parsed} transactions found" + if (b.queued > 0) ", ${b.queued} to review" else "",
                1f,
            )
            is BackfillProgress.Failed -> ProgressStep("Read past bank SMS", StepState.FAILED, b.message, null)
        }
        val backfillSettled = backfill.state in setOf(StepState.DONE, StepState.FAILED, StepState.SKIPPED)
        return OnboardingUiState(
            permission = permission,
            steps = listOf(catalog, templates, backfill),
            canFinish = catalog.state == StepState.DONE && templates.state == StepState.DONE && backfillSettled,
        )
    }
}
