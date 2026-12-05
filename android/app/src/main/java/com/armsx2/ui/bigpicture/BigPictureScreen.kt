package com.armsx2.ui.bigpicture

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import androidx.core.content.edit
import androidx.lifecycle.viewmodel.compose.viewModel
import com.armsx2.EnglishTitles
import com.armsx2.GameInfo
import com.armsx2.MenuSfx
import com.armsx2.i18n.str
import com.armsx2.navigation.AppRoute
import com.armsx2.navigation.UiNavigator
import com.armsx2.runtime.MainActivityRuntime
import com.armsx2.ui.common.GameCoverArt
import com.armsx2.ui.home.HomeViewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sign

/** "Start in Big Picture": open the app on Big Picture instead of the library. */
object BigPicturePreferences {
    private const val StartKey = "ui.bigPicture.startIn"
    val startIn = mutableStateOf(false)
    private var loaded = false
    private var applied = false

    fun load() {
        if (loaded) return
        loaded = true
        startIn.value = MainActivityRuntime.prefs.getBoolean(StartKey, false)
    }

    fun setStartIn(value: Boolean) {
        load()
        startIn.value = value
        MainActivityRuntime.prefs.edit { putBoolean(StartKey, value) }
    }

    /** Big Picture was in use when the app last closed (left with Library, it is not). */
    private const val OpenKey = "ui.bigPicture.wasOpen"

    fun rememberOpen(open: Boolean) {
        runCatching { MainActivityRuntime.prefs.edit { putBoolean(OpenKey, open) } }
    }

    /**
     * Once per process, before the first frame, so the library never flashes up first. Opens Big
     * Picture when it is set as the start screen, or when the app was closed while in it.
     */
    fun applyAtStartup() {
        if (applied) return
        applied = true
        load()
        val wasOpen = runCatching { MainActivityRuntime.prefs.getBoolean(OpenKey, false) }.getOrDefault(false)
        if ((startIn.value || wasOpen) && UiNavigator.route.value == AppRoute.Home) {
            UiNavigator.bigPictureHome = true
            UiNavigator.route.value = AppRoute.BigPicture
        }
    }
}

/**
 * The pad's way into Big Picture. MainActivityRuntime routes the D-pad, stick and face buttons here
 * while the screen is showing (the same way it feeds the library's HomeInputController), because
 * gamepad keys never reach a Composable.
 */
object BigPictureInput {
    private var onMove: ((Int, Int) -> Unit)? = null
    private var onConfirm: (() -> Unit)? = null
    private var onOptions: (() -> Unit)? = null

    /**
     * The game under Big Picture's selector, and the ones either side, for the second screen's
     * art. The library's own selection is unbound while Big Picture is up, so without these the
     * second screen would go blank. Null / empty whenever Big Picture is not on screen.
     */
    val highlighted = androidx.compose.runtime.mutableStateOf<GameInfo?>(null)
    val neighbours = androidx.compose.runtime.mutableStateOf<List<GameInfo>>(emptyList())

    fun active(): Boolean = onMove != null
    fun move(dx: Int, dy: Int) { onMove?.invoke(dx, dy) }
    fun confirm() { onConfirm?.invoke() }
    fun options() { onOptions?.invoke() }
    fun back() {
        MenuSfx.play(MenuSfx.Event.BACK)
        UiNavigator.back()
    }
    fun menu() {
        MenuSfx.play(MenuSfx.Event.SUBMENU)
        UiNavigator.drawerOpen.value = true
    }

    internal fun bind(move: (Int, Int) -> Unit, confirm: () -> Unit, options: () -> Unit) {
        onMove = move
        onConfirm = confirm
        onOptions = options
    }

    internal fun unbind() {
        onMove = null
        onConfirm = null
        onOptions = null
        highlighted.value = null
        neighbours.value = emptyList()
    }
}

// The palette: a late-90s console system menu. Deep navy into slate, pale steel panels.
private val SkyTop = Color(0xFF050B1E)
private val SkyMid = Color(0xFF1B2D55)
private val SkyLow = Color(0xFF4F6489)
private val PanelLight = Color(0xFFC9D1DD)
private val PanelDark = Color(0xFF6D7A8E)
private val Ink = Color(0xFFF2F5FA)
private val InkSoft = Color(0xFFAEBBD0)
private val Glow = Color(0xFF8FD3FF)
private val TextDrop = Shadow(Color(0xCC000000), Offset(0f, 4f), 6f)

