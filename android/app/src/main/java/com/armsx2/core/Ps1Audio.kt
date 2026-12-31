package com.armsx2.core

import android.content.Context
import com.armsx2.config.Ps1Settings
import com.armsx2.config.Ps1SettingsStore
import kr.co.iefriends.pcsx2.NativeApp

/** Pushes the `[audio]` settings into a running game, like [Ps1Display] does for the picture. */
object Ps1Audio {
    fun push(context: Context) {
        push(runCatching { Ps1SettingsStore.active(context) }.getOrNull() ?: return)
    }

    fun push(s: Ps1Settings) {
        runCatching {
            NativeApp.setAudioOptions(
                s.audioVolume.coerceIn(0, 200), s.audioMuted,
                s.audioFastForwardVolume.coerceIn(0, 200), s.audioMuteFastForward,
                s.audioSwapChannels, s.audioSkipReverb, s.audioBufferMs,
            )
        }
    }
}
