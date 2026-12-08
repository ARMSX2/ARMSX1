package com.armsx2.ui.bigpicture

import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

// The holiday looks' pictures: a drawn landscape along the bottom of the screen for each one, under
// its moving layer (fireworks, snow, bats...) and behind the game cases. Kept to the lower part of
// the screen and to dark or soft colours, so the cases and the caption stay the subject. Animated
// only in small ways (lit windows, candle flicker), from the same repeating [loop] as the rest.

private const val TAU = (2 * PI).toFloat()

/** The height of a rolling hill at [xFrac] across the screen, in pixels from the top. */
private fun DrawScope.hillY(xFrac: Float, top: Float, amp: Float, waves: Float, phase: Float): Float =
    size.height * top - amp * size.height * sin(xFrac * TAU * waves + phase)

/** A rolling hill filled to the bottom of the screen. */
private fun DrawScope.hill(top: Float, amp: Float, waves: Float, phase: Float, colour: Color) {
    val path = scenePath().apply {
        moveTo(0f, size.height)
        val steps = 48
        for (s in 0..steps) {
            val f = s / steps.toFloat()
            lineTo(size.width * f, hillY(f, top, amp, waves, phase))
        }
        lineTo(size.width, size.height)
        close()
    }
    drawPath(path, colour)
}

private fun DrawScope.triangle(a: Offset, b: Offset, c: Offset, colour: Color) {
    drawPath(scenePath().apply { moveTo(a.x, a.y); lineTo(b.x, b.y); lineTo(c.x, c.y); close() }, colour)
}

/** A grid of windows, some lit; a few lit ones blink on and off slowly. */
private fun DrawScope.windows(
    left: Float, top: Float, w: Float, h: Float, cols: Int, rows: Int, lit: Color, seed: Int, loop: Float,
) {
    if (cols <= 0 || rows <= 0) return
    val cw = w / cols
    val ch = h / rows
    for (r in 0 until rows) for (c in 0 until cols) {
        val s = scatter(seed * 37 + r * 11 + c, 101)
        var on = s > 0.4f
        if (s > 0.93f) on = sin(loop * TAU * 3 + seed + r + c) > 0f
        if (on) drawRect(lit.copy(alpha = 0.55f + 0.4f * s), Offset(left + c * cw + cw * 0.25f, top + r * ch + ch * 0.25f),
            Size(cw * 0.5f, ch * 0.5f))
    }
}

private fun DrawScope.pine(x: Float, baseY: Float, h: Float, colour: Color, snow: Boolean) {
    drawRect(Color(0xFF2A1A10), Offset(x - h * 0.04f, baseY - h * 0.14f), Size(h * 0.08f, h * 0.14f))
    for (k in 0 until 3) {
        val bottom = baseY - h * 0.1f - k * h * 0.25f
        val top = bottom - h * 0.42f
        val half = h * (0.34f - k * 0.08f)
        triangle(Offset(x - half, bottom), Offset(x, top), Offset(x + half, bottom), colour)
        if (snow) {
            triangle(Offset(x - half * 0.38f, top + h * 0.16f), Offset(x, top), Offset(x + half * 0.38f, top + h * 0.16f),
                Color.White.copy(alpha = 0.85f))
        }
    }
}

private fun DrawScope.cottage(x: Float, baseY: Float, w: Float, wall: Color, roof: Color, lit: Color, snow: Boolean) {
    val h = w * 0.6f
    drawRect(roof, Offset(x + w * 0.18f, baseY - h - w * 0.42f), Size(w * 0.12f, w * 0.3f)) // chimney
    drawRect(wall, Offset(x - w / 2, baseY - h), Size(w, h))
    triangle(Offset(x - w * 0.62f, baseY - h), Offset(x, baseY - h - w * 0.45f), Offset(x + w * 0.62f, baseY - h), roof)
    if (snow) {
        val snowCap = scenePath().apply {
            moveTo(x - w * 0.62f, baseY - h); lineTo(x, baseY - h - w * 0.45f); lineTo(x + w * 0.62f, baseY - h)
            lineTo(x + w * 0.5f, baseY - h - w * 0.05f); lineTo(x, baseY - h - w * 0.36f); lineTo(x - w * 0.5f, baseY - h - w * 0.05f)
            close()
        }
        drawPath(snowCap, Color.White.copy(alpha = 0.9f))
    }
    val win = w * 0.16f
    for (side in intArrayOf(-1, 1)) {
        val cx = x + side * w * 0.27f
        drawCircle(Brush.radialGradient(listOf(lit.copy(alpha = 0.45f), Color.Transparent), Offset(cx, baseY - h * 0.55f), win * 2.2f),
            win * 2.2f, Offset(cx, baseY - h * 0.55f))
        drawRect(lit, Offset(cx - win / 2, baseY - h * 0.55f - win / 2), Size(win, win))
    }
    drawRect(roof, Offset(x - w * 0.08f, baseY - h * 0.5f), Size(w * 0.16f, h * 0.5f)) // door
}

/** A curving branch and its forks, for the dead tree. */
private fun DrawScope.branch(start: Offset, angle: Float, length: Float, width: Float, depth: Int, colour: Color) {
    val end = Offset(start.x + cos(angle) * length, start.y + sin(angle) * length)
    drawLine(colour, start, end, width, cap = StrokeCap.Round)
    if (depth > 0) {
        branch(end, angle - 0.5f, length * 0.68f, width * 0.62f, depth - 1, colour)
        branch(end, angle + 0.38f, length * 0.6f, width * 0.62f, depth - 1, colour)
    }
}

/** A pumpkin; carved ones have a glowing face that flickers like a candle inside. */
private fun DrawScope.pumpkin(c: Offset, r: Float, carved: Boolean, flicker: Float) {
    if (carved) {
        drawCircle(Brush.radialGradient(listOf(Color(0xFFFFB02E).copy(alpha = 0.35f * flicker), Color.Transparent), c, r * 2.4f),
            r * 2.4f, c)
    }
    drawRect(Color(0xFF4A5A1E), Offset(c.x - r * 0.08f, c.y - r * 1.05f), Size(r * 0.16f, r * 0.3f))
    for (k in -1..1) {
        drawOval(if (k == 0) Color(0xFFE8771E) else Color(0xFFC9601A),
            Offset(c.x - r * 0.62f + k * r * 0.42f, c.y - r * 0.82f), Size(r * 1.24f, r * 1.64f))
    }
    if (carved) {
        val face = Color(0xFFFFE07A).copy(alpha = 0.7f + 0.3f * flicker)
        for (side in intArrayOf(-1, 1)) {
            triangle(Offset(c.x + side * r * 0.42f, c.y - r * 0.1f), Offset(c.x + side * r * 0.25f, c.y - r * 0.42f),
                Offset(c.x + side * r * 0.08f, c.y - r * 0.1f), face)
        }
        val mouth = scenePath().apply {
            moveTo(c.x - r * 0.5f, c.y + r * 0.18f)
            lineTo(c.x - r * 0.3f, c.y + r * 0.32f); lineTo(c.x - r * 0.15f, c.y + r * 0.2f)
            lineTo(c.x, c.y + r * 0.34f); lineTo(c.x + r * 0.15f, c.y + r * 0.2f)
            lineTo(c.x + r * 0.3f, c.y + r * 0.32f); lineTo(c.x + r * 0.5f, c.y + r * 0.18f)
            lineTo(c.x + r * 0.3f, c.y + r * 0.55f); lineTo(c.x - r * 0.3f, c.y + r * 0.55f)
            close()
        }
        drawPath(mouth, face)
    }
}

private fun DrawScope.flower(c: Offset, r: Float, petal: Color, centre: Color) {
    for (k in 0 until 5) {
        val a = k * TAU / 5
        drawCircle(petal, r * 0.55f, Offset(c.x + cos(a) * r * 0.6f, c.y + sin(a) * r * 0.6f))
    }
    drawCircle(centre, r * 0.4f, c)
}

/** An onion dome sitting on [base], [w] wide. */
private fun DrawScope.dome(base: Offset, w: Float, colour: Color) {
    val h = w * 1.25f
    val path = scenePath().apply {
        moveTo(base.x - w / 2, base.y)
        cubicTo(base.x - w * 0.75f, base.y - h * 0.45f, base.x - w * 0.15f, base.y - h * 0.62f, base.x, base.y - h)
        cubicTo(base.x + w * 0.15f, base.y - h * 0.62f, base.x + w * 0.75f, base.y - h * 0.45f, base.x + w / 2, base.y)
        close()
    }
    drawPath(path, colour)
    drawLine(colour, Offset(base.x, base.y - h), Offset(base.x, base.y - h * 1.18f), w * 0.05f)
}

// --- The scenes ---

/** New Year: a city skyline with lit windows under the fireworks. */
internal fun DrawScope.skylineScene(loop: Float) {
    val building = Color(0xFF070A1C)
    val lit = Color(0xFFFFD98A)
    streamers()
    happyNewYear(loop)
    searchlights(loop)
    ferrisWheel(Offset(size.width * 0.86f, size.height * 0.62f), size.height * 0.2f, loop)
    var x = -size.width * 0.02f
    var i = 0
    while (x < size.width) {
        val w = size.width * (0.05f + 0.06f * scatter(i, 111))
        val h = size.height * (0.12f + 0.22f * scatter(i, 112))
        val top = size.height - h
        // Leave the middle for the clock tower, and the right for the big wheel's base.
        if (x + w > size.width * 0.44f && x < size.width * 0.56f) { x += w + size.width * 0.004f; i++; continue }
        drawRect(building, Offset(x, top), Size(w, h))
        if (scatter(i, 113) > 0.7f) drawLine(building, Offset(x + w / 2, top), Offset(x + w / 2, top - h * 0.18f), 2.dp.toPx())
        windows(x + w * 0.08f, top + h * 0.06f, w * 0.84f, h * 0.9f, (w / 9.dp.toPx()).toInt().coerceAtLeast(2),
            (h / 11.dp.toPx()).toInt().coerceAtLeast(2), lit, i, loop)
        x += w + size.width * 0.004f
        i++
    }
    clockTower(Offset(size.width * 0.5f, size.height), size.height * 0.46f, lit)
    confetti(loop)
    champagne(Offset(size.width * 0.07f, size.height * 0.98f), size.height * 0.14f, loop)
}

