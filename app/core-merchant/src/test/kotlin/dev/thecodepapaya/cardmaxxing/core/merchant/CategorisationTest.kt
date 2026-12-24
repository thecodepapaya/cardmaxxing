package dev.thecodepapaya.cardmaxxing.core.merchant

import dev.thecodepapaya.cardmaxxing.core.model.catalog.CatalogSnapshot
import dev.thecodepapaya.cardmaxxing.core.model.serialization.CoreJson
import java.io.File
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource

/**
 * Raw merchant text, as a template would capture it, through key() and category(). Every string is synthetic:
 * invented shop names, references and VPAs around well-known public brand names.
 */
class CategorisationTest {
    private val normaliser = DefaultMerchantNormaliser(allowedCategories = seedCategories)

    @ParameterizedTest(name = "[{index}] {0} -> {1}")
    @MethodSource("cases")
    fun `categorises merchant text`(raw: String, expected: String?) {
        val key = normaliser.key(raw)
        val result = normaliser.categorise(key, null)
        assertEquals(expected, result.category, "key '$key' gave $result")
        if (expected != null) {
            assertTrue(result.confidence >= DefaultMerchantNormaliser.DEFAULT_MIN_CONFIDENCE)
            assertEquals(result.category, normaliser.category(key, null))
        } else {
            assertNull(normaliser.category(key, null))
        }
    }

    @Test
    fun `every expected category in the table is a catalog category`() {
        val used = cases().mapNotNull { it.get()[1] as String? }.toSet()
        assertTrue(seedCategories.containsAll(used), "unknown: ${used - seedCategories}")
        // The table exercises every category of the real catalog seed.
        assertEquals(seedCategories, used)
    }

    @Test
    fun `null and blank are unknown`() {
        assertEquals(CategoryResult.UNKNOWN, normaliser.categorise(null, null))
        assertEquals(CategoryResult.UNKNOWN, normaliser.categorise("  ", null))
        assertNull(normaliser.category(null, null))
    }

    @Test
    fun `vpa helps when the merchant text says nothing`() {
        val r = normaliser.categorise(normaliser.key("A K SHARMA"), "cred.rent@axisb")
        assertEquals("rent", r.category)
        assertEquals(CategorySource.VPA, r.source)
        assertTrue(r.confidence < RuleBasedCategoriser.PHRASE)

        assertEquals("utilities", normaliser.category(null, "bescom.bbps@hdfcbank"))
        assertNull(normaliser.category(null, "paytmqr2810050501@paytm"))
        assertNull(normaliser.category(null, "9000012345@ybl"))
    }

    @Test
    fun `merchant text beats the vpa`() {
        val r = normaliser.categorise(normaliser.key("BLUE FERN CAFE"), "cred.rent@axisb")
        assertEquals("dining", r.category)
        assertEquals(CategorySource.KEYWORD, r.source)
    }

    @Test
    fun `sources and confidences are ordered by strength`() {
        val exact = normaliser.categorise("swiggy", null)
        assertEquals(CategorySource.DICTIONARY, exact.source)
        assertEquals(RuleBasedCategoriser.EXACT, exact.confidence)
        assertEquals("swiggy", exact.matched)

        val phrase = normaliser.categorise("swiggy order 7", null)
        assertEquals(RuleBasedCategoriser.PHRASE, phrase.confidence)

        val compact = normaliser.categorise("zomatoorder", null)
        assertEquals("dining", compact.category)
        assertEquals(RuleBasedCategoriser.COMPACT, compact.confidence)

        val truncated = normaliser.categorise("swiggy instama", null)
        assertEquals("groceries", truncated.category)
        assertEquals(RuleBasedCategoriser.TRUNCATED, truncated.confidence)

        val keyword = normaliser.categorise("kesar sweets", null)
        assertEquals(CategorySource.KEYWORD, keyword.source)
        assertEquals(RuleBasedCategoriser.KEYWORD_ALONE, keyword.confidence)
        assertEquals("sweets", keyword.matched)
    }

    @Test
    fun `categories missing from the catalog are never returned`() {
        val onlyFuel = DefaultMerchantNormaliser(allowedCategories = setOf("fuel"))
        assertEquals("fuel", onlyFuel.category("indian oil", null))
        assertNull(onlyFuel.category("swiggy", null))
        assertNull(onlyFuel.category("blue fern cafe", null))
    }

