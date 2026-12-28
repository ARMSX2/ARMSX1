package com.armsx2.ui.home

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.systemGestureExclusion
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import java.text.Normalizer

/** Where each letter starts in a title-sorted library. Entry 0 is "#": digits, symbols, other scripts. */
internal object LetterIndex {
    const val LETTERS = "#ABCDEFGHIJKLMNOPQRSTUVWXYZ"
    /** With one letter there is nowhere to jump to. */
    private const val MIN_LETTERS = 2

    fun slotOf(title: String): Int {
        val first = title.trimStart().firstOrNull() ?: return 0
        val plain = Normalizer.normalize(first.toString(), Normalizer.Form.NFKD).first().uppercaseChar()
        return if (plain in 'A'..'Z') plain - 'A' + 1 else 0
    }

    /** The first game per letter once [titles] are in title order, or -1. Empty when the bar would not help. */
    fun build(titles: List<String>): List<Int> {
        val starts = IntArray(LETTERS.length) { -1 }
        titles.map { it.lowercase() }.sorted().forEachIndexed { index, title -> slotOf(title).let { if (starts[it] < 0) starts[it] = index } }
        return if (starts.count { it >= 0 } < MIN_LETTERS) emptyList() else starts.toList()
    }

    /** A letter with no games goes to the next one that has some, or the last before it. */
    fun resolve(starts: List<Int>, slot: Int): Int {
        val wanted = slot.coerceIn(starts.indices)
        return (wanted..starts.lastIndex).firstOrNull { starts[it] >= 0 }
            ?: (wanted downTo 0).first { starts[it] >= 0 }
    }

    /** The next letter's first game. Back goes to the first game of [game]'s own letter, then the one before. */
    fun step(starts: List<Int>, game: Int, forward: Boolean): Int? =
        if (forward) starts.filter { it > game }.minOrNull() else starts.filter { it in 0 until game }.maxOrNull()

    fun slotAt(y: Float, height: Float): Int =
        if (height <= 0f) 0 else (y / height * LETTERS.length).toInt().coerceIn(LETTERS.indices)

    /** Print every nth letter when the bar is too short for all of them; touch still reaches each one. */
    fun labelStep(height: Float, minLabel: Float): Int {
        var step = 1
        while (step < LETTERS.length && height / LETTERS.length * step < minLabel) step++
        return step
    }
}

internal val LetterBarWidth = 26.dp

/** Tap or drag to jump. [current] is the slot now at the top of the library, or -1. */
@Composable
internal fun LetterBar(
    starts: List<Int>,
    current: Int,
    description: String,
    modifier: Modifier = Modifier,
    onJump: (gameIndex: Int) -> Unit,
) {
    if (starts.isEmpty()) return
    var touched by remember { mutableIntStateOf(-1) }
    val latestStarts by rememberUpdatedState(starts)
    val jump by rememberUpdatedState(onJump)
    val colors = MaterialTheme.colorScheme
    BoxWithConstraints(
        modifier.width(LetterBarWidth).fillMaxHeight()
            .systemGestureExclusion()
            .clearAndSetSemantics { contentDescription = description }
            .pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown()
                    fun select(y: Float) {
                        val slot = LetterIndex.resolve(latestStarts, LetterIndex.slotAt(y, size.height.toFloat()))
                        if (slot != touched) { touched = slot; jump(latestStarts[slot]) }
                    }
                    try {
                        down.consume()
                        select(down.position.y)
                        while (true) {
                            val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                            if (!change.pressed) break
                            change.consume()
                            select(change.position.y)
                        }
                    } finally { touched = -1 }
                }
            },
    ) {
        val slotHeight = maxHeight / LetterIndex.LETTERS.length
        val step = LetterIndex.labelStep(maxHeight.value, 10f)
        // Sized from the bar, not the system font scale: 27 labels have to fit this height.
        val fontSize = with(LocalDensity.current) { (slotHeight * step * 0.72f).coerceAtMost(12.dp).toSp() }
        val active = if (touched >= 0) touched else current
        Column(
            Modifier.fillMaxSize().clip(RoundedCornerShape(13.dp))
                .background(colors.surface.copy(alpha = if (touched >= 0) 0.85f else 0.45f)),
            verticalArrangement = Arrangement.Top,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            LetterIndex.LETTERS.forEachIndexed { slot, letter ->
                Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                    if (slot % step == 0) Text(
                        letter.toString(),
                        Modifier.requiredSize(LetterBarWidth, slotHeight * step),
                        color = when {
                            slot == active -> colors.primary
                            starts[slot] >= 0 -> colors.onSurface
                            else -> colors.onSurface.copy(alpha = 0.3f)
                        },
                        fontSize = fontSize,
                        lineHeight = with(LocalDensity.current) { (slotHeight * step).toSp() },
                        fontWeight = if (slot == active) FontWeight.Black else FontWeight.SemiBold,
                        textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                        maxLines = 1,
                        softWrap = false,
                    )
                }
            }
        }
        if (touched >= 0) {
            // The finger hides the letter under it, so show it beside the bar.
            val bubble = 56.dp
            Box(
                Modifier.offset(
                    x = -(bubble + 10.dp),
                    y = (slotHeight * touched + slotHeight / 2 - bubble / 2).coerceIn(0.dp, (maxHeight - bubble).coerceAtLeast(0.dp)),
                ).requiredSize(bubble).clip(RoundedCornerShape(18.dp)).background(colors.primary),
                contentAlignment = Alignment.Center,
            ) {
                Text(LetterIndex.LETTERS[touched].toString(), color = colors.onPrimary,
                    style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Black)
            }
        }
    }
}
