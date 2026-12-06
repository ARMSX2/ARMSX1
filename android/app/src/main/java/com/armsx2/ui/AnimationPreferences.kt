package com.armsx2.ui

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.MotionDurationScale
import androidx.core.content.edit
import com.armsx2.runtime.MainActivityRuntime

/**
 * The Animations section of Settings > Customisation: Big Picture's moving backgrounds and cover
 * effects, the transitions between screens, and how fast the menus animate.
 *
 * The speed is applied to every Compose animation in the app at once, through [durationScale]: each
 * window's recomposer carries it (see MainActivityRuntime), and Compose stretches or shortens every
 * tween, spring and repeating animation by its factor. Each animation reads it as it starts.
 */
object AnimationPreferences {
    private const val KEY_BACKGROUND = "ui.anim.backgroundMotion"
    private const val KEY_COVERS = "ui.anim.coverEffects"
    private const val KEY_TRANSITIONS = "ui.anim.screenTransitions"
    private const val KEY_SPEED = "ui.anim.speedPercent"
    private const val KEY_COVER_FLIGHT = "ui.anim.coverFlight"
    private const val KEY_SPIN_DISCS = "ui.anim.spinDiscs"

    /** With Big Picture showing discs, the one you land on spins. Off unless switched on. */
    val spinDiscs = mutableStateOf(false)
    fun setSpinDiscs(on: Boolean) = store(KEY_SPIN_DISCS, on) { spinDiscs.value = it }

    /** Big Picture's game cover lifts and flies to the corner of the game's settings, and back. */
    val coverFlight = mutableStateOf(true)
    fun setCoverFlight(on: Boolean) = store(KEY_COVER_FLIGHT, on) { coverFlight.value = it }

    const val MIN_SPEED = 50
    const val MAX_SPEED = 200
    const val DEFAULT_SPEED = 100

    /** Big Picture's backgrounds move (snow falls, fireworks burst); off holds them still. */
    val backgroundMotion = mutableStateOf(true)

    /** Big Picture's disc slides out and spins, the highlight glow pulses, the side cases tilt. */
    val coverEffects = mutableStateOf(true)

    /** The fade and zoom between screens; off switches at once. */
    val screenTransitions = mutableStateOf(true)

    /** Menu animation speed, percent: 200 is twice as fast, 50 half as fast. */
    val speedPercent = mutableStateOf(DEFAULT_SPEED)

    /** Read by Compose for every animation: durations are multiplied by this. */
    val durationScale = object : MotionDurationScale {
        override val scaleFactor: Float
            get() = DEFAULT_SPEED.toFloat() / speedPercent.value.coerceIn(MIN_SPEED, MAX_SPEED)
    }

    fun load() {
        val prefs = runCatching { MainActivityRuntime.prefs }.getOrNull() ?: return
        backgroundMotion.value = prefs.getBoolean(KEY_BACKGROUND, true)
        coverEffects.value = prefs.getBoolean(KEY_COVERS, true)
        screenTransitions.value = prefs.getBoolean(KEY_TRANSITIONS, true)
        coverFlight.value = prefs.getBoolean(KEY_COVER_FLIGHT, true)
        spinDiscs.value = prefs.getBoolean(KEY_SPIN_DISCS, false)
        speedPercent.value = prefs.getInt(KEY_SPEED, DEFAULT_SPEED).coerceIn(MIN_SPEED, MAX_SPEED)
    }

    fun setBackgroundMotion(on: Boolean) = store(KEY_BACKGROUND, on) { backgroundMotion.value = it }
    fun setCoverEffects(on: Boolean) = store(KEY_COVERS, on) { coverEffects.value = it }
    fun setScreenTransitions(on: Boolean) = store(KEY_TRANSITIONS, on) { screenTransitions.value = it }

    fun setSpeedPercent(percent: Int) {
        speedPercent.value = percent.coerceIn(MIN_SPEED, MAX_SPEED)
        runCatching { MainActivityRuntime.prefs.edit { putInt(KEY_SPEED, speedPercent.value) } }
    }

    private fun store(key: String, value: Boolean, apply: (Boolean) -> Unit) {
        apply(value)
        runCatching { MainActivityRuntime.prefs.edit { putBoolean(key, value) } }
    }
}
