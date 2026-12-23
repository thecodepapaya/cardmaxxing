package app.cccompare.core.merchant

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource

/** All merchant strings are synthetic: invented merchants, references, VPAs and digits. */
class MerchantKeyCleanerTest {
    private val cleaner = MerchantKeyCleaner()

    @ParameterizedTest(name = "[{index}] {0} -> {1}")
    @MethodSource("cases")
    fun `cleans merchant text into a stable key`(raw: String, expected: String) {
        assertEquals(expected, cleaner.clean(raw))
    }

    @ParameterizedTest(name = "[{index}] idempotent: {0}")
    @MethodSource("cases")
    fun `cleaning is idempotent`(raw: String, @Suppress("UNUSED_PARAMETER") expected: String) {
        val once = cleaner.clean(raw)
        assertEquals(once, cleaner.clean(once))
    }

    @ParameterizedTest(name = "[{index}] key form: {0}")
    @MethodSource("cases")
    fun `output always has the spec key form`(raw: String, @Suppress("UNUSED_PARAMETER") expected: String) {
        val k = cleaner.clean(raw)!!
        assertEquals(MerchantText.basicKey(k), k)
    }

    @Test
    fun `blank and symbol-only input is null`() {
        assertNull(cleaner.clean(null))
        assertNull(cleaner.clean(""))
        assertNull(cleaner.clean("   "))
        assertNull(cleaner.clean("*** / --"))
    }

    @Test
    fun `plain names follow the spec rule exactly`() {
        // phone-data-model.md MerchantNormaliser.key: lower case, runs of non-alphanumerics to one space, trimmed.
        for (name in listOf("ACME ELECTRONICS", "Blue Kettle Cafe", "Zentro  Mart", "Skyline-Travels", "Daily Basket")) {
            assertEquals(MerchantText.basicKey(name), cleaner.clean(name))
        }
    }

    @Test
    fun `vpa name part for categorising`() {
        assertEquals("cred rent", cleaner.vpaName("cred.rent@axisb"))
        assertEquals("zentromart", cleaner.vpaName("zentromart01@ybl"))
        assertEquals("bescom bbps", cleaner.vpaName("bescom.bbps@hdfcbank"))
        assertNull(cleaner.vpaName("paytmqr2810050501@paytm"))
        assertNull(cleaner.vpaName("9000012345@ybl"))
        assertNull(cleaner.vpaName("q123456789@ybl"))
        assertNull(cleaner.vpaName(null))
    }

    companion object {
        @JvmStatic
        fun cases(): List<Arguments> = listOf(
            // Casing and punctuation.
            "ZENTRO MART" to "zentro mart",
            "Zentro Mart" to "zentro mart",
            "zentro-mart" to "zentro mart",
            "  Blue  Fern   Café  " to "blue fern cafe",
            "DOMINO'S PIZZA" to "domino s pizza",
            // Payment gateway prefixes.
            "RAZ*ZENTRO MART" to "zentro mart",
            "RAZ * ZENTRO MART" to "zentro mart",
            "RAZORPAY*SKYLINE TRAVELS" to "skyline travels",
            "RZP*BLUE FERN CAFE" to "blue fern cafe",
            "PAYU*DAILY BASKET" to "daily basket",
            "PYU*DAILY BASKET" to "daily basket",
            "CCA*HARBOR TRAVEL" to "harbor travel",
            "CCAVENUE-HARBOR TRAVEL" to "harbor travel",
            "BILLDESK*BESCOM" to "bescom",
            "BILLDESK BESCOM" to "bescom",
            "BD-TATA POWER" to "tata power",
            "PAYTM*KESAR SWEETS" to "kesar sweets",
            "PTM*KESAR SWEETS" to "kesar sweets",
            "CF*GREEN LEAF KITCHEN" to "green leaf kitchen",
            "SQ *LITTLE OWL BAKERY" to "little owl bakery",
            "PAYU*WWW.ZENTROMART.COM" to "zentromart",
            "ZENTRO MART VIA RAZORPAY" to "zentro mart",
            "RAZORPAY" to "razorpay",
            "BILLDESK" to "billdesk",
            // Gateway-like words that are not a prefix descriptor stay.
            "COCA-COLA DEPOT" to "coca cola depot",
            "PAYTM" to "paytm",
            "PAYTM WALLET" to "paytm wallet",
            // Web addresses.
            "WWW.ZENTROMART.COM" to "zentromart",
            "zentromart.in" to "zentromart",
            "https://www.harbortravel.co.in" to "harbortravel",
            "AMAZON.IN" to "amazon",
            // UPI wrappers and VPAs.
            "UPI/DR/412345678901/ZENTRO MART/YESB/zentromart@ybl/Payment" to "zentro mart",
            "UPI-ZENTRO MART-ZENTROMART@YBL-YESB0000123-412345678901-UPI" to "zentro mart",
            "UPI/P2M/512345678901/BLUE FERN CAFE" to "blue fern cafe",
            "UPI/DR/412345678901/zentromart@ybl" to "zentromart ybl",
            "zentromart@ybl" to "zentromart ybl",
            "paytmqr2810050501@paytm" to "paytmqr2810050501 paytm",
            "Blue Fern Cafe bluefern@okaxis" to "blue fern cafe",
            // Leading channel words.
            "POS ZENTRO MART" to "zentro mart",
            "ECOM HARBOR TRAVEL" to "harbor travel",
            "UPI ZENTRO MART" to "zentro mart",
            // Trailing references.
            "ZENTRO MART 412345678901" to "zentro mart",
            "ZENTRO MART REF 9981" to "zentro mart ref",
            "ZENTRO MART TXN8812345" to "zentro mart",
            "BOX8" to "box8",
            "FLY91" to "fly91",
            // Company forms.
            "ZENTRO MART PVT LTD" to "zentro mart",
            "Blue Kettle Cafe Pvt Ltd" to "blue kettle cafe",
            "ZENTRO MART PRIVATE LIMITED" to "zentro mart",
            "SKYLINE TRAVELS INDIA PVT LTD" to "skyline travels",
            "HARBOR TRAVEL LLP" to "harbor travel",
            // Cities, states, country.
            "ZENTRO MART MUMBAI" to "zentro mart",
            "ZENTRO MART MUMBAI IN" to "zentro mart",
            "ZENTRO MART MUMBAI MH IND" to "zentro mart",
            "BLUE FERN CAFE NEW DELHI" to "blue fern cafe",
            "BLUE FERN CAFE BENGALURU KA" to "blue fern cafe",
            "DAILY BASKET GURUGRAM HR" to "daily basket",
            "RAZ*ZENTRO MART PVT LTD MUMBAI IN 412345678901" to "zentro mart",
            // Dictionary names are never cut.
            "AIR INDIA" to "air india",
            "AIR INDIA LTD MUMBAI" to "air india",
            "LIC OF INDIA" to "lic of india",
            "LIC OF INDIA MUMBAI" to "lic of india",
            // Never cut to (almost) nothing.
            "MUMBAI" to "mumbai",
            "AB INDIA" to "ab india",
            "PVT LTD" to "pvt",
        ).map { (raw, key) -> Arguments.of(raw, key) }
    }
}
