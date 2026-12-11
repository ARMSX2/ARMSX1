package com.armsx2.config

import com.armsx2.i18n.EN
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Ps1HdPresetTest {
    @Test fun everyResolutionTheEngineRendersHasAPreset() {
        assertEquals(listOf(1, 2, 3, 4, 5), Ps1HdPreset.entries.map { it.scale })
        Ps1HdPreset.entries.forEach { assertTrue(it.labelKey, it.labelKey in EN) }
    }

    @Test fun pickingAPresetShowsItAsPicked() {
        Ps1HdPreset.entries.forEach {
            assertEquals(it, Ps1HdPreset.selected(it.applyTo(Ps1Settings())))
        }
    }

    @Test fun downsamplingIsCustom() {
        val settings = Ps1HdPreset.HD_5X.applyTo(Ps1Settings()).copy(downsample = 2)
        assertNull(Ps1HdPreset.selected(settings))
    }
}
