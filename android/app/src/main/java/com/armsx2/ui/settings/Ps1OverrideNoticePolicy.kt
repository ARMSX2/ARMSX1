package com.armsx2.ui.settings

/** Cheat selections are intentionally game-local, not an unexpected global override. */
internal object Ps1OverrideNoticePolicy {
    fun isCheatSetting(key: String): Boolean = key.startsWith("cheats.")

    // Settings that no longer have a row, because nothing reads them. A game's saved file keeps its
    // old lines, but they are not worth announcing: they change nothing and there is no row to visit.
    private val RETIRED = setOf(
        "input.analog_mode_default", "bios.override_file", "bios.resolved_file",
        "video.accurate_mask_bit", "video.accurate_dither", "video.deinterlace", "video.wide_upscale",
        "video.software_readbacks", "video.texture_preload", "video.shader_precompile",
        "video.threaded_gl_submission", "video.threaded_hardware_backend", "video.software_gpu_thread",
        "video.optimal_frame_pacing", "video.sync_host_refresh", "video.reduce_input_latency",
        "video.frame_time_buffer_ms", "video.max_queued_frames",
        "cpu.fastmem_mode", "cpu.block_linking", "cpu.instruction_cache", "cpu.fastmem_rewrite",
        "cpu.cd_read_thread", "audio.driver", "paths.expansion_rom", "paths.default_psx_exe",
    )

    fun visibleSettings(overrides: Map<String, String>): Map<String, String> =
        overrides.filterKeys { it !in RETIRED }

    fun visibleOverrides(overrides: Map<String, String>): Map<String, String> =
        visibleSettings(overrides).filterKeys { !isCheatSetting(it) }
}
