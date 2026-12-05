package com.armsx2.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.armsx2.config.Settings
import com.armsx2.i18n.str

/**
 * Customisation tab: how the app and its controls look, in drop-down sections. Replaces the Skins
 * tab; the controller skins are its first section. Opened with a game in scope (the in-game Skins
 * shortcut, or a game's settings) the skins section starts open, since that is what was asked for.
 */
@Composable
fun CustomisationTab(state: MutableState<Settings>, forceGlobal: Boolean = false) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        CollapsibleSection(str("skins.title"), initiallyExpanded = !forceGlobal) {
            SkinsTab(state, forceGlobal = forceGlobal)
        }
        // App-wide, so only in the global settings, not on a game's own page.
        if (forceGlobal) {
            CollapsibleSection(str("customisation.animations")) { AnimationsSection() }
        }
    }
}

/** Big Picture's backgrounds and cover effects, screen transitions, and menu animation speed. */
@Composable
private fun AnimationsSection() {
    val prefs = com.armsx2.ui.AnimationPreferences
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        ToggleRow(
            label = str("anim.background"),
            value = prefs.backgroundMotion.value,
            description = str("anim.background.desc"),
            onChange = prefs::setBackgroundMotion,
        )
        ToggleRow(
            label = str("anim.covers"),
            value = prefs.coverEffects.value,
            description = str("anim.covers.desc"),
            onChange = prefs::setCoverEffects,
        )
        ToggleRow(
            label = str("anim.coverFlight"),
            value = prefs.coverFlight.value,
            description = str("anim.coverFlight.desc"),
            onChange = prefs::setCoverFlight,
        )
        ToggleRow(
            label = str("anim.transitions"),
            value = prefs.screenTransitions.value,
            description = str("anim.transitions.desc"),
            onChange = prefs::setScreenTransitions,
        )
        IntSliderRow(
            label = str("anim.speed"),
            value = prefs.speedPercent.value,
            min = com.armsx2.ui.AnimationPreferences.MIN_SPEED,
            max = com.armsx2.ui.AnimationPreferences.MAX_SPEED,
            description = str("anim.speed.desc"),
            valueFormatter = { "$it%" },
            onReset = { prefs.setSpeedPercent(com.armsx2.ui.AnimationPreferences.DEFAULT_SPEED) },
            onChange = prefs::setSpeedPercent,
        )
    }
}