    @Test
    fun `min confidence turns weak guesses into unknown`() {
        val strict = DefaultMerchantNormaliser(allowedCategories = seedCategories, minConfidence = 0.9)
        assertEquals("dining", strict.category("swiggy", null))
        assertNull(strict.category("blue fern cafe", null))
    }

    @Test
    fun `deterministic across instances and repeated calls`() {
        val other = DefaultMerchantNormaliser(allowedCategories = seedCategories)
        for (args in cases()) {
            val raw = args.get()[0] as String
            val a = normaliser.categorise(normaliser.key(raw), null)
            repeat(3) { assertEquals(a, normaliser.categorise(normaliser.key(raw), null)) }
            assertEquals(a, other.categorise(other.key(raw), null))
        }
    }

    @Test
    fun `forCatalog takes the snapshot's categories`() {
        val n = DefaultMerchantNormaliser.forCatalog(sampleSnapshot)
        assertEquals(sampleCategories, n.allowedCategories)
        assertEquals("fuel", n.category(n.key("BPCL FUEL STATION MUMBAI"), null))
    }

    companion object {
        private val sampleSnapshot: CatalogSnapshot by lazy {
            val dir = File(requireNotNull(System.getProperty("fixtures.dir")) { "fixtures.dir not set" })
            CoreJson.decodeFromString(CatalogSnapshot.serializer(), dir.resolve("catalog/sample-snapshot.json").readText())
        }
        val sampleCategories: Set<String> by lazy { sampleSnapshot.spendCategories.map { it.id }.toSet() }
        val seedCategories: Set<String> get() = CatalogSeed.spendCategories

        @JvmStatic
        fun cases(): List<Arguments> = listOf(
            // fuel
            "INDIAN OIL CORPORATION LTD" to "fuel",
            "IOCL PETROL PUMP 0042" to "fuel",
            "HPCL FUEL STN MUMBAI" to "fuel",
            "BHARAT PETROLEUM CORP" to "fuel",
            "SHELL INDIA MARKETING" to "fuel",
            "NAYARA ENERGY PUNE" to "fuel",
            "JIO BP CHANDIGARH" to "fuel",
            "SAI KRUPA PETROLEUMS" to "fuel",
            "GANESH FILLING STATION" to "fuel",
            "HIGHWAY SERVICE STATION KM 42" to "fuel",
            "RAZ*SHRI BALAJI FUELS" to "fuel",
            // rent
            "CRED RENT" to "rent",
            "CREDRENT" to "rent",
            "NOBROKER TECHNOLOGIES" to "rent",
            "REDGIRAFFE" to "rent",
            "HOUSE RENT MARCH" to "rent",
            "PAYU*RENTPAY" to "rent",
            "STANZA LIVING" to "rent",
            "SAMPLE PAYING GUEST" to "rent",
            // wallet_load
            "MOBIKWIK" to "wallet_load",
            "FREECHARGE PAYMENT TECH" to "wallet_load",
            "PAYTM WALLET" to "wallet_load",
            "PAYTM ADD MONEY" to "wallet_load",
            "AMAZON PAY BALANCE" to "wallet_load",
            "OLA MONEY" to "wallet_load",
            "WALLET TOPUP 0098123" to "wallet_load",
            // utilities
            "BILLDESK*BESCOM" to "utilities",
            "BD-MSEDCL" to "utilities",
            "TATA POWER DDL" to "utilities",
            "ADANI ELECTRICITY MUMBAI LTD" to "utilities",
            "BSES RAJDHANI POWER" to "utilities",
            "MAHANAGAR GAS LTD" to "utilities",
            "INDANE GAS AGENCY" to "utilities",
            "HP GAS" to "utilities",
            "STATE ELECTRICITY BOARD" to "utilities",
            "BD*TPCODL" to "utilities",
            "SHREE SAI GAS AGENCY" to "utilities",
            "DELHI JAL BOARD" to "utilities",
            "SAMPLE NAGAR JAL NIGAM" to "utilities",
            "SAMPLE ELECTRICITY RECHARGE" to "utilities",
            // telecom (carved out of utilities)
            "AIRTEL POSTPAID" to "telecom",
            "BHARTI AIRTEL LTD" to "telecom",
            "AIRTEL RECHARGE" to "telecom",
            "JIO PREPAID RECHARGE" to "telecom",
            "RELIANCE JIO INFOCOMM LTD" to "telecom",
            "VODAFONE IDEA LTD" to "telecom",
            "VI PREPAID" to "telecom",
            "BSNL BROADBAND" to "telecom",
            "ACT FIBERNET BANGALORE" to "telecom",
            "TATA PLAY" to "telecom",
            "DISH TV RECHARGE" to "telecom",
            "SUN DIRECT" to "telecom",
            "SHREE GANESH BROADBAND" to "telecom",
            "SAMPLE CABLE NETWORK" to "telecom",
            "SAMPLE MOBILE RECHARGE" to "telecom",
            "PAYU*SAMPLE DTH RECHARGE" to "telecom",
            // insurance
            "LIC OF INDIA" to "insurance",
            "LIC" to "insurance",
            "HDFC LIFE INSURANCE CO" to "insurance",
            "ICICI LOMBARD GIC" to "insurance",
            "STAR HEALTH AND ALLIED INSURANCE" to "insurance",
            "POLICYBAZAAR INSURANCE BROKERS" to "insurance",
            "ACKO GENERAL INSURANCE" to "insurance",
            "SHIELD ASSURANCE CO" to "insurance",
            "INSURANCEDEKHO" to "insurance",
            "SAMPLE MEDICAL INSURANCE" to "insurance",
            // education
            "GREENWOOD PUBLIC SCHOOL" to "education",
            "SUNRISE INTERNATIONAL ACADEMY" to "education",
            "NORTHFIELD COLLEGE OF COMMERCE" to "education",
            "COURSERA" to "education",
            "UDEMY ONLINE COURSES" to "education",
            "PHYSICS WALLAH PVT LTD" to "education",
            "SHARMA TUITION CLASSES" to "education",
            "SARASWATI VIDYALAYA" to "education",
            "SAMPLE MEDICAL COLLEGE" to "education",
            "SAMPLE SCHOOL FEE" to "education",
            // government: fees, challans, fines, stamp duty, passport, RTO, municipal services (taxes are tax)
            "PASSPORT SEVA" to "government",
            "PARIVAHAN" to "government",
            "MUNICIPAL CORPORATION OF ZEDPUR" to "government",
            "TRAFFIC CHALLAN" to "government",
            "E CHALLAN" to "government",
            "GOVT OF MAHARASHTRA" to "government",
            "REGIONAL TRANSPORT OFFICE" to "government",
            "SHCIL ESTAMP" to "government",
            "BBMP" to "government",
            "NSDL" to "government",
            "EPFO" to "government",
            "SAMPLE DISTRICT COURT" to "government",
            // tax (carved out of government, D86): income tax, GST, TDS, property and other taxes, tax portals
            "INCOME TAX DEPARTMENT" to "tax",
            "BBMP PROPERTY TAX" to "tax",
            "PMC PROPERTY TAX" to "tax",
            "TIN NSDL" to "tax",
            "PROTEAN EGOV" to "tax",
            "ICEGATE" to "tax",
            "CBIC CUSTOMS DUTY" to "tax",
            "GSTN" to "tax",
            "SAMPLE PROFESSIONAL TAX" to "tax",
            "SAMPLE NAGAR NIGAM HOUSE TAX" to "tax",
            "SAMPLE ADVANCE TAX" to "tax",
            "SAMPLE TDS PAYMENT" to "tax",
            "SAMPLE ROAD TAX" to "tax",
            "MUNICIPAL CORPORATION TAX" to "tax",
            "BD*SAMPLE TAX PAYMENT" to "tax",
            // dining
            "SWIGGY" to "dining",
            "SWIGGY BANGALORE" to "dining",
            "ZOMATO LTD" to "dining",
            "RAZ*ZOMATO" to "dining",
            "DOMINOS PIZZA" to "dining",
            "DOMINO'S" to "dining",
            "MCDONALDS" to "dining",
            "KFC" to "dining",
            "STARBUCKS COFFEE" to "dining",
            "CAFE COFFEE DAY" to "dining",
            "BLUE FERN CAFE" to "dining",
            "GREEN LEAF RESTAURANT" to "dining",
            "PUNJABI DHABA NH 44" to "dining",
            "KESAR SWEETS" to "dining",
            "SQ *LITTLE OWL BAKERY" to "dining",
            "HOPS AND BARLEY BREWERY" to "dining",
            "Blue Kettle Café Pvt Ltd" to "dining",
            // groceries
            "BIGBASKET" to "groceries",
            "BIG BASKET" to "groceries",
            "BLINKIT" to "groceries",
            "ZEPTO MARKETPLACE PVT LTD" to "groceries",
            "SWIGGY INSTAMART" to "groceries",
            "DMART" to "groceries",
            "AVENUE SUPERMARTS LTD" to "groceries",
            "RELIANCE SMART BAZAAR" to "groceries",
            "AMAZON FRESH" to "groceries",
            "JIOMART" to "groceries",
            "SHREE RAM KIRANA STORE" to "groceries",
            "FRESHWAY SUPERMARKET" to "groceries",
            "OM PROVISION STORE" to "groceries",
            "DAILY BASKET SUPERMARKET" to "groceries",
            "AMAZON NOW" to "groceries",
            "FLIPKART MINUTES" to "groceries",
            "BB NOW" to "groceries",
            "VISHAL MEGA MART" to "groceries",
            "TRENT HYPERMARKET" to "groceries",
            "SHREE SAMPLE DEPARTMENTAL STORE" to "groceries",
            "SAMPLE DAIRY FARM" to "groceries",
            // online_shopping
            "AMAZON" to "online_shopping",
            "AMAZON.IN" to "online_shopping",
            "WWW.AMAZON.IN" to "online_shopping",
            "AMAZON SELLER SERVICES PVT LTD" to "online_shopping",
            "AMZN MKTP IN" to "online_shopping",
            "FLIPKART INTERNET PVT LTD" to "online_shopping",
            "PAYU*FLIPKART" to "online_shopping",
            "MYNTRA DESIGNS" to "online_shopping",
            "NYKAA E RETAIL" to "online_shopping",
            "AJIO" to "online_shopping",
            "MEESHO" to "online_shopping",
            "ZENTRO MART ONLINE STORE" to "online_shopping",
            // travel
            "IRCTC" to "travel",
            "IRCTC E TICKETING" to "travel",
            "MAKEMYTRIP INDIA PVT LTD" to "travel",
            "MAKE MY TRIP" to "travel",
            "INDIGO" to "travel",
            "INTERGLOBE AVIATION LTD" to "travel",
            "AIR INDIA" to "travel",
            "AIR INDIA EXPRESS" to "travel",
            "REDBUS" to "travel",
            "BOOKING.COM" to "travel",
            "SKYLINE TRAVELS" to "travel",
            "HARBOR TOURS AND TRAVELS" to "travel",
            "SEAVIEW RESORTS" to "travel",
            "IRCTC RAIL TICKET" to "travel",
            "SAMPLE AIRPORT HOTEL BOOKING" to "travel",
            // transport: cabs, metro, bus, parking (flights, hotels and rail stay travel; tolls are tolls)
            "UBER INDIA" to "transport",
            "UBER TRIP 4821" to "transport",
            "OLA CABS" to "transport",
            "ANI TECHNOLOGIES PVT LTD" to "transport",
            "RAPIDO" to "transport",
            "NAMMA YATRI" to "transport",
            "DMRC" to "transport",
            "DELHI METRO RAIL CORP" to "transport",
            "BMRCL" to "transport",
            "SAMPLE METRO CARD RECHARGE" to "transport",
            "KSRTC" to "transport",
            "BMTC BUS PASS" to "transport",
            "PARK PLUS" to "transport",
            "SAMPLE MALL PARKING" to "transport",
            "SAMPLE AIRPORT PARKING" to "transport",
            "SHIVA CAB SERVICES" to "transport",
            // tolls (carved out of transport, D86): toll plazas, expressways, FASTag recharges and issuers
            "NHAI FASTAG" to "tolls",
            "NHAI" to "tolls",
            "IHMCL" to "tolls",
            "ICICI FASTAG RECHARGE" to "tolls",
            "PAYTM FASTAG" to "tolls",
            "PHONEPE FASTAG" to "tolls",
            "PARK PLUS FASTAG" to "tolls",
            "SAMPLE TOLL PLAZA" to "tolls",
            "SAMPLE TOLL TAX" to "tolls",
            "SAMPLE EXPRESSWAY TOLL" to "tolls",
            "SAMPLE TOLLWAY PVT LTD" to "tolls",
            "ATAL SETU" to "tolls",
            "SAMPLE FASTAG" to "tolls",
            // unknown: ambiguous, blocked or meaningless
            "PAYTM" to null,
            "PHONEPE" to null,
            "GOOGLE PAY" to null,
            "AMAZON PAY" to null,
            "AMAZON WEB SERVICES" to null,
            "RAZORPAY" to null,
            "BILLDESK" to null,
            "CRED" to null,
            // jewellery
            "TANISHQ" to "jewellery",
            "KALYAN JEWELLERS" to "jewellery",
            "MALABAR GOLD AND DIAMONDS" to "jewellery",
            "SAMPLE JEWELLERS PVT LTD" to "jewellery",
            "SHREE SAMPLE GOLD PALACE" to "jewellery",
            "CARATLANE ONLINE" to "jewellery",
            "RAZ*SAMPLE ORNAMENTS" to "jewellery",
            // pharmacy
            "APOLLO PHARMACY" to "pharmacy",
            "SAMPLE MEDICALS" to "pharmacy",
            "SAMPLE CHEMIST AND DRUGGIST" to "pharmacy",
            "MEDPLUS MART" to "pharmacy",
            "PHARMEASY" to "pharmacy",
            "TATA 1MG" to "pharmacy",
            "NETMEDS.COM" to "pharmacy",
            "SHREE SAMPLE MEDICAL" to "pharmacy",
            "TRUEMEDS" to "pharmacy",
            "SAMPLE MEDICAL AND GENERAL STORES" to "pharmacy",
            // entertainment
            "PVR CINEMAS" to "entertainment",
            "PVR LTD" to "entertainment",
            "INOX LEISURE LTD" to "entertainment",
            "BOOKMYSHOW" to "entertainment",
            "BIGTREE ENTERTAINMENT PVT LTD" to "entertainment",
            "NETFLIX" to "entertainment",
            "NETFLIX.COM" to "entertainment",
            "SONYLIV" to "entertainment",
            "JIO CINEMA" to "entertainment",
            "SAMPLE TALKIES" to "entertainment",
            "SAMPLE MULTIPLEX" to "entertainment",
            "SAMPLE GAMING ZONE" to "entertainment",
            // healthcare: hospitals, clinics, diagnostics (medicines stay pharmacy)
            "APOLLO HOSPITALS ENTERPRISE" to "healthcare",
            "FORTIS HEALTHCARE LTD" to "healthcare",
            "MAX HEALTHCARE" to "healthcare",
            "MANIPAL HOSPITALS" to "healthcare",
            "DR LAL PATHLABS" to "healthcare",
            "THYROCARE" to "healthcare",
            "METROPOLIS HEALTHCARE" to "healthcare",
            "PRACTO" to "healthcare",
            "SAMPLE MULTISPECIALITY HOSPITAL" to "healthcare",
            "SAMPLE DENTAL CLINIC" to "healthcare",
            "SAMPLE DIAGNOSTIC CENTRE" to "healthcare",
            "SAMPLE MEDICAL CENTRE" to "healthcare",
            "SAMPLE INSTITUTE OF MEDICAL SCIENCES" to "healthcare",
            // apparel: clothing, footwear, department stores
            "SHOPPERS STOP" to "apparel",
            "LIFESTYLE INTERNATIONAL PVT LTD" to "apparel",
            "PANTALOONS" to "apparel",
            "WESTSIDE" to "apparel",
            "ZUDIO" to "apparel",
            "TRENT LTD" to "apparel",
            "MAX FASHION" to "apparel",
            "H&M" to "apparel",
            "MARKS & SPENCER" to "apparel",
            "BATA INDIA LTD" to "apparel",
            "BEWAKOOF" to "apparel",
            "SAMPLE GARMENTS" to "apparel",
            "SAMPLE SAREES AND SILKS" to "apparel",
            "SAMPLE FOOTWEAR" to "apparel",
            "SAMPLE DEPARTMENT STORE" to "apparel",
            // electronics
            "CROMA" to "electronics",
            "INFINITI RETAIL LTD" to "electronics",
            "RELIANCE DIGITAL" to "electronics",
            "VIJAY SALES" to "electronics",
            "POORVIKA MOBILES" to "electronics",
            "SAMSUNG INDIA ELECTRONICS" to "electronics",
            "ONEPLUS" to "electronics",
            "BOAT LIFESTYLE" to "electronics",
            "SAMPLE ELECTRONICS" to "electronics",
            "SAMPLE MOBILES" to "electronics",
            "SAMPLE HOME APPLIANCES" to "electronics",
            // gift_cards
            "WOOHOO" to "gift_cards",
            "QWIKCILVER" to "gift_cards",
            "GYFTR" to "gift_cards",
            "FLIPKART GIFT CARD" to "gift_cards",
            "SAMPLE GIFT VOUCHERS" to "gift_cards",
            "SAMPLE EGIFT" to "gift_cards",
            // gaming
            "DREAM11" to "gaming",
            "SPORTA TECHNOLOGIES PVT LTD" to "gaming",
            "MY11CIRCLE" to "gaming",
            "MPL" to "gaming",
            "WINZO GAMES" to "gaming",
            "RUMMYCIRCLE" to "gaming",
            "JUNGLEE RUMMY" to "gaming",
            "PLAYSTATION NETWORK" to "gaming",
            "SAMPLE FANTASY SPORTS" to "gaming",
            "SAMPLE GAMES PVT LTD" to "gaming",
            // donations
            "GIVEINDIA" to "donations",
            "KETTO" to "donations",
            "MILAAP" to "donations",
            "AKSHAYA PATRA" to "donations",
            "PM CARES FUND" to "donations",
            "ISKCON" to "donations",
            "TIRUMALA TIRUPATI DEVASTHANAMS" to "donations",
            "SAMPLE CHARITABLE TRUST" to "donations",
            "SHRI SAMPLE MANDIR" to "donations",
            "SAMPLE TEMPLE DONATION" to "donations",
            // investments
            "ZERODHA BROKING LTD" to "investments",
            "GROWW" to "investments",
            "UPSTOX" to "investments",
            "ANGEL ONE" to "investments",
            "PAYTM MONEY" to "investments",
            "ICICI PRUDENTIAL MUTUAL FUND" to "investments",
            "BSE STAR MF" to "investments",
            "NPS TRUST" to "investments",
            "INDIAN CLEARING CORPORATION" to "investments",
            "SAMPLE SECURITIES" to "investments",
            "SAMPLE MUTUAL FUND SIP" to "investments",
            // unknown: too broad, or a one-word brand inside an unrelated name
            "ONLINE PAYMENT" to null,
            "SAMPLE ONLINE PAYMENT" to null,
            "SHELL BEACH CAFE" to null,
            "GOLD LEAF CAFE" to null,
            "TITAN" to null,
            "CULT FIT" to null,
            "LOAN EMI" to null,
            "RENTOMOJO" to null,
            "LIC HOUSING FINANCE" to null,
            "HP" to null,
            "A K SHARMA" to null,
            "ZENTRO MART" to null,
            "XYZ ENTERPRISES" to null,
            "paytmqr2810050501@paytm" to null,
            "UPI/DR/412345678901/sample.payee@oksbi" to null,
            "SEA SHELL" to null,
            "CHICKEN BIRYANI CENTRE" to "dining",
            // boundaries of the new categories
            "ZEPTO CAFE" to "dining",
            "WALLET RECHARGE" to "wallet_load",
            "AIRTEL MONEY" to "wallet_load",
            "AIRTEL PAYMENTS BANK" to null,
            "INDIA POST PAYMENTS BANK" to null,
            "SAMSUNG PAY" to null,
            "SIMPL" to null,
            "CREDIT CARD BILL PAYMENT" to null,
            "FORTIS PHARMACY" to null,
            "SAMPLE HOSPITAL PHARMACY" to null,
            "METRO CASH AND CARRY" to "groceries",
            "METRO SHOES" to "apparel",
            "SAMPLE TAX CONSULTANTS" to null,
            "SAMPLE AMC SERVICES" to null,
            "SAMPLE GIFT SHOP" to null,
            "SAMPLE FOUNDATION SCHOOL" to "education",
            "SAMPLE VIDYA MANDIR" to "education",
            "SAMPLE TEMPLE VIEW RESTAURANT" to "dining",
            "INDIA POST" to "government",
        ).map { (raw, category) -> Arguments.of(raw, category) }
    }
}
