package dev.thecodepapaya.cardmaxxing.ui.common

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import androidx.core.net.toUri

/**
 * The published privacy policy, the page Google Play links to. The app only opens it and holds none of its text. Fixed
 * on purpose: every build opens this page, whichever API it talks to (`debugApiTarget`, `ccApiBaseUrl`).
 */
internal const val PRIVACY_POLICY_URL = "https://cardmaxxing.thecodepapaya.dev/privacy-policy.html"

/** The link's words, the same wherever it is. */
internal const val PRIVACY_POLICY_LABEL = "Privacy policy"

/** Said when [openPrivacyPolicy] could not open the page. */
internal const val PRIVACY_POLICY_FAILED = "Couldn't open the privacy policy. Check that your phone has a browser."

/** Opens the privacy policy in the user's browser. False on a phone where nothing can open it. */
internal fun Context.openPrivacyPolicy(): Boolean = try {
    startActivity(Intent(Intent.ACTION_VIEW, PRIVACY_POLICY_URL.toUri()))
    true
} catch (_: ActivityNotFoundException) {
    false
} catch (_: SecurityException) {
    false
}
