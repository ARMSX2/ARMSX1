package com.armsx2.ui.settings

import androidx.compose.runtime.Composable
import com.armsx2.i18n.str

/**
 * The phone's own speed levers: present queue, sustained-performance clock cap and ADPF. Host settings (the lifted Settings and app prefs), not settings.toml, so they are the
 * same for every game whatever the scope switch says. Moved here from the Video tab's Device group.
 */
@Composable
internal fun Ps1DevicePerformanceOptions() {
    val host = com.armsx2.ui.InGameOverlay.settingsState.value
    ToggleRow(
        str("renderer.lowLatency.label"),
        host.vsyncQueueSize == 0,
        description = str("renderer.lowLatency.description"),
    ) { on ->
        com.armsx2.ui.InGameOverlay.saveSettings(
            host.copy(vsyncQueueSize = if (on) 0 else 2),
        )
        runCatching {
            com.armsx2.runtime.MainActivityRuntime.surface.value?.applyFrameRatePreference()
        }
    }
    SettingsDivider()

    val sustained = androidx.compose.runtime.remember {
        androidx.compose.runtime.mutableStateOf(
            com.armsx2.runtime.MainActivityRuntime.prefs
                .getBoolean("ui.sustainedPerf", false),
        )
    }
    ToggleRow(
        str("renderer.sustainedPerf.label"),
        sustained.value,
        description = str("renderer.sustainedPerf.description"),
    ) { on ->
        sustained.value = on
        com.armsx2.runtime.MainActivityRuntime.prefs.edit()
            .putBoolean("ui.sustainedPerf", on).apply()
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.N) {
            runCatching {
                (com.armsx2.runtime.MainActivityRuntime.surface.value?.context
                    as? android.app.Activity)
                    ?.window?.setSustainedPerformanceMode(on)
            }
        }
    }
    SettingsDivider()

    // The exact opposite lever to the one above, which is why they sit together:
    // Sustained performance CAPS the clock for thermal steadiness, ADPF asks for the
    // clock the frame's work actually needs. Native reports the emulation thread's WORK
    // per frame — not the frame's wall clock, which would include the limiter's sleep
    // and read as permanent max demand. frontend/perf_hint.c.
    val adpf = androidx.compose.runtime.remember {
        androidx.compose.runtime.mutableStateOf(
            com.armsx2.runtime.MainActivityRuntime.prefs.getBoolean("ui.adpf", false),
        )
    }
    ToggleRow(
        str("renderer.adpf.label"),
        adpf.value,
        description = str("renderer.adpf.description"),
    ) { on ->
        adpf.value = on
        com.armsx2.runtime.MainActivityRuntime.prefs.edit()
            .putBoolean("ui.adpf", on).apply()
        runCatching { kr.co.iefriends.pcsx2.NativeApp.setAdpfEnabled(on) }
    }
    SettingsDivider()
}