/**
 * "Happy New Year" in big bold letters, each a different bright colour with a soft glow, the
 * colours shimmering along the word.
 */
private fun DrawScope.happyNewYear(loop: Float) {
    val text = "Happy New Year"
    val colours = listOf(0xFFFF5252, 0xFFFFAB40, 0xFFFFEB3B, 0xFF69F0AE, 0xFF40C4FF, 0xFF7C4DFF, 0xFFFF4081)
    val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        textSize = size.height * 0.062f
        typeface = android.graphics.Typeface.create(android.graphics.Typeface.DEFAULT, android.graphics.Typeface.BOLD)
        letterSpacing = 0.04f
    }
    val total = paint.measureText(text)
    var x = (size.width - total) / 2f
    // In the gap between Big Picture's header and the tops of its game cases.
    val y = size.height * 0.215f
    val shift = (loop * colours.size).toInt()
    val canvas = drawContext.canvas.nativeCanvas
    for ((k, ch) in text.withIndex()) {
        val s = ch.toString()
        val w = paint.measureText(s)
        if (ch != ' ') {
            val colour = colours[(k + shift) % colours.size].toInt()
            paint.color = colour
            // The glow, then the letter itself crisp on top of it.
            paint.setShadowLayer(size.height * 0.018f, 0f, 0f, colour)
            canvas.drawText(s, x, y, paint)
            paint.clearShadowLayer()
            canvas.drawText(s, x, y, paint)
        }
        x += w
    }
}

/** Searchlight beams sweeping up into the sky from behind the city. */
private fun DrawScope.searchlights(loop: Float) {
    for (k in 0 until 4) {
        val base = Offset(size.width * (0.15f + 0.23f * k), size.height * 0.95f)
        val a = -PI.toFloat() / 2 + sin(loop * TAU + k * 1.6f) * 0.45f
        val len = size.height * 1.1f
        val spread = 0.06f
        val tip1 = Offset(base.x + cos(a - spread) * len, base.y + sin(a - spread) * len)
        val tip2 = Offset(base.x + cos(a + spread) * len, base.y + sin(a + spread) * len)
        val beam = scenePath().apply { moveTo(base.x, base.y); lineTo(tip1.x, tip1.y); lineTo(tip2.x, tip2.y); close() }
        drawPath(beam, Brush.linearGradient(listOf(Color(0xFFFFF3C4).copy(alpha = 0.18f), Color.Transparent), base,
            Offset(base.x + cos(a) * len, base.y + sin(a) * len)))
    }
}

/** A lit-up big wheel, slowly turning (one spoke-step a loop, so the loop has no jump). */
private fun DrawScope.ferrisWheel(c: Offset, r: Float, loop: Float) {
    val frame = Color(0xFF0B1030)
    val spokes = 12
    val turn = loop * TAU / spokes
    drawLine(frame, c, Offset(c.x - r * 0.55f, size.height), r * 0.06f)
    drawLine(frame, c, Offset(c.x + r * 0.55f, size.height), r * 0.06f)
    drawCircle(frame, r, c, style = Stroke(r * 0.05f))
    val colours = listOf(0xFFFF4081, 0xFFFFEB3B, 0xFF40C4FF, 0xFF69F0AE).map { Color(it) }
    for (k in 0 until spokes) {
        val a = turn + k * TAU / spokes
        val end = Offset(c.x + cos(a) * r, c.y + sin(a) * r)
        drawLine(frame, c, end, r * 0.02f)
        // A lit car hanging at each spoke, and bulbs round the rim.
        drawCircle(colours[k % colours.size].copy(alpha = 0.9f), r * 0.07f, Offset(end.x, end.y + r * 0.08f))
        val bulb = Offset(c.x + cos(a + TAU / spokes / 2) * r, c.y + sin(a + TAU / spokes / 2) * r)
        drawCircle(Color(0xFFFFF3C4), r * 0.025f, bulb)
    }
    drawCircle(Color(0xFFFFD54F), r * 0.08f, c)
}

/** A clock tower, its lit face a minute to midnight. */
private fun DrawScope.clockTower(base: Offset, h: Float, lit: Color) {
    val stone = Color(0xFF0A0E24)
    val w = h * 0.2f
    drawRect(stone, Offset(base.x - w / 2f, base.y - h), Size(w, h))
    triangle(Offset(base.x - w * 0.6f, base.y - h), Offset(base.x, base.y - h - w * 1.4f), Offset(base.x + w * 0.6f, base.y - h), stone)
    windows(base.x - w * 0.35f, base.y - h * 0.55f, w * 0.7f, h * 0.5f, 2, 5, lit, 77, 0f)
    val face = Offset(base.x, base.y - h * 0.82f)
    val fr = w * 0.38f
    drawCircle(Brush.radialGradient(listOf(lit.copy(alpha = 0.5f), Color.Transparent), face, fr * 2.4f), fr * 2.4f, face)
    drawCircle(Color(0xFFFFF4D6), fr, face)
    for (k in 0 until 12) {
        val a = k * TAU / 12
        drawLine(Color(0xFF3A2A10), Offset(face.x + cos(a) * fr * 0.8f, face.y + sin(a) * fr * 0.8f),
            Offset(face.x + cos(a) * fr * 0.92f, face.y + sin(a) * fr * 0.92f), fr * 0.05f)
    }
    // Hour hand at twelve, minute hand a minute before it.
    drawLine(Color(0xFF1A1206), face, Offset(face.x, face.y - fr * 0.5f), fr * 0.09f, cap = StrokeCap.Round)
    val m = -PI.toFloat() / 2 - TAU / 60
    drawLine(Color(0xFF1A1206), face, Offset(face.x + cos(m) * fr * 0.78f, face.y + sin(m) * fr * 0.78f), fr * 0.06f, cap = StrokeCap.Round)
}

/** Party streamers swagged across the top of the screen. */
private fun DrawScope.streamers() {
    val colours = listOf(0xFFFF4081, 0xFFFFEB3B, 0xFF40C4FF, 0xFF69F0AE, 0xFFFFAB40).map { Color(it) }
    val swags = 4
    for (k in 0 until swags) {
        val x0 = size.width * k / swags
        val x1 = size.width * (k + 1) / swags
        val sag = size.height * (0.07f + 0.02f * (k % 2))
        val path = scenePath().apply {
            moveTo(x0, 0f)
            quadraticTo((x0 + x1) / 2f, sag * 2f, x1, 0f)
        }
        drawPath(path, colours[k % colours.size], style = Stroke(4.dp.toPx(), cap = StrokeCap.Round))
        drawPath(path, colours[(k + 2) % colours.size].copy(alpha = 0.7f), style = Stroke(1.5.dp.toPx(),
            pathEffect = androidx.compose.ui.graphics.PathEffect.dashPathEffect(floatArrayOf(10f, 14f))))
    }
}

/** Confetti tumbling down over everything. */
private fun DrawScope.confetti(loop: Float) {
    val colours = listOf(0xFFFF5252, 0xFFFFEB3B, 0xFF40C4FF, 0xFF69F0AE, 0xFFFF4081, 0xFFFFAB40, 0xFFE040FB).map { Color(it) }
    for (i in 0 until 70) {
        val y = ((scatter(i, 241) + loop) % 1f) * (size.height + 20f) - 10f
        val x = size.width * scatter(i, 242) + sin(loop * TAU * 2 + i) * 10.dp.toPx()
        val w = (3f + 4f * scatter(i, 243)).dp.toPx()
        val c = Offset(x, y)
        rotate(loop * 360f * (1 + i % 3) + i * 37f, c) {
            drawRect(colours[i % colours.size].copy(alpha = 0.9f), Offset(c.x - w / 2, c.y - w / 4), Size(w, w / 2))
        }
    }
}

/** Two champagne glasses clinking in the front corner, bubbles rising from them. */
private fun DrawScope.champagne(base: Offset, h: Float, loop: Float) {
    val glass = Color(0xFFE8F1FF).copy(alpha = 0.55f)
    val fizz = Color(0xFFFFE082)
    for (side in intArrayOf(-1, 1)) {
        val x = base.x + side * h * 0.22f
        val tilt = side * 12f
        rotate(tilt, Offset(x, base.y)) {
            drawLine(glass, Offset(x - h * 0.12f, base.y), Offset(x + h * 0.12f, base.y), h * 0.03f, cap = StrokeCap.Round)
            drawLine(glass, Offset(x, base.y), Offset(x, base.y - h * 0.45f), h * 0.03f)
            val bowlTop = base.y - h
            val bowl = scenePath().apply {
                moveTo(x - h * 0.13f, bowlTop)
                lineTo(x + h * 0.13f, bowlTop)
                quadraticTo(x + h * 0.13f, base.y - h * 0.45f, x, base.y - h * 0.45f)
                quadraticTo(x - h * 0.13f, base.y - h * 0.45f, x - h * 0.13f, bowlTop)
                close()
            }
            drawPath(bowl, fizz.copy(alpha = 0.75f))
            drawPath(bowl, glass, style = Stroke(h * 0.015f))
            for (k in 0 until 5) {
                val p = (loop * 2 + k / 5f) % 1f
                drawCircle(Color.White.copy(alpha = 0.8f * (1f - p)), h * 0.012f,
                    Offset(x + (scatter(k + side * 5, 251) - 0.5f) * h * 0.14f, base.y - h * 0.5f - p * h * 0.45f))
            }
        }
    }
    // The clink: a little burst where the rims meet.
    val clink = Offset(base.x, base.y - h * 1.02f)
    for (k in 0 until 6) {
        val a = k * TAU / 6
        drawLine(Color(0xFFFFF59D).copy(alpha = 0.8f), Offset(clink.x + cos(a) * h * 0.06f, clink.y + sin(a) * h * 0.06f),
            Offset(clink.x + cos(a) * h * 0.12f, clink.y + sin(a) * h * 0.12f), h * 0.015f, cap = StrokeCap.Round)
    }
}