/** How far a Left/Right step on the pad moves, and how far Up/Down jump. */
private const val JUMP = 5

@Composable
fun BigPictureScreen(viewModel: HomeViewModel = viewModel()) {
    val directories = MainActivityRuntime.romsDirs.value
    val nativeReady = MainActivityRuntime.nativeReady.value
    LaunchedEffect(directories, nativeReady) { viewModel.load(directories, nativeReady) }
    val state = viewModel.state.value
    val games = state.visibleGames
    val englishTitles = EnglishTitles.enabled.value

    var selected by remember { mutableIntStateOf(state.selectedIndex) }
    LaunchedEffect(games.size) {
        if (games.isNotEmpty()) selected = selected.coerceIn(games.indices)
    }
    var launching by remember { mutableStateOf<GameInfo?>(null) }
    val scope = rememberCoroutineScope()
    val latestGames by rememberUpdatedState(games)

    fun select(index: Int) {
        val list = latestGames
        if (list.isEmpty() || launching != null) return
        val target = index.coerceIn(list.indices)
        if (target == selected) return
        selected = target
        viewModel.setSelection(target)
        MenuSfx.play(MenuSfx.Event.NAV)
    }

    fun launch(index: Int) {
        val game = latestGames.getOrNull(index) ?: return
        if (launching != null) return
        launching = game
        MenuSfx.play(MenuSfx.Event.SELECT)
        // Long enough to see the disc spin up and the screen dim, short enough not to feel slow.
        scope.launch {
            delay(520)
            viewModel.launch(game)
            delay(400)
            launching = null
        }
    }

    DisposableEffect(Unit) {
        BigPictureInput.bind(
            move = { dx, dy -> select(selected + if (dy != 0) dy * JUMP else dx) },
            confirm = { launch(selected) },
            options = {
                latestGames.getOrNull(selected)?.let {
                    MenuSfx.play(MenuSfx.Event.SUBMENU)
                    UiNavigator.navigate(AppRoute.Settings(game = it))
                }
            },
        )
        onDispose { BigPictureInput.unbind() }
    }
    // Tell the second screen which game to show (and which to decode ahead) as the selector moves.
    androidx.compose.runtime.SideEffect {
        BigPictureInput.highlighted.value = games.getOrNull(selected)
        BigPictureInput.neighbours.value = listOf(selected + 1, selected - 1, selected + JUMP, selected - JUMP)
            .mapNotNull { games.getOrNull(it) }
    }

    val fade by animateFloatAsState(if (launching != null) 1f else 0f, tween(480), label = "bp-fade")

    Box(Modifier.fillMaxSize().background(SkyTop)) {
        Backdrop()
        Column(
            Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)
                .padding(horizontal = 28.dp, vertical = 18.dp),
        ) {
            Header(count = games.size, position = if (games.isEmpty()) 0 else selected + 1)
            Spacer(Modifier.weight(0.6f))
            when {
                games.isNotEmpty() -> {
                    Carousel(
                        games = games,
                        selected = selected,
                        launching = launching,
                        onTap = { i -> if (i == selected) launch(i) else select(i) },
                        onStep = { step -> select(selected + step) },
                        modifier = Modifier.fillMaxWidth().weight(5f),
                    )
                    Spacer(Modifier.height(14.dp))
                    games.getOrNull(selected)?.let { GameCaption(it, englishTitles) }
                }
                else -> EmptyPanel(
                    loading = !state.initialized || state.scanning,
                    modifier = Modifier.fillMaxWidth().weight(5f),
                )
            }
            Spacer(Modifier.weight(0.6f))
            HintBar()
        }
        if (fade > 0f) Box(Modifier.fillMaxSize().graphicsLayer { alpha = fade }.background(Color.Black))
    }
}

