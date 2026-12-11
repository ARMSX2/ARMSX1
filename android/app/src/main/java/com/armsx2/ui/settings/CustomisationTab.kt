package com.armsx2.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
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
            CollapsibleSection(str("customisation.holidays")) { HolidayLooksSection() }
            CollapsibleSection(str("customisation.bigPicture")) { BigPictureScreenSection() }
            CollapsibleSection(str("customisation.windows")) { WindowsSection() }
        }
    }
}

/** How the panels look: the settings window (global and a game's own) and the app's other panels. */
@Composable
private fun WindowsSection() {
    val prefs = com.armsx2.ui.theme.InterfacePreferences
    val styles = com.armsx2.ui.theme.WindowStyle.entries
    ToggleRow(
        label = str("window.settingsTopBar"),
        value = prefs.settingsTopBar.value,
        description = str("window.settingsTopBar.desc"),
        onChange = prefs::setSettingsTopBar,
    )
    SegmentedRow(
        label = str("window.style"),
        options = styles.map { str(it.labelKey) },
        selectedIndex = styles.indexOf(prefs.window.value),
        onChange = { prefs.setWindow(styles[it]) },
    )
}

/** How Big Picture's main screen is laid out. */
@Composable
private fun BigPictureScreenSection() {
    val prefs = com.armsx2.ui.bigpicture.BigPicturePreferences
    prefs.load()
    ToggleRow(
        label = str("bigPicture.showHints"),
        value = prefs.showHints.value,
        description = str("bigPicture.showHints.desc"),
        onChange = prefs::setShowHints,
    )
    ToggleRow(
        label = str("bigPicture.showLogos"),
        value = prefs.showLogos.value,
        description = str("bigPicture.showLogos.desc"),
        onChange = prefs::setShowLogos,
    )
    SegmentedRow(
        label = str("bigPicture.covers"),
        options = listOf(str("bigPicture.covers.box"), str("bigPicture.covers.disc")),
        selectedIndex = if (prefs.discCovers.value) 1 else 0,
        onChange = { prefs.setDiscCovers(it == 1) },
    )
    val sizes = com.armsx2.ui.bigpicture.BigPicturePreferences.SIZES
    SegmentedRow(
        label = str("bigPicture.coverSize"),
        options = sizes.map { "$it%" },
        selectedIndex = sizes.indexOf(prefs.coverSize.intValue).takeIf { it >= 0 } ?: sizes.indexOf(100),
        onChange = { prefs.setCoverSize(sizes[it]) },
    )
    SegmentedRow(
        label = str("bigPicture.logoSize"),
        options = sizes.map { "$it%" },
        selectedIndex = sizes.indexOf(prefs.logoSize.intValue).takeIf { it >= 0 } ?: sizes.indexOf(100),
        onChange = { prefs.setLogoSize(sizes[it]) },
    )
}

/** Big Picture switching to the holiday look on each holiday's dates. */
@Composable
private fun HolidayLooksSection() {
    val prefs = com.armsx2.ui.bigpicture.BigPicturePreferences
    prefs.load()
    ToggleRow(
        label = str("holidays.auto"),
        value = prefs.holidayLooks.value,
        description = str("holidays.auto.desc"),
        onChange = prefs::setHolidayLooks,
    )
    if (prefs.holidayLooks.value) {
        // What it is doing today, so the switch can be seen working.
        val today = prefs.holidayToday.value
        androidx.compose.material3.Text(
            if (today != null) str("holidays.today").format(str("bigPicture.look.$today")) else str("holidays.none"),
            color = androidx.compose.material3.MaterialTheme.colorScheme.onSurfaceVariant,
            fontSize = 14.sp,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 4.dp),
        )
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
            label = str("anim.spinDiscs"),
            value = prefs.spinDiscs.value,
            onChange = prefs::setSpinDiscs,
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
