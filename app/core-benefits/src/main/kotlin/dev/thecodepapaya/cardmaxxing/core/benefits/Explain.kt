package dev.thecodepapaya.cardmaxxing.core.benefits

import dev.thecodepapaya.cardmaxxing.core.model.BenefitType
import dev.thecodepapaya.cardmaxxing.core.model.catalog.EarnUnit
import dev.thecodepapaya.cardmaxxing.core.model.catalog.PeriodType

/** Building blocks of the explanation templates in catalog-schema.md section 4.9. */
object Explain {
    /** Indian digit grouping of a non-negative integer: last three digits, then groups of two. */
    fun indianGrouping(n: Long): String {
        if (n < 0) return "-" + indianGrouping(-n)
        val s = n.toString()
        if (s.length <= 3) return s
        val head = s.substring(0, s.length - 3)
        val tail = s.substring(s.length - 3)
        val groups = ArrayList<String>()
        var end = head.length
        while (end > 0) {
            val start = maxOf(0, end - 2)
            groups.add(head.substring(start, end))
            end = start
        }
        return groups.asReversed().joinToString(",") + "," + tail
    }

    /** `₹1,02,000`, `₹324.99`: paise digits only when non-zero. */
    fun money(paise: Long): String {
        if (paise < 0) return "-" + money(-paise)
        val rupees = paise / 100
        val rest = paise % 100
        val base = "₹" + indianGrouping(rupees)
        return if (rest == 0L) base else base + "." + rest.toString().padStart(2, '0')
    }

    fun pts(n: Long): String = indianGrouping(n) + if (n == 1L) " point" else " points"

    fun unit(unit: EarnUnit, v: Long): String = when (unit) {
        EarnUnit.PAISE -> money(v)
        EarnUnit.POINTS -> pts(v)
    }

    /**
     * Lounge nouns per the spec. The schema also lets `welcome_benefit` and `other` rules carry a quota, for which the
     * spec defines no noun; those read "use"/"uses" (reported as a spec gap).
     */
    fun noun(type: BenefitType, n: Int): String {
        val base = when (type) {
            BenefitType.DOMESTIC_AIRPORT_LOUNGE -> "domestic airport lounge visit"
            BenefitType.INTERNATIONAL_AIRPORT_LOUNGE -> "international airport lounge visit"
            BenefitType.AIRPORT_LOUNGE -> "airport lounge visit"
            BenefitType.RAILWAY_LOUNGE -> "railway lounge visit"
            else -> "use"
        }
        return if (n == 1) base else base + "s"
    }

    fun thisPeriod(type: PeriodType): String = when (type) {
        PeriodType.CALENDAR_MONTH -> "this month"
        PeriodType.CALENDAR_QUARTER -> "this quarter"
        PeriodType.CALENDAR_YEAR -> "this year"
        PeriodType.STATEMENT_CYCLE -> "this statement cycle"
        PeriodType.CARD_ANNIVERSARY_YEAR -> "this card year"
    }

    fun lastPeriod(type: PeriodType): String = when (type) {
        PeriodType.CALENDAR_MONTH -> "last month"
        PeriodType.CALENDAR_QUARTER -> "last quarter"
        PeriodType.CALENDAR_YEAR -> "last year"
        PeriodType.STATEMENT_CYCLE -> "last statement cycle"
        PeriodType.CARD_ANNIVERSARY_YEAR -> "last card year"
    }
}
