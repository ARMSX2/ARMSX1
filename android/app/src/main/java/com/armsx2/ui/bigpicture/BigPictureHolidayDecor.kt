package com.armsx2.ui.bigpicture

import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin

// The moving layers of the holiday looks, each drawn over its picture (BigPictureHolidayScenes.kt). Like the others in BigPictureLooks.kt, everything is
// drawn from [loop] (0..1, repeating) and fixed scatters, so nothing is remembered between frames,
// and anything that repeats within a loop does so a whole number of times so the loop has no jump.

private const val TWO_PI = (2 * PI).toFloat()

private fun DrawScope.glow(colour: Color, centre: Offset, radius: Float) {
    if (radius <= 0f) return
    drawCircle(Brush.radialGradient(listOf(colour, Color.Transparent), centre, radius), radius, centre)
}

/** A candle or lamp flame: a teardrop with a hot core, flickering in height. */
private fun DrawScope.flame(base: Offset, height: Float, flicker: Float) {
    val h = height * flicker
    val w = height * 0.42f
    glow(Color(0xFFFFB347).copy(alpha = 0.35f), Offset(base.x, base.y - h * 0.5f), height * 1.6f)
    fun drop(scale: Float, colour: Color) {
        val hh = h * scale
        val ww = w * scale
        val path = Path().apply {
            moveTo(base.x, base.y - hh)
            cubicTo(base.x + ww * 0.9f, base.y - hh * 0.45f, base.x + ww * 0.6f, base.y, base.x, base.y)
            cubicTo(base.x - ww * 0.6f, base.y, base.x - ww * 0.9f, base.y - hh * 0.45f, base.x, base.y - hh)
            close()
        }
        drawPath(path, colour)
    }
    drop(1f, Color(0xFFFF9A2E))
    drop(0.55f, Color(0xFFFFF2B0))
}

private fun heartPath(c: Offset, s: Float) = Path().apply {
    moveTo(c.x, c.y + s * 0.8f)
    cubicTo(c.x - s * 1.2f, c.y, c.x - s * 0.6f, c.y - s * 0.95f, c.x, c.y - s * 0.35f)
    cubicTo(c.x + s * 0.6f, c.y - s * 0.95f, c.x + s * 1.2f, c.y, c.x, c.y + s * 0.8f)
    close()
}

/** New Year: fireworks rising and bursting, one after another, in party colours. */
internal fun DrawScope.fireworks(loop: Float, tint: Color) {
    skylineScene(loop)
    val colours = listOf(tint, Color(0xFFFF6FA8), Color(0xFF6FE3FF), Color(0xFFB8FF7A), Color.White, Color(0xFFFF9F45))
    for (i in 0 until 6) {
        val p = (loop + i / 6f + scatter(i, 11) * 0.08f) % 1f
        val ox = size.width * (0.1f + 0.8f * scatter(i, 12))
        val oy = size.height * (0.12f + 0.32f * scatter(i, 13))
        val colour = colours[i % colours.size]
        if (p < 0.22f) {
            // The rocket climbing, easing off as it nears the top.
            val q = p / 0.22f
            val y = size.height + (oy - size.height) * (1 - (1 - q) * (1 - q))
            drawLine(colour.copy(alpha = 0.25f), Offset(ox, y), Offset(ox, y + 26.dp.toPx()), 2.dp.toPx())
            drawCircle(colour.copy(alpha = 0.85f), 2.5.dp.toPx(), Offset(ox, y))
        } else {
            val q = (p - 0.22f) / 0.78f
            val radius = size.minDimension * (0.10f + 0.10f * scatter(i, 14)) * (1 - (1 - q).pow(3))
            val fade = (1 - q).pow(1.5f)
            val drop = q * q * 30.dp.toPx()
            glow(colour.copy(alpha = 0.18f * fade), Offset(ox, oy), radius * 1.4f + 1f)
            val sparks = 28
            for (k in 0 until sparks) {
                val a = TWO_PI * k / sparks
                drawCircle(
                    colour.copy(alpha = 0.85f * fade), (2.6f * (1 - q * 0.5f)).dp.toPx(),
                    Offset(ox + cos(a) * radius, oy + sin(a) * radius + drop),
                )
            }
        }
    }
}

