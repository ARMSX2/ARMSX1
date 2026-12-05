package com.armsx2.ui.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.armsx2.i18n.str

/**
 * A reset button with its confirmation inline (no dialog, so the pad drives it like any other row):
 * the first press shows [warning] with "[confirmLabel]" and Cancel under it, and only the confirm
 * button runs [onConfirm]. Used for the App tab's full reset and the Controls and Hotkeys resets.
 *
 * Opening the warning moves the pad to Cancel, the safe answer, and scrolls the warning into view:
 * these rows sit at the bottom of their tab, so it opens below the screen's edge, and with the pad
 * left on the button a second A used to close it again unseen. Pressing the button again keeps it
 * open rather than toggling it shut.
 *
 * [onConfirm] returns a line to show under the button afterwards (what happened, or why nothing
 * did), or null.
 */
@Composable
internal fun InlineResetRow(
    label: String,
    description: String,
    warning: String,
    confirmLabel: String,
    controllerId: String,
    onConfirm: () -> String?,
) {
    var confirming by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    val warningInView = remember { BringIntoViewRequester() }
    val nav = SettingsControllerNav
    LaunchedEffect(confirming) {
        if (!confirming) return@LaunchedEffect
        withFrameNanos { }
        nav.selectById("$controllerId.cancel")
        runCatching { warningInView.bringIntoView() }
    }
    Column(Modifier.fillMaxWidth()) {
        Ps1ActionRow(label = label, controllerId = controllerId, description = message ?: description) {
            message = null
            confirming = true
        }
        if (confirming) {
            Column(Modifier.fillMaxWidth().bringIntoViewRequester(warningInView)) {
                Text(
                    warning,
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(horizontal = 4.dp, vertical = 8.dp),
                )
                Ps1ActionRow(label = confirmLabel, controllerId = "$controllerId.yes") {
                    message = onConfirm()
                    confirming = false
                    nav.selectById(controllerId)
                }
                Ps1ActionRow(label = str("action.cancel"), controllerId = "$controllerId.cancel") {
                    confirming = false
                    nav.selectById(controllerId)
                }
            }
        }
    }
}
