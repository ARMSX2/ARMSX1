package com.armsx2.ui.bigpicture

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.pow
import kotlin.math.sin

/** The moving layer drawn over a look's sky. */
internal enum class Decor { PANES, ORBS, GRID, RIBBONS, FLAKES }

/**
 * One Big Picture look: the sky, the moulded panels, the text, the glow round the highlighted case,
 * and what drifts in the background. L1 / R1 step through [BigPictureLooks.all].
 */
internal data class Look(
    val key: String,
    val skyTop: Color,
    val skyMid: Color,
    val skyLow: Color,
    val panelLight: Color,
    val panelDark: Color,
    val panelEdge: Color,
    val panelFill: Color,
    /** Text drawn on a panel (the wordmark, the empty-library message, the hint buttons' backs). */
    val panelInk: Color,
    val ink: Color,
    val inkSoft: Color,
    val glow: Color,
    /** The text drop shadow: dark on dark skies, a pale lift on the light one. */
    val shadow: Color,
    val decorTint: Color,
    val decor: Decor,
    val scanlines: Boolean,
) {
    val nameKey: String get() = "bigPicture.look.$key"
}

internal object BigPictureLooks {
    val all = listOf(
        // A late-90s console system menu: deep navy into slate, pale steel panels, glass panes.
        Look(
            key = "steel",
            skyTop = Color(0xFF050B1E), skyMid = Color(0xFF1B2D55), skyLow = Color(0xFF4F6489),
            panelLight = Color(0xFFC9D1DD), panelDark = Color(0xFF6D7A8E),
            panelEdge = Color(0xFF2A3446), panelFill = Color(0xFFB7C1D0), panelInk = Color(0xFF1B2540),
            ink = Color(0xFFF2F5FA), inkSoft = Color(0xFFAEBBD0), glow = Color(0xFF8FD3FF),
            shadow = Color(0xCC000000), decorTint = Color.White, decor = Decor.PANES, scanlines = true,
        ),
        // Near-black into violet, lilac panels, soft out-of-focus lights rising.
        Look(
            key = "midnight",
            skyTop = Color(0xFF07030F), skyMid = Color(0xFF22103D), skyLow = Color(0xFF4A1F5E),
            panelLight = Color(0xFFD6C9E6), panelDark = Color(0xFF5E4C78),
            panelEdge = Color(0xFF1E1430), panelFill = Color(0xFFB3A2CB), panelInk = Color(0xFF231436),
            ink = Color(0xFFF7F0FF), inkSoft = Color(0xFFC2AEDB), glow = Color(0xFFE58CFF),
            shadow = Color(0xCC000000), decorTint = Color(0xFFFFB8F2), decor = Decor.ORBS, scanlines = false,
        ),
        // Black-teal with a glowing floor grid rolling toward you, cyan panels.
        Look(
            key = "neon",
            skyTop = Color(0xFF02060A), skyMid = Color(0xFF071D2A), skyLow = Color(0xFF0E3B4A),
            panelLight = Color(0xFF9FE9F0), panelDark = Color(0xFF1F5C68),
            panelEdge = Color(0xFF04161C), panelFill = Color(0xFF6CC7D2), panelInk = Color(0xFF04222A),
            ink = Color(0xFFE9FEFF), inkSoft = Color(0xFF7FD9E3), glow = Color(0xFF3FF2FF),
            shadow = Color(0xCC000000), decorTint = Color(0xFF3FF2FF), decor = Decor.GRID, scanlines = true,
        ),
        // Dusk: deep red into burnt orange, warm sand panels, slow ribbons of light.
        Look(
            key = "ember",
            skyTop = Color(0xFF140504), skyMid = Color(0xFF4A140B), skyLow = Color(0xFFB0481A),
            panelLight = Color(0xFFF2D5B8), panelDark = Color(0xFF8E5A3C),
            panelEdge = Color(0xFF3A1A0E), panelFill = Color(0xFFDDB08A), panelInk = Color(0xFF3A160A),
            ink = Color(0xFFFFF4E8), inkSoft = Color(0xFFF2C29A), glow = Color(0xFFFFB25C),
            shadow = Color(0xCC000000), decorTint = Color(0xFFFFC27A), decor = Decor.RIBBONS, scanlines = false,
        ),
        // Daylight: pale sky, white panels, dark text, snow falling.
        Look(
            key = "arctic",
            skyTop = Color(0xFF8DB8E2), skyMid = Color(0xFFCADFF2), skyLow = Color(0xFFF2F7FC),
            panelLight = Color(0xFFFFFFFF), panelDark = Color(0xFFB2C4D8),
            panelEdge = Color(0xFF7F93AA), panelFill = Color(0xFFE6EEF7), panelInk = Color(0xFF1E3550),
            ink = Color(0xFF14273D), inkSoft = Color(0xFF45607E), glow = Color(0xFF3E9BFF),
            shadow = Color(0x80FFFFFF), decorTint = Color.White, decor = Decor.FLAKES, scanlines = false,
        ),
    )