/** Lunar New Year: red lanterns swaying from the top, small sky lanterns drifting up. */
internal fun DrawScope.lanterns(loop: Float, tint: Color) {
    pagodaScene(loop)
    val gold = Color(0xFFFFC94D)
    for (i in 0 until 8) {
        val y = 1f - (scatter(i, 23) + loop) % 1f
        val cx = size.width * scatter(i, 24) + sin(loop * TWO_PI * 3 + i) * 10.dp.toPx()
        val cy = size.height * (0.3f + 0.7f * y)
        val r = (3f + 4f * scatter(i, 25)).dp.toPx()
        glow(gold.copy(alpha = 0.5f), Offset(cx, cy), r * 3)
        drawRoundRect(Color(0xFFFFB347).copy(alpha = 0.8f), Offset(cx - r * 0.7f, cy - r), Size(r * 1.4f, r * 2f),
            CornerRadius(r * 0.5f))
    }
    val count = 7
    for (i in 0 until count) {
        val x = size.width * (i + 0.5f) / count
        val string = size.height * (0.05f + 0.09f * scatter(i, 21))
        val w = size.minDimension * (0.07f + 0.025f * scatter(i, 22))
        val h = w * 1.25f
        val swing = sin(loop * TWO_PI * 5 + i * 1.3f) * 5f
        rotate(swing, Offset(x, 0f)) {
            drawLine(gold.copy(alpha = 0.6f), Offset(x, 0f), Offset(x, string), 1.5.dp.toPx())
            glow(tint.copy(alpha = 0.35f), Offset(x, string + h / 2), h * 1.3f)
            drawRect(gold, Offset(x - w * 0.3f, string), Size(w * 0.6f, h * 0.1f))
            drawOval(tint, Offset(x - w / 2, string + h * 0.08f), Size(w, h * 0.84f))
            for (rib in 1..2) {
                val rw = w * 0.32f * rib
                drawOval(Color.Black.copy(alpha = 0.18f), Offset(x - rw / 2, string + h * 0.08f), Size(rw, h * 0.84f),
                    style = Stroke(1.dp.toPx()))
            }
            drawRect(gold, Offset(x - w * 0.3f, string + h * 0.9f), Size(w * 0.6f, h * 0.1f))
            drawLine(gold.copy(alpha = 0.8f), Offset(x, string + h), Offset(x, string + h * 1.35f), 2.dp.toPx())
        }
    }
}

/** Valentine's: hearts rising and swaying. */
internal fun DrawScope.hearts(loop: Float, tint: Color) {
    heartScene()
    for (i in 0 until 16) {
        val s = size.minDimension * (0.025f + 0.045f * scatter(i, 31))
        val speed = (1 + (scatter(i, 32) * 2).toInt()).toFloat()
        val y = ((scatter(i, 33) - loop * speed) % 1f + 1f) % 1f
        val cy = -s * 2 + y * (size.height + s * 4)
        val cx = size.width * scatter(i, 34) + sin(loop * TWO_PI * speed * 2 + i) * s * 0.8f
        val tilt = sin(loop * TWO_PI * speed + i) * 12f
        rotate(tilt, Offset(cx, cy)) {
            drawPath(heartPath(Offset(cx, cy), s), tint.copy(alpha = 0.10f + 0.22f * scatter(i, 35)))
        }
    }
}

/** St Patrick's: shamrocks tumbling down; each leaf is a little heart pointing in. */
internal fun DrawScope.clovers(loop: Float, tint: Color) {
    rainbowScene()
    for (i in 0 until 18) {
        val s = size.minDimension * (0.018f + 0.03f * scatter(i, 41))
        val speed = (1 + (scatter(i, 42) * 2).toInt()).toFloat()
        val y = (scatter(i, 43) + loop * speed) % 1f
        val cy = -s * 3 + y * (size.height + s * 6)
        val cx = size.width * scatter(i, 44) + sin(loop * TWO_PI * speed * 2 + i) * s * 2
        val spin = loop * 360f * speed * (if (i % 2 == 0) 1 else -1) + scatter(i, 45) * 360f
        val colour = tint.copy(alpha = 0.18f + 0.25f * scatter(i, 46))
        val c = Offset(cx, cy)
        rotate(spin, c) {
            drawLine(colour, c, Offset(cx + s * 0.25f, cy + s * 1.4f), s * 0.16f)
            for (k in 0 until 3) {
                // A heart above the centre points its tip down at it, lobes outward.
                rotate(k * 120f, c) { drawPath(heartPath(Offset(cx, cy - s * 0.55f), s * 0.5f), colour) }
            }
        }
    }
}

