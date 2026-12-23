package dev.thecodepapaya.cardmaxxing.sms

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat

/** Where the app stands on the permissions SMS ingestion needs. */
enum class SmsPermissionState {
    /** RECEIVE_SMS and READ_SMS granted: live messages and inbox backfill both work. */
    GRANTED,

    /** Only RECEIVE_SMS: new messages are read, history cannot be backfilled. */
    RECEIVE_ONLY,

    /** Not granted, and asking again will show the system dialog (possibly after a rationale). */
    NOT_GRANTED,

    /** Denied and the system will not ask again: the user has to grant it in system settings. */
    PERMANENTLY_DENIED,
}

/**
 * Runtime permission helpers for SMS ingestion. RECEIVE_SMS drives [SmsReceiver]; READ_SMS drives the inbox backfill.
 * POST_NOTIFICATIONS (API 33+) is optional and only used for the "map this new card" prompt.
 */
object SmsPermissions {
    val REQUIRED: Array<String> = arrayOf(Manifest.permission.RECEIVE_SMS, Manifest.permission.READ_SMS)

    /** Required permissions plus the optional notification permission where the platform has it. */
    fun toRequest(): Array<String> =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) REQUIRED + Manifest.permission.POST_NOTIFICATIONS else REQUIRED

    fun isGranted(context: Context, permission: String): Boolean =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

    fun canReceive(context: Context): Boolean = isGranted(context, Manifest.permission.RECEIVE_SMS)

    fun canReadInbox(context: Context): Boolean = isGranted(context, Manifest.permission.READ_SMS)

    fun canNotify(context: Context): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU || isGranted(context, Manifest.permission.POST_NOTIFICATIONS)

    fun missing(context: Context): List<String> = REQUIRED.filterNot { isGranted(context, it) }

    /**
     * State for the onboarding screen. [askedBefore] is whether the app has requested the permissions at least once
     * (the platform cannot tell "never asked" from "permanently denied" on its own).
     */
    fun state(activity: Activity, askedBefore: Boolean): SmsPermissionState {
        val receive = canReceive(activity)
        val read = canReadInbox(activity)
        return when {
            receive && read -> SmsPermissionState.GRANTED
            receive -> SmsPermissionState.RECEIVE_ONLY
            askedBefore && missing(activity).none { ActivityCompat.shouldShowRequestPermissionRationale(activity, it) } ->
                SmsPermissionState.PERMANENTLY_DENIED
            else -> SmsPermissionState.NOT_GRANTED
        }
    }

    /** True when a rationale should be shown before asking again. */
    fun shouldShowRationale(activity: Activity): Boolean =
        missing(activity).any { ActivityCompat.shouldShowRequestPermissionRationale(activity, it) }

    /**
     * Registers the permission request. Call before the activity is STARTED (for example in onCreate).
     * [onResult] receives the resulting state of RECEIVE_SMS and READ_SMS. When READ_SMS is newly granted the caller
     * should start the inbox backfill with [SmsWork.enqueueBackfill].
     */
    fun register(activity: ComponentActivity, onResult: (receive: Boolean, readInbox: Boolean) -> Unit): ActivityResultLauncher<Array<String>> =
        activity.registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { granted ->
            onResult(
                granted[Manifest.permission.RECEIVE_SMS] ?: canReceive(activity),
                granted[Manifest.permission.READ_SMS] ?: canReadInbox(activity),
            )
        }
}
