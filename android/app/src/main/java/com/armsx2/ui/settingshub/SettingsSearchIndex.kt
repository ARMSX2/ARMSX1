// SPDX-License-Identifier: GPL-3.0+
package com.armsx2.ui.settingshub

import com.armsx2.navigation.SettingsCategory

/**
 * Settings-search index: the label of every settings-row widget
 * (ToggleRow/IntSliderRow/SegmentedRow/CollapsibleSection/...) in each settings tab, mapped to its
 * hosting category. Labels that are i18n keys are resolved (and matched against the English source
 * too, so search works in every language); raw-literal labels are matched as-is.
 *
 * Trimmed for the PS1 port. Roughly 180 PCSX2 entries were removed here (GS hacks, VU/EE clamps and
 * round modes, DEV9 networking, SPU2, the emulator OSD toggles, PNACH patches) because the tabs that
 * hosted them are gone: a stale entry is not harmless, it hands the user a search hit that switches
 * to a tab and then fails to find the row, which reads as a broken search. The PS1 rows are i18n
 * keys now that their tabs are: the jump matches on the RENDERED label, so an English literal here
 * would miss every row in every other language.
 */
internal data class SettingsSearchEntry(
    val text: String,
    val isI18nKey: Boolean,
    val category: SettingsCategory,
    /** App-wide rows on a tab that also shows for a game, where they are left out. */
    val globalOnly: Boolean = false,
) {
    /** Whether the open Settings has this row: a game's own or the main ones, Big Picture's pages or not. */
    fun reachable(gameSpecific: Boolean, pages: Boolean): Boolean =
        !(globalOnly && gameSpecific) &&
            if (pages) bigPictureCategoryVisible(category, gameSpecific) else settingsCategoryVisible(category, gameSpecific)
}

