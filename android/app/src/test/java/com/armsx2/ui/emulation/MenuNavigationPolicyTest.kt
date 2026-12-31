package com.armsx2.ui.emulation

import com.armsx2.ui.settings.SettingsControllerNav
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class MenuNavigationPolicyTest {
    private val ids = listOf("save", "load", "below")

    @Before fun layOutARowOfTwoAboveAFullWidthRow() {
        SettingsControllerNav.activeLayer.value = null
        SettingsControllerNav.clearSelection()
        ids.forEach { SettingsControllerNav.register(it) }
        SettingsControllerNav.setPosition("save", 0f, 100f)
        SettingsControllerNav.setPosition("load", 400f, 100f)
        SettingsControllerNav.setPosition("below", 0f, 300f)
    }

    @After fun clear() {
        SettingsControllerNav.clearSelection()
        ids.forEach(SettingsControllerNav::unregister)
    }

    @Test fun rightReachesLoadStateBeforeTheSideTabs() {
        assertEquals(MenuNavigationPolicy.Move.RightOrExitContent,
            MenuNavigationPolicy.move(horizontalTabs = false, inContent = true, dx = 1, dy = 0))
        SettingsControllerNav.selectById("save")
        assertTrue(SettingsControllerNav.moveSpatial(1, 0, wrap = false))
        assertEquals("load", SettingsControllerNav.currentSelectedId())
        // Nothing further right: the caller leaves for the tabs, and the selection has not wrapped down.
        assertFalse(SettingsControllerNav.moveSpatial(1, 0, wrap = false))
        assertEquals("load", SettingsControllerNav.currentSelectedId())
    }

    @Test fun leftReachesTheFirstOfARowBeforeTheTabList() {
        SettingsControllerNav.selectById("load")
        assertTrue(SettingsControllerNav.moveSpatial(-1, 0, wrap = false))
        assertEquals("save", SettingsControllerNav.currentSelectedId())
        assertFalse(SettingsControllerNav.moveSpatial(-1, 0, wrap = false))
    }

    @Test fun rowsStillWrapElsewhere() {
        SettingsControllerNav.selectById("load")
        assertTrue(SettingsControllerNav.moveSpatial(1, 0))
        assertEquals("below", SettingsControllerNav.currentSelectedId())
    }
}
