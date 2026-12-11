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

    @Test fun neverHidesThePadOverTheGameOnly() {
        assertFalse(padShown(edit = false, mode = 0, visible = true, onSecondScreen = false))
        assertTrue(padShown(edit = false, mode = 0, visible = true, onSecondScreen = true))
    }

    @Test fun theInGameSwitchStillHidesThePadOnASecondScreen() {
        assertFalse(padShown(edit = false, mode = 11, visible = false, onSecondScreen = true))
    }

    @Test fun editingAlwaysShowsThePad() {
        assertTrue(padShown(edit = true, mode = 0, visible = false, onSecondScreen = false))
    }
}
