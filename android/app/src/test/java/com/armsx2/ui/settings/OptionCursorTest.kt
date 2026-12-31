package com.armsx2.ui.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OptionCursorTest {
    @Test fun arrowsWalkTheOptionsAndLeaveAtTheEnds() {
        val cursor = OptionCursor()
        assertEquals(1, cursor.shown(1, 4))
        assertTrue(cursor.step(-1, 1, 4))
        assertEquals(0, cursor.choice(1, 4))
        assertFalse(cursor.step(-1, 1, 4))
        repeat(3) { assertTrue(cursor.step(1, 1, 4)) }
        assertFalse(cursor.step(1, 1, 4))
        assertEquals(3, cursor.choice(1, 4))
    }

    @Test fun confirmWithoutMovingStillGoesRound() {
        val cursor = OptionCursor()
        assertEquals(0, cursor.choice(3, 4))
        cursor.step(-1, 3, 4)
        cursor.reset()
        assertEquals(3, cursor.shown(3, 4))
    }
}
