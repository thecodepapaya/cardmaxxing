package dev.thecodepapaya.cardmaxxing.ui.common

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LifecycleResumeEffect
import dev.thecodepapaya.cardmaxxing.sms.SmsPermissions

/** The activity behind a composable's context, or null in a preview. */
internal fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

/** This app's page in Android's settings, where a permission Android no longer asks about can be turned on. */
internal fun Context.appSettingsIntent(): Intent =
    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null))

/** A permission result sooner than this after the request means the system showed no dialog. */
internal const val NO_DIALOG_MS = 500L

/**
 * True when the answer to a permission request made at [requestedAt] came back too fast for a dialog to have been
 * shown. A dialog the user merely closed leaves the same traces as "don't ask again", except for the time it took.
 * Both times are [SystemClock.elapsedRealtime].
 */
internal fun answeredWithoutDialog(requestedAt: Long, now: Long = SystemClock.elapsedRealtime()): Boolean =
    now - requestedAt < NO_DIALOG_MS

/**
 * Whether a refused request should send the user to Android's settings: only when Android showed no dialog at all, so
 * the tap would otherwise do nothing. Never after a dialog the user closed or answered.
 */
internal fun needsSystemSettings(explainedBefore: Boolean, explainNow: Boolean, withoutDialog: Boolean): Boolean =
    !explainedBefore && !explainNow && withoutDialog

/** SMS access as a screen needs it: whether it is [off], and how to [turnOn]. */
@Immutable
class SmsAccess(val off: Boolean, val turnOn: () -> Unit)

/**
 * SMS access for a screen with a "Turn on SMS access" button (Home, Spend). Asks with Android's dialog, or opens the
 * app's page in system settings when Android no longer shows one. [onAllowed] runs when access to the messages already
 * on the phone has just been given, here or in system settings.
 */
@Composable
internal fun rememberSmsAccess(onAllowed: () -> Unit): SmsAccess {
    val context = LocalContext.current
    val allowed by rememberUpdatedState(onAllowed)
    var off by remember { mutableStateOf(!SmsPermissions.canReceive(context)) }
    // What was true when the request was made, to tell a closed dialog from one that never showed.
    var explainedBefore by rememberSaveable { mutableStateOf(false) }
    var requestedAt by rememberSaveable { mutableLongStateOf(0L) }
    // A second tap while Android's dialog is up would come straight back as a refusal.
    var asking by remember { mutableStateOf(false) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { results ->
        asking = false
        off = !SmsPermissions.canReceive(context)
        val explainNow = context.findActivity()?.let(SmsPermissions::shouldShowRationale) ?: false
        when {
            SmsPermissions.canReadInbox(context) -> allowed()
            // No results at all means the request was cut short, not refused.
            results.isNotEmpty() && off && needsSystemSettings(explainedBefore, explainNow, answeredWithoutDialog(requestedAt)) ->
                context.startActivity(context.appSettingsIntent())
        }
    }
    // Access may change in system settings while the app is in the background.
    LifecycleResumeEffect(Unit) {
        val nowOff = !SmsPermissions.canReceive(context)
        if (off && !nowOff && SmsPermissions.canReadInbox(context)) allowed()
        off = nowOff
        onPauseOrDispose { }
    }
    return SmsAccess(off) {
        if (!asking) {
            asking = true
            explainedBefore = context.findActivity()?.let(SmsPermissions::shouldShowRationale) ?: false
            requestedAt = SystemClock.elapsedRealtime()
            launcher.launch(SmsPermissions.REQUIRED)
        }
    }
}
