package com.armsx2.ui.bigpicture

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.pow
import kotlin.math.sin

/** The moving layer drawn over a look's sky. */
internal enum class Decor {
    PANES, ORBS, GRID, RIBBONS, FLAKES,
    FIREWORKS, LANTERNS, HEARTS, CLOVERS, EGGS, BATS, LEAVES, LIGHTS, LAMPS,
}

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
        // The holidays, in calendar order.
        // New Year: midnight blue, gold panels, fireworks.
        Look(
            key = "newyear",
            skyTop = Color(0xFF02030A), skyMid = Color(0xFF0B1030), skyLow = Color(0xFF1F1A45),
            panelLight = Color(0xFFF6E7B8), panelDark = Color(0xFF9C7A2E),
            panelEdge = Color(0xFF3A2A08), panelFill = Color(0xFFE3C878), panelInk = Color(0xFF2A1E05),
            ink = Color(0xFFFFF8E6), inkSoft = Color(0xFFE8D39A), glow = Color(0xFFFFD36B),
            shadow = Color(0xCC000000), decorTint = Color(0xFFFFD36B), decor = Decor.FIREWORKS, scanlines = false,
        ),
        // Lunar New Year: deep red, gold panels, red lanterns.
        Look(
            key = "lunar",
            skyTop = Color(0xFF1A0204), skyMid = Color(0xFF5A0A10), skyLow = Color(0xFF9A1B1B),
            panelLight = Color(0xFFFBE3A6), panelDark = Color(0xFFB07A1E),
            panelEdge = Color(0xFF4A1A04), panelFill = Color(0xFFF0C661), panelInk = Color(0xFF5A0A0A),
            ink = Color(0xFFFFF4DC), inkSoft = Color(0xFFF7CB7A), glow = Color(0xFFFFC94D),
            shadow = Color(0xCC000000), decorTint = Color(0xFFE8231F), decor = Decor.LANTERNS, scanlines = false,
        ),
        // Valentine's: wine into rose, pink panels, hearts rising.
        Look(
            key = "valentine",
            skyTop = Color(0xFF1A0510), skyMid = Color(0xFF5C1232), skyLow = Color(0xFFB0406A),
            panelLight = Color(0xFFFFE1EA), panelDark = Color(0xFFC0607E),
            panelEdge = Color(0xFF4A1024), panelFill = Color(0xFFF6B5C8), panelInk = Color(0xFF4A0F24),
            ink = Color(0xFFFFF0F5), inkSoft = Color(0xFFF7B3C8), glow = Color(0xFFFF7FA8),
            shadow = Color(0xCC000000), decorTint = Color(0xFFFF6F9C), decor = Decor.HEARTS, scanlines = false,
        ),
        // St Patrick's: deep green into emerald, gold glow, shamrocks.
        Look(
            key = "stpatrick",
            skyTop = Color(0xFF02120A), skyMid = Color(0xFF0A3A20), skyLow = Color(0xFF1F7A40),
            panelLight = Color(0xFFE4F5D4), panelDark = Color(0xFF5E8F45),
            panelEdge = Color(0xFF0F2A12), panelFill = Color(0xFFC2E3A2), panelInk = Color(0xFF0F2E14),
            ink = Color(0xFFF2FFF0), inkSoft = Color(0xFFB5E3A0), glow = Color(0xFFFFD86B),
            shadow = Color(0xCC000000), decorTint = Color(0xFF6BD86B), decor = Decor.CLOVERS, scanlines = false,
        ),
        // Easter: a light pastel sky, lavender into soft yellow, painted eggs.
        Look(
            key = "easter",
            skyTop = Color(0xFFB9A6E8), skyMid = Color(0xFFDCCFF5), skyLow = Color(0xFFF4F0D8),
            panelLight = Color(0xFFFFFFFF), panelDark = Color(0xFFC8B8E6),
            panelEdge = Color(0xFF8A78B8), panelFill = Color(0xFFF2ECFF), panelInk = Color(0xFF3A2A66),
            ink = Color(0xFF2E2350), inkSoft = Color(0xFF5E4E8E), glow = Color(0xFFFFB0D6),
            shadow = Color(0x80FFFFFF), decorTint = Color.White, decor = Decor.EGGS, scanlines = false,
        ),
        // Halloween: black-purple into an orange horizon, pumpkin panels, moon and bats.
        Look(
            key = "halloween",
            skyTop = Color(0xFF06020C), skyMid = Color(0xFF26103A), skyLow = Color(0xFF8A3A0A),
            panelLight = Color(0xFFFFC27A), panelDark = Color(0xFF8A3E0A),
            panelEdge = Color(0xFF1E0A02), panelFill = Color(0xFFF09A3A), panelInk = Color(0xFF1E0A02),
            ink = Color(0xFFFFF0E0), inkSoft = Color(0xFFF7A85A), glow = Color(0xFFFF8A1E),
            shadow = Color(0xCC000000), decorTint = Color(0xFFFFF2C2), decor = Decor.BATS, scanlines = false,
        ),
        // Harvest: brown into amber, wheat panels, falling leaves.
        Look(
            key = "harvest",
            skyTop = Color(0xFF1A0E04), skyMid = Color(0xFF4A2A0C), skyLow = Color(0xFF9A5A1A),
            panelLight = Color(0xFFF5E2B8), panelDark = Color(0xFF9A6E3A),
            panelEdge = Color(0xFF3A2208), panelFill = Color(0xFFE5C88A), panelInk = Color(0xFF3A2208),
            ink = Color(0xFFFFF6E6), inkSoft = Color(0xFFF0C890), glow = Color(0xFFFFB347),
            shadow = Color(0xCC000000), decorTint = Color(0xFFE8862A), decor = Decor.LEAVES, scanlines = false,
        ),
        // Diwali: violet into saffron, gold panels, a row of lamps.
        Look(
            key = "diwali",
            skyTop = Color(0xFF12021A), skyMid = Color(0xFF4A0A4A), skyLow = Color(0xFFC2561A),
            panelLight = Color(0xFFFFE6B0), panelDark = Color(0xFFB0661A),
            panelEdge = Color(0xFF3A0A2A), panelFill = Color(0xFFF5C26A), panelInk = Color(0xFF4A0A3A),
            ink = Color(0xFFFFF4E0), inkSoft = Color(0xFFF7C27A), glow = Color(0xFFFFB02E),
            shadow = Color(0xCC000000), decorTint = Color(0xFFFFC24D), decor = Decor.LAMPS, scanlines = false,
        ),
        // Christmas: a snowy night over pine green, cream and red panels, string lights.
        Look(
            key = "christmas",
            skyTop = Color(0xFF03081A), skyMid = Color(0xFF0E2340), skyLow = Color(0xFF1E4A3A),
            panelLight = Color(0xFFFFF4F0), panelDark = Color(0xFFB02A2A),
            panelEdge = Color(0xFF3A0808), panelFill = Color(0xFFF2D6D0), panelInk = Color(0xFF5A0A0A),
            ink = Color(0xFFFFFBF2), inkSoft = Color(0xFFE8C8B0), glow = Color(0xFFFFD86B),
            shadow = Color(0xCC000000), decorTint = Color.White, decor = Decor.LIGHTS, scanlines = false,
        ),
    )

    /** The look on screen right now; mid-way between two while one fades into the next. */
    val shown = mutableStateOf(all.first())

    fun indexOf(key: String?): Int = all.indexOfFirst { it.key == key }.coerceAtLeast(0)
}

