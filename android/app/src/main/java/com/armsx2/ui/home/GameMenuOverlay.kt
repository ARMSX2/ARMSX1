package com.armsx2.ui.home

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.armsx2.i18n.str
import com.armsx2.ui.settings.SettingsControllerNav
import com.armsx2.ui.settings.controllerFocusable

/** Which row a cover belongs to: the same game can be in a folder, in Recently Played and in the library. */
internal enum class CoverRow { Library, Recent, Folder }

internal val LocalCoverRow = compositionLocalOf { CoverRow.Library }

/** Where each cover is, so the game menu can lift the one it was opened from. */
internal object CoverSpots {
    class Spot { var coordinates: LayoutCoordinates? = null }

    private val spots = HashMap<String, Spot>()

    /** The cover the menu is holding. Its place in the library stays empty meanwhile. */
    val lifted = mutableStateOf<String?>(null)

    fun key(row: CoverRow, uri: String) = "$row/$uri"
    fun add(key: String, spot: Spot) { spots[key] = spot }
    fun remove(key: String, spot: Spot) { if (spots[key] === spot) spots.remove(key) }

    /** The square the artwork fills in its slot, inside [container]; null when it is not on screen. */
    fun find(key: String, container: LayoutCoordinates?): Rect? {
        val cover = spots[key]?.coordinates?.takeIf { it.isAttached } ?: return null
        val screen = container?.takeIf { it.isAttached } ?: return null
        val slot = screen.localBoundingBoxOf(cover, clipBounds = false)
        if (slot.isEmpty || !slot.overlaps(Rect(0f, 0f, screen.size.width.toFloat(), screen.size.height.toFloat())))
            return null
        return Rect(slot.center, slot.minDimension / 2f)
    }
}

/** Record this cover's place, and hide it while the menu holds it. */
@Composable
internal fun Modifier.coverSpot(uri: String, record: Boolean): Modifier {
    val key = CoverSpots.key(LocalCoverRow.current, uri)
    val spot = remember { CoverSpots.Spot() }
    if (record) DisposableEffect(key) {
        CoverSpots.add(key, spot)
        onDispose { CoverSpots.remove(key, spot) }
    }
    return this
        .then(if (record) Modifier.onPlaced { spot.coordinates = it } else Modifier)
        .graphicsLayer { alpha = if (CoverSpots.lifted.value == key) 0f else 1f }
}

/** Where the cover and the menu rest, in dp. */
internal data class GameMenuPlaces(
    val coverX: Float, val coverY: Float, val coverSize: Float,
    val menuX: Float, val menuY: Float, val menuWidth: Float, val menuHeight: Float,
    /** The menu is to the right of the cover, not under it. */
    val beside: Boolean,
) {
    companion object {
        private const val MARGIN = 16f
        private const val GAP = 14f
        private const val MENU_MIN = 230f
        private const val MENU_MAX = 360f
        private const val COVER_MIN = 120f
        private const val COVER_MAX = 340f

        fun of(width: Float, height: Float): GameMenuPlaces {
            // The cover sits in the middle, so the menu has what is left of the right half.
            val besideCover = minOf(height * 0.62f, COVER_MAX, width - 2 * (MENU_MIN + GAP + MARGIN))
            if (besideCover >= COVER_MIN) {
                val menuX = (width + besideCover) / 2 + GAP
                return GameMenuPlaces((width - besideCover) / 2, (height - besideCover) / 2, besideCover,
                    menuX, MARGIN, minOf(MENU_MAX, width - menuX - MARGIN), height - 2 * MARGIN, true)
            }
            // Too narrow for both side by side (a phone held upright): the menu goes under the cover.
            val cover = minOf(width * 0.5f, height * 0.28f, COVER_MAX)
            val top = height * 0.08f
            val menuY = top + cover + GAP
            val menuWidth = minOf(width - 2 * MARGIN, 420f)
            return GameMenuPlaces((width - cover) / 2, top, cover,
                (width - menuWidth) / 2, menuY, menuWidth, height - menuY - MARGIN, false)
        }
    }
}

/** The confirm-overlay prefix gives this menu the pad ahead of the library; B presses the ".cancel" item. */
private const val MenuLayer = "confirm-overlay:game-menu"
private const val FirstAction = "$MenuLayer.0"

/**
 * The per-game menu: the cover leaves its place in the library for the middle of the screen, then the menu
 * slides out on its right. Drawn in the library's own window, so the cover can start exactly where it was.
 */