/** Lunar New Year: misty mountains and two pagodas. */
internal fun DrawScope.pagodaScene(loop: Float) {
    hill(0.72f, 0.06f, 1.3f, 0.4f, Color(0xFF5A1018).copy(alpha = 0.55f))
    hill(0.8f, 0.04f, 2.1f, 1.7f, Color(0xFF3A0810).copy(alpha = 0.8f))
    for ((frac, scale) in listOf(0.12f to 1f, 0.9f to 0.8f)) {
        val x = size.width * frac
        val baseY = size.height * 0.98f
        val h = size.height * 0.34f * scale
        val tiers = 4
        val tierH = h / (tiers + 0.6f)
        val body = Color(0xFF240408)
        for (k in 0 until tiers) {
            val bottom = baseY - k * tierH
            val bw = h * (0.3f - k * 0.045f)
            drawRect(body, Offset(x - bw / 2, bottom - tierH * 0.62f), Size(bw, tierH * 0.62f))
            windows(x - bw * 0.35f, bottom - tierH * 0.55f, bw * 0.7f, tierH * 0.45f, 3, 1, Color(0xFFFFC94D), k + 40, loop)
            val y = bottom - tierH * 0.62f
            val half = bw * 0.82f
            val roof = scenePath().apply {
                moveTo(x - half * 1.2f, y - tierH * 0.14f)
                cubicTo(x - half * 0.75f, y + tierH * 0.02f, x - half * 0.4f, y - tierH * 0.22f, x, y - tierH * 0.4f)
                cubicTo(x + half * 0.4f, y - tierH * 0.22f, x + half * 0.75f, y + tierH * 0.02f, x + half * 1.2f, y - tierH * 0.14f)
                lineTo(x + half * 0.9f, y)
                lineTo(x - half * 0.9f, y)
                close()
            }
            drawPath(roof, Color(0xFF14020A))
        }
        val top = baseY - tiers * tierH - tierH * 0.3f
        drawLine(Color(0xFF14020A), Offset(x, top + tierH * 0.3f), Offset(x, top - tierH * 0.5f), 3.dp.toPx())
    }
}

/** Valentine's: rose-coloured hills with little flowers, and a glowing heart in the sky. */
internal fun DrawScope.heartScene() {
    val c = Offset(size.width * 0.16f, size.height * 0.2f)
    val s = size.minDimension * 0.09f
    drawCircle(Brush.radialGradient(listOf(Color(0xFFFFB3C9).copy(alpha = 0.45f), Color.Transparent), c, s * 3f), s * 3f, c)
    val heart = scenePath().apply {
        moveTo(c.x, c.y + s * 0.8f)
        cubicTo(c.x - s * 1.2f, c.y, c.x - s * 0.6f, c.y - s * 0.95f, c.x, c.y - s * 0.35f)
        cubicTo(c.x + s * 0.6f, c.y - s * 0.95f, c.x + s * 1.2f, c.y, c.x, c.y + s * 0.8f)
        close()
    }
    drawPath(heart, Color(0xFFFFD6E2).copy(alpha = 0.85f))
    hill(0.78f, 0.05f, 1.2f, 0.9f, Color(0xFF6E1A3C).copy(alpha = 0.75f))
    hill(0.86f, 0.035f, 1.9f, 2.4f, Color(0xFF4A0C26))
    for (i in 0 until 26) {
        val f = scatter(i, 121)
        val y = hillY(f, 0.86f, 0.035f, 1.9f, 2.4f) + size.height * 0.03f * (0.3f + scatter(i, 122))
        flower(Offset(size.width * f, y), (3f + 3f * scatter(i, 123)).dp.toPx(),
            if (i % 2 == 0) Color(0xFFFF7AA2) else Color(0xFFFFC2D4), Color(0xFFFFE08A))
    }
}

/** St Patrick's: rolling green hills, a rainbow, and a pot of gold at its end. */
internal fun DrawScope.rainbowScene() {
    val centre = Offset(size.width * 0.62f, size.height * 0.92f)
    val bands = listOf(0xFFFF4D4D, 0xFFFF9E3D, 0xFFFFE14D, 0xFF5BD65B, 0xFF4DA6FF, 0xFF6B5BFF, 0xFFB05BFF).map { Color(it) }
    val outer = size.minDimension * 0.62f
    val band = size.minDimension * 0.022f
    for ((k, colour) in bands.withIndex()) {
        val r = outer - k * band
        drawArc(colour.copy(alpha = 0.32f), 180f, 180f, false, Offset(centre.x - r, centre.y - r), Size(r * 2, r * 2),
            style = Stroke(band))
    }
    hill(0.78f, 0.05f, 1.1f, 0.3f, Color(0xFF2E8A3E))
    hill(0.86f, 0.04f, 1.7f, 2.2f, Color(0xFF1E6A2C))
    // The pot where the rainbow comes down on the right.
    val potX = centre.x + outer - band * 3
    val potY = hillY(potX / size.width, 0.86f, 0.04f, 1.7f, 2.2f) + 6.dp.toPx()
    val pr = size.minDimension * 0.035f
    for (k in 0 until 7) {
        drawCircle(Color(0xFFFFD23B), pr * 0.32f, Offset(potX - pr * 0.6f + k * pr * 0.2f, potY - pr * 1.05f - (k % 2) * pr * 0.15f))
    }
    drawOval(Color(0xFF151515), Offset(potX - pr, potY - pr), Size(pr * 2, pr * 1.6f))
    drawRect(Color(0xFF151515), Offset(potX - pr * 1.1f, potY - pr * 1.05f), Size(pr * 2.2f, pr * 0.22f))
}

/** Easter: a sunny meadow with flowers, eggs in the grass and a bunny. */
internal fun DrawScope.meadowScene(loop: Float) {
    val sun = Offset(size.width * 0.12f, size.height * 0.16f)
    val sr = size.minDimension * 0.07f
    for (k in 0 until 12) {
        val a = k * TAU / 12 + loop * TAU
        drawLine(Color(0xFFFFE27A).copy(alpha = 0.5f), Offset(sun.x + cos(a) * sr * 1.3f, sun.y + sin(a) * sr * 1.3f),
            Offset(sun.x + cos(a) * sr * 1.9f, sun.y + sin(a) * sr * 1.9f), 3.dp.toPx(), cap = StrokeCap.Round)
    }
    drawCircle(Color(0xFFFFE27A), sr, sun)
    hill(0.78f, 0.04f, 1.2f, 0.6f, Color(0xFFB8E6A0))
    blossomTree(size.width * 0.1f, hillY(0.1f, 0.78f, 0.04f, 1.2f, 0.6f) + 6.dp.toPx(), size.height * 0.36f, loop)
    hill(0.86f, 0.03f, 1.8f, 2.0f, Color(0xFF8ED07A))
    val petals = listOf(0xFFFFFFFF, 0xFFFFB3C7, 0xFFD9C2FF, 0xFFFFE9A8).map { Color(it) }
    for (i in 0 until 30) {
        val f = scatter(i, 131)
        val y = hillY(f, 0.86f, 0.03f, 1.8f, 2.0f) + size.height * 0.04f * (0.2f + scatter(i, 132))
        flower(Offset(size.width * f, y), (3f + 3f * scatter(i, 133)).dp.toPx(), petals[i % petals.size], Color(0xFFFFD23B))
    }
    val eggColours = listOf(0xFFFFB3C7, 0xFFB3E5FF, 0xFFFFE9A8, 0xFFD9C2FF, 0xFFC8F0B0).map { Color(it) }
    // Painted eggs dotted about the grass.
    for (i in 0 until 4) {
        val f = 0.22f + i * 0.17f
        val w = size.minDimension * 0.034f
        val y = hillY(f, 0.86f, 0.03f, 1.8f, 2.0f) + w * 0.5f
        paintedEgg(Offset(size.width * f, y - w * 0.65f), w, eggColours[i], eggColours[(i + 2) % eggColours.size], i)
    }
    // A basket of painted eggs, left of centre.
    val basketX = size.width * 0.34f
    eggBasket(Offset(basketX, hillY(0.34f, 0.86f, 0.03f, 1.8f, 2.0f) + 6.dp.toPx()), size.minDimension * 0.15f, eggColours)
    // A chick hatching, right of centre.
    val chickX = size.width * 0.62f
    hatchingChick(Offset(chickX, hillY(0.62f, 0.86f, 0.03f, 1.8f, 2.0f) + 4.dp.toPx()), size.minDimension * 0.06f, loop)
    // A bunny hopping to and fro across the right of the meadow.
    val hop = (sin(loop * TAU * 2) + 1f) / 2f
    val bx = size.width * (0.72f + 0.18f * hop)
    val facingRight = kotlin.math.cos(loop * TAU * 2) > 0f
    val lift = kotlin.math.abs(sin(loop * TAU * 16)) * size.minDimension * 0.03f
    bunny(Offset(bx, hillY(bx / size.width, 0.86f, 0.03f, 1.8f, 2.0f) + 4.dp.toPx() - lift), size.minDimension * 0.05f,
        facingRight, midHop = lift > size.minDimension * 0.01f)
    // Tulips and daffodils along the front.
    for (i in 0 until 9) {
        val f = 0.03f + i * 0.118f + 0.02f * scatter(i, 191)
        val base = Offset(size.width * f, size.height * 0.995f)
        val h = size.height * (0.07f + 0.03f * scatter(i, 192))
        if (i % 2 == 0) tulip(base, h, listOf(0xFFE53935, 0xFFFF7AA2, 0xFFFFB300)[i / 2 % 3].let { Color(it) })
        else daffodil(base, h)
    }
    butterfly(loop, 0)
    butterfly(loop, 1)
}