/**
 * The current look as a Material colour scheme, so ordinary screens (Settings opened from Big
 * Picture) take its colours: the look's glow as the accent, its ink as text, and translucent
 * panels so its moving background shows through. Light looks get a light scheme. Its text is set
 * the way Big Picture's own is: heavier, spaced out a little, with the look's drop shadow.
 */
@Composable
internal fun BigPictureTheme(content: @Composable () -> Unit) {
    val look = BigPictureLooks.shown.value
    val light = look.ink.luminance() < 0.5f
    val panel = lerp(look.skyTop, look.skyMid, 0.35f)
    val scheme = if (light) {
        androidx.compose.material3.lightColorScheme(
            primary = lerp(look.glow, look.ink, 0.25f),
            onPrimary = Color.White,
            primaryContainer = lerp(look.panelLight, look.glow, 0.3f),
            onPrimaryContainer = look.ink,
            secondary = look.inkSoft,
            onSecondary = Color.White,
            secondaryContainer = lerp(look.panelLight, look.inkSoft, 0.2f),
            onSecondaryContainer = look.ink,
            tertiary = look.panelDark,
            background = look.skyLow,
            onBackground = look.ink,
            surface = look.panelLight.copy(alpha = 0.86f),
            onSurface = look.ink,
            surfaceVariant = lerp(look.panelLight, look.panelDark, 0.25f).copy(alpha = 0.9f),
            onSurfaceVariant = look.inkSoft,
            outline = look.inkSoft.copy(alpha = 0.55f),
            outlineVariant = look.inkSoft.copy(alpha = 0.3f),
            surfaceTint = Color.Transparent,
        )
    } else {
        androidx.compose.material3.darkColorScheme(
            primary = look.glow,
            onPrimary = look.panelInk,
            primaryContainer = lerp(look.skyMid, look.glow, 0.35f),
            onPrimaryContainer = look.ink,
            secondary = look.inkSoft,
            onSecondary = look.skyTop,
            secondaryContainer = lerp(look.skyMid, look.inkSoft, 0.25f),
            onSecondaryContainer = look.ink,
            tertiary = look.panelLight,
            background = look.skyTop,
            onBackground = look.ink,
            surface = panel.copy(alpha = 0.84f),
            onSurface = look.ink,
            surfaceVariant = lerp(panel, look.skyLow, 0.35f).copy(alpha = 0.9f),
            onSurfaceVariant = look.inkSoft,
            outline = look.inkSoft.copy(alpha = 0.55f),
            outlineVariant = look.inkSoft.copy(alpha = 0.3f),
            surfaceTint = Color.Transparent,
        )
    }
    val base = androidx.compose.material3.MaterialTheme.typography
    // Headings (and anything larger) as Big Picture's titles, everything else as its details.
    val heading = androidx.compose.ui.graphics.Shadow(look.shadow, Offset(0f, 4f), 6f)
    val body = androidx.compose.ui.graphics.Shadow(look.shadow, Offset(0f, 2f), 4f)
    fun androidx.compose.ui.text.TextStyle.titled() = copy(
        fontWeight = androidx.compose.ui.text.font.FontWeight.ExtraBold,
        letterSpacing = androidx.compose.ui.unit.TextUnit(1.5f, androidx.compose.ui.unit.TextUnitType.Sp),
        shadow = heading,
    )
    fun androidx.compose.ui.text.TextStyle.detailed() = copy(
        fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold,
        letterSpacing = androidx.compose.ui.unit.TextUnit(0.5f, androidx.compose.ui.unit.TextUnitType.Sp),
        shadow = body,
    )
    val typography = base.copy(
        displayLarge = base.displayLarge.titled(), displayMedium = base.displayMedium.titled(),
        displaySmall = base.displaySmall.titled(), headlineLarge = base.headlineLarge.titled(),
        headlineMedium = base.headlineMedium.titled(), headlineSmall = base.headlineSmall.titled(),
        titleLarge = base.titleLarge.titled(), titleMedium = base.titleMedium.titled(),
        titleSmall = base.titleSmall.detailed(),
        bodyLarge = base.bodyLarge.detailed(), bodyMedium = base.bodyMedium.detailed(),
        bodySmall = base.bodySmall.detailed(),
        labelLarge = base.labelLarge.detailed(), labelMedium = base.labelMedium.detailed(),
        labelSmall = base.labelSmall.detailed(),
    )
    androidx.compose.material3.MaterialTheme(
        colorScheme = scheme,
        typography = typography,
        shapes = androidx.compose.material3.MaterialTheme.shapes,
        content = content,
    )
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
    // Settings > Customisation > Animations > Big Picture background motion: off draws one still
    // frame of the same picture.
    if (!com.armsx2.ui.AnimationPreferences.backgroundMotion.value) {
        DecorCanvas(decor, tint, { 0.5f }, { STILL_FRAME })
        return
    }
    val motion = rememberInfiniteTransition(label = "bp-decor")
    // A slow sway for the panes, and a steady loop for things that travel (grid, orbs, snow).
    val sway by motion.animateFloat(
        0f, 1f, infiniteRepeatable(tween(42_000, easing = LinearEasing), RepeatMode.Reverse), label = "bp-sway",
    )
    val loop by motion.animateFloat(
        0f, 1f, infiniteRepeatable(tween(loopMs(decor), easing = LinearEasing)), label = "bp-loop",
    )
    // Read while drawing, so the moving frames redraw without recomposing.
    DecorCanvas(decor, tint, { sway }, { loop })
}

