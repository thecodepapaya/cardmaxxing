package dev.thecodepapaya.cardmaxxing.ui.preview

import dev.thecodepapaya.cardmaxxing.ui.source.ReviewEntry
import dev.thecodepapaya.cardmaxxing.core.model.EventType
import dev.thecodepapaya.cardmaxxing.core.model.ParseStatus
import dev.thecodepapaya.cardmaxxing.core.model.RawSms
import dev.thecodepapaya.cardmaxxing.core.model.RawSmsId
import dev.thecodepapaya.cardmaxxing.core.model.ReviewItem
import dev.thecodepapaya.cardmaxxing.core.model.ReviewReason
import java.time.Instant

/**
 * More review-queue cases for previews and screenshots of the review screen: one message per reason. Every bank,
 * card number, merchant and amount is invented (fictional issuers of docs/specs/fixtures).
 */
object ReviewFakeData {
    private fun entry(id: String, reason: ReviewReason, type: EventType?, at: String, attempts: Int, header: String, key: String, body: String) =
        Instant.parse(at).let { t ->
            ReviewEntry(
                ReviewItem(RawSmsId(id), reason, type, t, attempts, null, null),
                RawSms(RawSmsId(id), header, key, t, body, ParseStatus.IN_REVIEW, null, null, null, null),
            )
        }

    /** A full queue: two ready to send, one retrying, one declined, two that sending would not help. */
    val queue: List<ReviewEntry> = FakeData.review + listOf(
        entry(
            "r3", ReviewReason.BACKEND_UNAVAILABLE, EventType.SPEND, "2026-12-21T14:12:00Z", 2, "JM-MRBANK-S", "MRBANK",
            "Rs.2,450.00 debited from a/c **5566 for UPI/ZEST GROCERS on 21-12-26. Not you? Call 1800-000-000",
        ),
        entry(
            "r4", ReviewReason.UPLOAD_DECLINED, EventType.REFUND, "2026-12-19T11:40:00Z", 0, "AX-NWBANK", "NWBANK",
            "Refund of INR 899.00 from PAPER LANTERN BOOKS credited to NWB card XX9087 on 19-Dec-26.",
        ),
        entry(
            "r5", ReviewReason.TEMPLATE_TEST_FAILED, EventType.STATEMENT_GENERATED, "2026-12-18T03:05:00Z", 1, "VK-LSBANK-S", "LSBANK",
            "Stmt for card ending 7720: Total due Rs 18,420.75, Min due Rs 921.00, pay by 07-Jan-27.",
        ),
    )

    /** A message the phone's own model has not tried yet (P30): "We'll keep trying", with no way to send it. */
    val waiting: ReviewEntry = entry(
        "r6", ReviewReason.WAITING_FOR_PHONE_MODEL, EventType.SPEND, "2026-12-22T06:20:00Z", 0, "AX-NWBANK", "NWBANK",
        "INR 312.00 paid with NWB card XX9087 to CORNER MART on 22-Dec-26.",
    )

    /** Placeholders highlighted in the sheet; mirrors the scrubber's output for r1. */
    const val SCRUBBED = "Txn of INR {AMT} on NWB card XX{CARD4} at {MERCHANT} on {DATE:dd-MMM-yy}. Avl lmt INR {BAL}"

    /** A scrub that left a reference number in place: sending is blocked. */
    const val SCRUBBED_UNSAFE = "Rs.{AMT} debited from a/c **{ACCT} for UPI/{MERCHANT} ref 600112345678. Not you? Call {PHONE}"
}