@Composable
internal fun GameMenuOverlay(
    title: String,
    identity: String,
    coverKey: String,
    onDismissed: () -> Unit,
    cover: @Composable (Modifier) -> Unit,
    actions: @Composable ColumnScope.() -> Unit,
) {
    var screen by remember { mutableStateOf<LayoutCoordinates?>(null) }
    var closing by remember { mutableStateOf(false) }
    val travel = remember { Animatable(0f) }
    val reveal = remember { Animatable(0f) }
    var start by remember { mutableStateOf<Rect?>(null) }
    var ready by remember { mutableStateOf(false) }
    val dismissed by rememberUpdatedState(onDismissed)
    val close = { closing = true }

    DisposableEffect(Unit) {
        val release = SettingsControllerNav.claimLayer(MenuLayer)
        onDispose {
            release()
            if (CoverSpots.lifted.value == coverKey) CoverSpots.lifted.value = null
        }
    }
    LaunchedEffect(Unit) {
        var attempts = 0
        while (!SettingsControllerNav.selectById(FirstAction) && attempts++ < 10) withFrameNanos {}
    }
    LaunchedEffect(closing) {
        if (!closing) {
            // The overlay's own place is known once it has been laid out.
            withFrameNanos {}
            start = CoverSpots.find(coverKey, screen)
            CoverSpots.lifted.value = coverKey
            ready = true
            travel.animateTo(1f, tween(340, easing = FastOutSlowInEasing))
            reveal.animateTo(1f, tween(260, easing = FastOutSlowInEasing))
        } else {
            reveal.animateTo(0f, tween(180, easing = FastOutSlowInEasing))
            // The library can have moved or been turned since.
            start = CoverSpots.find(coverKey, screen)
            travel.animateTo(0f, tween(260, easing = FastOutSlowInEasing))
            dismissed()
        }
    }
    BackHandler { close() }

    BoxWithConstraints(
        Modifier.fillMaxSize().onPlaced { screen = it }
            .clickable(remember { MutableInteractionSource() }, indication = null, onClick = close),
    ) {
        val places = GameMenuPlaces.of(maxWidth.value, maxHeight.value)
        val density = LocalDensity.current
        Box(Modifier.fillMaxSize().graphicsLayer { alpha = travel.value }.background(Color.Black.copy(alpha = 0.74f)))

        // Clipped where the cover ends, so the menu comes out from behind it.
        Box(
            Modifier.absoluteOffset(places.menuX.dp, places.menuY.dp)
                .size(places.menuWidth.dp, places.menuHeight.dp)
                .clipToBounds(),
            contentAlignment = if (places.beside) Alignment.CenterStart else Alignment.TopCenter,
        ) {
            Surface(
                modifier = Modifier.fillMaxWidth().heightIn(max = places.menuHeight.dp)
                    .graphicsLayer {
                        translationX = (if (places.beside) reveal.value - 1f else 1f - reveal.value) * size.width
                        alpha = if (reveal.value > 0f) 1f else 0f
                    }
                    // A tap between the rows must not close the menu.
                    .clickable(remember { MutableInteractionSource() }, indication = null) {},
                shape = RoundedCornerShape(22.dp),
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.5f)),
            ) {
                Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f).padding(start = 8.dp)) {
                            Text(title, style = MaterialTheme.typography.titleMedium, maxLines = 2,
                                overflow = TextOverflow.Ellipsis)
                            Text(identity, style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        val closeLabel = str("action.close")
                        Box(
                            Modifier.controllerFocusable("$MenuLayer.cancel", RoundedCornerShape(14.dp),
                                onConfirm = close, layer = MenuLayer)
                                .clickable(onClick = close).size(44.dp)
                                .semantics { contentDescription = closeLabel },
                            contentAlignment = Alignment.Center,
                        ) { Text("✕", style = MaterialTheme.typography.titleMedium) }
                    }
                    Column(Modifier.fillMaxWidth().weight(1f, fill = false).verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(8.dp), content = actions)
                }
            }
        }

        if (ready) cover(
            Modifier.absoluteOffset(places.coverX.dp, places.coverY.dp).size(places.coverSize.dp)
                .graphicsLayer {
                    val from = start
                    val t = travel.value
                    if (from == null) {
                        // Its place is off screen: rise in the middle instead.
                        alpha = t
                        scaleX = 0.7f + 0.3f * t
                    } else {
                        val restX = with(density) { (places.coverX + places.coverSize / 2).dp.toPx() }
                        val restY = with(density) { (places.coverY + places.coverSize / 2).dp.toPx() }
                        translationX = (from.center.x - restX) * (1f - t)
                        translationY = (from.center.y - restY) * (1f - t)
                        scaleX = from.width / size.width + (1f - from.width / size.width) * t
                    }
                    scaleY = scaleX
                },
        )
    }
}

/** One row of the menu. [index] 0 is where the pad starts. */
@Composable
internal fun GameMenuAction(index: Int, glyph: String, label: String, onClick: () -> Unit) {
    val shape = RoundedCornerShape(16.dp)
    Surface(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth()
            .controllerFocusable("$MenuLayer.$index", shape, onConfirm = onClick, layer = MenuLayer),
        shape = shape,
        color = MaterialTheme.colorScheme.surfaceVariant,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.45f)),
    ) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(glyph, Modifier.width(26.dp), color = MaterialTheme.colorScheme.primary,
                style = MaterialTheme.typography.titleMedium)
            Text(label, style = MaterialTheme.typography.titleSmall)
        }
    }
}