/** The sky, slow drifting light panes, and faint scanlines. All drawn; no image assets. */
@Composable
private fun Backdrop() {
    Box(
        Modifier.fillMaxSize().background(
            Brush.verticalGradient(0f to SkyTop, 0.55f to SkyMid, 1f to SkyLow),
        ),
    )
    val drift = rememberInfiniteTransition(label = "bp-drift")
    val t by drift.animateFloat(
        0f, 1f, infiniteRepeatable(tween(42_000, easing = LinearEasing), RepeatMode.Reverse), label = "bp-t",
    )
    Canvas(Modifier.fillMaxSize()) {
        // Three large translucent panes sliding past at different speeds, tilted like glass.
        pane(0.18f + 0.30f * t, 0.22f, 0.55f, 0.20f, -9f, 0.07f)
        pane(0.85f - 0.40f * t, 0.48f, 0.70f, 0.16f, 6f, 0.05f)
        pane(0.30f + 0.25f * t, 0.78f, 0.60f, 0.22f, -4f, 0.06f)
        // A soft horizon glow behind where the discs sit.
        drawRect(
            Brush.radialGradient(
                listOf(Glow.copy(alpha = 0.16f), Color.Transparent),
                center = Offset(size.width / 2f, size.height * 0.52f),
                radius = size.width * 0.45f,
            ),
        )
    }
    // Static, so it is drawn once and not every frame of the drift above.
    Canvas(Modifier.fillMaxSize()) {
        val step = 3.dp.toPx()
        var y = 0f
        while (y < size.height) {
            drawRect(Color.Black.copy(alpha = 0.10f), Offset(0f, y), Size(size.width, 1f))
            y += step
        }
    }
}

private fun DrawScope.pane(cx: Float, cy: Float, w: Float, h: Float, tilt: Float, alpha: Float) {
    val pw = size.width * w
    val ph = size.height * h
    val left = size.width * cx - pw / 2f
    val top = size.height * cy - ph / 2f
    drawContext.transform.rotate(tilt, Offset(left + pw / 2f, top + ph / 2f))
    drawRoundRect(
        Brush.verticalGradient(listOf(Color.White.copy(alpha = alpha * 1.6f), Color.White.copy(alpha = alpha * 0.2f)),
            startY = top, endY = top + ph),
        Offset(left, top), Size(pw, ph), CornerRadius(18.dp.toPx()),
    )
    drawContext.transform.rotate(-tilt, Offset(left + pw / 2f, top + ph / 2f))
}

/** A raised steel panel: light upper-left edges, dark lower-right ones, like moulded plastic. */
private fun Modifier.bevel(radius: Dp = 10.dp, depth: Dp = 3.dp, fill: Brush? = null): Modifier = drawBehind {
    val r = CornerRadius(radius.toPx())
    val d = depth.toPx()
    drawRoundRect(Color(0xFF2A3446), cornerRadius = r)
    drawRoundRect(PanelLight, Offset.Zero, Size(size.width - d, size.height - d), r)
    drawRoundRect(
        fill ?: Brush.linearGradient(listOf(Color(0xFFB7C1D0), PanelDark), Offset.Zero, Offset(size.width, size.height)),
        Offset(d, d), Size(size.width - d * 2, size.height - d * 2), r,
    )
}

@Composable
private fun Header(count: Int, position: Int) {
    var clock by remember { mutableStateOf(currentTime()) }
    LaunchedEffect(Unit) {
        while (true) {
            clock = currentTime()
            delay(15_000)
        }
    }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Box(
            Modifier.bevel(radius = 8.dp).padding(horizontal = 18.dp, vertical = 8.dp),
        ) {
            Text(
                "ARMSX1",
                style = TextStyle(
                    fontSize = 26.sp, fontWeight = FontWeight.Black, letterSpacing = 5.sp,
                    color = Color(0xFF1B2540),
                    shadow = Shadow(Color.White.copy(alpha = 0.7f), Offset(0f, 2f), 0f),
                ),
            )
        }
        Spacer(Modifier.width(16.dp))
        Text(
            str("bigPicture.title").uppercase(),
            style = TextStyle(fontSize = 18.sp, fontWeight = FontWeight.Bold, letterSpacing = 4.sp,
                color = InkSoft, shadow = TextDrop),
        )
        Spacer(Modifier.weight(1f))
        if (count > 0) {
            Text(
                "$position / $count",
                style = TextStyle(fontSize = 18.sp, fontWeight = FontWeight.Bold, letterSpacing = 2.sp,
                    color = InkSoft, shadow = TextDrop),
            )
            Spacer(Modifier.width(22.dp))
        }
        Text(
            clock,
            style = TextStyle(fontSize = 22.sp, fontWeight = FontWeight.ExtraBold, letterSpacing = 2.sp,
                color = Ink, shadow = TextDrop),
        )
    }
}

private fun currentTime(): String =
    java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT).format(java.util.Date())

/**
 * The games as cases in a row that slides as one: the highlighted case sits large in the middle,
 * its disc sliding out and spinning; the neighbours shrink, turn away and dim with distance.
 */
