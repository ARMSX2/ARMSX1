package com.armsx2.ui.settingshub

import com.armsx2.i18n.EN
import com.armsx2.navigation.SettingsCategory
import com.armsx2.ui.settings.SettingsJump
import com.armsx2.ui.settings.SettingsSectionHandle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsSearchIndexTest {
    @Test fun everyEntryHasAName() {
        SETTINGS_SEARCH_INDEX.filter { it.isI18nKey }.forEach { assertTrue(it.text, it.text in EN) }
    }

    @Test fun nothingIsListedTwiceOnOnePage() {
        val seen = SETTINGS_SEARCH_INDEX.map { it.text to it.category }
        assertEquals(seen.distinct(), seen)
    }

    @Test fun appWideCustomisationIsLeftOutOfAGamesSettings() {
        val bar = SETTINGS_SEARCH_INDEX.single { it.text == "window.settingsTopBar" }
        assertTrue(bar.reachable(gameSpecific = false, pages = false))
        assertFalse(bar.reachable(gameSpecific = true, pages = false))
    }

    @Test fun bigPicturesGameSettingsOnlyFindTheirOwnPages() {
        val dual = SETTINGS_SEARCH_INDEX.single { it.text == "overlay.dualScreen.label" }
        assertEquals(SettingsCategory.DualScreen, dual.category)
        assertTrue(dual.reachable(gameSpecific = true, pages = false))
        assertFalse(dual.reachable(gameSpecific = true, pages = true))
    }

    @Test fun rowsAreMatchedByTheirWholeLabel() {
        assertTrue(SettingsJump.matches("toggle:Covers", "Covers"))
        assertTrue(SettingsJump.matches("slider:Covers:123", "Covers"))
        assertTrue(SettingsJump.matches("section.Covers", "Covers"))
        assertFalse(SettingsJump.matches("toggle:Covers on the wheel", "Covers"))
    }

    @Test fun sectionsOpenFromTheOutsideIn() {
        var outer = false
        var inner = false
        val outside = SettingsSectionHandle(null, { outer }, { outer = true })
        val inside = SettingsSectionHandle(outside, { inner }, { inner = true })
        assertFalse(inside.shown)
        inside.openNext()
        assertTrue(outer)
        assertFalse(inner)
        inside.openNext()
        assertTrue(inside.shown)
    }
}
