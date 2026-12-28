package com.armsx2.ui.home

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GameMenuPlacesTest {
    private fun check(name: String, width: Float, height: Float, beside: Boolean) {
        val p = GameMenuPlaces.of(width, height)
        assertEquals(name, beside, p.beside)
        assertEquals("$name: cover in the middle", width / 2, p.coverX + p.coverSize / 2, 0.01f)
        assertTrue("$name: cover on screen", p.coverX >= 0 && p.coverY >= 0 && p.coverY + p.coverSize <= height)
        assertTrue("$name: menu on screen", p.menuX >= 0 && p.menuX + p.menuWidth <= width && p.menuY + p.menuHeight <= height)
        assertTrue("$name: menu readable $p", p.menuWidth >= 229f && p.menuHeight >= 180f)
        if (beside) {
            assertTrue("$name: right of the cover", p.menuX >= p.coverX + p.coverSize)
            assertEquals("$name: cover halfway down", height / 2, p.coverY + p.coverSize / 2, 0.01f)
        } else assertTrue("$name: under the cover", p.menuY >= p.coverY + p.coverSize)
    }

    @Test fun coverIsCentredAndTheMenuFitsBesideOrUnderIt() {
        check("Odin 3", 832f, 468f, true)
        check("phone on its side", 800f, 360f, true)
        check("small phone on its side", 640f, 360f, true)
        check("tablet", 1280f, 800f, true)
        check("TV", 960f, 540f, true)
        check("phone upright", 411f, 891f, false)
        check("small phone upright", 320f, 568f, false)
        check("square second screen", 540f, 480f, false)
    }
}
