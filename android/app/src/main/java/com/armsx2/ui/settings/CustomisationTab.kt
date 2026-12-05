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
    }
}