internal val SETTINGS_SEARCH_INDEX: List<SettingsSearchEntry> = listOf(
    SettingsSearchEntry("games.overflow.setup", true, SettingsCategory.General),
    SettingsSearchEntry("app.bootLogo", true, SettingsCategory.General),
    SettingsSearchEntry("app.library.search", true, SettingsCategory.General),
    SettingsSearchEntry("app.library.recents", true, SettingsCategory.General),
    SettingsSearchEntry("app.library.collections", true, SettingsCategory.General),
    SettingsSearchEntry("app.library.letterBar", true, SettingsCategory.General),
    SettingsSearchEntry("app.library.coverSize", true, SettingsCategory.General),
    SettingsSearchEntry("games.overflow.gridNames", true, SettingsCategory.General),
    SettingsSearchEntry("app.backup.export", true, SettingsCategory.General),
    SettingsSearchEntry("app.backup.import", true, SettingsCategory.General),
    SettingsSearchEntry("app.blockHome", true, SettingsCategory.General),
    SettingsSearchEntry("app.toolbarPosition", true, SettingsCategory.General),
    SettingsSearchEntry("app.launcherRotation", true, SettingsCategory.General),
    SettingsSearchEntry("app.menuSfx", true, SettingsCategory.General),
    SettingsSearchEntry("app.interface.style", true, SettingsCategory.General),
    SettingsSearchEntry("app.theme", true, SettingsCategory.General),
    SettingsSearchEntry("app.bg.style", true, SettingsCategory.General),
    SettingsSearchEntry("app.shareRecentGames", true, SettingsCategory.General),
    SettingsSearchEntry("app.libraryMusic", true, SettingsCategory.General),
    SettingsSearchEntry("app.pauseMusic", true, SettingsCategory.General),
    SettingsSearchEntry("app.library.opacity", true, SettingsCategory.General),
    SettingsSearchEntry("app.logs", true, SettingsCategory.General),
    SettingsSearchEntry("bigPicture.startIn", true, SettingsCategory.General),
    // Customisation and Themes
    SettingsSearchEntry("skins.title", true, SettingsCategory.Customisation),
    SettingsSearchEntry("customisation.animations", true, SettingsCategory.Customisation, globalOnly = true),
    SettingsSearchEntry("anim.background", true, SettingsCategory.Customisation, globalOnly = true),
    SettingsSearchEntry("anim.covers", true, SettingsCategory.Customisation, globalOnly = true),
    SettingsSearchEntry("anim.coverFlight", true, SettingsCategory.Customisation, globalOnly = true),
    SettingsSearchEntry("anim.spinDiscs", true, SettingsCategory.Customisation, globalOnly = true),
    SettingsSearchEntry("anim.transitions", true, SettingsCategory.Customisation, globalOnly = true),
    SettingsSearchEntry("anim.speed", true, SettingsCategory.Customisation, globalOnly = true),
    SettingsSearchEntry("customisation.holidays", true, SettingsCategory.Customisation, globalOnly = true),
    SettingsSearchEntry("holidays.auto", true, SettingsCategory.Customisation, globalOnly = true),
    SettingsSearchEntry("customisation.bigPicture", true, SettingsCategory.Customisation, globalOnly = true),
    SettingsSearchEntry("bigPicture.showHints", true, SettingsCategory.Customisation, globalOnly = true),
    SettingsSearchEntry("bigPicture.showLogos", true, SettingsCategory.Customisation, globalOnly = true),
    SettingsSearchEntry("bigPicture.covers", true, SettingsCategory.Customisation, globalOnly = true),
    SettingsSearchEntry("bigPicture.coverSize", true, SettingsCategory.Customisation, globalOnly = true),
    SettingsSearchEntry("bigPicture.logoSize", true, SettingsCategory.Customisation, globalOnly = true),
    SettingsSearchEntry("customisation.windows", true, SettingsCategory.Customisation, globalOnly = true),
    SettingsSearchEntry("window.settingsTopBar", true, SettingsCategory.Customisation, globalOnly = true),
    SettingsSearchEntry("window.style", true, SettingsCategory.Customisation, globalOnly = true),
    SettingsSearchEntry("bigPicture.music", true, SettingsCategory.Themes),
    SettingsSearchEntry("themes.looks", true, SettingsCategory.Themes),
    SettingsSearchEntry("memcard.title", true, SettingsCategory.MemoryCards),
    SettingsSearchEntry("memcard.slot1", true, SettingsCategory.MemoryCards),
    SettingsSearchEntry("memcard.slot2", true, SettingsCategory.MemoryCards),
    SettingsSearchEntry("pad.rumble.label", true, SettingsCategory.Controls),
    SettingsSearchEntry("pad.controllerType.player1", true, SettingsCategory.Controls),
    SettingsSearchEntry("pad.controllerType.player2", true, SettingsCategory.Controls),
    SettingsSearchEntry("pad.gyro.mode.label", true, SettingsCategory.Controls),
    SettingsSearchEntry("pad.gyro.sensitivity.label", true, SettingsCategory.Controls),
    SettingsSearchEntry("pad.gyro.smoothing.label", true, SettingsCategory.Controls),
    SettingsSearchEntry("pad.gyro.invertX.label", true, SettingsCategory.Controls),
    SettingsSearchEntry("pad.gyro.invertY.label", true, SettingsCategory.Controls),
    SettingsSearchEntry("pad.multiplayer.label", true, SettingsCategory.Controls),
    SettingsSearchEntry("pad.multiplayer.advanced", true, SettingsCategory.Controls),
    SettingsSearchEntry("pad.leftStick.swapXY.label", true, SettingsCategory.Controls),
    SettingsSearchEntry("pad.leftStick.invertX.label", true, SettingsCategory.Controls),
    SettingsSearchEntry("pad.leftStick.invertY.label", true, SettingsCategory.Controls),
    SettingsSearchEntry("pad.rightStick.swapXY.label", true, SettingsCategory.Controls),
    SettingsSearchEntry("pad.rightStick.invertX.label", true, SettingsCategory.Controls),
    SettingsSearchEntry("pad.rightStick.invertY.label", true, SettingsCategory.Controls),
    SettingsSearchEntry("pad.dpadAsLeftStick.label", true, SettingsCategory.Controls),
    SettingsSearchEntry("pad.touchHaptics.label", true, SettingsCategory.Controls),
    SettingsSearchEntry("pad.onScreenControls.label", true, SettingsCategory.Controls),
    SettingsSearchEntry("touch.editor.multiTouchOn", true, SettingsCategory.Controls),
    SettingsSearchEntry("pad.stickFeel.deadzone.label", true, SettingsCategory.Controls),
    SettingsSearchEntry("pad.stickFeel.outerDeadzone.label", true, SettingsCategory.Controls),
    SettingsSearchEntry("pad.stickFeel.antiDeadzone.label", true, SettingsCategory.Controls),
    SettingsSearchEntry("pad.stickFeel.sensitivity.label", true, SettingsCategory.Controls),
    SettingsSearchEntry("pad.stickFeel.acceleration.label", true, SettingsCategory.Controls),
    SettingsSearchEntry("pad.editing.label", true, SettingsCategory.Controls),
    SettingsSearchEntry("pad.leftStick.label", true, SettingsCategory.Controls),
    SettingsSearchEntry("pad.rightStick.label", true, SettingsCategory.Controls),
    SettingsSearchEntry("pad.section.playerRumble", true, SettingsCategory.Controls),
    SettingsSearchEntry("pad.section.analogSticks", true, SettingsCategory.Controls),
    SettingsSearchEntry("pad.section.buttonMapping", true, SettingsCategory.Controls),
    SettingsSearchEntry("pad.section.onScreenControls", true, SettingsCategory.Controls),
    SettingsSearchEntry("pad.section.macros", true, SettingsCategory.Controls),
    SettingsSearchEntry("pad.section.padProfiles", true, SettingsCategory.Controls),
    SettingsSearchEntry("pad.hapticStrength.label", true, SettingsCategory.Controls),
    SettingsSearchEntry("pad.compactShoulders.label", true, SettingsCategory.Controls),
    SettingsSearchEntry("pad.gesture.section", true, SettingsCategory.Controls),
    SettingsSearchEntry("pad.gesture.enable.label", true, SettingsCategory.Controls),
    SettingsSearchEntry("pad.gyro.section", true, SettingsCategory.Controls),
    SettingsSearchEntry("pad.gyro.aimStick.label", true, SettingsCategory.Controls),
    SettingsSearchEntry("pad.leftStickFeel.title", true, SettingsCategory.Controls),
    SettingsSearchEntry("pad.rightStickFeel.title", true, SettingsCategory.Controls),
    SettingsSearchEntry("pad.stickFeel.responseCurve.label", true, SettingsCategory.Controls),
    SettingsSearchEntry("pad.multiplayer.port1", true, SettingsCategory.Controls),
    SettingsSearchEntry("pad.multiplayer.port2", true, SettingsCategory.Controls),
    SettingsSearchEntry("hotkeys.exitToLauncher.label", true, SettingsCategory.Hotkeys),
    SettingsSearchEntry("hotkeys.backOpensMenu.label", true, SettingsCategory.Hotkeys),
    SettingsSearchEntry("overlay.toggle.fastForwardPopups", true, SettingsCategory.OnScreen),
    SettingsSearchEntry("overlay.uiSize.label", true, SettingsCategory.OnScreen),
    SettingsSearchEntry("overlay.uiFontSize.label", true, SettingsCategory.OnScreen),
    SettingsSearchEntry("overlay.dualScreen.label", true, SettingsCategory.DualScreen),
    SettingsSearchEntry("dualScreen.infoPanel.label", true, SettingsCategory.DualScreen),
    SettingsSearchEntry("dualScreen.libraryArt.label", true, SettingsCategory.DualScreen),
    SettingsSearchEntry("dualScreen.libraryArtStyle.label", true, SettingsCategory.DualScreen),
    SettingsSearchEntry("dualScreen.ySettings.label", true, SettingsCategory.DualScreen),
    SettingsSearchEntry("dualScreen.media.snaps.label", true, SettingsCategory.DualScreen),
    SettingsSearchEntry("dualScreen.media.titles.label", true, SettingsCategory.DualScreen),
    SettingsSearchEntry("dualScreen.media.fanArt.label", true, SettingsCategory.DualScreen),

    // --- PS1 core settings ---
    // Video tab — settings.toml [video] + [runtime].display_scale
    SettingsSearchEntry("renderer.hdPreset.label", true, SettingsCategory.Graphics),
    SettingsSearchEntry("renderer.gpuBackend.label", true, SettingsCategory.Graphics),
    // The real upscale, and the two rows a user searching for "resolution" or "upscale" is
    // actually looking for. Both existed on the Video tab from the start and neither was indexed.
    SettingsSearchEntry("renderer.hwRasterizer.label", true, SettingsCategory.Graphics),
    SettingsSearchEntry("renderer.internalRes.label", true, SettingsCategory.Graphics),
    SettingsSearchEntry("renderer.pgxp.label", true, SettingsCategory.Graphics),
    SettingsSearchEntry("video.frameGeneration.label", true, SettingsCategory.Performance),
    SettingsSearchEntry("video.frameGenerationMultiplier.label", true, SettingsCategory.Performance),
    SettingsSearchEntry("video.stereo.label", true, SettingsCategory.Graphics),
    SettingsSearchEntry("video.stereoStrength.label", true, SettingsCategory.Graphics),
    SettingsSearchEntry("video.stereoPopOut.label", true, SettingsCategory.Graphics),
    SettingsSearchEntry("renderer.widescreenHack.label", true, SettingsCategory.Graphics),
    SettingsSearchEntry("renderer.textureFilter.label", true, SettingsCategory.Graphics),
    SettingsSearchEntry("renderer.textureReplacements.label", true, SettingsCategory.Graphics),
    SettingsSearchEntry("textures.browser", true, SettingsCategory.Graphics),
    SettingsSearchEntry("renderer.textureDump.label", true, SettingsCategory.Graphics),
    SettingsSearchEntry("renderer.textureDir.label", true, SettingsCategory.Graphics),
    SettingsSearchEntry("renderer.downsample.label", true, SettingsCategory.Graphics),
    SettingsSearchEntry("renderer.downsampleScale.label", true, SettingsCategory.Graphics),
    SettingsSearchEntry("renderer.shaderChain.label", true, SettingsCategory.Graphics),
    SettingsSearchEntry("renderer.shaderChain.params.label", true, SettingsCategory.Graphics),
    SettingsSearchEntry("High-refresh presentation black frame insertion BFI shader subframes", false, SettingsCategory.Graphics),
    SettingsSearchEntry("renderer.deinterlace.label", true, SettingsCategory.Graphics),
    SettingsSearchEntry("renderer.overscan.label", true, SettingsCategory.Graphics),
    SettingsSearchEntry("renderer.orientation.label", true, SettingsCategory.Graphics),
    SettingsSearchEntry("renderer.rotation.label", true, SettingsCategory.Graphics),
    SettingsSearchEntry("renderer.verticalSync.label", true, SettingsCategory.Graphics),
    SettingsSearchEntry("renderer.bilinear.label", true, SettingsCategory.Graphics),
    SettingsSearchEntry("renderer.integerScaling.label", true, SettingsCategory.Graphics),
    SettingsSearchEntry("renderer.aspect.label", true, SettingsCategory.Graphics),
    SettingsSearchEntry("renderer.wideUpscale.label", true, SettingsCategory.Graphics),
    SettingsSearchEntry("renderer.debugPanel.label", true, SettingsCategory.Graphics),
    SettingsSearchEntry("renderer.debugPanel.label", true, SettingsCategory.OnScreen),
    SettingsSearchEntry("renderer.maskBit.label", true, SettingsCategory.Graphics),
    SettingsSearchEntry("renderer.dither.label", true, SettingsCategory.Graphics),
    // Output scale and screen resolution stay on the Video tab. The four host speed levers after
    // them are on the Performance tab's Device group; indexed because "affinity" and "ADPF" are
    // the words people type.
    SettingsSearchEntry("renderer.outputScale.label", true, SettingsCategory.Graphics),
    SettingsSearchEntry("renderer.screenRes.label", true, SettingsCategory.Graphics),
    SettingsSearchEntry("renderer.lowLatency.label", true, SettingsCategory.Performance),
    SettingsSearchEntry("renderer.sustainedPerf.label", true, SettingsCategory.Performance),
    SettingsSearchEntry("renderer.adpf.label", true, SettingsCategory.Performance),
    SettingsSearchEntry("renderer.affinity.label", true, SettingsCategory.Performance),
    // Emulation tab — settings.toml [cpu] + [console] + [runtime]
    SettingsSearchEntry("perf.cpuMode.label", true, SettingsCategory.Performance),
    SettingsSearchEntry("perf.overclock.label", true, SettingsCategory.Performance),
    SettingsSearchEntry("perf.region.label", true, SettingsCategory.Bios),
    SettingsSearchEntry("perf.skipBios.label", true, SettingsCategory.Bios),
    SettingsSearchEntry("perf.frameLimit.label", true, SettingsCategory.Performance),
    SettingsSearchEntry("perf.emulationSpeed.label", true, SettingsCategory.Performance),
    SettingsSearchEntry("perf.fpsCap.label", true, SettingsCategory.Performance),
    SettingsSearchEntry("perf.frameSkipMode.label", true, SettingsCategory.Performance),
    SettingsSearchEntry("perf.fastForwardSpeed.label", true, SettingsCategory.Performance),
    SettingsSearchEntry("perf.rewind.label", true, SettingsCategory.General),
    SettingsSearchEntry("perf.rewindBuffer.label", true, SettingsCategory.General),
    SettingsSearchEntry("perf.rewindPrecision.label", true, SettingsCategory.General),
    SettingsSearchEntry("perf.runahead.label", true, SettingsCategory.Performance),
    SettingsSearchEntry("perf.section.latency", true, SettingsCategory.Performance),
    SettingsSearchEntry("perf.section.device", true, SettingsCategory.Performance),
    // Audio tab — settings.toml [audio]
    SettingsSearchEntry("audio.master.label", true, SettingsCategory.Audio),
    SettingsSearchEntry("audio.muted.label", true, SettingsCategory.Audio),
    SettingsSearchEntry("audio.swap.label", true, SettingsCategory.Audio),
    SettingsSearchEntry("audio.bufferMs.label", true, SettingsCategory.Audio),
    SettingsSearchEntry("audio.skipReverb.label", true, SettingsCategory.Audio),
    SettingsSearchEntry("audio.backend.label", true, SettingsCategory.Audio),
    SettingsSearchEntry("audio.background.label", true, SettingsCategory.Audio),
    SettingsSearchEntry("audio.muteFastForward.label", true, SettingsCategory.Audio),
    SettingsSearchEntry("audio.ffVolume.label", true, SettingsCategory.Audio),
    // BIOS tab — settings.toml [bios]. Only the model grid and its section are listed: the rest of
    // that tab is info/action rows, and SettingsControllerNav.selectByLabel can only jump to
    // toggle:/segmented:/segmented-grid:/slider:/section. ids, so indexing them would produce hits that
    // switch tabs and then highlight nothing.
    SettingsSearchEntry("bios.model.label", true, SettingsCategory.Bios),
    SettingsSearchEntry("bios.files.section", true, SettingsCategory.Bios),
    // Advanced tab — settings.toml [runtime] logging + [paths]
    SettingsSearchEntry("advanced.logging.label", true, SettingsCategory.Advanced),
    SettingsSearchEntry("advanced.logLevel.label", true, SettingsCategory.Advanced),
    SettingsSearchEntry("advanced.quiet.label", true, SettingsCategory.Advanced),
    // Cheats. The per-cheat rows are NOT indexed and cannot be: their labels are the names in
    // a user's own .cht file, which this list cannot know. The master switch and the three
    // actions are what a search for "cheat" needs to land on. (SettingsCategory.Patches is the
    // Cheats tab — see settingsSections().)
    SettingsSearchEntry("cheats.master.label", true, SettingsCategory.Patches),
    SettingsSearchEntry("cheats.action.paste", true, SettingsCategory.Patches),
    SettingsSearchEntry("cheats.action.import", true, SettingsCategory.Patches),
    SettingsSearchEntry("cheats.action.reload", true, SettingsCategory.Patches),
)