/** A cherry blossom tree in full flower, petals drifting down from it. */
private fun DrawScope.blossomTree(x: Float, baseY: Float, h: Float, loop: Float) {
    val bark = Color(0xFF6D4C41)
    branch(Offset(x, baseY), -PI.toFloat() / 2 + 0.05f, h * 0.38f, h * 0.06f, 3, bark)
    val pinks = listOf(0xFFFFC1D6, 0xFFFFA8C5, 0xFFFFD6E4, 0xFFF48FB1).map { Color(it) }
    // Clouds of blossom over the branches.
    for (i in 0 until 26) {
        val a = scatter(i, 201) * TAU
        val d = h * 0.3f * kotlin.math.sqrt(scatter(i, 202))
        val c = Offset(x + cos(a) * d * 1.3f, baseY - h * 0.62f + sin(a) * d * 0.7f)
        drawCircle(pinks[i % pinks.size].copy(alpha = 0.92f), h * (0.07f + 0.05f * scatter(i, 203)), c)
    }
    for (i in 0 until 14) {
        val c = Offset(x + (scatter(i, 204) - 0.5f) * h * 0.8f, baseY - h * 0.62f + (scatter(i, 205) - 0.5f) * h * 0.4f)
        flower(c, h * 0.025f, Color.White, Color(0xFFFF80AB))
    }
    // Petals drifting down and to the right.
    for (i in 0 until 10) {
        val p = (loop * 3 + scatter(i, 206)) % 1f
        val px = x + (scatter(i, 207) - 0.3f) * h * 0.8f + p * h * 0.9f + sin(p * TAU * 2 + i) * h * 0.05f
        val py = baseY - h * 0.55f + p * h * 0.6f
        drawOval(pinks[i % pinks.size].copy(alpha = 0.85f * (1f - p * 0.6f)), Offset(px, py), Size(h * 0.025f, h * 0.016f))
    }
}

/** An egg painted with a zigzag band, stripes or dots, by [style]. */
private fun DrawScope.paintedEgg(c: Offset, w: Float, base: Color, paint: Color, style: Int) {
    val h = w * 1.3f
    drawOval(base, Offset(c.x - w / 2, c.y - h / 2), Size(w, h))
    when (style % 3) {
        0 -> {
            val zig = scenePath()
            val steps = 6
            for (k in 0..steps) {
                val x = c.x - w * 0.46f + w * 0.92f * k / steps
                val y = c.y + (if (k % 2 == 0) -1 else 1) * h * 0.06f
                if (k == 0) zig.moveTo(x, y) else zig.lineTo(x, y)
            }
            drawPath(zig, paint, style = Stroke(w * 0.1f))
        }
        1 -> {
            drawRect(paint, Offset(c.x - w * 0.48f, c.y - h * 0.18f), Size(w * 0.96f, h * 0.08f))
            drawRect(paint, Offset(c.x - w * 0.45f, c.y + h * 0.1f), Size(w * 0.9f, h * 0.08f))
        }
        else -> for (k in 0 until 5) {
            drawCircle(paint, w * 0.08f, Offset(c.x + (scatter(k, 211) - 0.5f) * w * 0.6f, c.y + (scatter(k, 212) - 0.5f) * h * 0.6f))
        }
    }
    drawOval(Color.White.copy(alpha = 0.4f), Offset(c.x - w * 0.3f, c.y - h * 0.38f), Size(w * 0.2f, h * 0.28f))
}

/** A woven basket heaped with painted eggs on a bed of grass. */
private fun DrawScope.eggBasket(base: Offset, w: Float, colours: List<Color>) {
    val h = w * 0.5f
    val top = base.y - h
    // The handle behind the eggs.
    drawArc(Color(0xFFA1887F), 180f, 180f, false, Offset(base.x - w * 0.42f, top - w * 0.42f), Size(w * 0.84f, w * 0.84f),
        style = Stroke(w * 0.05f))
    // The eggs, heaped up.
    val ew = w * 0.17f
    for (k in 0 until 6) {
        val ex = base.x - w * 0.33f + (k % 4) * w * 0.22f + (if (k >= 4) w * 0.11f else 0f)
        val ey = top - (if (k >= 4) ew * 0.95f else ew * 0.35f)
        paintedEgg(Offset(ex, ey), ew, colours[k % colours.size], colours[(k + 2) % colours.size], k)
    }
    // Grass spilling over the rim.
    for (k in 0 until 14) {
        val gx = base.x - w * 0.5f + w * k / 13f
        drawLine(Color(0xFF7CB342), Offset(gx, top + h * 0.1f), Offset(gx + w * 0.02f, top - h * 0.18f), w * 0.025f,
            cap = StrokeCap.Round)
    }
    // The basket, with a woven pattern.
    val basket = scenePath().apply {
        moveTo(base.x - w * 0.5f, top)
        lineTo(base.x + w * 0.5f, top)
        lineTo(base.x + w * 0.4f, base.y)
        lineTo(base.x - w * 0.4f, base.y)
        close()
    }
    drawPath(basket, Color(0xFFC08A55))
    for (k in 1 until 4) {
        val y = top + h * k / 4f
        drawLine(Color(0xFF8D5A2B), Offset(base.x - w * (0.5f - 0.1f * k / 4f), y), Offset(base.x + w * (0.5f - 0.1f * k / 4f), y), w * 0.02f)
    }
    for (k in 0..8) {
        val tx = base.x - w * 0.5f + w * k / 8f
        drawLine(Color(0xFF8D5A2B).copy(alpha = 0.6f), Offset(tx, top), Offset(base.x + (tx - base.x) * 0.8f, base.y), w * 0.012f)
    }
    drawRoundRect(Color(0xFFA0703F), Offset(base.x - w * 0.53f, top - h * 0.06f), Size(w * 1.06f, h * 0.14f), CornerRadius(h * 0.07f))
}

/** A fluffy chick peeping out of a cracked egg, bobbing a little. */
private fun DrawScope.hatchingChick(base: Offset, w: Float, loop: Float) {
    val bob = sin(loop * TAU * 10) * w * 0.05f
    val shell = Color(0xFFFFF8E1)
    // The bottom half of the shell, with a jagged rim.
    drawArc(shell, 0f, 180f, true, Offset(base.x - w * 0.55f, base.y - w * 0.9f), Size(w * 1.1f, w * 1.1f))
    // The chick.
    val body = Offset(base.x, base.y - w * 0.55f + bob)
    drawCircle(Color(0xFFFFE04D), w * 0.42f, body)
    val head = Offset(base.x + w * 0.05f, body.y - w * 0.45f)
    drawCircle(Color(0xFFFFE04D), w * 0.28f, head)
    drawCircle(Color(0xFF212121), w * 0.05f, Offset(head.x + w * 0.08f, head.y - w * 0.04f))
    triangle(Offset(head.x + w * 0.22f, head.y), Offset(head.x + w * 0.4f, head.y + w * 0.05f), Offset(head.x + w * 0.22f, head.y + w * 0.1f), Color(0xFFFF8F00))
    // The top of the shell, tipped back like a cap.
    drawArc(shell, 180f, 180f, true, Offset(head.x - w * 0.42f, head.y - w * 0.5f), Size(w * 0.84f, w * 0.6f))
    val rim = scenePath().apply {
        moveTo(base.x - w * 0.55f, base.y - w * 0.35f)
        for (k in 1..8) lineTo(base.x - w * 0.55f + w * 1.1f * k / 8f, base.y - w * 0.35f + (if (k % 2 == 0) 0f else -w * 0.12f))
    }
    drawPath(rim, shell, style = Stroke(w * 0.06f))
}

/** A white bunny, facing either way, its ears laid back in the air mid-hop. */
private fun DrawScope.bunny(base: Offset, b: Float, facingRight: Boolean, midHop: Boolean) {
    val dir = if (facingRight) 1f else -1f
    val fur = Color(0xFFF7F2EC)
    drawOval(fur, Offset(base.x - b * 0.7f, base.y - b * 1.1f), Size(b * 1.4f, b * 1.1f))
    val head = Offset(base.x + dir * b * 0.55f, base.y - b * 1.25f)
    drawCircle(fur, b * 0.42f, head)
    val tilt = if (midHop) -dir * 0.35f else 0f
    for (side in intArrayOf(0, 1)) {
        val ex = head.x + dir * (b * (-0.12f + side * 0.22f))
        val earTop = Offset(ex - dir * tilt * b, head.y - b * 1.1f)
        drawLine(fur, Offset(ex, head.y - b * 0.25f), earTop, b * 0.22f, cap = StrokeCap.Round)
        drawLine(Color(0xFFFFC2D4), Offset(ex, head.y - b * 0.35f), Offset(earTop.x, earTop.y + b * 0.12f), b * 0.09f, cap = StrokeCap.Round)
    }
    drawCircle(Color(0xFF3E2723), b * 0.06f, Offset(head.x + dir * b * 0.18f, head.y - b * 0.06f))
    drawCircle(Color(0xFFFF8FAB), b * 0.05f, Offset(head.x + dir * b * 0.38f, head.y + b * 0.06f))
    drawCircle(Color.White, b * 0.2f, Offset(base.x - dir * b * 0.72f, base.y - b * 0.6f))
}

