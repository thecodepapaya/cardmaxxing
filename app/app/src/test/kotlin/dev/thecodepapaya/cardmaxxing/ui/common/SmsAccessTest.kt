package dev.thecodepapaya.cardmaxxing.ui.common

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** When a refused SMS request may send the user to Android's settings: only when no dialog was ever on screen. */
class SmsAccessTest {
    @Test fun anInstantAnswerMeansNoDialogWasShown() {
        assertTrue(answeredWithoutDialog(requestedAt = 10_000, now = 10_040))
        assertTrue(answeredWithoutDialog(requestedAt = 10_000, now = 10_000 + NO_DIALOG_MS - 1))
        assertFalse(answeredWithoutDialog(requestedAt = 10_000, now = 10_000 + NO_DIALOG_MS))
        assertFalse(answeredWithoutDialog(requestedAt = 10_000, now = 14_000))
    }

    @Test fun closingTheDialogNeverOpensSettings() {
        // Closed with Back: no rationale before or after, like "don't ask again", but it took the user a moment.
        assertFalse(needsSystemSettings(explainedBefore = false, explainNow = false, withoutDialog = false))
        // Refused for the first time, and refused for good.
        assertFalse(needsSystemSettings(explainedBefore = false, explainNow = true, withoutDialog = false))
        assertFalse(needsSystemSettings(explainedBefore = true, explainNow = false, withoutDialog = false))
        // Android no longer asks: the tap must lead somewhere.
        assertTrue(needsSystemSettings(explainedBefore = false, explainNow = false, withoutDialog = true))
    }
}
