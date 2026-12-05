package com.armsx2.ui.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.armsx2.config.Ps1Settings
import com.armsx2.i18n.str

/**
 * Performance tab: every setting that trades speed against accuracy, latency or battery, in one
 * place. They used to be split between the Video tab (GPU worker, frame pacing, the Device group)
 * and the Emulation tab (CPU and the frame pacer's speed rows).
 *
 * Top to bottom: the speed rows (`[runtime]`, applied live through `Ps1Pacing`, the same values
 * the in-game Performance pane edits), the CPU (`[cpu]`, read at boot), the GPU worker and
 * presentation pacing (`[video]`, next game start), then the phone's own levers (host settings,
 * the same for every game).
 */
@Composable
fun Ps1PerformanceTab() {
    val editor = rememberPs1SettingsEditor()
    val s = editor.value
    val scroll = settingsScrollState()
    ControllerAutoScroll(scroll)

    Column(modifier = Modifier.fillMaxWidth()) {
        Text(
            str("performance.intro"),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            fontSize = 14.sp,
            modifier = Modifier.padding(bottom = 8.dp),
        )

        // ---- Speed -----------------------------------------------------------------------
        ToggleRow(
            str("perf.frameLimit.label"),
            s.frameLimit,
            description = str("perf.frameLimit.description"),
        ) { v -> editor.update { it.copy(frameLimit = v) } }
        SettingsDivider()

        SegmentedRow(
            label = str("perf.emulationSpeed.label"),
            options = Ps1Settings.SPEED_PERCENTS.map { "$it%" },
            selectedIndex = Ps1Settings.SPEED_PERCENTS.indexOf(s.speedPercent)
                .takeIf { it >= 0 } ?: Ps1Settings.SPEED_PERCENTS.indexOf(100),
            description = str("perf.emulationSpeed.description"),
            onChange = { idx -> editor.update { it.copy(speedPercent = Ps1Settings.SPEED_PERCENTS[idx]) } },
        )
        SettingsDivider()

        SegmentedRow(
            label = str("perf.fpsCap.label"),
            options = Ps1Settings.FPS_LIMITS.map { if (it == 0) str("common.off") else "$it" },
            selectedIndex = Ps1Settings.FPS_LIMITS.indexOf(s.fpsLimit).takeIf { it >= 0 } ?: 0,
            description = str("perf.fpsCap.description"),
            onChange = { idx -> editor.update { it.copy(fpsLimit = Ps1Settings.FPS_LIMITS[idx]) } },
        )
        SettingsDivider()

        // The second entry point for frame skip; the in-game pause menu's Performance pane is the
        // other. Both write [runtime] frame_skip and both live-apply through Ps1Pacing — fixing
        // only one of a pair like this is how a feature stays half-broken on this project.
        SegmentedRow(
            label = str("perf.frameSkipMode.label"),
            options = Ps1Settings.FRAME_SKIPS.map { Ps1Settings.frameSkipLabel(it) },
            selectedIndex = Ps1Settings.FRAME_SKIPS.indexOf(s.frameSkip).takeIf { it >= 0 } ?: 0,
            description = str("perf.frameSkipMode.description"),
            onChange = { idx -> editor.update { it.copy(frameSkip = Ps1Settings.FRAME_SKIPS[idx]) } },
        )
        SettingsDivider()

        SegmentedRow(
            label = str("perf.fastForwardSpeed.label"),
            options = Ps1Settings.FAST_FORWARD_SPEEDS.map { Ps1Settings.fastForwardSpeedLabel(it) },
            selectedIndex = Ps1Settings.FAST_FORWARD_SPEEDS.indexOf(s.fastForwardSpeed)
                .takeIf { it >= 0 } ?: Ps1Settings.FAST_FORWARD_SPEEDS.indexOf(Ps1Settings().fastForwardSpeed),
            description = str("perf.fastForwardSpeed.description"),
            onChange = { idx ->
                editor.update { it.copy(fastForwardSpeed = Ps1Settings.FAST_FORWARD_SPEEDS[idx]) }
            },
        )
        SettingsDivider()

        // Runahead trades extra emulation every frame for less input delay; moved from Emulation.
        SegmentedRow(
            label = str("perf.runahead.label"),
            options = Ps1Settings.RUNAHEAD_FRAMES.map { if (it == 0) str("common.off") else "$it" },
            selectedIndex = Ps1Settings.RUNAHEAD_FRAMES.indexOf(s.runahead).takeIf { it >= 0 } ?: 0,
            description = str("perf.runahead.description"),
            onChange = { idx -> editor.update { it.copy(runahead = Ps1Settings.RUNAHEAD_FRAMES[idx]) } },
        )
        SettingsDivider()

        // ---- CPU -------------------------------------------------------------------------
        SegmentedRow(
            label = str("perf.cpuMode.label"),
            options = listOf("Recompiler (JIT)", str("perf.cpuMode.interpreter"), "Cached interpreter"),
            selectedIndex = Ps1Settings.CPU_ENGINES.indexOf(s.cpuEngine).coerceAtLeast(0),
            description = "The ARM64 recompiler is normally fastest. Interpreter modes are for compatibility and debugging. Changes apply at the next game start.",
            onChange = { idx -> editor.update { it.copy(cpuEngine = Ps1Settings.CPU_ENGINES[idx]) } },
        )
        SettingsDivider()

        SegmentedRow(
            label = str("perf.overclock.label"),
            options = Ps1Settings.OVERCLOCK_PERCENTS.map { "$it%" },
            // A hand-edited settings.toml value has no segment; the description names it instead.
            selectedIndex = Ps1Settings.OVERCLOCK_PERCENTS.indexOf(s.cpuOverclock).takeIf { it >= 0 } ?: 0,
            description = str("perf.overclock.description") +
                (if (s.cpuOverclock !in Ps1Settings.OVERCLOCK_PERCENTS) " (${s.cpuOverclock}% set in settings.toml)" else ""),
            onChange = { idx -> editor.update { it.copy(cpuOverclock = Ps1Settings.OVERCLOCK_PERCENTS[idx]) } },
        )
        SettingsDivider()

        Ps1CpuPerformanceOptions(editor)

        // ---- GPU and presentation pacing ---------------------------------------------------
        FrameGenerationSetting(s) { enabled -> editor.update { it.copy(frameGeneration = enabled) } }
        Ps1GpuPerformanceOptions(editor)
        Ps1FramePacingOptions(editor)

        // ---- Device ----------------------------------------------------------------------
        Ps1DevicePerformanceOptions()

        // Resets the settings.toml rows above. The Device rows are app-wide host settings and,
        // as before on the Video tab, are left alone.
        Ps1ActionRow(
            label = str("performance.reset.label"),
            controllerId = "ps1.performance.reset",
            description = str("performance.reset.description"),
        ) {
            val d = Ps1Settings()
            editor.update {
                it.copy(
                    frameLimit = d.frameLimit,
                    speedPercent = d.speedPercent,
                    fpsLimit = d.fpsLimit,
                    frameSkip = d.frameSkip,
                    fastForwardSpeed = d.fastForwardSpeed,
                    runahead = d.runahead,
                    cpuEngine = d.cpuEngine,
                    cpuOverclock = d.cpuOverclock,
                    cpuFastmemMode = d.cpuFastmemMode,
                    cpuBlockLinking = d.cpuBlockLinking,
                    cpuInstructionCache = d.cpuInstructionCache,
                    cpuFastmemRewrite = d.cpuFastmemRewrite,
                    cdReadThread = d.cdReadThread,
                    threadedGlSubmission = d.threadedGlSubmission,
                    threadedHardwareBackend = d.threadedHardwareBackend,
                    softwareGpuThread = d.softwareGpuThread,
                    softwareReadbacks = d.softwareReadbacks,
                    shaderPrecompile = d.shaderPrecompile,
                    texturePreload = d.texturePreload,
                    optimalFramePacing = d.optimalFramePacing,
                    syncHostRefresh = d.syncHostRefresh,
                    reduceInputLatency = d.reduceInputLatency,
                    frameTimeBufferMs = d.frameTimeBufferMs,
                    maxQueuedFrames = d.maxQueuedFrames,
                    frameGeneration = d.frameGeneration,
                )
            }
        }
    }
}