@Composable
private fun Carousel(
    games: List<GameInfo>,
    selected: Int,
    launching: GameInfo?,
    onTap: (Int) -> Unit,
    onStep: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val position by animateFloatAsState(
        selected.toFloat(), spring(dampingRatio = 0.86f, stiffness = 420f), label = "bp-position",
    )
    BoxWithConstraints(modifier, contentAlignment = Alignment.Center) {
        val density = LocalDensity.current
        val caseSize = minOf(maxHeight * 0.80f, maxWidth * 0.30f)
        val casePx = with(density) { caseSize.toPx() }
        val latestStep by rememberUpdatedState(onStep)
        val dragModifier = Modifier.pointerInput(casePx) {
            var travelled = 0f
            detectHorizontalDragGestures(
                onDragStart = { travelled = 0f },
                onHorizontalDrag = { change, amount ->
                    change.consume()
                    travelled += amount
                    val threshold = casePx * 0.45f
                    while (abs(travelled) >= threshold) {
                        latestStep(if (travelled > 0) -1 else 1)
                        travelled -= threshold * sign(travelled)
                    }
                },
            )
        }
        Box(Modifier.fillMaxSize().then(dragModifier), contentAlignment = Alignment.Center) {
            val first = (position - 5).roundToInt().coerceAtLeast(0)
            val last = (position + 5).roundToInt().coerceAtMost(games.lastIndex)
            for (index in first..last) {
                val game = games[index]
                val distance = index - position
                val far = abs(distance)
                // Close neighbours sit just clear of the highlighted case; further ones bunch up.
                val offset = sign(distance) * (minOf(far, 1f) * 0.86f + maxOf(far - 1f, 0f) * 0.52f) * casePx
                val scale = 1f - 0.36f * minOf(far, 1f) - 0.07f * maxOf(far - 1f, 0f)
                val highlighted = index == selected
                Box(
                    Modifier.zIndex(-far)
                        .graphicsLayer {
                            translationX = offset
                            scaleX = scale
                            scaleY = scale
                            alpha = (1f - 0.24f * maxOf(far - 0.4f, 0f)).coerceIn(0f, 1f)
                            rotationY = -distance.coerceIn(-1f, 1f) * 22f
                            cameraDistance = 14f * density.density
                        }
                        .pointerInput(index) { detectTapGestures { onTap(index) } },
                ) {
                    GameCase(
                        game = game,
                        size = caseSize,
                        highlighted = highlighted,
                        launching = highlighted && launching == game,
                    )
                }
            }
        }
    }
}

@Composable
private fun GameCase(game: GameInfo, size: Dp, highlighted: Boolean, launching: Boolean) {
    // The disc slides out from behind the case to the right when the case is highlighted.
    val slide by animateFloatAsState(
        if (highlighted) 1f else 0f, spring(dampingRatio = 0.8f, stiffness = 260f), label = "bp-slide",
    )
    val lift by animateFloatAsState(if (launching) 1.08f else 1f, tween(420), label = "bp-lift")
    val pulse = rememberInfiniteTransition(label = "bp-pulse")
    val glow by pulse.animateFloat(
        0.35f, 0.85f, infiniteRepeatable(tween(1100), RepeatMode.Reverse), label = "bp-glow",
    )
    Box(Modifier.size(size).graphicsLayer { scaleX = lift; scaleY = lift }, contentAlignment = Alignment.Center) {
        if (slide > 0.01f) {
            Disc(
                spinning = highlighted,
                fast = launching,
                modifier = Modifier.size(size * 0.9f)
                    .graphicsLayer { translationX = size.toPx() * 0.34f * slide; alpha = slide },
            )
        }
        Box(
            Modifier.size(size)
                .then(
                    if (highlighted) Modifier.drawBehind {
                        val spread = 10.dp.toPx()
                        drawRoundRect(
                            Glow.copy(alpha = glow * 0.55f), Offset(-spread, -spread),
                            Size(this.size.width + spread * 2, this.size.height + spread * 2),
                            CornerRadius(18.dp.toPx()),
                        )
                    } else Modifier,
                )
                .bevel(radius = 12.dp, depth = 4.dp)
                .padding(9.dp),
        ) {
            GameCoverArt(game, Modifier.fillMaxSize(), size = 500, shape = RoundedCornerShape(6.dp))
        }
    }
}

