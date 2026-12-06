package com.armsx2.ui.bigpicture

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.armsx2.GameInfo
import com.armsx2.navigation.AppRoute
import com.armsx2.ui.common.CoverArtCache
import com.armsx2.ui.common.GameCoverArt
import kotlin.math.roundToInt

/**
 * The cover that carries a game into its settings from Big Picture: Y lifts the highlighted cover
 * up out of the carousel, flies it to the top-left corner of the settings page, where it stays
 * while that game's settings are open, and closing them flies it back the same way. Settings >
 * Customisation > Animations > Game settings cover animation turns it off.
 *
 * The cover is its own layer over every screen ([CoverFlightOverlay], in AppNavigation), so it can
 * travel from one screen to the next; while it flies, the carousel hides its own copy.
 */
internal object CoverFlight {
    /** The game whose cover is flying or docked; null when there is none. */
    val game = mutableStateOf<GameInfo?>(null)

    /** Where the flight starts and returns: the highlighted cover in the carousel, in root pixels. */
    private var caseGame: String? = null
    private var caseRect: Rect? = null

    /**
     * The settings page's slot for the cover (its top bar's leading space), in pixels from the
     * page's top-left corner. Measured within the page, not the screen, so the page sliding in as
     * a drawer does not move it: the cover lands once and stays still instead of following the
     * end of the slide.
     */
    val dockRect = mutableStateOf<Rect?>(null)

    /** Size of the docked cover, and of the slot the settings top bar leaves for it. */
    val DOCK_SIZE = 52.dp

    // The sequence, shared with the settings drawer (AppNavigation): the cover lifts, flies to the
    // corner, and only once it has landed does the drawer draw out; closing runs it backwards.
    const val LIFT_MS = 260
    const val FLY_MS = 480
    const val DRAWER_MS = 420

    /** The drawer runs with the flight only when screen transitions are on too. */
    fun drawerOn(): Boolean = enabled() && com.armsx2.ui.AnimationPreferences.screenTransitions.value

    fun enabled(): Boolean = com.armsx2.ui.AnimationPreferences.coverFlight.value

    /** The carousel reports where its highlighted cover is, each time it is laid out. */
    fun reportCase(game: GameInfo, rect: Rect) {
        caseGame = game.uri.toString()
        caseRect = rect
    }

    fun caseRectFor(game: GameInfo): Rect? = caseRect.takeIf { caseGame == game.uri.toString() }

    /** Start a flight for [game]; the caller then opens its settings. */
    fun begin(game: GameInfo) {
        if (!enabled()) return
        this.game.value = game
    }

    /** The carousel hides its copy of [game]'s cover while that cover is in flight or docked. */
    fun hides(game: GameInfo): Boolean = this.game.value?.uri == game.uri

    /** The settings page leaves its cover slot for [game] while its cover is docked. */
    fun docks(game: GameInfo?): Boolean = game != null && this.game.value?.uri == game.uri

    fun end() {
        game.value = null
    }
}

/** How far the cover lifts before it flies: a little larger and up off the carousel. */
private const val LIFT_SCALE = 1.12f
private const val LIFT_MS = CoverFlight.LIFT_MS
private const val FLY_MS = CoverFlight.FLY_MS

@Composable
internal fun CoverFlightOverlay(route: AppRoute) {
    val game = CoverFlight.game.value ?: return
    val density = LocalDensity.current
    var origin by remember { mutableStateOf(Offset.Zero) }
    // 0 = in the carousel, 1 = lifted, 2 = docked in the settings page's corner.
    val progress = remember { Animatable(0f) }
    LaunchedEffect(route) {
        when {
            route is AppRoute.Settings && route.game?.uri == game.uri -> {
                progress.animateTo(1f, tween(LIFT_MS, easing = FastOutSlowInEasing))
                progress.animateTo(2f, tween(FLY_MS, easing = FastOutSlowInEasing))
            }
            route == AppRoute.BigPicture -> {
                // The settings drawer slides back into the cover first; then the cover flies home.
                // (Waiting also lets the carousel lay out and report where the cover goes.)
                if (CoverFlight.drawerOn()) kotlinx.coroutines.delay(CoverFlight.DRAWER_MS.toLong())
                repeat(2) { withFrameNanos { } }
                progress.animateTo(1f, tween(FLY_MS, easing = FastOutSlowInEasing))
                progress.animateTo(0f, tween(LIFT_MS, easing = FastOutSlowInEasing))
                CoverFlight.end()
            }
            // Anywhere else (Exit Big Picture from the game's settings): no flight back.
            else -> CoverFlight.end()
        }
    }
    // A game starting (this host leaves with the frontend) ends any flight.
    DisposableEffect(Unit) { onDispose { CoverFlight.end() } }

    // The size comes from the constraints, so the cover is drawn on the very frame Y hides the
    // carousel's copy. Measured after layout instead, the first frame drew nothing, and with no tile
    // left around the carousel's covers the cover visibly blinked out. The overlay fills the screen,
    // so its origin is the screen's corner until measured.
    BoxWithConstraints(
        Modifier.fillMaxSize().onGloballyPositioned { origin = it.positionInRoot() },
    ) {
        val area = Size(constraints.maxWidth.toFloat(), constraints.maxHeight.toFloat())
        val start = CoverFlight.caseRectFor(game) ?: run {
            // No carousel position known: start from the middle of the screen.
            val side = with(density) { 240.dp.toPx() }
            Rect(Offset(origin.x + area.width / 2 - side / 2, origin.y + area.height / 2 - side / 2), Size(side, side))
        }
        // The page fills this same area once open, so its slot sits at the same offset from here.
        val dock = CoverFlight.dockRect.value?.translate(origin) ?: with(density) {
            Rect(Offset(origin.x + 20.dp.toPx(), origin.y + 14.dp.toPx()), Size(CoverFlight.DOCK_SIZE.toPx(), CoverFlight.DOCK_SIZE.toPx()))
        }
        val liftOffset = with(density) { 28.dp.toPx() }
        fun lifted(t: Float): Rect {
            val scale = 1f + (LIFT_SCALE - 1f) * t
            val w = start.width * scale
            val h = start.height * scale
            val c = start.center
            return Rect(Offset(c.x - w / 2, c.y - h / 2 - liftOffset * t), Size(w, h))
        }
        val p = progress.value
        val rect = if (p <= 1f) lifted(p) else {
            val from = lifted(1f)
            val t = p - 1f
            Rect(
                androidx.compose.ui.geometry.lerp(from.topLeft, dock.topLeft, t),
                Size(from.width + (dock.width - from.width) * t, from.height + (dock.height - from.height) * t),
            )
        }
        Box(
            Modifier
                .offset { IntOffset((rect.left - origin.x).roundToInt(), (rect.top - origin.y).roundToInt()) }
                .size(with(density) { rect.width.toDp() }, with(density) { rect.height.toDp() })
                .shadow(((2f - kotlin.math.abs(p - 1f)) * 6f).dp, RoundedCornerShape(8.dp)),
        ) {
            GameCoverArt(game, Modifier.fillMaxSize(), size = CoverArtCache.BIG_PICTURE_SIZE, shape = RoundedCornerShape(8.dp))
        }
    }
}
