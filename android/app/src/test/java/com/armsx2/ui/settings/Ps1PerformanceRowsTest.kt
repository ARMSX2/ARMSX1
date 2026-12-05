package com.armsx2.ui.settings

import com.armsx2.navigation.SettingsCategory
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Ps1PerformanceRowsTest {
    @Test fun performanceTabResetIncludesTheCpuOptions() {
        assertTrue(ps1KeysForCategory(SettingsCategory.Performance).containsAll(listOf(
            "cpu.fastmem_mode", "cpu.block_linking", "cpu.instruction_cache", "cpu.fastmem_rewrite", "cpu.cd_read_thread",
            "cpu.overclock", "cpu.execution_mode")))
    }
    @Test fun performanceTabResetIncludesTheGpuOptions() {
        assertTrue(ps1KeysForCategory(SettingsCategory.Performance).containsAll(listOf(
            "video.threaded_gl_submission", "video.threaded_hardware_backend", "video.software_gpu_thread", "video.software_readbacks",
            "video.shader_precompile", "video.texture_preload")))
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
        val emulation = ps1KeysForCategory(SettingsCategory.Emulation)
        assertTrue(ps1KeysForCategory(SettingsCategory.Performance).none { it in video || it in emulation })
        assertTrue("console.region" in ps1KeysForCategory(SettingsCategory.Bios))
        assertFalse("cpu.fast_boot" in emulation)
        assertTrue("cpu.fast_boot" in ps1KeysForCategory(SettingsCategory.Bios))
    }
}