/** Easter: pastel painted eggs floating up and rocking. */
internal fun DrawScope.eggs(loop: Float, @Suppress("UNUSED_PARAMETER") tint: Color) {
    meadowScene(loop)
    val pastel = listOf(0xFFFFB3C7, 0xFFB3E5FF, 0xFFC9F2B0, 0xFFFFE9A8, 0xFFD9C2FF, 0xFFFFC9A8).map { Color(it) }
    for (i in 0 until 11) {
        val w = size.minDimension * (0.05f + 0.04f * scatter(i, 51))
        val h = w * 1.3f
        val y = ((scatter(i, 52) - loop) % 1f + 1f) % 1f
        val cy = -h + y * (size.height + h * 2)
        val cx = size.width * scatter(i, 53) + sin(loop * TWO_PI * 2 + i) * w * 0.5f
        val tilt = sin(loop * TWO_PI * 3 + i) * 14f
        val base = pastel[i % pastel.size]
        val stripe = pastel[(i + 3) % pastel.size]
        rotate(tilt, Offset(cx, cy)) {
            drawOval(base.copy(alpha = 0.6f), Offset(cx - w / 2, cy - h / 2), Size(w, h))
            val zig = Path()
            val steps = 8
            for (k in 0..steps) {
                val x = cx - w * 0.47f + w * 0.94f * k / steps
                val yy = cy + (if (k % 2 == 0) -1 else 1) * h * 0.06f
                if (k == 0) zig.moveTo(x, yy) else zig.lineTo(x, yy)
            }
            drawPath(zig, stripe, style = Stroke(2.dp.toPx()))
            drawCircle(Color.White.copy(alpha = 0.75f), w * 0.06f, Offset(cx - w * 0.18f, cy - h * 0.22f))
            drawCircle(Color.White.copy(alpha = 0.75f), w * 0.06f, Offset(cx + w * 0.16f, cy + h * 0.25f))
            drawOval(Color.White.copy(alpha = 0.35f), Offset(cx - w * 0.3f, cy - h * 0.4f), Size(w * 0.22f, h * 0.3f))
        }
    }
}

/** Halloween: a big moon, and bats flapping across it. */
internal fun DrawScope.bats(loop: Float, tint: Color) {
    hauntedScene(loop)
    val moon = Offset(size.width * 0.8f, size.height * 0.2f)
    val moonR = size.minDimension * 0.13f
    glow(tint.copy(alpha = 0.35f), moon, moonR * 2.6f)
    drawCircle(tint.copy(alpha = 0.9f), moonR, moon)
    drawCircle(Color.Black.copy(alpha = 0.06f), moonR * 0.22f, Offset(moon.x - moonR * 0.3f, moon.y - moonR * 0.2f))
    drawCircle(Color.Black.copy(alpha = 0.05f), moonR * 0.14f, Offset(moon.x + moonR * 0.35f, moon.y + moonR * 0.3f))
    val bat = Color(0xFF0A0510)
    for (i in 0 until 8) {
        val s = size.minDimension * (0.018f + 0.022f * scatter(i, 61))
        val speed = (1 + (scatter(i, 62) * 2).toInt()).toFloat()
        val x = (scatter(i, 63) + loop * speed) % 1f * (size.width + s * 8) - s * 4
        val y = size.height * (0.08f + 0.5f * scatter(i, 64)) + sin(loop * TWO_PI * speed * 3 + i) * s * 2
        val flap = sin(loop * TWO_PI * 56f + i * 1.7f)
        val wings = Path()
        for (side in intArrayOf(-1, 1)) {
            wings.moveTo(x, y)
            wings.lineTo(x + side * s * 0.9f, y - s * 0.5f - s * 0.5f * flap)
            wings.lineTo(x + side * s * 2.0f, y - s * 0.1f - s * 0.9f * flap)
            wings.lineTo(x + side * s * 1.5f, y + s * 0.15f - s * 0.4f * flap)
            wings.lineTo(x + side * s * 1.0f, y + s * 0.05f - s * 0.2f * flap)
            wings.lineTo(x + side * s * 0.5f, y + s * 0.3f)
            wings.close()
        }
        drawPath(wings, bat.copy(alpha = 0.85f))
        drawOval(bat, Offset(x - s * 0.28f, y - s * 0.3f), Size(s * 0.56f, s * 0.8f))
        val ears = Path().apply {
            moveTo(x - s * 0.22f, y - s * 0.2f); lineTo(x - s * 0.15f, y - s * 0.55f); lineTo(x - s * 0.05f, y - s * 0.25f)
            moveTo(x + s * 0.22f, y - s * 0.2f); lineTo(x + s * 0.15f, y - s * 0.55f); lineTo(x + s * 0.05f, y - s * 0.25f)
        }
        drawPath(ears, bat)
    }
}

