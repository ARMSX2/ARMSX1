package com.armsx2.ui.touch

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TouchControlsAutoHideTest {
    @Test fun autoHidesOverTheGameWhenAControllerIsUsed() {
        assertTrue(hidesOnController(mode = 11, onSecondScreen = false))
    }

    @Test fun autoKeepsTheControlsOnASecondScreen() {
        assertFalse(hidesOnController(mode = 11, onSecondScreen = true))
    }

    @Test fun timedModesLeaveHidingToTheTimer() {
        for (mode in 0..10) assertFalse(hidesOnController(mode, onSecondScreen = false))
    }
}