private fun DrawScope.tulip(base: Offset, h: Float, colour: Color) {
    val stem = Color(0xFF558B2F)
    drawLine(stem, base, Offset(base.x, base.y - h * 0.75f), h * 0.05f)
    drawOval(stem, Offset(base.x - h * 0.22f, base.y - h * 0.4f), Size(h * 0.2f, h * 0.36f))
    val top = base.y - h
    val cup = scenePath().apply {
        moveTo(base.x - h * 0.16f, top + h * 0.05f)
        lineTo(base.x - h * 0.08f, top + h * 0.12f)
        lineTo(base.x, top)
        lineTo(base.x + h * 0.08f, top + h * 0.12f)
        lineTo(base.x + h * 0.16f, top + h * 0.05f)
        quadraticTo(base.x + h * 0.17f, top + h * 0.3f, base.x, top + h * 0.3f)
        quadraticTo(base.x - h * 0.17f, top + h * 0.3f, base.x - h * 0.16f, top + h * 0.05f)
        close()
    }
    drawPath(cup, colour)
}

private fun DrawScope.daffodil(base: Offset, h: Float) {
    val stem = Color(0xFF558B2F)
    drawLine(stem, base, Offset(base.x, base.y - h * 0.8f), h * 0.05f)
    drawLine(stem, Offset(base.x, base.y), Offset(base.x - h * 0.2f, base.y - h * 0.5f), h * 0.06f, cap = StrokeCap.Round)
    val c = Offset(base.x, base.y - h * 0.85f)
    for (k in 0 until 6) {
        val a = k * TAU / 6
        drawCircle(Color(0xFFFFF59D), h * 0.1f, Offset(c.x + cos(a) * h * 0.11f, c.y + sin(a) * h * 0.11f))
    }
    drawCircle(Color(0xFFFFB300), h * 0.08f, c)
}

/** A butterfly fluttering about over the meadow, wings beating. */
private fun DrawScope.butterfly(loop: Float, n: Int) {
    val t = loop * TAU * (2 + n)
    val c = Offset(
        size.width * (0.35f + 0.25f * n + 0.12f * sin(t + n)),
        size.height * (0.58f + 0.08f * sin(t * 1.7f + n * 2)),
    )
    val s = size.minDimension * 0.022f
    val beat = 0.35f + 0.65f * kotlin.math.abs(sin(loop * TAU * 60 + n))
    val wing = if (n == 0) Color(0xFFFFB74D) else Color(0xFFBA68C8)
    for (side in intArrayOf(-1, 1)) {
        drawOval(wing, Offset(c.x + (if (side < 0) -s * 1.1f * beat else 0f), c.y - s), Size(s * 1.1f * beat, s * 1.1f))
        drawOval(wing.copy(alpha = 0.85f), Offset(c.x + (if (side < 0) -s * 0.8f * beat else 0f), c.y), Size(s * 0.8f * beat, s * 0.8f))
    }
    drawLine(Color(0xFF3E2723), Offset(c.x, c.y - s * 0.9f), Offset(c.x, c.y + s * 0.7f), s * 0.18f, cap = StrokeCap.Round)
}

/** Halloween: a haunted house on a hill, a dead tree, gravestones and jack-o'-lanterns. */
internal fun DrawScope.hauntedScene(loop: Float) {
    val ground = Color(0xFF0A0510)
    spiderWeb(loop)
    hill(0.74f, 0.07f, 0.8f, 2.4f, Color(0xFF140A1E))
    // The house on the hill, left of centre.
    val hx = size.width * 0.2f
    val hy = hillY(0.2f, 0.74f, 0.07f, 0.8f, 2.4f) + 4.dp.toPx()
    val hw = size.minDimension * 0.22f
    val house = Color(0xFF0C0612)
    drawRect(house, Offset(hx - hw / 2, hy - hw * 0.55f), Size(hw, hw * 0.55f))
    triangle(Offset(hx - hw * 0.6f, hy - hw * 0.55f), Offset(hx, hy - hw * 0.95f), Offset(hx + hw * 0.6f, hy - hw * 0.55f), house)
    drawRect(house, Offset(hx - hw * 0.62f, hy - hw * 0.95f), Size(hw * 0.2f, hw * 0.45f))
    triangle(Offset(hx - hw * 0.68f, hy - hw * 0.95f), Offset(hx - hw * 0.52f, hy - hw * 1.3f), Offset(hx - hw * 0.36f, hy - hw * 0.95f), house)
    val glow = Color(0xFFFFB347)
    for ((n, pos) in listOf(-0.28f to 0.38f, 0.0f to 0.38f, 0.28f to 0.38f, -0.52f to 0.8f).withIndex()) {
        val on = n != 1 || sin(loop * TAU * 4) > -0.3f
        if (!on) continue
        val wx = hx + hw * pos.first
        val wy = hy - hw * pos.second
        drawCircle(Brush.radialGradient(listOf(glow.copy(alpha = 0.4f), Color.Transparent), Offset(wx, wy), hw * 0.16f),
            hw * 0.16f, Offset(wx, wy))
        drawRect(glow, Offset(wx - hw * 0.045f, wy - hw * 0.06f), Size(hw * 0.09f, hw * 0.12f))
    }
    // A dead tree on the right of the hill.
    val tx = size.width * 0.7f
    val ty = hillY(0.7f, 0.74f, 0.07f, 0.8f, 2.4f) + 6.dp.toPx()
    branch(Offset(tx, ty), -PI.toFloat() / 2 - 0.08f, size.height * 0.13f, size.minDimension * 0.022f, 4, ground)
    hill(0.88f, 0.025f, 1.6f, 0.7f, ground)
    // Gravestones along the front.
    for (i in 0 until 5) {
        val gx = size.width * (0.36f + i * 0.08f + 0.02f * scatter(i, 141))
        val gw = size.minDimension * (0.03f + 0.012f * scatter(i, 142))
        val gy = hillY(gx / size.width, 0.88f, 0.025f, 1.6f, 0.7f) + 6.dp.toPx()
        val stone = Color(0xFF3A3346)
        drawRect(stone, Offset(gx - gw / 2, gy - gw * 1.2f), Size(gw, gw * 1.2f))
        drawCircle(stone, gw / 2, Offset(gx, gy - gw * 1.2f))
        if (i % 2 == 0) {
            drawLine(Color(0xFF221C2C), Offset(gx, gy - gw * 1.45f), Offset(gx, gy - gw * 0.7f), 2.dp.toPx())
            drawLine(Color(0xFF221C2C), Offset(gx - gw * 0.22f, gy - gw * 1.2f), Offset(gx + gw * 0.22f, gy - gw * 1.2f), 2.dp.toPx())
        }
        // A black cat arching its back on the middle stone.
        if (i == 2) blackCat(Offset(gx, gy - gw * 1.7f), gw * 0.9f, loop)
    }
    // Ghosts floating over the graveyard.
    for (k in 0 until 3) {
        val gx = size.width * (0.42f + k * 0.12f) + sin(loop * TAU * (1 + k) + k) * size.width * 0.02f
        val gy = size.height * (0.6f - 0.04f * k) + sin(loop * TAU * (2 + k) + k * 2) * size.height * 0.02f
        ghost(Offset(gx, gy), size.minDimension * (0.05f - 0.008f * k), loop, k)
    }
    // A cauldron bubbling green, left of the graves.
    cauldron(Offset(size.width * 0.28f, hillY(0.28f, 0.88f, 0.025f, 1.6f, 0.7f) + 10.dp.toPx()), size.minDimension * 0.09f, loop)
    // Jack-o'-lanterns in the front corners.
    val r = size.minDimension * 0.045f
    for ((n, f) in listOf(0.08f, 0.15f, 0.88f, 0.94f).withIndex()) {
        val py = hillY(f, 0.88f, 0.025f, 1.6f, 0.7f) + r * 1.1f
        val flicker = 0.75f + 0.25f * sin(loop * TAU * 70 + n * 2.1f)
        pumpkin(Offset(size.width * f, py), r * (if (n % 2 == 0) 1f else 0.75f), carved = true, flicker = flicker)
    }
    groundFog(loop)
}

/** A cobweb in the top-left corner, a spider letting itself down on a thread and back up. */
private fun DrawScope.spiderWeb(loop: Float) {
    val silk = Color(0xFFE6E0F0).copy(alpha = 0.35f)
    val corner = Offset(0f, 0f)
    val reach = size.minDimension * 0.32f
    val spokes = 6
    val angles = (0..spokes).map { k -> (PI.toFloat() / 2) * k / spokes }
    for (a in angles) {
        drawLine(silk, corner, Offset(cos(a) * reach, sin(a) * reach), 1.2.dp.toPx())
    }
    for (ring in 1..5) {
        val d = reach * ring / 5.5f
        val path = scenePath()
        for ((k, a) in angles.withIndex()) {
            val p = Offset(cos(a) * d, sin(a) * d)
            if (k == 0) path.moveTo(p.x, p.y) else {
                val prev = angles[k - 1]
                val mid = (a + prev) / 2
                path.quadraticTo(cos(mid) * d * 0.88f, sin(mid) * d * 0.88f, p.x, p.y)
            }
        }
        drawPath(path, silk, style = Stroke(1.dp.toPx()))
    }
    // The spider on its thread.
    val anchor = Offset(reach * 0.55f, reach * 0.3f)
    val drop = reach * (0.35f + 0.3f * (0.5f + 0.5f * sin(loop * TAU * 2)))
    val body = Offset(anchor.x, anchor.y + drop)
    drawLine(silk, anchor, body, 1.dp.toPx())
    val s = size.minDimension * 0.014f
    val ink = Color(0xFF07030C)
    for (side in intArrayOf(-1, 1)) for (k in 0 until 4) {
        val ky = body.y - s * 0.6f + k * s * 0.45f
        drawLine(ink, Offset(body.x, ky), Offset(body.x + side * s * 1.9f, ky + (k - 1.5f) * s * 0.5f), s * 0.22f, cap = StrokeCap.Round)
    }
    drawCircle(ink, s, body)
    drawCircle(ink, s * 0.6f, Offset(body.x, body.y - s * 1.2f))
}