/** A disc with a dark data side, a rainbow sheen, a clear hub and a real hole. */
@Composable
private fun Disc(spinning: Boolean, fast: Boolean, modifier: Modifier = Modifier) {
    val spin = rememberInfiniteTransition(label = "bp-spin")
    val angle by spin.animateFloat(
        0f, 360f, infiniteRepeatable(tween(if (fast) 380 else 2400, easing = LinearEasing)), label = "bp-angle",
    )
    Canvas(
        modifier.graphicsLayer {
            rotationZ = if (spinning) angle else 0f
            compositingStrategy = CompositingStrategy.Offscreen
        },
    ) {
        val r = size.minDimension / 2f
        val c = center
        drawCircle(
            Brush.sweepGradient(
                listOf(Color(0xFF14161C), Color(0xFF3B4352), Color(0xFF15171D), Color(0xFF2D3B4D), Color(0xFF14161C)), c,
            ),
            r, c,
        )
        drawCircle(
            Brush.sweepGradient(
                listOf(
                    Color(0x00FFFFFF), Color(0x66FF5FD2), Color(0x6648C6FF), Color(0x0048C6FF),
                    Color(0x6670FF9A), Color(0x66FFE25C), Color(0x00FFFFFF),
                ),
                c,
            ),
            r, c,
        )
        for (k in 1..7) {
            drawCircle(Color.White.copy(alpha = 0.05f), r * (0.42f + k * 0.075f), c, style = Stroke(1.dp.toPx()))
        }
        drawCircle(Color.White.copy(alpha = 0.18f), r, c, style = Stroke(2.dp.toPx()))
        drawCircle(Color(0xCCB8C3D2), r * 0.34f, c)
        drawCircle(Color(0xFF7E8A9B), r * 0.22f, c)
        drawCircle(Color.Black, r * 0.09f, c, blendMode = BlendMode.Clear)
    }
}

@Composable
private fun GameCaption(game: GameInfo, englishTitles: Boolean) {
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            game.displayTitle(englishTitles),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            style = TextStyle(fontSize = 34.sp, fontWeight = FontWeight.ExtraBold, letterSpacing = 1.sp,
                color = Ink, shadow = TextDrop),
        )
        val details = listOfNotNull(game.serial?.takeIf { it.isNotBlank() }, game.extension.takeIf { it.isNotBlank() })
        if (details.isNotEmpty()) {
            Text(
                details.joinToString("  ·  "),
                style = TextStyle(fontSize = 16.sp, fontWeight = FontWeight.Bold, letterSpacing = 3.sp,
                    color = InkSoft, shadow = TextDrop),
                modifier = Modifier.padding(top = 4.dp),
            )
        }
    }
}

@Composable
private fun EmptyPanel(loading: Boolean, modifier: Modifier = Modifier) {
    Box(modifier, contentAlignment = Alignment.Center) {
        Column(
            Modifier.bevel(radius = 12.dp, depth = 4.dp).padding(horizontal = 36.dp, vertical = 26.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                str(if (loading) "bigPicture.loading" else "bigPicture.empty"),
                style = TextStyle(fontSize = 24.sp, fontWeight = FontWeight.ExtraBold, color = Color(0xFF1B2540)),
            )
            if (!loading) {
                Text(
                    str("bigPicture.empty.hint"),
                    style = TextStyle(fontSize = 16.sp, fontWeight = FontWeight.Bold, color = Color(0xFF2E3A55)),
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
        }
    }
}

@Composable
private fun HintBar() {
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(22.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Hint("A", Color(0xFF6FD08C), str("bigPicture.hint.play"))
        Hint("X", Color(0xFF7FB2FF), str("bigPicture.hint.settings"))
        Hint("B", Color(0xFFFF7A7A), str("bigPicture.hint.library"))
        Hint("≡", Color(0xFFE9D27A), str("bigPicture.hint.menu"))
    }
}

@Composable
private fun Hint(button: String, color: Color, label: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            Modifier.size(30.dp).background(Color(0xFF1B2540), CircleShape)
                .drawBehind { drawCircle(color, style = Stroke(2.5.dp.toPx())) },
            contentAlignment = Alignment.Center,
        ) {
            Text(button, style = TextStyle(fontSize = 15.sp, fontWeight = FontWeight.Black, color = color))
        }
        Spacer(Modifier.width(8.dp))
        Text(
            label.uppercase(),
            style = TextStyle(fontSize = 15.sp, fontWeight = FontWeight.Bold, letterSpacing = 2.sp,
                color = Ink, shadow = TextDrop),
        )
    }
}
