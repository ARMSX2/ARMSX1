package com.armsx2.ui.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.material3.Text
import androidx.compose.material3.MaterialTheme
import kotlinx.coroutines.delay
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.ui.Modifier
import com.armsx2.config.Ps1Settings
import com.armsx2.i18n.str

@Composable
internal fun FramePresentationSettings(
    s: Ps1Settings,
    onMode: (String) -> Unit,
    onMultiplier: (Int) -> Unit,
) {
    val status by produceState(initialValue="Checking presentation status") {
        while(true){value=runCatching { kr.co.iefriends.pcsx2.NativeApp.framePresentationStatus() }.getOrDefault("Presentation status unavailable");delay(500)}
    }
    val modes = listOf("off", "bfi", "shader_subframes")
    Column(Modifier.fillMaxWidth()) {
    SegmentedRow(
        label = "High-refresh presentation (experimental)",
        options = listOf("Off", "Black frame insertion", "Shader subframes"),
        selectedIndex = modes.indexOf(s.framePresentation).coerceAtLeast(0),
        description = "Requires a matching display refresh rate: 2× needs 120 Hz for NTSC or " +
            "100 Hz for PAL. Inactive at incompatible refresh rates, during fast-forward or rewind. " +
            "Black frame insertion causes flicker and reduces brightness; avoid it if sensitive " +
            "to flashing images. Shader subframes require an enabled, subframe-aware shader " +
            "and increase GPU load. Shaders use shared Vulkan presentation with any game renderer. Neither changes game speed.",
        onChange = { i -> onMode(modes[i]) },
    )
    Text(status,style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
    if (s.framePresentation != "off") {
        SegmentedRow(
            label = "Presentation multiplier",
            options = listOf("2×", "3×", "4×"),
            selectedIndex = s.presentationMultiplier.coerceIn(2, 4) - 2,
            description = "Display refresh must equal the game's frame rate × this value. " +
                "BFI presents one game image followed by black frames. Default is Off.",
            onChange = { i -> onMultiplier(i + 2) },
        )
    }
    }
}

/**
 * Frame generation: the switch, and while it is on the core's live status under it. On the
 * Performance tab and the in-game Performance pane; it used to sit with the presentation options
 * above on Video / Graphics.
 */
@Composable
internal fun FrameGenerationSetting(s: Ps1Settings, onMultiplier: (Int) -> Unit, onFrameGeneration: (Boolean) -> Unit) {
    val generationStatus by produceState(initialValue = "Checking frame generation status") {
        while (true) {
            value = runCatching { kr.co.iefriends.pcsx2.NativeApp.frameGenerationStatus() }
                .getOrDefault("Frame generation status unavailable")
            delay(500)
        }
    }
    Column(Modifier.fillMaxWidth()) {
        ToggleRow(
            str("video.frameGeneration.label"),
            s.frameGeneration,
            description = str("video.frameGeneration.description"),
            idSuffix = "ps1.frameGeneration",
        ) { v -> onFrameGeneration(v) }
        if (s.frameGeneration) {
            // Max is the slider's last stop but is stored as 0, so it keeps meaning "every refresh".
            IntSliderRow(
                label = str("video.frameGenerationMultiplier.label"),
                value = if (s.frameGenerationMultiplier in 2..4) s.frameGenerationMultiplier else 5,
                min = 2,
                max = 5,
                description = str("video.frameGenerationMultiplier.description"),
                valueFormatter = { if (it == 5) "Max" else "$it×" },
                onReset = { onMultiplier(0) },
                onChange = { onMultiplier(if (it == 5) 0 else it) },
            )
            Text(generationStatus, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        SettingsDivider()
    }
}

/** Side-by-side 3D for AR glasses. On Video and in the in-game Display pane, under the presentation options. */
@Composable
internal fun Stereo3dSettings(s: Ps1Settings, onChange: ((Ps1Settings) -> Ps1Settings) -> Unit) {
    val status by produceState(initialValue = "Checking 3D status") {
        while (true) {
            value = runCatching { kr.co.iefriends.pcsx2.NativeApp.stereo3dStatus() }.getOrDefault("3D status unavailable")
            delay(500)
        }
    }
    val layouts = listOf("off", "auto", "half", "full")
    Column(Modifier.fillMaxWidth()) {
        SegmentedRow(
            label = str("video.stereo.label"),
            options = listOf("Off", "Auto", "Half width", "Full width"),
            selectedIndex = layouts.indexOf(s.stereoLayout).coerceAtLeast(0),
            description = str("video.stereo.description"),
            onChange = { i -> onChange { it.copy(stereoLayout = layouts[i]) } },
        )
        if (s.stereoLayout != "off") {
            Text(status, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            IntSliderRow(
                label = str("video.stereoStrength.label"), value = s.stereoStrength, min = 0, max = 100,
                description = str("video.stereoStrength.description"), valueFormatter = { "$it%" },
                onReset = { onChange { it.copy(stereoStrength = 40) } },
                onChange = { v -> onChange { it.copy(stereoStrength = v) } },
            )
            IntSliderRow(
                label = str("video.stereoPopOut.label"), value = s.stereoPopOut, min = 0, max = 100,
                description = str("video.stereoPopOut.description"), valueFormatter = { "$it%" },
                onReset = { onChange { it.copy(stereoPopOut = 0) } },
                onChange = { v -> onChange { it.copy(stereoPopOut = v) } },
            )
        }
    }
}
