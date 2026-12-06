package com.armsx2.ui.bigpicture

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.MonthDay
import java.time.temporal.TemporalAdjusters

/**
 * Settings > Customisation > Holiday looks: which holiday look (by [Look.key]) belongs to a date,
 * or null for none. Fixed-date holidays are by calendar; Easter is calculated; Lunar New Year,
 * Diwali and Hanukkah follow other calendars, so their start dates come from a table (through 2035;
 * after that those three simply don't switch on). Where two overlap, the shorter, more specific
 * one wins, except that Christmas Eve to Boxing Day is always Christmas.
 */
internal object BigPictureHolidays {
    fun lookFor(date: LocalDate): String? {
        val md = MonthDay.from(date)
        fun between(from: MonthDay, to: MonthDay) = !md.isBefore(from) && !md.isAfter(to)
        fun near(start: LocalDate?, before: Long, after: Long) =
            start != null && !date.isBefore(start.minusDays(before)) && !date.isAfter(start.plusDays(after))
        val year = date.year
        return when {
            md >= MonthDay.of(12, 31) || md <= MonthDay.of(1, 2) -> "newyear"
            between(MonthDay.of(12, 24), MonthDay.of(12, 26)) -> "christmas"
            between(MonthDay.of(2, 10), MonthDay.of(2, 14)) -> "valentine"
            between(MonthDay.of(3, 14), MonthDay.of(3, 17)) -> "stpatrick"
            near(easter(year), 4, 1) -> "easter"
            near(DIWALI[year], 2, 2) -> "diwali"
            near(LUNAR_NEW_YEAR[year], 3, 7) -> "lunar"
            near(HANUKKAH[year], 0, 8) -> "hanukkah"
            between(MonthDay.of(10, 24), MonthDay.of(10, 31)) -> "halloween"
            near(thanksgiving(year), 3, 1) -> "harvest"
            between(MonthDay.of(12, 1), MonthDay.of(12, 23)) -> "christmas"
            between(MonthDay.of(9, 20), MonthDay.of(10, 15)) -> "harvest"
            else -> null
        }
    }

    /** Western Easter Sunday (the anonymous Gregorian computus). */
    fun easter(year: Int): LocalDate {
        val a = year % 19
        val b = year / 100
        val c = year % 100
        val d = b / 4
        val e = b % 4
        val f = (b + 8) / 25
        val g = (b - f + 1) / 3
        val h = (19 * a + b - d - g + 15) % 30
        val i = c / 4
        val k = c % 4
        val l = (32 + 2 * e + 2 * i - h - k) % 7
        val m = (a + 11 * h + 22 * l) / 451
        val month = (h + l - 7 * m + 114) / 31
        val day = (h + l - 7 * m + 114) % 31 + 1
        return LocalDate.of(year, month, day)
    }

    /** US Thanksgiving: the fourth Thursday of November. */
    private fun thanksgiving(year: Int): LocalDate =
        LocalDate.of(year, 11, 1).with(TemporalAdjusters.dayOfWeekInMonth(4, DayOfWeek.THURSDAY))

    private fun dates(vararg days: String): Map<Int, LocalDate> =
        days.map(LocalDate::parse).associateBy { it.year }

    private val LUNAR_NEW_YEAR = dates(
        "2025-01-29", "2026-02-17", "2027-02-06", "2028-01-26", "2029-02-13", "2030-02-03",
        "2031-01-23", "2032-02-11", "2033-01-31", "2034-02-19", "2035-02-08",
    )
    private val DIWALI = dates(
        "2025-10-20", "2026-11-08", "2027-10-29", "2028-10-17", "2029-11-05", "2030-10-26",
        "2031-11-14", "2032-11-02", "2033-10-22", "2034-11-10", "2035-10-30",
    )
    /** The first night of Hanukkah. */
    private val HANUKKAH = dates(
        "2025-12-14", "2026-12-04", "2027-12-24", "2028-12-12", "2029-12-01", "2030-12-20",
        "2031-12-09", "2032-11-27", "2033-12-16", "2034-12-06", "2035-12-25",
    )
}
