package com.armsx2.ui.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import kotlinx.coroutines.delay
import kr.co.iefriends.pcsx2.NativeApp
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.platform.LocalContext
import com.armsx2.config.Ps1Settings
import com.armsx2.config.Ps1HdPreset
import com.armsx2.core.Ps1Textures
import com.armsx2.i18n.str

/**
 * Video tab — the `[video]` + `[runtime].display_scale` half of the PS1 core's `settings.toml`.
 *
 * Every row here maps 1:1 to a key `frontend/config.c` parses:
 *   gpu_backend, vsync, texture_scale_mode, stretch_mode, display_aspect, wide_upscale,
 *   debug_panel  (+ display_scale from `[runtime]`).
 *
 * There is no upscale multiplier and no blending-accuracy level: the PS1 GPU emulation has
 * neither. `wide_upscale` is the only resolution lever and it only applies to the widescreen
 * output path, hence the guard note on that row.
 *
 * Texture dumping and replacement ARE here (`texture_dump`, `texture_replacements`,
 * `texture_dir`), but they are a rewrite rather than the PS2 feature of the same name — the
 * PlayStation has no texture objects to key off, so the core hashes the VRAM region a
 * primitive samples. See `psx/texrep.h`.
 */
@Composable
fun Ps1VideoTab() {
    val editor = rememberPs1SettingsEditor()
    val s = editor.value
    val scroll = settingsScrollState()
    val context = LocalContext.current
    ControllerAutoScroll(scroll)

    Column(modifier = Modifier.fillMaxWidth()) {
        val hdPreset = Ps1HdPreset.selected(s)
        SegmentedRow(
            label = str("renderer.hdPreset.label"),
            options = Ps1HdPreset.entries.map { str(it.labelKey) },
            selectedIndex = hdPreset?.ordinal ?: -1,
            description = (if (hdPreset == null) str("renderer.hdPreset.custom") + " " else "") +
                str("renderer.hdPreset.description") + " " +
                str(if (LocalPs1SettingsScope.current?.gameKey == null)
                    "renderer.hdPreset.global" else "renderer.hdPreset.game"),
            onChange = { index ->
                val preset = Ps1HdPreset.entries[index]
                editor.update { preset.applyTo(it) }
            },
        )
        SettingsDivider()

        SegmentedRow(
            label = str("renderer.gpuBackend.label"),
            options = Ps1Settings.GPU_BACKEND_LABELS,
            selectedIndex = Ps1Settings.GPU_BACKENDS.indexOf(s.gpuBackend).coerceAtLeast(0),
            description = str("renderer.gpuBackend.description"),
            onChange = { idx -> editor.update { it.copy(gpuBackend = Ps1Settings.GPU_BACKENDS[idx]) } },
        )
        SettingsDivider()

        // The custom-driver managers, matched to the backend selected above. These were reachable
        // ONLY from the in-game pause menu, so choosing Vulkan here offered no way to install or
        // pick a driver pack — the same screen, two different answers depending on how you got to
        // it. Same components as the pause menu uses, so the two cannot drift apart.
        //
        // Directly under the backend picker, as in ARMSX2/ARMSX3. They used to come AFTER the GPU
        // performance and frame-pacing groups -- about twenty controls further down -- so picking
        // Vulkan appeared to offer no driver manager at all: it was there, several screens below
        // the choice it depends on.
        if (s.gpuBackend == Ps1Settings.GPU_VULKAN) {
            com.armsx2.ui.common.DriverManagerSection()
            SettingsDivider()
        } else if (s.gpuBackend == Ps1Settings.GPU_OPENGL || s.gpuBackend == Ps1Settings.GPU_ANGLE) {
            com.armsx2.ui.common.AngleDriverSection(s.gpuBackend == Ps1Settings.GPU_ANGLE) { on ->
                editor.update {
                    it.copy(gpuBackend = if (on) Ps1Settings.GPU_ANGLE else Ps1Settings.GPU_OPENGL)
                }
            }
            SettingsDivider()
        }

        // The GPU worker and frame-pacing options moved to the Performance tab.

        // Display scale is NOT shown. It reaches applyWindowMetrics() -> SDL_SetWindowSize, which
        // is gated behind SupportsManagedWindowSizing() — false on Android, where the surface is
        // always fullscreen — and it does not raise render resolution either. It did nothing on a
        // phone, so a row for it was a control that could only mislead. The field and the
        // settings.toml key stay: the core still honours them on desktop.

        // The rasteriser is a SEPARATE axis from the backend above: that one picks how the
        // finished frame is presented, this one picks what draws it. Only the hardware
        // rasteriser can render above native resolution.
        ToggleRow(
            str("renderer.hwRasterizer.label"),
            s.hwRasterizer || s.pgxp,
            // The old text warned that this "costs roughly twice the CPU even at 1x, and more as
            // the scale rises". That describes the CPU FALLBACK rasteriser, not the one that
            // normally runs: the GLES path draws on the GPU, so raising the scale costs GPU time
            // and essentially no extra CPU (measured: 2x was 90.9 fps against 91.4 at 1x). The
            // warning told users the opposite of the truth about the feature's whole point.
            description = str("renderer.hwRasterizer.description"),
        ) { v ->
            editor.update { it.copy(hwRasterizer = v, pgxp = it.pgxp && v) }
            pushPgxp(s.pgxp && v)
        }
        SettingsDivider()

        ToggleRow(
            str("renderer.pgxp.label"),
            s.pgxp,
            description = str("renderer.pgxp.description"),
        ) { v ->
            editor.update { it.copy(pgxp = v, hwRasterizer = it.hwRasterizer || v) }
            pushPgxp(v)
        }
        SettingsDivider()

        ToggleRow(
            str("renderer.maskBit.label"),
            s.accurateMaskBit,
            description = str("renderer.maskBit.description"),
        ) { v -> editor.update { it.copy(accurateMaskBit = v) } }
        SettingsDivider()

        ToggleRow(
            str("renderer.dither.label"),
            s.accurateDither,
            description = str("renderer.dither.description"),
        ) { v -> editor.update { it.copy(accurateDither = v) } }
        SettingsDivider()

        // Accuracy for framebuffer effects under hardware rendering; next game start. On the
        // Performance tab until it was tidied, though it is about how the picture comes out.
        ToggleRow("Software VRAM readbacks", s.softwareReadbacks) { on ->
            editor.update { it.copy(softwareReadbacks = on) }
        }
        SettingsDivider()

        // ---- Display / video feature set -------------------------------------------------
        // Each of these writes settings.toml AND pushes the matching native, so the change is
        // visible on the next frame instead of at the next launch. Every one defaults to
        // off/neutral, and the native default matches, so a fresh install behaves exactly as
        // this build did before they existed.

        ToggleRow(
            str("renderer.widescreenHack.label"),
            s.widescreenHack,
            description = str("renderer.widescreenHack.description"),
        ) { v ->
            editor.update { it.copy(widescreenHack = v) }
            runCatching { kr.co.iefriends.pcsx2.NativeApp.setWidescreenHack(v) }
        }
        SettingsDivider()

        SegmentedRow(
            label = str("renderer.textureFilter.label"),
            options = Ps1Settings.TEXTURE_FILTER_LABELS,
            selectedIndex = Ps1Settings.indexOfOrZero(
                Ps1Settings.TEXTURE_FILTERS, s.textureFilter,
            ),
            description = str("renderer.textureFilter.description"),
            onChange = { idx ->
                val next = Ps1Settings.TEXTURE_FILTERS[idx]
                editor.update { it.copy(textureFilter = next) }
            },
        )
        SettingsDivider()

        // ---- Texture replacement / dumping (psx/texrep.h) -------------------------------
        com.armsx2.ui.textures.TexturePacksSection(editor)
        SettingsDivider()
        // Deliberately next to Texture filtering, and deliberately on this MAIN tab rather
        // than behind a manager screen: the PS2 build put its (unrelated) texture feature in
        // a drawer entry, where nobody found it.
        //
        // Replacement is listed first because it is the one a player uses; dumping is the
        // authoring half. Both push live — psx_texrep_configure() rebuilds the pack index on
        // the emulation thread, so a pack dropped in while a game runs is picked up without
        // a restart.
        ToggleRow(
            str("renderer.textureReplacements.label"),
            s.textureReplacements,
            description = str("renderer.textureReplacements.description"),
        ) { v ->
            editor.update { it.copy(textureReplacements = v) }
            Ps1Textures.push(context, s.copy(textureReplacements = v))
        }
        SettingsDivider()

        ToggleRow(
            str("renderer.textureDump.label"),
            s.textureDump,
            description = str("renderer.textureDump.description"),
        ) { v ->
            editor.update { it.copy(textureDump = v) }
            Ps1Textures.push(context, s.copy(textureDump = v))
        }
        SettingsDivider()

        // Loads the installed replacements into RAM at boot instead of reading them as needed;
        // only matters with replacements on. Next game start.
        ToggleRow("Preload replacement textures", s.texturePreload) { on ->
            editor.update { it.copy(texturePreload = on) }
        }
        SettingsDivider()

        // "It is on" is useless without "and the files are HERE". Shown whenever either half
        // is on, and resolved through the same helper the push uses, so the path on screen is
        // the path the core was actually handed — including the per-game serial folder.
        if (s.textureDump || s.textureReplacements) {
            val runtimeStatus by produceState(initialValue = NativeApp.getPs1TextureStatus()) {
                while (true) { value = NativeApp.getPs1TextureStatus(); delay(1000) }
            }
            Text(runtimeStatus, style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            Ps1InfoRow(
                label = str("renderer.textureFolder.label"),
                value = Ps1Textures.resolveDir(context, s),
            )
            SettingsDivider()
        }

        // Escape hatch for a pack on shared storage. Blank restores the per-game default,
        // which is why this is a text row and not a folder picker: a picker cannot express
        // "go back to automatic".
        Ps1TextRow(
            label = str("renderer.textureDir.label"),
            value = s.textureDir,
            controllerId = "ps1.video.textureDir",
            placeholder = str("renderer.textureDir.placeholder"),
        ) { v ->
            editor.update { it.copy(textureDir = v.trim()) }
            Ps1Textures.push(context, s.copy(textureDir = v.trim()))
        }
        SettingsDivider()

        // Shown UNCONDITIONALLY, even though it does nothing until the internal resolution is
        // above 1x. Hiding a row until some other setting is right is how a feature gets
        // reported missing — the requirement belongs in the description, not in a visibility
        // condition. The active-or-not line below says which of the two it currently is.
        SegmentedRow(
            label = str("renderer.downsample.label"),
            options = Ps1Settings.DOWNSAMPLE_FACTORS.map { Ps1Settings.downsampleLabel(it) },
            selectedIndex = Ps1Settings.DOWNSAMPLE_FACTORS.indexOf(if (s.downsample > 0) 1 else s.downsample)
                .coerceAtLeast(0),
            description = str("renderer.downsample.description"),
            onChange = { idx ->
                val next = Ps1Settings.DOWNSAMPLE_FACTORS[idx]
                editor.update { it.copy(downsample = next) }
                pushDownsample(next, s.downsampleScale)
            },
        )
        SettingsDivider()

        SegmentedRow(
            label = str("renderer.downsampleScale.label"),
            options = Ps1Settings.DOWNSAMPLE_SCALES.map { "${it}×" },
            selectedIndex = Ps1Settings.DOWNSAMPLE_SCALES.indexOf(s.downsampleScale).coerceAtLeast(0),
            description = str("renderer.downsampleScale.description") + " " +
                if (s.hwRasterizer && s.internalScale > s.downsampleScale) {
                    str("renderer.downsample.active").format(s.internalScale)
                } else {
                    str("renderer.downsample.inactive").format(s.downsampleScale)
                },
            onChange = { idx ->
                val next = Ps1Settings.DOWNSAMPLE_SCALES[idx]
                editor.update { it.copy(downsampleScale = next) }
                pushDownsample(s.downsample, next)
            },
        )
        SettingsDivider()

        ScopedShaderSettings()
        com.armsx2.ui.common.ShaderManagerSection()
        SettingsDivider()
        FramePresentationSettings(s,
            onMode = { mode -> editor.update { it.copy(framePresentation = mode) } },
            onMultiplier = { multiple -> editor.update { it.copy(presentationMultiplier = multiple) } },
        )
        Stereo3dSettings(s) { change -> editor.update(change) }
        PacingDiagnosticSection()
        SettingsDivider()

        SegmentedRow(
            label = str("renderer.deinterlace.label"),
            options = Ps1Settings.DEINTERLACE_LABELS,
            selectedIndex = Ps1Settings.indexOfOrZero(Ps1Settings.DEINTERLACES, s.deinterlace),
            description = str("renderer.deinterlace.description"),
            onChange = { idx ->
                val next = Ps1Settings.DEINTERLACES[idx]
                editor.update { it.copy(deinterlace = next) }
                runCatching { kr.co.iefriends.pcsx2.NativeApp.setDeinterlaceMode(idx) }
            },
        )
        SettingsDivider()

        SegmentedRow(
            label = str("renderer.overscan.label"),
            options = Ps1Settings.OVERSCAN_LABELS,
            selectedIndex = Ps1Settings.indexOfOrZero(Ps1Settings.OVERSCAN_CROPS, s.overscanCrop),
            description = str("renderer.overscan.description"),
            onChange = { idx ->
                val next = Ps1Settings.OVERSCAN_CROPS[idx]
                editor.update { it.copy(overscanCrop = next) }
                runCatching { kr.co.iefriends.pcsx2.NativeApp.setOverscanCrop(idx) }
            },
        )
        SettingsDivider()

        GameplayOrientationSettings()
        SettingsDivider()

        SegmentedRow(
            label = str("renderer.rotation.label"),
            options = Ps1Settings.DISPLAY_ROTATION_LABELS,
            selectedIndex = Ps1Settings.DISPLAY_ROTATIONS.indexOf(s.displayRotation)
                .coerceAtLeast(0),
            description = str("renderer.rotation.description"),
            onChange = { idx ->
                val next = Ps1Settings.DISPLAY_ROTATIONS[idx]
                editor.update { it.copy(displayRotation = next) }
                runCatching { kr.co.iefriends.pcsx2.NativeApp.setDisplayRotation(next) }
            },
        )
        SettingsDivider()

        // Keep this control visible even when the software rasteriser is active. Previously the
        // user could change the unrelated display/window scale and reasonably believe that was
        // PS1 rendering resolution, while the actual Internal Resolution row was hidden. Choosing
        // 2x or higher now selects the only renderer capable of honouring it; returning to Native
        // restores the classic software path. Persist both fields in one edit so a per-game layer
        // cannot retain one half of an impossible renderer/scale combination.
        val resetScaleInternal: (() -> Unit)? =
            if (s.hwRasterizer || s.internalScale != Ps1Settings().internalScale) {
                {
                    editor.update {
                        it.copy(hwRasterizer = false, internalScale = Ps1Settings().internalScale)
                    }
                }
            } else {
                null
            }
        IntSliderRow(
            label = str("renderer.internalRes.label"),
            // 5x is the most PSX Lab renders; 6x-8x were accepted and drawn at 5x.
            value = if (s.hwRasterizer) s.internalScale.coerceIn(1, 5) else 1,
            min = 1,
            max = 5,
            description = str("renderer.internalRes.description"),
            valueFormatter = { if (it == 1) "Native" else "${it}x" },
            onReset = resetScaleInternal,
            onChange = { v ->
                editor.update { it.copy(hwRasterizer = v > 1, internalScale = v) }
                println(
                    "@@PS1_RESOLUTION@@ scale=$v renderer=" +
                        if (v > 1) "hardware" else "software",
                )
            },
        )
        SettingsDivider()

        // ---- Device output --------------------------------------------------------------------
        // HOST levers: they act on the phone's output surface and clock policy, not on the
        // emulated console. Stored in the lifted Settings/prefs rather than settings.toml, since
        // EmulationSurface and the Activity are what consume them.
        run {
            val cfg = com.armsx2.ui.InGameOverlay.settingsState
            val host = cfg.value
            fun applyHost(next: com.armsx2.config.Settings) {
                com.armsx2.ui.InGameOverlay.saveSettings(next)
                runCatching {
                    com.armsx2.runtime.MainActivityRuntime.surface.value?.applyOutputScale()
                }
            }

            SegmentedRow(
                label = str("renderer.outputScale.label"),
                options = listOf(
                    str("renderer.outputScale.screen"),
                    str("renderer.outputScale.native3x"),
                    str("renderer.outputScale.native2x"),
                    str("renderer.outputScale.native1x"),
                ),
                selectedIndex = when (host.hwScaler) { 3 -> 1; 2 -> 2; 1 -> 3; else -> 0 },
                description = str("renderer.outputScale.description"),
                onChange = { idx ->
                    applyHost(host.copy(hwScaler = when (idx) { 1 -> 3; 2 -> 2; 3 -> 1; else -> 0 }))
                },
            )
            SettingsDivider()

            val presets = listOf("auto", "2560x1440", "1920x1080", "1280x720")
            SegmentedRow(
                label = str("renderer.screenRes.label"),
                options = listOf(str("common.auto"), "1440p", "1080p", "720p"),
                selectedIndex = presets.indexOf(host.screenResOverride).coerceAtLeast(0),
                description = str("renderer.screenRes.description"),
                onChange = { idx -> applyHost(host.copy(screenResOverride = presets[idx])) },
            )
            SettingsDivider()

            SegmentedRow(
                label = "Display refresh rate",
                options = listOf("Auto", "60 Hz", "120 Hz"),
                selectedIndex = listOf(0, 60, 120).indexOf(host.displayRefreshRate).coerceAtLeast(0),
                description = "Requests the screen refresh rate without changing game speed. Requires a supported display mode; Android may limit refresh rate.",
                onChange = { idx ->
                    applyHost(host.copy(displayRefreshRate = listOf(0, 60, 120)[idx]))
                    com.armsx2.runtime.MainActivityRuntime.surface.value?.applyFrameRatePreference()
                },
            )
            SettingsDivider()

        }

        ToggleRow(
            str("renderer.verticalSync.label"),
            s.vsync,
            description = str("renderer.verticalSync.description"),
        ) { v -> editor.update { it.copy(vsync = v) } }
        SettingsDivider()

        ToggleRow(
            str("renderer.bilinear.label"),
            s.textureScaleMode,
            description = str("renderer.bilinear.description"),
        ) { v -> editor.update { it.copy(textureScaleMode = v) } }
        SettingsDivider()

        ToggleRow(
            str("renderer.integerScaling.label"),
            s.integerScaling,
            description = str("renderer.integerScaling.description"),
        ) { v -> editor.update { it.copy(integerScaling = v) } }
        SettingsDivider()

        // Stretch is an ENTRY here, not a separate switch — same shape as the in-game menu.
        // As two controls they could contradict each other: "Stretch on" plus a highlighted "4:3"
        // showed a ratio that was not in effect, and this screen and the pause menu disagreed
        // about the same setting.
        SegmentedRow(
            label = str("renderer.aspect.label"),
            options = listOf(str("renderer.aspect.stretch")) + Ps1Settings.ASPECT_LABELS,
            selectedIndex = if (s.stretchMode) {
                0
            } else {
                Ps1Settings.ASPECTS.indexOf(s.displayAspect).coerceAtLeast(0) + 1
            },
            description = str("renderer.aspect.description"),
            onChange = { idx ->
                editor.update {
                    if (idx == 0) {
                        it.copy(stretchMode = true)
                    } else {
                        it.copy(stretchMode = false, displayAspect = Ps1Settings.ASPECTS[idx - 1])
                    }
                }
            },
        )
        SettingsDivider()

        if (!s.stretchMode && s.displayAspect == Ps1Settings.ASPECT_CUSTOM) {
            val presetIndex = Ps1Settings.ASPECT_CUSTOM_PRESETS.indexOfFirst {
                kotlin.math.abs(it.second - s.displayAspectCustom) < 0.001f
            }
            SegmentedRow(
                label = str("renderer.customRatio.label"),
                options = Ps1Settings.ASPECT_CUSTOM_PRESETS.map { it.first },
                selectedIndex = presetIndex.coerceAtLeast(0),
                description = str("renderer.customRatio.description").format(
                    s.displayAspectCustom, Ps1Settings.ASPECT_CUSTOM_MIN, Ps1Settings.ASPECT_CUSTOM_MAX,
                ),
                onChange = { idx ->
                    editor.update {
                        it.copy(displayAspectCustom = Ps1Settings.ASPECT_CUSTOM_PRESETS[idx].second)
                    }
                },
            )
            SettingsDivider()
        }

        SegmentedRow(
            label = str("renderer.wideUpscale.label"),
            options = Ps1Settings.WIDE_UPSCALES,
            selectedIndex = Ps1Settings.WIDE_UPSCALES.indexOf(s.wideUpscale).coerceAtLeast(0),
            // Same caveat as Display scale: wide_upscale only feeds SDL_SetWindowSize on desktop.
            // It is NOT an internal-resolution upscaler.
            description = str("renderer.wideUpscale.description"),
            onChange = { idx -> editor.update { it.copy(wideUpscale = Ps1Settings.WIDE_UPSCALES[idx]) } },
        )
        SettingsDivider()

        val osdScope = LocalPs1SettingsScope.current
        PerformanceOverlaySettings(osdScope?.gameKey, osdScope?.contextKey)
        SettingsDivider()

        Ps1ActionRow(
            label = str("renderer.reset.label"),
            controllerId = "ps1.video.reset",
        ) {
            val d = Ps1Settings()
            editor.update {
                it.copy(
                    gpuBackend = d.gpuBackend,
                    hwRasterizer = d.hwRasterizer,
                    internalScale = d.internalScale,
                    displayScale = d.displayScale,
                    vsync = d.vsync,
                    textureScaleMode = d.textureScaleMode,
                    stretchMode = d.stretchMode,
                    displayAspect = d.displayAspect,
                    wideUpscale = d.wideUpscale,
                    debugPanel = d.debugPanel,
                    widescreenHack = d.widescreenHack,
                    textureFilter = d.textureFilter,
                    downsample = d.downsample,
                    downsampleScale = d.downsampleScale,
                    framePresentation = d.framePresentation,
                    presentationMultiplier = d.presentationMultiplier,
                    stereoLayout = d.stereoLayout,
                    stereoStrength = d.stereoStrength,
                    stereoPopOut = d.stereoPopOut,
                    deinterlace = d.deinterlace,
                    overscanCrop = d.overscanCrop,
                    displayRotation = d.displayRotation,
                    lineDetect = d.lineDetect,
                    textureDump = d.textureDump,
                    textureReplacements = d.textureReplacements,
                    textureDir = d.textureDir,
                    softwareReadbacks = d.softwareReadbacks,
                    texturePreload = d.texturePreload,
                )
            }
            // Reset has to reach the natives too, or the live overrides keep the old values
            // until the next launch and the tab shows one thing while the screen shows another.
            runCatching {
                kr.co.iefriends.pcsx2.NativeApp.setWidescreenHack(d.widescreenHack)
                kr.co.iefriends.pcsx2.NativeApp.setDeinterlaceMode(
                    Ps1Settings.indexOfOrZero(Ps1Settings.DEINTERLACES, d.deinterlace),
                )
                kr.co.iefriends.pcsx2.NativeApp.setOverscanCrop(
                    Ps1Settings.indexOfOrZero(Ps1Settings.OVERSCAN_CROPS, d.overscanCrop),
                )
                kr.co.iefriends.pcsx2.NativeApp.setDisplayRotation(d.displayRotation)
            }
            pushPgxp(d.pgxp)
            pushDownsample(d.downsample, d.downsampleScale)
            // Texture dumping/replacement is live too, so the reset has to tear the native
            // subsystem down as well or it keeps running against the old pack.
            Ps1Textures.push(context, d)
        }
    }
}

private fun pushPgxp(enabled: Boolean) {
    runCatching { kr.co.iefriends.pcsx2.NativeApp.setPgxp(enabled) }
}

/**
 * Downsampling only changes how the finished picture is shown, so a running game takes it at once.
 * The method and its resolution travel together: neither means anything without the other.
 */
private fun pushDownsample(mode: Int, scale: Int) {
    runCatching { kr.co.iefriends.pcsx2.NativeApp.setDownsample(mode, scale) }
}
