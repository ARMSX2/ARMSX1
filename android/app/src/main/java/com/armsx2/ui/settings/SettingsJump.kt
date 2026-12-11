package com.armsx2.ui.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.staticCompositionLocalOf
import kotlinx.coroutines.delay

/** A drop-down section on a settings page, and the one it sits in, if any. */
internal class SettingsSectionHandle(
    val parent: SettingsSectionHandle?,
    private val isOpen: () -> Boolean,
    private val setOpen: () -> Unit,
) {
    /** The outermost closed section on the way down to this one; null when all are open. */
    private fun firstClosed(): SettingsSectionHandle? = parent?.firstClosed() ?: takeUnless { isOpen() }

    val shown: Boolean get() = firstClosed() == null

    /** Opens one level. What is inside is composed afresh then, so the next level is looked up again. */
    fun openNext() { firstClosed()?.setOpen?.invoke() }
}

/** The section the content is in. */
internal val LocalSettingsSection = staticCompositionLocalOf<SettingsSectionHandle?> { null }

/**
 * Settings search going to a setting. A closed section does not compose its rows, so a setting in
 * one could not be found: while [target] is set, closed sections compose theirs unseen
 * ([CollapsibleSection]), the row that matches reports the section it is in ([Track]), and that
 * section opens before the row is selected.
 */
internal object SettingsJump {
    /** The label of the setting being looked for. */
    val target = mutableStateOf<String?>(null)

    private val found = LinkedHashMap<Any, SettingsSectionHandle?>()

    /** Whether a row's controller id is the setting labelled [label]. Sliders append a hash. */
    fun matches(id: String, label: String): Boolean =
        id == "toggle:$label" || id == "segmented:$label" || id == "segmented-grid:$label" ||
            id == "slider:$label" || id.startsWith("slider:$label:") || id == "section.$label"

    @Composable
    fun Track(id: String) {
        val label = target.value ?: return
        if (!matches(id, label)) return
        val section = LocalSettingsSection.current
        DisposableEffect(id, label, section) {
            val key = Any()
            found[key] = section
            onDispose { found.remove(key) }
        }
    }

    /** Finds [label] on the open page, opens the sections it is in, then selects it. */
    suspend fun go(label: String) {
        var opened = false
        target.value = label
        try {
            var tries = 0
            while (tries++ < TRIES) {
                delay(TICK_MS)
                val rows = found.values.toList()
                if (rows.isEmpty()) continue
                // The same label can be in two sections (left and right stick): open only one.
                if (rows.any { it == null || it.shown }) break
                rows.first()?.openNext()
                opened = true
            }
        } finally {
            target.value = null
        }
        // Let the section finish sliding open, so the scroll goes to where the row ends up.
        if (opened) delay(SECTION_MS + 60L)
        var tries = 0
        while (tries++ < TRIES && !SettingsControllerNav.selectByLabel(label)) delay(TICK_MS)
    }

    private const val TICK_MS = 25L
    private const val TRIES = 40
}
