package com.armsx2.ui.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.armsx2.config.Ps1Settings
import com.armsx2.i18n.str

/**
 * Emulation tab — console region, Skip BIOS, rewind and runahead.
 *
 * The CPU and speed rows that used to open this tab are on the Performance tab now.
 */
@Composable
fun Ps1EmulationTab() {
    val editor = rememberPs1SettingsEditor()
    val s = editor.value
    val scroll = settingsScrollState()
    ControllerAutoScroll(scroll)

    Column(modifier = Modifier.fillMaxWidth()) {
        Text(
            str("perf.intro"),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            fontSize = 14.sp,
            modifier = Modifier.padding(bottom = 8.dp),
        )

        SegmentedRow(
            label = str("perf.region.label"),
            // NTSC / PAL are the broadcast standards' own names, left as-is in every language.
            options = listOf(str("common.auto"), "NTSC", "PAL"),
            selectedIndex = Ps1Settings.REGIONS.indexOf(s.region).coerceAtLeast(0),
            description = str("perf.region.description"),
            onChange = { idx -> editor.update { it.copy(region = Ps1Settings.REGIONS[idx]) } },
        )
        SettingsDivider()

        ToggleRow(
            str("perf.skipBios.label"),
            s.fastBoot,
            description = str("perf.skipBios.description"),
        ) { v -> editor.update { it.copy(fastBoot = v) } }
        SettingsDivider()

        // ---- Rewind ------------------------------------------------------------------
        //
        // The buffer length is shown WITH its memory cost, every time, because on a handheld
        // that is the setting: one PS1 snapshot is ~3.5 MB, so 60 s at 4/s is ~840 MB and
        // would simply be killed by the OS. The figure comes from the core
        // (NativeApp.rewindSnapshotBytes) rather than a constant here, so it is the real
        // measured size as soon as a game has run.
        val snapshotBytes = remember { com.armsx2.core.Ps1Emulation.snapshotBytes() }
        val rewindCost = Ps1Settings.rewindBufferLabel(s.rewindSeconds, s.rewindFrequency, snapshotBytes)
        // What the memory budget really allows. Shown when it is less than what was asked
        // for, so a 60s buffer that the core will only keep ~28s of says so on the row
        // instead of quietly under-delivering.
        val rewindReal = Ps1Settings.rewindEffectiveSeconds(s.rewindSeconds, s.rewindFrequency, snapshotBytes)
        val rewindCapNote =
            if (rewindReal < s.rewindSeconds) {
                " " + str("perf.rewindBuffer.capped").format(rewindReal)
            } else {
                ""
            }

        ToggleRow(
            str("perf.rewind.label"),
            s.rewind,
            description = str("perf.rewind.description").format(rewindCost),
            idSuffix = "ps1.rewind",
        ) { v -> editor.update { it.copy(rewind = v) } }
        SettingsDivider()

        SegmentedRow(
            label = str("perf.rewindBuffer.label"),
            options = Ps1Settings.REWIND_SECONDS.map { "${it}s" },
            selectedIndex = Ps1Settings.REWIND_SECONDS.indexOf(s.rewindSeconds).takeIf { it >= 0 }
                ?: Ps1Settings.REWIND_SECONDS.indexOf(10),
            description = str("perf.rewindBuffer.description").format(rewindCost, rewindCapNote),
            onChange = { idx -> editor.update { it.copy(rewindSeconds = Ps1Settings.REWIND_SECONDS[idx]) } },
        )
        SettingsDivider()

        SegmentedRow(
            label = str("perf.rewindPrecision.label"),
            options = Ps1Settings.REWIND_FREQUENCIES.map { "$it/s" },
            selectedIndex = Ps1Settings.REWIND_FREQUENCIES.indexOf(s.rewindFrequency)
                .takeIf { it >= 0 } ?: Ps1Settings.REWIND_FREQUENCIES.indexOf(2),
            description = str("perf.rewindPrecision.description"),
            onChange = { idx ->
                editor.update { it.copy(rewindFrequency = Ps1Settings.REWIND_FREQUENCIES[idx]) }
            },
        )
        SettingsDivider()

        // ---- Runahead ----------------------------------------------------------------
        SegmentedRow(
            label = str("perf.runahead.label"),
            options = Ps1Settings.RUNAHEAD_FRAMES.map { if (it == 0) str("common.off") else "$it" },
            selectedIndex = Ps1Settings.RUNAHEAD_FRAMES.indexOf(s.runahead).takeIf { it >= 0 } ?: 0,
            description = str("perf.runahead.description"),
            onChange = { idx -> editor.update { it.copy(runahead = Ps1Settings.RUNAHEAD_FRAMES[idx]) } },
        )
        SettingsDivider()

        Ps1ActionRow(
            label = str("perf.reset.label"),
            controllerId = "ps1.emulation.reset",
            description = str("perf.reset.description"),
        ) {
            val d = Ps1Settings()
            editor.update {
                it.copy(
                    region = d.region,
                    rewind = d.rewind,
                    rewindSeconds = d.rewindSeconds,
                    rewindFrequency = d.rewindFrequency,
                    runahead = d.runahead,
                )
            }
        }
    }
}