    /** The look on screen right now; mid-way between two while one fades into the next. */
    val shown = mutableStateOf(all.first())

    fun indexOf(key: String?): Int = all.indexOfFirst { it.key == key }.coerceAtLeast(0)
}

/** [a] blended toward [b]; what drifts in the background is [b]'s (the layer itself cross-fades). */
internal fun lerpLook(a: Look, b: Look, t: Float): Look = b.copy(
    skyTop = lerp(a.skyTop, b.skyTop, t),
    skyMid = lerp(a.skyMid, b.skyMid, t),
    skyLow = lerp(a.skyLow, b.skyLow, t),
    panelLight = lerp(a.panelLight, b.panelLight, t),
    panelDark = lerp(a.panelDark, b.panelDark, t),
    panelEdge = lerp(a.panelEdge, b.panelEdge, t),
    panelFill = lerp(a.panelFill, b.panelFill, t),
    panelInk = lerp(a.panelInk, b.panelInk, t),
    ink = lerp(a.ink, b.ink, t),
    inkSoft = lerp(a.inkSoft, b.inkSoft, t),
    glow = lerp(a.glow, b.glow, t),
    shadow = lerp(a.shadow, b.shadow, t),
    decorTint = lerp(a.decorTint, b.decorTint, t),
)

/** The moving layer for [decor], in [tint]. All drawn; no image assets. */
@Composable
internal fun DecorLayer(decor: Decor, tint: Color) {
    val motion = rememberInfiniteTransition(label = "bp-decor")
    // A slow sway for the panes, and a steady loop for things that travel (grid, orbs, snow).
    val sway by motion.animateFloat(
        0f, 1f, infiniteRepeatable(tween(42_000, easing = LinearEasing), RepeatMode.Reverse), label = "bp-sway",
    )
    val loop by motion.animateFloat(
        0f, 1f, infiniteRepeatable(tween(loopMs(decor), easing = LinearEasing)), label = "bp-loop",
    )
    Canvas(Modifier.fillMaxSize()) {
        when (decor) {
            Decor.PANES -> {
                pane(0.18f + 0.30f * sway, 0.22f, 0.55f, 0.20f, -9f, 0.07f, tint)
                pane(0.85f - 0.40f * sway, 0.48f, 0.70f, 0.16f, 6f, 0.05f, tint)
                pane(0.30f + 0.25f * sway, 0.78f, 0.60f, 0.22f, -4f, 0.06f, tint)
            }
            Decor.ORBS -> orbs(loop, tint)
            Decor.GRID -> grid(loop, tint)
            Decor.RIBBONS -> ribbons(loop, tint)
            Decor.FLAKES -> flakes(loop, tint)
        }
    }
}

private fun loopMs(decor: Decor): Int = when (decor) {
    Decor.GRID -> 2_400
    Decor.ORBS -> 60_000
    Decor.RIBBONS -> 18_000
    Decor.FLAKES -> 24_000
    Decor.PANES -> 42_000
}

private fun DrawScope.pane(cx: Float, cy: Float, w: Float, h: Float, tilt: Float, alpha: Float, tint: Color) {
    val pw = size.width * w
    val ph = size.height * h
    val left = size.width * cx - pw / 2f
    val top = size.height * cy - ph / 2f
    drawContext.transform.rotate(tilt, Offset(left + pw / 2f, top + ph / 2f))
    drawRoundRect(
        Brush.verticalGradient(listOf(tint.copy(alpha = alpha * 1.6f), tint.copy(alpha = alpha * 0.2f)),
            startY = top, endY = top + ph),
        Offset(left, top), Size(pw, ph), CornerRadius(18.dp.toPx()),
    )
    drawContext.transform.rotate(-tilt, Offset(left + pw / 2f, top + ph / 2f))
}

/** A fixed scatter in 0..1, the same every frame, so nothing needs remembering. */
private fun scatter(i: Int, salt: Int): Float {
    val x = sin((i * 12.9898f + salt * 78.233f)) * 43758.547f
    return x - kotlin.math.floor(x)
}

