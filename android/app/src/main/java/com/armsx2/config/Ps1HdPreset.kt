package com.armsx2.config

/** Shortcuts over existing video settings, not a new persisted layer or texture pack. */
enum class Ps1HdPreset(val scale: Int, val labelKey: String) {
    NATIVE(1, "renderer.hdPreset.native"),
    HD_2X(2, "renderer.hdPreset.2x"),
    HD_3X(3, "renderer.hdPreset.3x"),
    HD_4X(4, "renderer.hdPreset.4x"),
    /** The most PSX Lab renders, as on the Internal resolution slider and the in-game menu. */
    HD_5X(5, "renderer.hdPreset.5x");

    fun applyTo(settings: Ps1Settings): Ps1Settings = settings.copy(
        internalScale = scale,
        // Native means native resolution, not disabling a user's hardware renderer/PGXP/packs.
        hwRasterizer = settings.hwRasterizer || scale > 1,
        downsample = 0,
    )

    companion object {
        /** No matching chip is selected when manual resolution/downsampling is custom. */
        fun selected(settings: Ps1Settings): Ps1HdPreset? {
            val scale = if (settings.hwRasterizer) settings.internalScale else 1
            return entries.firstOrNull { it.scale == scale && settings.downsample == 0 }
        }
    }
}