/** A witch on her broomstick, a silhouette flying across the sky (past the moon) now and then. */
internal fun DrawScope.witch(loop: Float) {
    val p = (loop * 1.4f) % 1.4f
    if (p > 1f) return
    val s = size.minDimension * 0.05f
    val x = size.width + s * 4 - p * (size.width + s * 10)
    val y = size.height * 0.24f + sin(p * TAU * 2) * s * 0.8f
    val ink = Color(0xFF07030C)
    // The broom: a long handle and a bristly brush behind her.
    drawLine(ink, Offset(x - s * 1.6f, y + s * 0.3f), Offset(x + s * 2.6f, y + s * 0.1f), s * 0.12f, cap = StrokeCap.Round)
    triangle(Offset(x + s * 2.2f, y + s * 0.1f), Offset(x + s * 3.4f, y - s * 0.35f), Offset(x + s * 3.4f, y + s * 0.6f), ink)
    // Her cloak streaming out behind, her body and her pointed hat.
    triangle(Offset(x - s * 0.2f, y - s * 0.9f), Offset(x + s * 1.4f, y - s * 0.2f), Offset(x + s * 0.2f, y + s * 0.3f), ink)
    drawOval(ink, Offset(x - s * 0.55f, y - s * 0.95f), Size(s * 0.9f, s * 1.2f))
    drawCircle(ink, s * 0.3f, Offset(x - s * 0.35f, y - s * 1.15f))
    triangle(Offset(x - s * 0.85f, y - s * 1.3f), Offset(x + s * 0.15f, y - s * 1.3f), Offset(x - s * 0.15f, y - s * 2.2f), ink)
    drawLine(ink, Offset(x - s * 1.0f, y - s * 1.3f), Offset(x + s * 0.3f, y - s * 1.3f), s * 0.1f)
}

/** A sheet ghost with hollow eyes and a wavy hem, bobbing as it floats. */
private fun DrawScope.ghost(c: Offset, s: Float, loop: Float, n: Int) {
    val sheet = Color(0xFFF2F0FF).copy(alpha = 0.82f)
    drawCircle(Brush.radialGradient(listOf(Color(0xFFE0D8FF).copy(alpha = 0.25f), Color.Transparent), c, s * 2.2f), s * 2.2f, c)
    val body = scenePath().apply {
        moveTo(c.x - s, c.y)
        cubicTo(c.x - s, c.y - s * 1.6f, c.x + s, c.y - s * 1.6f, c.x + s, c.y)
        lineTo(c.x + s, c.y + s * 1.1f)
        val waves = 4
        for (k in waves downTo 1) {
            val x0 = c.x - s + 2 * s * k / waves
            val x1 = c.x - s + 2 * s * (k - 1) / waves
            val dip = c.y + s * 1.1f + (if ((k + n) % 2 == 0) s * 0.25f else -s * 0.05f) + sin(loop * TAU * 6 + k) * s * 0.08f
            quadraticTo((x0 + x1) / 2, dip, x1, c.y + s * 1.1f)
        }
        close()
    }
    drawPath(body, sheet)
    drawOval(Color(0xFF14082A), Offset(c.x - s * 0.5f, c.y - s * 0.55f), Size(s * 0.3f, s * 0.42f))
    drawOval(Color(0xFF14082A), Offset(c.x + s * 0.2f, c.y - s * 0.55f), Size(s * 0.3f, s * 0.42f))
    drawOval(Color(0xFF14082A), Offset(c.x - s * 0.18f, c.y + s * 0.05f), Size(s * 0.36f, s * 0.3f))
}

/** A black cauldron on the boil: green brew, a glow, bubbles rising and popping. */
private fun DrawScope.cauldron(base: Offset, w: Float, loop: Float) {
    val brew = Color(0xFF76FF03)
    val rim = Offset(base.x, base.y - w * 0.62f)
    drawCircle(Brush.radialGradient(listOf(brew.copy(alpha = 0.35f), Color.Transparent), rim, w * 1.1f), w * 1.1f, rim)
    // Its legs, the pot and the brew in the mouth.
    val iron = Color(0xFF151018)
    drawLine(iron, Offset(base.x - w * 0.35f, base.y - w * 0.2f), Offset(base.x - w * 0.42f, base.y), w * 0.06f)
    drawLine(iron, Offset(base.x + w * 0.35f, base.y - w * 0.2f), Offset(base.x + w * 0.42f, base.y), w * 0.06f)
    drawOval(iron, Offset(base.x - w * 0.5f, base.y - w * 0.7f), Size(w, w * 0.62f))
    drawOval(brew, Offset(base.x - w * 0.42f, rim.y - w * 0.07f), Size(w * 0.84f, w * 0.16f))
    drawOval(iron, Offset(base.x - w * 0.5f, rim.y - w * 0.09f), Size(w, w * 0.2f), style = Stroke(w * 0.06f))
    // Bubbles rising and fading.
    for (k in 0 until 6) {
        val p = (loop * 4 + k / 6f) % 1f
        val bx = base.x + (scatter(k, 221) - 0.5f) * w * 0.6f + sin(p * TAU + k) * w * 0.05f
        val by = rim.y - p * w * 0.9f
        drawCircle(brew.copy(alpha = 0.7f * (1f - p)), w * (0.04f + 0.03f * scatter(k, 222)), Offset(bx, by), style = Stroke(w * 0.015f))
    }
}

/** A black cat arching its back, its eyes glowing and blinking now and then. */
private fun DrawScope.blackCat(base: Offset, s: Float, loop: Float) {
    val ink = Color(0xFF050208)
    val body = scenePath().apply {
        moveTo(base.x - s, base.y)
        cubicTo(base.x - s * 0.9f, base.y - s * 1.2f, base.x + s * 0.5f, base.y - s * 1.2f, base.x + s * 0.7f, base.y)
        close()
    }
    drawPath(body, ink)
    val head = Offset(base.x + s * 0.8f, base.y - s * 0.55f)
    drawCircle(ink, s * 0.38f, head)
    triangle(Offset(head.x - s * 0.3f, head.y - s * 0.2f), Offset(head.x - s * 0.22f, head.y - s * 0.62f), Offset(head.x - s * 0.02f, head.y - s * 0.3f), ink)
    triangle(Offset(head.x + s * 0.3f, head.y - s * 0.2f), Offset(head.x + s * 0.22f, head.y - s * 0.62f), Offset(head.x + s * 0.02f, head.y - s * 0.3f), ink)
    // The tail curling up.
    val tail = scenePath().apply {
        moveTo(base.x - s * 0.95f, base.y - s * 0.1f)
        cubicTo(base.x - s * 1.6f, base.y - s * 0.4f, base.x - s * 1.2f, base.y - s * 1.5f, base.x - s * 1.5f, base.y - s * 1.7f)
    }
    drawPath(tail, ink, style = Stroke(s * 0.14f, cap = StrokeCap.Round))
    if (sin(loop * TAU * 3) > -0.92f) {
        for (side in intArrayOf(-1, 1)) {
            drawOval(Color(0xFFC6FF00), Offset(head.x + side * s * 0.15f - s * 0.07f, head.y - s * 0.08f), Size(s * 0.14f, s * 0.1f))
        }
    }
}

/** Low mist drifting along the ground. */
private fun DrawScope.groundFog(loop: Float) {
    for (k in 0 until 9) {
        val w = size.width * 0.35f
        val x = ((scatter(k, 231) + loop * (if (k % 2 == 0) 1f else -1f)) % 1f + 1f) % 1f * (size.width + w) - w / 2f
        val y = size.height * (0.86f + 0.1f * scatter(k, 232))
        drawOval(
            Brush.radialGradient(listOf(Color(0xFFB8A9D9).copy(alpha = 0.18f), Color.Transparent), Offset(x, y), w / 2f),
            Offset(x - w / 2f, y - w * 0.12f), Size(w, w * 0.24f),
        )
    }
}