/** Where a still background is frozen: early in each loop, with fireworks mid-burst. */
private const val STILL_FRAME = 0.37f

/** The size a look's picture is drawn at before it is scaled to fit (a small screen's worth). */
private val PICTURE_WIDTH = 640.dp
private val PICTURE_HEIGHT = 360.dp

/**
 * A still picture of [look], as Big Picture would show it: its sky, its scene and moving layer
 * frozen on one frame, the glow, and three game cases in its colours. Drawn at screen proportions
 * and scaled down to fill [modifier]'s size, so snow, lights and flames keep their proportions.
 * Settings > Themes shows one on each look's card.
 */
@Composable
internal fun LookPicture(look: Look, modifier: Modifier = Modifier) {
    androidx.compose.foundation.layout.BoxWithConstraints(modifier.clipToBounds()) {
        val scale = maxOf(maxWidth / PICTURE_WIDTH, maxHeight / PICTURE_HEIGHT)
        Box(
            Modifier
                .requiredSize(PICTURE_WIDTH, PICTURE_HEIGHT)
                .graphicsLayer { scaleX = scale; scaleY = scale },
        ) {
            Canvas(Modifier.fillMaxSize()) {
                drawRect(Brush.verticalGradient(0f to look.skyTop, 0.55f to look.skyMid, 1f to look.skyLow))
            }
            DecorCanvas(look.decor, look.decorTint, { 0.5f }, { STILL_FRAME })
            Canvas(Modifier.fillMaxSize()) {
                val c = Offset(size.width / 2f, size.height * 0.48f)
                drawCircle(
                    Brush.radialGradient(listOf(look.glow.copy(alpha = 0.3f), Color.Transparent), c, size.width * 0.32f),
                    size.width * 0.32f, c,
                )
                // Three cases: the middle one large, the others smaller and to either side.
                for ((offset, caseScale) in listOf(-1 to 0.62f, 1 to 0.62f, 0 to 1f)) {
                    val side = size.height * 0.42f * caseScale
                    val cx = c.x + offset * size.height * 0.42f * 0.95f
                    val topLeft = Offset(cx - side / 2f, c.y - side / 2f)
                    val r = CornerRadius(side * 0.09f)
                    if (offset == 0) {
                        drawRoundRect(look.glow.copy(alpha = 0.45f), Offset(topLeft.x - 8.dp.toPx(), topLeft.y - 8.dp.toPx()),
                            Size(side + 16.dp.toPx(), side + 16.dp.toPx()), CornerRadius(side * 0.14f))
                    }
                    drawRoundRect(look.panelEdge, topLeft, Size(side, side), r)
                    drawRoundRect(look.panelLight, topLeft, Size(side * 0.97f, side * 0.97f), r)
                    drawRoundRect(
                        Brush.linearGradient(listOf(look.panelFill, look.panelDark), topLeft, Offset(topLeft.x + side, topLeft.y + side)),
                        Offset(topLeft.x + side * 0.03f, topLeft.y + side * 0.03f), Size(side * 0.94f, side * 0.94f), r,
                    )
                    // Where the box art would be.
                    drawRoundRect(
                        Brush.verticalGradient(listOf(look.skyMid, look.skyTop), topLeft.y, topLeft.y + side),
                        Offset(topLeft.x + side * 0.1f, topLeft.y + side * 0.1f), Size(side * 0.8f, side * 0.8f),
                        CornerRadius(side * 0.04f),
                    )
                }
            }
            if (look.scanlines) {
                Canvas(Modifier.fillMaxSize()) {
                    val step = 3.dp.toPx()
                    var y = 0f
                    while (y < size.height) {
                        drawRect(Color.Black.copy(alpha = 0.10f), Offset(0f, y), Size(size.width, 1f))
                        y += step
                    }
                }
            }
        }
    }
}