/** Harvest: autumn leaves spinning down. */
internal fun DrawScope.leaves(loop: Float, tint: Color) {
    farmScene()
    val colours = listOf(tint, Color(0xFFC23B22), Color(0xFFE8B23A), Color(0xFF8A4B1E), Color(0xFFD9661F))
    for (i in 0 until 22) {
        val s = size.minDimension * (0.015f + 0.025f * scatter(i, 71))
        val speed = (1 + (scatter(i, 72) * 3).toInt()).coerceAtMost(3).toFloat()
        val y = (scatter(i, 73) + loop * speed) % 1f
        val cy = -s * 2 + y * (size.height + s * 4)
        val cx = size.width * scatter(i, 74) + sin(loop * TWO_PI * speed * 2 + i) * s * 3
        val spin = loop * 360f * speed * (if (i % 2 == 0) 1 else -1) + scatter(i, 75) * 360f
        val colour = colours[i % colours.size].copy(alpha = 0.5f + 0.35f * scatter(i, 76))
        rotate(spin, Offset(cx, cy)) {
            val leaf = Path().apply {
                moveTo(cx, cy - s)
                cubicTo(cx + s * 0.7f, cy - s * 0.5f, cx + s * 0.7f, cy + s * 0.5f, cx, cy + s)
                cubicTo(cx - s * 0.7f, cy + s * 0.5f, cx - s * 0.7f, cy - s * 0.5f, cx, cy - s)
                close()
            }
            drawPath(leaf, colour)
            drawLine(Color.Black.copy(alpha = 0.2f), Offset(cx, cy - s * 0.85f), Offset(cx, cy + s * 1.3f), 1.dp.toPx())
        }
    }
}

/** Christmas: snow falling, under swags of coloured lights that twinkle. */
internal fun DrawScope.lights(loop: Float, tint: Color) {
    villageScene()
    flakes(loop, tint, sun = false)
    val colours = listOf(0xFFFF3B3B, 0xFF3BD16F, 0xFFFFD23B, 0xFF3BA8FF, 0xFFFF7AE0).map { Color(it) }
    val swags = 3
    val bulbs = 7
    val sag = size.height * 0.06f
    for (sw in 0 until swags) {
        val x0 = size.width * sw / swags
        val x1 = size.width * (sw + 1) / swags
        val wire = Path().apply {
            moveTo(x0, 0f)
            cubicTo(x0 + (x1 - x0) / 3f, sag * 1.33f, x0 + (x1 - x0) * 2f / 3f, sag * 1.33f, x1, 0f)
        }
        drawPath(wire, Color(0xFF14261A).copy(alpha = 0.85f), style = Stroke(2.dp.toPx()))
        for (b in 1 until bulbs) {
            val u = b / bulbs.toFloat()
            val bx = x0 + (x1 - x0) * u
            val by = 4f * sag * u * (1 - u)
            val n = sw * bulbs + b
            val colour = colours[n % colours.size]
            val twinkle = 0.55f + 0.45f * sin(loop * TWO_PI * 12 + n * 2.1f)
            val r = 5.dp.toPx()
            glow(colour.copy(alpha = 0.45f * twinkle), Offset(bx, by + r), r * 4)
            drawRect(Color(0xFF2A3A2A), Offset(bx - r * 0.35f, by), Size(r * 0.7f, r * 0.6f))
            drawOval(colour.copy(alpha = 0.6f + 0.4f * twinkle), Offset(bx - r * 0.7f, by + r * 0.5f), Size(r * 1.4f, r * 2f))
        }
    }
}