/** Harvest: fields with crop rows, a red barn, haystacks and pumpkins. */
internal fun DrawScope.farmScene() {
    hill(0.76f, 0.04f, 1.0f, 0.5f, Color(0xFF7A5A1E))
    // Crop rows across the far field.
    for (k in 0 until 8) {
        val f = k / 8f
        drawLine(Color(0xFF5E4214).copy(alpha = 0.6f), Offset(0f, hillY(0f, 0.78f + f * 0.08f, 0.04f, 1f, 0.5f)),
            Offset(size.width, hillY(1f, 0.78f + f * 0.08f, 0.04f, 1f, 0.5f)), 2.dp.toPx())
    }
    // The barn, right of centre.
    val bx = size.width * 0.78f
    val by = hillY(0.78f, 0.76f, 0.04f, 1f, 0.5f) + 6.dp.toPx()
    val bw = size.minDimension * 0.2f
    val red = Color(0xFF8E1E14)
    drawRect(red, Offset(bx - bw / 2, by - bw * 0.55f), Size(bw, bw * 0.55f))
    val roof = scenePath().apply {
        moveTo(bx - bw * 0.56f, by - bw * 0.55f)
        lineTo(bx - bw * 0.42f, by - bw * 0.82f)
        lineTo(bx, by - bw * 0.98f)
        lineTo(bx + bw * 0.42f, by - bw * 0.82f)
        lineTo(bx + bw * 0.56f, by - bw * 0.55f)
        close()
    }
    drawPath(roof, Color(0xFF4A120C))
    val door = Size(bw * 0.3f, bw * 0.34f)
    val doorTop = Offset(bx - door.width / 2, by - door.height)
    drawRect(Color(0xFF5E140E), doorTop, door)
    val trim = Color(0xFFF2E6D0)
    drawRect(trim, doorTop, door, style = Stroke(2.dp.toPx()))
    drawLine(trim, doorTop, Offset(doorTop.x + door.width, doorTop.y + door.height), 2.dp.toPx())
    drawLine(trim, Offset(doorTop.x + door.width, doorTop.y), Offset(doorTop.x, doorTop.y + door.height), 2.dp.toPx())
    // Haystacks on the left.
    for (i in 0 until 3) {
        val hx = size.width * (0.08f + i * 0.1f)
        val hy = hillY(hx / size.width, 0.76f, 0.04f, 1f, 0.5f) + 8.dp.toPx()
        val r = size.minDimension * (0.05f - i * 0.008f)
        drawArc(Color(0xFFE0B04A), 180f, 180f, true, Offset(hx - r, hy - r), Size(r * 2, r * 2))
        for (k in 1..2) drawArc(Color(0xFFB8862E), 200f, 140f, false, Offset(hx - r * k / 3f, hy - r * k / 3f),
            Size(r * 2 * k / 3f, r * 2 * k / 3f), style = Stroke(1.5.dp.toPx()))
    }
    hill(0.9f, 0.02f, 1.5f, 1.4f, Color(0xFF4A3410))
    // A fence and a row of pumpkins in front.
    val fence = Color(0xFF2A1C0C)
    val fenceY = size.height * 0.9f
    drawLine(fence, Offset(0f, fenceY - 18.dp.toPx()), Offset(size.width, fenceY - 18.dp.toPx()), 3.dp.toPx())
    var x = 10.dp.toPx()
    while (x < size.width) {
        drawLine(fence, Offset(x, fenceY), Offset(x, fenceY - 28.dp.toPx()), 4.dp.toPx())
        x += 46.dp.toPx()
    }
    val r = size.minDimension * 0.032f
    for (i in 0 until 6) {
        pumpkin(Offset(size.width * (0.06f + i * 0.17f + 0.03f * scatter(i, 151)), size.height * 0.95f),
            r * (0.8f + 0.4f * scatter(i, 152)), carved = false, flicker = 0f)
    }
}

/** Diwali: a palace with onion domes and glowing arches, behind the lamps. */
internal fun DrawScope.palaceScene(loop: Float) {
    val stone = Color(0xFF2A0828)
    val lit = Color(0xFFFFC24D)
    val cx = size.width * 0.5f
    val baseY = size.height * 0.93f
    val w = size.width * 0.62f
    val h = size.height * 0.12f
    drawRect(stone, Offset(cx - w / 2, baseY - h), Size(w, h))
    // A row of glowing arches along the front.
    val arches = 9
    for (k in 0 until arches) {
        val ax = cx - w / 2 + w * (k + 0.5f) / arches
        val aw = w / arches * 0.42f
        val ah = h * 0.55f
        val top = baseY - h * 0.18f - ah
        val flicker = 0.75f + 0.25f * sin(loop * TAU * 40 + k * 1.3f)
        drawCircle(Brush.radialGradient(listOf(lit.copy(alpha = 0.35f * flicker), Color.Transparent), Offset(ax, top + ah * 0.6f), aw * 1.6f),
            aw * 1.6f, Offset(ax, top + ah * 0.6f))
        drawRect(lit.copy(alpha = 0.75f * flicker), Offset(ax - aw / 2, top + aw / 2), Size(aw, ah - aw / 2))
        drawCircle(lit.copy(alpha = 0.75f * flicker), aw / 2, Offset(ax, top + aw / 2))
    }
    // The great dome, two smaller ones, and minarets at the ends.
    drawRect(stone, Offset(cx - w * 0.14f, baseY - h * 1.5f), Size(w * 0.28f, h * 0.5f))
    dome(Offset(cx, baseY - h * 1.5f), w * 0.24f, stone)
    for (side in intArrayOf(-1, 1)) {
        dome(Offset(cx + side * w * 0.3f, baseY - h), w * 0.11f, stone)
        val mx = cx + side * w * 0.52f
        drawRect(stone, Offset(mx - w * 0.018f, baseY - h * 2.1f), Size(w * 0.036f, h * 2.1f))
        dome(Offset(mx, baseY - h * 2.1f), w * 0.05f, stone)
    }
}

/** Christmas: a snowy village with pine trees and a cottage with warm windows. */
internal fun DrawScope.villageScene(loop: Float) {
    santaSleigh(loop)
    hill(0.76f, 0.05f, 1.1f, 0.8f, Color(0xFFB9CCE6))
    // Decorated trees along the far hill, leaving room for the cottage.
    for (i in 0 until 7) {
        val f = 0.04f + i * 0.15f + 0.03f * scatter(i, 171)
        if (f in 0.38f..0.66f) continue
        val y = hillY(f, 0.76f, 0.05f, 1.1f, 0.8f) + 6.dp.toPx()
        christmasTree(size.width * f, y, size.height * (0.13f + 0.07f * scatter(i, 172)), Color(0xFF0E3A26), loop, i)
    }
    val cx = size.width * 0.5f
    val cottageY = hillY(0.5f, 0.76f, 0.05f, 1.1f, 0.8f) + 8.dp.toPx()
    val cottageW = size.minDimension * 0.16f
    chimneySmoke(Offset(cx + cottageW * 0.24f, cottageY - cottageW * 0.6f - cottageW * 0.42f), cottageW, loop)
    cottage(cx, cottageY, cottageW, Color(0xFF5A2A1A), Color(0xFF3A160E), Color(0xFFFFD27A), snow = true)
    wreath(Offset(cx, cottageY - cottageW * 0.6f * 0.68f), cottageW * 0.1f)
    // The big tree beside the cottage, with presents under it.
    val bigX = cx + cottageW * 1.05f
    val bigY = hillY(bigX / size.width, 0.76f, 0.05f, 1.1f, 0.8f) + 8.dp.toPx()
    christmasTree(bigX, bigY, size.height * 0.26f, Color(0xFF0F4A2C), loop, 40)
    presents(bigX, bigY, size.height * 0.26f)
    hill(0.88f, 0.025f, 1.7f, 2.3f, Color(0xFFE6EEF8))
    snowman(size.width * 0.72f, hillY(0.72f, 0.88f, 0.025f, 1.7f, 2.3f) + 10.dp.toPx(), size.height * 0.13f)
    for (i in 0 until 4) {
        val f = if (i < 2) 0.03f + i * 0.08f else 0.84f + (i - 2) * 0.1f
        val y = hillY(f, 0.88f, 0.025f, 1.7f, 2.3f) + 8.dp.toPx()
        christmasTree(size.width * f, y, size.height * 0.2f, Color(0xFF0A2E1E), loop, 20 + i)
    }
}

/** A five-pointed star centred on [c]. */
private fun starPath(c: Offset, outer: Float, inner: Float): Path = scenePath().apply {
    for (k in 0 until 10) {
        val r = if (k % 2 == 0) outer else inner
        val a = -PI.toFloat() / 2 + k * PI.toFloat() / 5
        val x = c.x + cos(a) * r
        val y = c.y + sin(a) * r
        if (k == 0) moveTo(x, y) else lineTo(x, y)
    }
    close()
}

/**
 * A decorated Christmas tree: snow-capped tiers with a gold garland swagged across each, baubles,
 * twinkling lights, and a glowing star on top. [seed] keeps each tree's decorations its own.
 */
private fun DrawScope.christmasTree(x: Float, baseY: Float, h: Float, colour: Color, loop: Float, seed: Int) {
    pine(x, baseY, h, colour, snow = true)
    val baubles = listOf(0xFFE53935, 0xFFFFC93C, 0xFF42A5F5, 0xFFE0E0E0, 0xFFAB47BC).map { Color(it) }
    for (k in 0 until 3) {
        val bottom = baseY - h * 0.1f - k * h * 0.25f
        val top = bottom - h * 0.42f
        val half = h * (0.34f - k * 0.08f)
        // The garland: a gold swag from low on one side to higher on the other.
        val gy = bottom - h * 0.1f
        val garland = scenePath().apply {
            moveTo(x - half * 0.78f, gy)
            quadraticTo(x, gy + h * 0.06f, x + half * 0.62f, gy - h * 0.08f)
        }
        drawPath(garland, Color(0xFFFFD54F).copy(alpha = 0.9f), style = Stroke(h * 0.012f, cap = StrokeCap.Round))
        // Baubles along the tier, inside its edges.
        for (b in 0 until 3) {
            val t = (b + 0.5f) / 3f
            val by = bottom - h * 0.04f - scatter(seed * 7 + k * 3 + b, 181) * h * 0.12f
            val widthAt = half * ((by - top) / (bottom - top)).coerceIn(0.2f, 1f)
            val bx = x - widthAt * 0.8f + widthAt * 1.6f * t
            val r = h * 0.028f
            drawCircle(baubles[(seed + k * 3 + b) % baubles.size], r, Offset(bx, by))
            drawCircle(Color.White.copy(alpha = 0.6f), r * 0.35f, Offset(bx - r * 0.3f, by - r * 0.3f))
        }
        // Little twinkling lights.
        for (l in 0 until 4) {
            val lt = scatter(seed * 11 + k * 4 + l, 183)
            val ly = top + (bottom - top) * (0.35f + 0.6f * scatter(seed * 13 + k * 4 + l, 184))
            val widthAt = half * ((ly - top) / (bottom - top))
            val lx = x - widthAt * 0.85f + widthAt * 1.7f * lt
            val twinkle = 0.4f + 0.6f * (0.5f + 0.5f * sin(loop * TAU * 9 + seed + k * 4 + l))
            drawCircle(Color(0xFFFFF3B0).copy(alpha = twinkle), h * 0.012f, Offset(lx, ly))
        }
    }
    // The star on top.
    val tip = Offset(x, baseY - h * 0.1f - 2 * h * 0.25f - h * 0.42f)
    drawCircle(Brush.radialGradient(listOf(Color(0xFFFFE082).copy(alpha = 0.55f), Color.Transparent), tip, h * 0.14f),
        h * 0.14f, tip)
    drawPath(starPath(tip, h * 0.06f, h * 0.025f), Color(0xFFFFD54F))
}