@Composable
private fun DecorCanvas(decor: Decor, tint: Color, swayOf: () -> Float, loopOf: () -> Float) {
    Canvas(Modifier.fillMaxSize()) {
        ScenePaths.begin()
        val sway = swayOf()
        val loop = loopOf()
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
            Decor.FIREWORKS -> fireworks(loop, tint)
            Decor.LANTERNS -> lanterns(loop, tint)
            Decor.HEARTS -> hearts(loop, tint)
            Decor.CLOVERS -> clovers(loop, tint)
            Decor.EGGS -> eggs(loop, tint)
            Decor.BATS -> bats(loop, tint)
            Decor.LEAVES -> leaves(loop, tint)
            Decor.LIGHTS -> lights(loop, tint)
            Decor.LAMPS -> lamps(loop, tint)
        }
    }
}

private fun loopMs(decor: Decor): Int = when (decor) {
    Decor.GRID -> 2_400
    Decor.ORBS -> 60_000
    Decor.RIBBONS -> 18_000
    Decor.FLAKES, Decor.LIGHTS -> 24_000
    Decor.PANES -> 42_000
    Decor.FIREWORKS -> 4_200
    Decor.LANTERNS, Decor.EGGS -> 30_000
    Decor.HEARTS, Decor.LAMPS -> 20_000
    Decor.CLOVERS -> 26_000
    Decor.BATS -> 14_000
    Decor.LEAVES -> 22_000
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
internal fun scatter(i: Int, salt: Int): Float {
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
        val top = scenePath()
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

/** Snow: small flakes falling at different speeds, drifting side to side; [sun] adds a cold sun. */
internal fun DrawScope.flakes(loop: Float, tint: Color, sun: Boolean = true) {
    val count = 60
    for (i in 0 until count) {
        val near = scatter(i, 6)
        val r = (1.2f + 3.2f * near).dp.toPx()
        val speed = (1 + (near * 3).toInt()).coerceAtMost(3).toFloat() // whole laps, see orbs
        val y = ((scatter(i, 7) + loop * speed) % 1f) * (size.height + r * 2) - r
        val x = size.width * scatter(i, 8) + sin(loop * 2f * PI.toFloat() * 3f + i) * 14.dp.toPx() * near
        drawCircle(tint.copy(alpha = 0.35f + 0.5f * near), r, Offset(x, y))
    }
    if (!sun) return
    // A thin frosted ring of light near the top, like sun through cold air.
    drawCircle(
        Brush.radialGradient(listOf(Color.White.copy(alpha = 0.35f), Color.Transparent),
            Offset(size.width * 0.78f, size.height * 0.12f), size.minDimension * 0.35f),
        size.minDimension * 0.35f, Offset(size.width * 0.78f, size.height * 0.12f),
    )
    drawCircle(Color.White.copy(alpha = 0.18f), size.minDimension * 0.11f,
        Offset(size.width * 0.78f, size.height * 0.12f), style = Stroke(1.5.dp.toPx()))
}

/**
 * Scratch paths for the backdrop drawing in this file, BigPictureHolidayDecor.kt and
 * BigPictureHolidayScenes.kt.
 *
 * Those pictures are redrawn on every animation frame and build dozens of shapes each time. Each
 * one used to be a new Path, so the backdrop alone produced a steady stream of garbage (and its
 * native allocations) while Big Picture was on screen. They are all built and drawn straight away,
 * so they can come from a pool instead: [DecorCanvas] calls [begin] at the top of each draw, and
 * every [scenePath] after that hands out the next pooled path, emptied.
 *
 * A path from here must not be kept past the draw it was made in. Drawing happens on the UI
 * thread only, so no locking.
 */
internal object ScenePaths {
    private val pool = ArrayList<Path>()
    private var used = 0

    /** Start of one backdrop draw: every path handed out before this is free again. */
    fun begin() {
        used = 0
    }

    fun next(): Path {
        if (used == pool.size) pool.add(Path())
        return pool[used++].also { it.reset() }
    }
}

/** An empty path to build and draw immediately. See [ScenePaths]. */
internal fun scenePath(): Path = ScenePaths.next()
