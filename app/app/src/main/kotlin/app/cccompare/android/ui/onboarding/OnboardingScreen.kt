package app.cccompare.android.ui.onboarding

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import app.cccompare.android.sms.SmsPermissionState
import app.cccompare.android.sms.SmsPermissions
import app.cccompare.android.ui.source.BackfillProgress
import app.cccompare.android.ui.source.LocalUiEnv
import app.cccompare.android.ui.source.SetupProgress
import app.cccompare.android.ui.source.envFactory
import app.cccompare.android.theme.CcCompareTheme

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

/** First launch: why SMS access is needed, the permission request, then catalog, template and backfill progress. */
@Composable
fun OnboardingRoute(onDone: () -> Unit) {
    val env = LocalUiEnv.current
    val vm: OnboardingViewModel = viewModel(factory = envFactory(env) { OnboardingViewModel(it) })
    val state by vm.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var asked by remember { mutableStateOf(false) }

    fun refresh() {
        val activity = context.findActivity() ?: return
        vm.onPermission(SmsPermissions.state(activity, asked).toUi())
    }

    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        asked = true
        refresh()
    }
    LaunchedEffect(Unit) { vm.startSync() }
    // Re-check on every resume, so a permission granted in system settings (after "Open system settings") is picked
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
    )
}

@Composable
fun OnboardingScreen(
    state: OnboardingUiState,
    onRequestPermission: () -> Unit = {},
    onOpenSystemSettings: () -> Unit = {},
    onFinish: () -> Unit = {},
) {
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("Track your cards from bank SMS", style = MaterialTheme.typography.headlineSmall)
        Text("The app reads bank messages to work out spend, balances, due dates and which card benefits you have left.",
            style = MaterialTheme.typography.bodyLarge)
        OnboardingPresenter.permissionExplanation.forEach { line ->
            Row {
                Icon(Icons.Filled.Info, contentDescription = null, modifier = Modifier.size(18.dp).padding(top = 2.dp), tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(8.dp))
                Text(line, style = MaterialTheme.typography.bodyMedium)
            }
        }

        when (state.permission) {
            PermissionStatus.GRANTED -> Text("SMS access granted.", color = MaterialTheme.colorScheme.tertiary)
            PermissionStatus.RECEIVE_ONLY -> {
                Text("New messages will be read, but past messages cannot be imported without inbox access.", style = MaterialTheme.typography.bodyMedium)
                OutlinedButton(onClick = onRequestPermission) { Text("Allow inbox access") }
            }
            PermissionStatus.PERMANENTLY_DENIED -> {
                Text("SMS access is turned off for this app. Turn it on in system settings to import messages.", style = MaterialTheme.typography.bodyMedium)
                OutlinedButton(onClick = onOpenSystemSettings) { Text("Open system settings") }
            }
            PermissionStatus.UNKNOWN, PermissionStatus.NOT_GRANTED -> Button(onClick = onRequestPermission, modifier = Modifier.fillMaxWidth()) { Text("Allow SMS access") }
        }

        Spacer(Modifier.height(8.dp))
        Text("Setting up", style = MaterialTheme.typography.titleMedium)
        state.steps.forEach { s -> StepRow(s) }

        Spacer(Modifier.height(8.dp))
        Button(onClick = onFinish, enabled = state.canFinish, modifier = Modifier.fillMaxWidth()) { Text("Continue") }
        if (!state.canFinish) {
            TextButton(onClick = onFinish, modifier = Modifier.align(Alignment.CenterHorizontally)) { Text("Continue in the background") }
        }
    }
}

@Composable
private fun StepRow(s: ProgressStep) {
    Column(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            when (s.state) {
                StepState.DONE -> Icon(Icons.Filled.CheckCircle, contentDescription = "done", tint = MaterialTheme.colorScheme.tertiary, modifier = Modifier.size(20.dp))
                StepState.RUNNING -> CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                StepState.FAILED -> Icon(Icons.Filled.Warning, contentDescription = "failed", tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(20.dp))
                StepState.TODO, StepState.SKIPPED -> Spacer(Modifier.size(20.dp))
            }
            Spacer(Modifier.width(12.dp))
            Column {
                Text(s.label, style = MaterialTheme.typography.bodyLarge)
                s.detail?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
        }
        if (s.state == StepState.RUNNING && s.fraction != null) {
            LinearProgressIndicator(progress = { s.fraction }, modifier = Modifier.fillMaxWidth().padding(start = 32.dp, top = 4.dp))
        }
    }
}

@Preview(showBackground = true, heightDp = 900)
@Composable
private fun OnboardingPreview() {
    CcCompareTheme(dynamicColor = false) {
        OnboardingScreen(OnboardingPresenter.build(PermissionStatus.GRANTED, SetupProgress(true, false, BackfillProgress.Running(340, 1200))))
    }
}

@Preview(showBackground = true, heightDp = 900)
@Composable
private fun OnboardingFreshPreview() {
    CcCompareTheme(dynamicColor = false) {
        OnboardingScreen(OnboardingPresenter.build(PermissionStatus.UNKNOWN, null))
    }
}
