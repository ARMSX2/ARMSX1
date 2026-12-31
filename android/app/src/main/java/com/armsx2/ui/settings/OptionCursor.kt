package com.armsx2.ui.settings

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue

/**
 * The pad's place inside a row of options. Left and Right move it without changing the setting; A
 * picks the option it is on. Off either end the press is not used, so it leaves the row as before.
 */
internal class OptionCursor {
    private var index by mutableIntStateOf(-1)

    fun reset() { index = -1 }

    /** The option the pad is on: the chosen one until it has moved. */
    fun shown(selected: Int, count: Int): Int = if (index in 0 until count) index else selected

    fun step(delta: Int, selected: Int, count: Int): Boolean {
        val next = shown(selected, count) + delta
        if (delta == 0 || next !in 0 until count) return false
        index = next
        return true
    }

    /** What A picks: the option the pad moved to, else the next one round. */
    fun choice(selected: Int, count: Int): Int {
        val at = shown(selected, count)
        return if (at != selected) at else (selected + 1).mod(count)
    }
}
