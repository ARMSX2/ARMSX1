package com.armsx2.ui.bigpicture

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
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
    val path = Path().apply {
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
    drawPath(Path().apply { moveTo(a.x, a.y); lineTo(b.x, b.y); lineTo(c.x, c.y); close() }, colour)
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
        val snowCap = Path().apply {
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
        val mouth = Path().apply {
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
    val path = Path().apply {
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
    var x = -size.width * 0.02f
    var i = 0
    while (x < size.width) {
        val w = size.width * (0.05f + 0.06f * scatter(i, 111))
        val h = size.height * (0.12f + 0.22f * scatter(i, 112))
        val top = size.height - h
        drawRect(building, Offset(x, top), Size(w, h))
        if (scatter(i, 113) > 0.7f) drawLine(building, Offset(x + w / 2, top), Offset(x + w / 2, top - h * 0.18f), 2.dp.toPx())
        windows(x + w * 0.08f, top + h * 0.06f, w * 0.84f, h * 0.9f, (w / 9.dp.toPx()).toInt().coerceAtLeast(2),
            (h / 11.dp.toPx()).toInt().coerceAtLeast(2), lit, i, loop)
        x += w + size.width * 0.004f
        i++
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
            val roof = Path().apply {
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
    val heart = Path().apply {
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
    hill(0.86f, 0.03f, 1.8f, 2.0f, Color(0xFF8ED07A))
    val petals = listOf(0xFFFFFFFF, 0xFFFFB3C7, 0xFFD9C2FF, 0xFFFFE9A8).map { Color(it) }
    for (i in 0 until 30) {
        val f = scatter(i, 131)
        val y = hillY(f, 0.86f, 0.03f, 1.8f, 2.0f) + size.height * 0.04f * (0.2f + scatter(i, 132))
        flower(Offset(size.width * f, y), (3f + 3f * scatter(i, 133)).dp.toPx(), petals[i % petals.size], Color(0xFFFFD23B))
    }
    val eggColours = listOf(0xFFFFB3C7, 0xFFB3E5FF, 0xFFFFE9A8, 0xFFD9C2FF).map { Color(it) }
    for (i in 0 until 4) {
        val f = 0.3f + i * 0.13f
        val w = size.minDimension * 0.03f
        val y = hillY(f, 0.86f, 0.03f, 1.8f, 2.0f) + w * 0.4f
        drawOval(eggColours[i], Offset(size.width * f - w / 2, y - w * 1.3f), Size(w, w * 1.3f))
    }
    // A bunny sitting on the right.
    val bx = size.width * 0.86f
    val by = hillY(0.86f, 0.86f, 0.03f, 1.8f, 2.0f) + 4.dp.toPx()
    val b = size.minDimension * 0.05f
    val fur = Color(0xFFF7F2EC)
    drawOval(fur, Offset(bx - b * 0.7f, by - b * 1.1f), Size(b * 1.4f, b * 1.1f))
    drawCircle(fur, b * 0.42f, Offset(bx + b * 0.45f, by - b * 1.25f))
    for (side in intArrayOf(0, 1)) {
        drawOval(fur, Offset(bx + b * (0.3f + side * 0.25f), by - b * 2.4f), Size(b * 0.22f, b * 0.9f))
        drawOval(Color(0xFFFFC2D4), Offset(bx + b * (0.35f + side * 0.25f), by - b * 2.25f), Size(b * 0.1f, b * 0.6f))
    }
    drawCircle(Color.White, b * 0.2f, Offset(bx - b * 0.72f, by - b * 0.6f))
}

/** Halloween: a haunted house on a hill, a dead tree, gravestones and jack-o'-lanterns. */
internal fun DrawScope.hauntedScene(loop: Float) {
    val ground = Color(0xFF0A0510)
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
    }
    // Jack-o'-lanterns in the front corners.
    val r = size.minDimension * 0.045f
    for ((n, f) in listOf(0.08f, 0.15f, 0.88f, 0.94f).withIndex()) {
        val py = hillY(f, 0.88f, 0.025f, 1.6f, 0.7f) + r * 1.1f
        val flicker = 0.75f + 0.25f * sin(loop * TAU * 70 + n * 2.1f)
        pumpkin(Offset(size.width * f, py), r * (if (n % 2 == 0) 1f else 0.75f), carved = true, flicker = flicker)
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
    val roof = Path().apply {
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

/** Hanukkah: a snowy town of rooftops with lit windows. */
internal fun DrawScope.townScene(loop: Float) {
    val wall = Color(0xFF0A1838)
    val lit = Color(0xFFFFE4A0)
    var x = -size.width * 0.02f
    var i = 0
    while (x < size.width * 0.8f) {
        val w = size.width * (0.07f + 0.05f * scatter(i, 161))
        val h = size.height * (0.08f + 0.1f * scatter(i, 162))
        val top = size.height * 0.94f - h
        drawRect(wall, Offset(x, top), Size(w, h))
        triangle(Offset(x - w * 0.06f, top), Offset(x + w / 2, top - w * 0.4f), Offset(x + w * 1.06f, top), wall)
        val snow = Path().apply {
            moveTo(x - w * 0.06f, top); lineTo(x + w / 2, top - w * 0.4f); lineTo(x + w * 1.06f, top)
            lineTo(x + w * 0.9f, top - w * 0.03f); lineTo(x + w / 2, top - w * 0.32f); lineTo(x + w * 0.1f, top - w * 0.03f)
            close()
        }
        drawPath(snow, Color.White.copy(alpha = 0.85f))
        windows(x + w * 0.1f, top + h * 0.12f, w * 0.8f, h * 0.7f, 2, 2, lit, i + 60, loop)
        x += w + size.width * 0.012f
        i++
    }
    drawRect(Color(0xFFDDE6F5), Offset(0f, size.height * 0.94f), Size(size.width, size.height * 0.06f))
}

/** Christmas: a snowy village with pine trees and a cottage with warm windows. */
internal fun DrawScope.villageScene() {
    hill(0.76f, 0.05f, 1.1f, 0.8f, Color(0xFFB9CCE6))
    for (i in 0 until 7) {
        val f = 0.04f + i * 0.15f + 0.03f * scatter(i, 171)
        if (f in 0.4f..0.62f) continue
        val y = hillY(f, 0.76f, 0.05f, 1.1f, 0.8f) + 6.dp.toPx()
        pine(size.width * f, y, size.height * (0.13f + 0.07f * scatter(i, 172)), Color(0xFF0E3A26), snow = true)
    }
    val cx = size.width * 0.52f
    cottage(cx, hillY(0.52f, 0.76f, 0.05f, 1.1f, 0.8f) + 8.dp.toPx(), size.minDimension * 0.16f,
        Color(0xFF5A2A1A), Color(0xFF3A160E), Color(0xFFFFD27A), snow = true)
    hill(0.88f, 0.025f, 1.7f, 2.3f, Color(0xFFE6EEF8))
    for (i in 0 until 4) {
        val f = if (i < 2) 0.03f + i * 0.08f else 0.82f + (i - 2) * 0.1f
        val y = hillY(f, 0.88f, 0.025f, 1.7f, 2.3f) + 8.dp.toPx()
        pine(size.width * f, y, size.height * 0.2f, Color(0xFF0A2E1E), snow = true)
    }
}
