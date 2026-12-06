package com.armsx2.ui.bigpicture

import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BigPictureHolidaysTest {
    private fun on(date: String) = BigPictureHolidays.lookFor(LocalDate.parse(date))

    @Test
    fun easterMatchesKnownDates() {
        assertEquals(LocalDate.parse("2024-03-31"), BigPictureHolidays.easter(2024))
        assertEquals(LocalDate.parse("2025-04-20"), BigPictureHolidays.easter(2025))
        assertEquals(LocalDate.parse("2026-04-05"), BigPictureHolidays.easter(2026))
        assertEquals(LocalDate.parse("2027-03-28"), BigPictureHolidays.easter(2027))
    }

    @Test
    fun fixedHolidays() {
        assertEquals("newyear", on("2026-12-31"))
        assertEquals("newyear", on("2027-01-02"))
        assertEquals("valentine", on("2026-02-14"))
        assertEquals("stpatrick", on("2026-03-17"))
        assertEquals("halloween", on("2026-10-31"))
        assertEquals("christmas", on("2026-12-25"))
        assertEquals("easter", on("2026-04-05"))
    }

    @Test
    fun movingHolidaysAndOverlaps() {
        assertEquals("lunar", on("2026-02-18"))
        assertEquals("diwali", on("2026-11-08"))
        // December is Christmas, from the 1st to Boxing Day.
        assertEquals("christmas", on("2026-12-01"))
        assertEquals("christmas", on("2026-12-06"))
        assertEquals("christmas", on("2027-12-26"))
        assertNull(on("2027-12-27"))
        // US Thanksgiving week is Harvest.
        assertEquals("harvest", on("2026-11-26"))
    }

    @Test
    fun ordinaryDaysHaveNone() {
        assertNull(on("2026-06-15"))
        assertNull(on("2026-08-01"))
    }
}
