package com.armsx2.ui.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import com.armsx2.config.Ps1Settings
import com.armsx2.i18n.str

/**
 * Rewind's settings: on/off, buffer length (with its memory cost) and precision. In the App tab's
 * Rewind section; the Emulation tab that used to hold them is gone, its other rows having moved to
 * the Performance and BIOS tabs. Rewind is live in the core, so changes apply immediately.
 */
@Composable
internal fun Ps1RewindSettings() {
    val editor = rememberPs1SettingsEditor()
    val s = editor.value

    Column(modifier = Modifier.fillMaxWidth()) {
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
    }
}