/** Wrapped presents with ribbons, at the foot of a tree [h] tall standing at [x]. */
private fun DrawScope.presents(x: Float, baseY: Float, h: Float) {
    val boxes = listOf(
        Triple(-0.22f, 0.13f, 0xFFE53935), Triple(0.02f, 0.1f, 0xFF43A047),
        Triple(0.2f, 0.12f, 0xFF1E88E5), Triple(-0.06f, 0.08f, 0xFFFFC93C),
    )
    for ((dx, side, colour) in boxes) {
        val s = h * side
        val left = x + h * dx - s / 2f
        val top = baseY - s
        drawRoundRect(Color(colour), Offset(left, top), Size(s, s), CornerRadius(s * 0.06f))
        val ribbon = if (colour == 0xFFFFC93C) Color(0xFFE53935) else Color(0xFFFFF3E0)
        drawRect(ribbon, Offset(left + s * 0.42f, top), Size(s * 0.16f, s))
        drawRect(ribbon, Offset(left, top + s * 0.42f), Size(s, s * 0.16f))
        drawCircle(ribbon, s * 0.12f, Offset(left + s * 0.38f, top))
        drawCircle(ribbon, s * 0.12f, Offset(left + s * 0.62f, top))
    }
}

/** A green wreath with a red bow, centred on [c]. */
private fun DrawScope.wreath(c: Offset, r: Float) {
    drawCircle(Color(0xFF1B5E20), r, c, style = Stroke(r * 0.55f))
    for (k in 0 until 6) {
        val a = k * TAU / 6
        drawCircle(Color(0xFFE53935), r * 0.13f, Offset(c.x + cos(a) * r, c.y + sin(a) * r))
    }
    triangle(Offset(c.x, c.y + r * 0.9f), Offset(c.x - r * 0.5f, c.y + r * 0.6f), Offset(c.x - r * 0.5f, c.y + r * 1.2f), Color(0xFFC62828))
    triangle(Offset(c.x, c.y + r * 0.9f), Offset(c.x + r * 0.5f, c.y + r * 0.6f), Offset(c.x + r * 0.5f, c.y + r * 1.2f), Color(0xFFC62828))
}

/** Soft puffs of smoke rising and spreading from a chimney at [top]. */
private fun DrawScope.chimneySmoke(top: Offset, w: Float, loop: Float) {
    for (k in 0 until 5) {
        val p = (loop * 6 + k / 5f) % 1f
        val c = Offset(top.x + w * 0.2f * p + sin(p * TAU) * w * 0.05f, top.y - w * 0.9f * p)
        drawCircle(Color(0xFFDDE4EE).copy(alpha = 0.45f * (1f - p)), w * (0.06f + 0.12f * p), c)
    }
}

/** A snowman with a top hat, a scarf, a carrot nose and stick arms. */
private fun DrawScope.snowman(x: Float, baseY: Float, h: Float) {
    val white = Color(0xFFF7FAFF)
    val shade = Color(0xFFCCD8E8)
    val r1 = h * 0.26f
    val r2 = h * 0.19f
    val r3 = h * 0.14f
    val c1 = Offset(x, baseY - r1)
    val c2 = Offset(x, c1.y - r1 - r2 * 0.75f)
    val c3 = Offset(x, c2.y - r2 - r3 * 0.75f)
    val stick = Color(0xFF5D4037)
    drawLine(stick, Offset(x - r2 * 0.8f, c2.y), Offset(x - r2 * 2.0f, c2.y - r2 * 0.8f), h * 0.02f, cap = StrokeCap.Round)
    drawLine(stick, Offset(x + r2 * 0.8f, c2.y), Offset(x + r2 * 2.0f, c2.y - r2 * 0.6f), h * 0.02f, cap = StrokeCap.Round)
    for ((c, r) in listOf(c1 to r1, c2 to r2, c3 to r3)) {
        drawCircle(shade, r, Offset(c.x + r * 0.06f, c.y + r * 0.06f))
        drawCircle(white, r, c)
    }
    // Coal buttons, eyes and the carrot nose.
    for (k in 0 until 3) drawCircle(Color(0xFF263238), h * 0.018f, Offset(x, c2.y - r2 * 0.45f + k * r2 * 0.45f))
    drawCircle(Color(0xFF263238), h * 0.016f, Offset(x - r3 * 0.35f, c3.y - r3 * 0.2f))
    drawCircle(Color(0xFF263238), h * 0.016f, Offset(x + r3 * 0.35f, c3.y - r3 * 0.2f))
    triangle(Offset(x, c3.y), Offset(x, c3.y + r3 * 0.22f), Offset(x + r3 * 0.85f, c3.y + r3 * 0.12f), Color(0xFFFF8F00))
    // The scarf.
    drawRoundRect(Color(0xFFD32F2F), Offset(x - r3 * 1.05f, c3.y + r3 * 0.72f), Size(r3 * 2.1f, r3 * 0.32f), CornerRadius(r3 * 0.12f))
    drawRoundRect(Color(0xFFD32F2F), Offset(x + r3 * 0.35f, c3.y + r3 * 0.8f), Size(r3 * 0.34f, r3 * 1.0f), CornerRadius(r3 * 0.12f))
    // The top hat.
    val hat = Color(0xFF212121)
    drawRect(hat, Offset(x - r3 * 1.0f, c3.y - r3 * 0.9f), Size(r3 * 2.0f, r3 * 0.16f))
    drawRect(hat, Offset(x - r3 * 0.62f, c3.y - r3 * 1.8f), Size(r3 * 1.24f, r3 * 0.95f))
    drawRect(Color(0xFFD32F2F), Offset(x - r3 * 0.62f, c3.y - r3 * 1.05f), Size(r3 * 1.24f, r3 * 0.14f))
}

/** Santa's sleigh and reindeer, a silhouette crossing the sky once a loop (Rudolph's nose glowing). */
private fun DrawScope.santaSleigh(loop: Float) {
    val p = (loop * 1.5f) % 1.5f
    if (p > 1f) return // a while with no sleigh before it comes round again
    val s = size.minDimension * 0.045f
    val x = -s * 14 + p * (size.width + s * 20)
    val y = size.height * 0.16f + sin(p * TAU * 2) * s * 0.6f
    val ink = Color(0xFF0B1630).copy(alpha = 0.85f)
    // The sleigh, with Santa and his sack.
    val sleigh = scenePath().apply {
        moveTo(x - s * 2.2f, y - s * 0.2f)
        lineTo(x + s * 0.6f, y - s * 0.2f)
        quadraticTo(x + s * 1.2f, y - s * 0.2f, x + s * 1.3f, y - s * 1.0f)
        lineTo(x + s * 1.6f, y - s * 1.0f)
        lineTo(x + s * 1.4f, y + s * 0.4f)
        lineTo(x - s * 2.0f, y + s * 0.4f)
        close()
    }
    drawPath(sleigh, ink)
    drawLine(ink, Offset(x - s * 2.6f, y + s * 0.7f), Offset(x + s * 1.8f, y + s * 0.7f), s * 0.12f, cap = StrokeCap.Round)
    drawCircle(ink, s * 0.55f, Offset(x - s * 0.4f, y - s * 0.75f))   // Santa
    drawCircle(ink, s * 0.32f, Offset(x - s * 0.25f, y - s * 1.45f))  // his head
    drawCircle(ink, s * 0.7f, Offset(x - s * 1.6f, y - s * 0.75f))    // the sack
    // Three pairs of reindeer ahead, joined by the reins; the leader is Rudolph.
    for (k in 0 until 3) {
        val rx = x + s * (3.4f + k * 2.4f)
        val ry = y - s * 0.4f + sin(loop * TAU * 12 + k) * s * 0.15f
        drawLine(ink, Offset(x + s * 1.4f, y - s * 0.3f), Offset(rx, ry), s * 0.06f)
        drawOval(ink, Offset(rx - s * 0.9f, ry - s * 0.3f), Size(s * 1.8f, s * 0.6f))       // body
        drawCircle(ink, s * 0.28f, Offset(rx + s * 1.0f, ry - s * 0.55f))                  // head
        drawLine(ink, Offset(rx - s * 0.6f, ry + s * 0.2f), Offset(rx - s * 0.9f, ry + s * 0.7f), s * 0.1f)
        drawLine(ink, Offset(rx + s * 0.6f, ry + s * 0.2f), Offset(rx + s * 0.9f, ry + s * 0.7f), s * 0.1f)
        drawLine(ink, Offset(rx + s * 0.9f, ry - s * 0.8f), Offset(rx + s * 0.7f, ry - s * 1.25f), s * 0.08f) // antler
        drawLine(ink, Offset(rx + s * 1.1f, ry - s * 0.8f), Offset(rx + s * 1.3f, ry - s * 1.25f), s * 0.08f)
        if (k == 2) {
            val nose = Offset(rx + s * 1.28f, ry - s * 0.5f)
            drawCircle(Brush.radialGradient(listOf(Color(0xFFFF5252).copy(alpha = 0.6f), Color.Transparent), nose, s * 0.6f),
                s * 0.6f, nose)
            drawCircle(Color(0xFFFF1744), s * 0.12f, nose)
        }
    }
}