private fun starOfDavid(c: Offset, r: Float): Path = Path().apply {
    for (flip in intArrayOf(1, -1)) {
        for (k in 0 until 3) {
            val a = -PI.toFloat() / 2 * flip + k * TWO_PI / 3
            val x = c.x + cos(a) * r
            val y = c.y + sin(a) * r
            if (k == 0) moveTo(x, y) else lineTo(x, y)
        }
        close()
    }
}

/** Hanukkah: twinkling six-pointed stars, and a menorah with its nine flames. */
internal fun DrawScope.stars(loop: Float, tint: Color) {
    townScene(loop)
    for (i in 0 until 26) {
        val c = Offset(size.width * scatter(i, 81), size.height * 0.75f * scatter(i, 82))
        val r = (4f + 9f * scatter(i, 83)).dp.toPx()
        val twinkle = 0.3f + 0.7f * (0.5f + 0.5f * sin(loop * TWO_PI * (2 + i % 3) + i))
        glow(tint.copy(alpha = 0.15f * twinkle), c, r * 2.5f)
        drawPath(starOfDavid(c, r), tint.copy(alpha = 0.45f * twinkle), style = Stroke(1.6.dp.toPx()))
    }
    // The menorah, low on the right: eight arms in pairs and the taller helper candle in the middle.
    val silver = tint.copy(alpha = 0.6f)
    val span = size.minDimension * 0.30f
    val bx = size.width * 0.86f
    val by = size.height * 0.96f
    val armsY = by - span * 0.42f
    val line = 3.dp.toPx()
    drawLine(silver, Offset(bx, by), Offset(bx, armsY - span * 0.1f), line)
    drawRoundRect(silver, Offset(bx - span * 0.14f, by - line), Size(span * 0.28f, line * 1.6f), CornerRadius(line))
    for (k in 1..4) {
        val rk = k * span / 8.5f
        drawArc(silver, 0f, 180f, false, Offset(bx - rk, armsY - rk), Size(rk * 2, rk * 2), style = Stroke(line))
    }
    val candleW = span * 0.03f
    val candleH = span * 0.12f
    val tips = (1..4).flatMap { k -> listOf(bx - k * span / 8.5f, bx + k * span / 8.5f) }
    for ((n, x) in (tips + bx).withIndex()) {
        val top = if (x == bx) armsY - span * 0.1f else armsY
        drawRect(Color(0xFFE6EEFF).copy(alpha = 0.85f), Offset(x - candleW / 2, top - candleH), Size(candleW, candleH))
        flame(Offset(x, top - candleH), candleH * 0.55f, 0.85f + 0.15f * sin(loop * TWO_PI * 80 + n * 1.9f))
    }
}

/** Diwali: a row of glowing oil lamps along the bottom, sparks drifting up. */
internal fun DrawScope.lamps(loop: Float, tint: Color) {
    palaceScene(loop)
    for (i in 0 until 40) {
        val near = scatter(i, 91)
        val speed = (1 + (near * 2).toInt()).toFloat()
        val y = 1f - (scatter(i, 92) + loop * speed) % 1f
        val x = size.width * scatter(i, 93) + sin(loop * TWO_PI * 4 + i) * 8.dp.toPx()
        drawCircle(tint.copy(alpha = 0.25f + 0.5f * near), (1f + 2f * near).dp.toPx(), Offset(x, y * size.height))
    }
    val count = 9
    val w = size.minDimension * 0.07f
    for (k in 0 until count) {
        val x = size.width * (k + 0.5f) / count
        val rim = size.height * 0.97f - w * 0.35f
        glow(tint.copy(alpha = 0.3f), Offset(x, rim - w * 0.3f), w * 2.2f)
        drawArc(Color(0xFFB5541E), 0f, 180f, true, Offset(x - w / 2, rim - w * 0.3f), Size(w, w * 0.6f))
        drawLine(Color(0xFFFFB066), Offset(x - w / 2, rim), Offset(x + w / 2, rim), 2.dp.toPx())
        flame(Offset(x + w * 0.28f, rim), w * 0.55f, 0.85f + 0.15f * sin(loop * TWO_PI * 80 + k * 2.3f))
    }
}
