package com.armsx2.ui.settings

import com.armsx2.config.Ps1Settings
import com.armsx2.navigation.SettingsCategory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Ps1PerformanceRowsTest {
    @Test fun performanceTabResetIncludesTheCpuOptions() {
        assertTrue(ps1KeysForCategory(SettingsCategory.Performance).containsAll(listOf(
            "cpu.overclock", "cpu.execution_mode")))
    }
    @Test fun rowsForThingsTheEngineDoesNotHaveAreGone() {
        val rows = SettingsCategory.entries.flatMap { ps1KeysForCategory(it) }
        for (key in listOf("cpu.fastmem_mode", "video.shader_precompile", "video.optimal_frame_pacing",
            "video.wide_upscale", "video.software_readbacks", "audio.driver", "paths.expansion_rom")) {
            assertFalse(key, key in rows)
            // A game that still has one saved is not told about an override it cannot find.
            assertTrue(key, Ps1OverrideNoticePolicy.visibleSettings(mapOf(key to "x")).isEmpty())
        }
    }
    @Test fun oldOpenGlBackendsShowAsOpenGl() {
        val gl = Ps1Settings.GPU_BACKENDS.indexOf(Ps1Settings.GPU_OPENGL)
        for (old in listOf("angle", "sdl-accelerated", "opengl")) assertEquals(gl, Ps1Settings.gpuBackendIndex(old))
        assertEquals(Ps1Settings.GPU_BACKENDS.size, Ps1Settings.GPU_BACKEND_LABELS.size)
    }
    @Test fun performanceTabResetIncludesTheSpeedOptions() {
        assertTrue(ps1KeysForCategory(SettingsCategory.Performance).containsAll(listOf(
            "runtime.frame_limit", "runtime.speed_percent", "runtime.fps_limit", "runtime.frame_skip",
            "runtime.fast_forward_speed")))
    }
    @Test fun frameGenerationMovedToThePerformanceTab() {
        assertTrue("video.frame_generation" in ps1KeysForCategory(SettingsCategory.Performance))
        assertFalse("video.frame_generation" in ps1KeysForCategory(SettingsCategory.Graphics))
    }
    @Test fun movedRowsLeaveTheirOldTabs() {
        val video = ps1KeysForCategory(SettingsCategory.Graphics)
        assertTrue(ps1KeysForCategory(SettingsCategory.Performance).none { it in video })
        assertTrue("console.region" in ps1KeysForCategory(SettingsCategory.Bios))
        assertFalse("cpu.fast_boot" in ps1KeysForCategory(SettingsCategory.Performance))
        assertTrue("cpu.fast_boot" in ps1KeysForCategory(SettingsCategory.Bios))
    }
}