/** Large soft lights rising slowly and swaying, like out-of-focus city lights. */
private fun DrawScope.orbs(loop: Float, tint: Color) {
    val count = 11
    for (i in 0 until count) {
        val r = size.minDimension * (0.05f + 0.10f * scatter(i, 1))
        // Whole laps per loop, so the loop restarting is not a visible jump.
        val speed = (1 + (scatter(i, 2) * 2).toInt()).toFloat()
        val y = ((scatter(i, 3) - loop * speed) % 1f + 1f) % 1f
        val cy = -r + y * (size.height + r * 2)
        val cx = size.width * scatter(i, 4) + sin((loop * 2f * PI.toFloat() * speed) + i) * r * 0.6f
        val alpha = 0.06f + 0.12f * scatter(i, 5)
        drawCircle(
            Brush.radialGradient(listOf(tint.copy(alpha = alpha), Color.Transparent), Offset(cx, cy), r),
            r, Offset(cx, cy),
        )
    }
}

/** A floor grid below the horizon, rolling toward the viewer, with a glowing horizon line. */
private fun DrawScope.grid(loop: Float, tint: Color) {
    val horizon = size.height * 0.60f
    val depth = size.height - horizon
    val stroke = 1.5.dp.toPx()
    // Horizontal rows: spacing grows toward the bottom; the loop slides each into the next one's place.
    val rows = 12
    for (k in 0 until rows) {
        val p = (k + loop) / rows
        val y = horizon + depth * p.pow(2.2f)
        drawLine(tint.copy(alpha = 0.10f + 0.45f * p), Offset(0f, y), Offset(size.width, y), stroke)
    }
    // Columns converge on a vanishing point at the middle of the horizon.
    val vanish = Offset(size.width / 2f, horizon)
    val columns = 18
    for (k in -columns..columns) {
        val bottomX = size.width / 2f + k * size.width / columns * 1.4f
        drawLine(
            Brush.verticalGradient(listOf(tint.copy(alpha = 0.02f), tint.copy(alpha = 0.40f)), horizon, size.height),
            vanish, Offset(bottomX, size.height), stroke,
        )
    }
    drawRect(
        Brush.verticalGradient(
            listOf(Color.Transparent, tint.copy(alpha = 0.22f), Color.Transparent),
            horizon - 40.dp.toPx(), horizon + 18.dp.toPx(),
        ),
        Offset(0f, horizon - 40.dp.toPx()), Size(size.width, 58.dp.toPx()),
    )
    drawLine(tint.copy(alpha = 0.7f), Offset(0f, horizon), Offset(size.width, horizon), 2.dp.toPx())
}

/** Three broad, slow waves of light across the lower half. */
private fun DrawScope.ribbons(loop: Float, tint: Color) {
    val twoPi = 2f * PI.toFloat()
    for (band in 0 until 3) {
        val base = size.height * (0.50f + band * 0.13f)
        val amp = size.height * (0.05f + band * 0.015f)
        val thick = size.height * (0.07f - band * 0.012f)
        val phase = loop * twoPi * (if (band % 2 == 0) 1f else -1f) + band * 1.7f
        val waves = 1.2f + band * 0.35f
        val top = Path()
        val steps = 48
        for (s in 0..steps) {
            val x = size.width * s / steps
            val y = base + amp * sin(x / size.width * twoPi * waves + phase)
            if (s == 0) top.moveTo(x, y) else top.lineTo(x, y)
        }
        for (s in steps downTo 0) {
            val x = size.width * s / steps
            val y = base + thick + amp * sin(x / size.width * twoPi * waves + phase + 0.6f)
            top.lineTo(x, y)
        }
        top.close()
        drawPath(top, Brush.verticalGradient(
            listOf(tint.copy(alpha = 0.16f - band * 0.03f), tint.copy(alpha = 0.02f)),
            base - amp, base + thick + amp,
        ))
    }
}

/** Snow: small flakes falling at different speeds, drifting side to side. */
private fun DrawScope.flakes(loop: Float, tint: Color) {
    val count = 60
    for (i in 0 until count) {
        val near = scatter(i, 6)
        val r = (1.2f + 3.2f * near).dp.toPx()
        val speed = (1 + (near * 3).toInt()).coerceAtMost(3).toFloat() // whole laps, see orbs
        val y = ((scatter(i, 7) + loop * speed) % 1f) * (size.height + r * 2) - r
        val x = size.width * scatter(i, 8) + sin(loop * 2f * PI.toFloat() * 3f + i) * 14.dp.toPx() * near
        drawCircle(tint.copy(alpha = 0.35f + 0.5f * near), r, Offset(x, y))
    }
    // A thin frosted ring of light near the top, like sun through cold air.
    drawCircle(
        Brush.radialGradient(listOf(Color.White.copy(alpha = 0.35f), Color.Transparent),
            Offset(size.width * 0.78f, size.height * 0.12f), size.minDimension * 0.35f),
        size.minDimension * 0.35f, Offset(size.width * 0.78f, size.height * 0.12f),
    )
    drawCircle(Color.White.copy(alpha = 0.18f), size.minDimension * 0.11f,
        Offset(size.width * 0.78f, size.height * 0.12f), style = Stroke(1.5.dp.toPx()))
}
