package com.armsx2.ui.bigpicture

import android.content.Context
import android.hardware.input.InputManager
import android.os.SystemClock
import android.text.format.DateFormat
import android.util.Log
import android.view.InputDevice
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import androidx.core.content.edit
import androidx.lifecycle.viewmodel.compose.viewModel
import coil.compose.AsyncImagePainter
import coil.compose.rememberAsyncImagePainter
import coil.request.ImageRequest
import coil.size.Precision
import coil.size.Scale
import com.armsx2.CustomCovers
import com.armsx2.EnglishTitles
import com.armsx2.GameInfo
import com.armsx2.MenuSfx
import com.armsx2.core.Ps1Discs
import com.armsx2.core.Ps1GameMedia
import com.armsx2.core.Ps1Logos
import com.armsx2.i18n.I18n
import com.armsx2.i18n.str
import com.armsx2.navigation.AppRoute
import com.armsx2.navigation.UiNavigator
import com.armsx2.runtime.MainActivityRuntime
import com.armsx2.ui.AnimationPreferences
import com.armsx2.ui.common.CoverArtCache
import com.armsx2.ui.common.GameCoverArt
import com.armsx2.ui.home.HomeViewModel
import java.text.SimpleDateFormat
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sign
import kotlin.math.sin
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** "Start in Big Picture": open the app on Big Picture instead of the library. */
object BigPicturePreferences {
    private const val StartKey = "ui.bigPicture.startIn"
    val startIn = mutableStateOf(false)
    private var loaded = false
    private var applied = false

    private const val LookKey = "ui.bigPicture.look"

    /** Which of [BigPictureLooks.all] is chosen; L1 / R1 step through them. */
    val look = mutableIntStateOf(0)

    private const val HintsKey = "ui.bigPicture.showHints"

    /** Settings > Customisation: the row of button hints along the bottom of Big Picture. */
    val showHints = mutableStateOf(true)

    fun setShowHints(show: Boolean) {
        load()
        showHints.value = show
        runCatching { MainActivityRuntime.prefs.edit { putBoolean(HintsKey, show) } }
    }

    private const val ViewKey = "ui.bigPicture.view"

    /**
     * Big Picture's views, in the order X steps through them; [key] is what is saved. The wheel
     * comes twice: curving down the right of the screen, then down the left.
     */
    enum class View(val key: String) {
        Carousel("carousel"), Wheel("wheel"), WheelLeft("wheelLeft"), Row("row");

        val isWheel: Boolean get() = this == Wheel || this == WheelLeft
    }

    /** Which view Big Picture shows; X steps to the next one, and it is remembered. */
    val view = mutableStateOf(View.Carousel)

    fun toggleView() {
        load()
        view.value = View.entries[(view.value.ordinal + 1) % View.entries.size]
        runCatching { MainActivityRuntime.prefs.edit { putString(ViewKey, view.value.key) } }
    }

    private const val LogosKey = "ui.bigPicture.showLogos"

    /** Settings > Customisation: each game's logo in place of its name, where there is one. */
    val showLogos = mutableStateOf(true)

    fun setShowLogos(show: Boolean) {
        load()
        showLogos.value = show
        runCatching { MainActivityRuntime.prefs.edit { putBoolean(LogosKey, show) } }
    }

    private const val CoversKey = "ui.bigPicture.covers"

    /**
     * Settings > Customisation: Big Picture shows each game's disc (LaunchBox's disc picture) in
     * place of its box, for the games that have one.
     */
    val discCovers = mutableStateOf(false)

    fun setDiscCovers(discs: Boolean) {
        load()
        discCovers.value = discs
        runCatching { MainActivityRuntime.prefs.edit { putString(CoversKey, if (discs) "disc" else "box") } }
    }

    /** The sizes Box art size and Logo size offer, in percent of each view's own size. */
    val SIZES = listOf(70, 85, 100, 115, 130)

    private const val CoverSizeKey = "ui.bigPicture.coverSize"
    private const val LogoSizeKey = "ui.bigPicture.logoSize"

    /** Settings > Customisation: the box art's (or disc's) size in every view, in percent. */
    val coverSize = mutableIntStateOf(100)

    /** Settings > Customisation: the game logos' size in every view, in percent. */
    val logoSize = mutableIntStateOf(100)

    fun setCoverSize(percent: Int) {
        load()
        coverSize.intValue = percent.coerceIn(SIZES.first(), SIZES.last())
        runCatching { MainActivityRuntime.prefs.edit { putInt(CoverSizeKey, coverSize.intValue) } }
    }

    fun setLogoSize(percent: Int) {
        load()
        logoSize.intValue = percent.coerceIn(SIZES.first(), SIZES.last())
        runCatching { MainActivityRuntime.prefs.edit { putInt(LogoSizeKey, logoSize.intValue) } }
    }

    /** The old Customisation "Wheel side" setting, now the left wheel's place in the X views. */
    private const val WheelSideKey = "ui.bigPicture.wheelSide"

    private const val HolidayKey = "ui.bigPicture.holidayLooks"

    /**
     * Settings > Customisation > Holiday looks: on a holiday's dates Big Picture shows that
     * holiday's look, then goes back to the one chosen. The chosen look is never overwritten; a
     * look picked by hand (L / R, Themes) wins for the rest of that holiday, restarts included.
     * On unless turned off.
     */
    val holidayLooks = mutableStateOf(true)

    /** Today's holiday look, while Holiday looks is on and it is showing; null otherwise. */
    val holidayToday = mutableStateOf<String?>(null)

    /** A look was picked by hand this session, so the holiday switch leaves it alone. */
    private var pickedByHand = false

    /**
     * The holiday a look was picked by hand during, and the day, as "<holiday>|<date>". That
     * holiday's look then stays down for the rest of it, across restarts too: picking a look by
     * hand used to last only until the app closed, and the next start put the holiday look back.
     */
    private const val HolidaySkipKey = "ui.bigPicture.holidaySkipped"

    /** Remember that today's holiday look was turned down by picking another by hand. */
    private fun skipTodaysHoliday() {
        val today = LocalDate.now()
        val holiday = if (holidayLooks.value) BigPictureHolidays.lookFor(today) else null
        runCatching {
            MainActivityRuntime.prefs.edit {
                if (holiday != null) putString(HolidaySkipKey, "$holiday|$today") else remove(HolidaySkipKey)
            }
        }
    }

    /** True while [holiday] is the one a look was picked by hand during (within its dates). */
    private fun holidaySkipped(holiday: String, today: LocalDate): Boolean {
        val saved = runCatching { MainActivityRuntime.prefs.getString(HolidaySkipKey, null) }.getOrNull() ?: return false
        val key = saved.substringBefore('|')
        val day = runCatching { LocalDate.parse(saved.substringAfter('|')) }.getOrNull() ?: return false
        // A holiday lasts days, not months, so the same holiday next year shows again.
        return key == holiday && ChronoUnit.DAYS.between(day, today) in 0..45
    }

    private fun savedLook(): Int =
        BigPictureLooks.indexOf(runCatching { MainActivityRuntime.prefs.getString(LookKey, null) }.getOrNull())

    fun load() {
        if (loaded) return
        loaded = true
        startIn.value = runCatching { MainActivityRuntime.prefs.getBoolean(StartKey, false) }.getOrDefault(false)
        holidayLooks.value = runCatching { MainActivityRuntime.prefs.getBoolean(HolidayKey, true) }.getOrDefault(true)
        view.value = runCatching { MainActivityRuntime.prefs.getString(ViewKey, null) }.getOrNull()
            .let { saved -> View.entries.firstOrNull { it.key == saved } } ?: View.Carousel
        // Someone who had set the wheel to the left side opens on the left wheel.
        if (view.value == View.Wheel &&
            runCatching { MainActivityRuntime.prefs.getString(WheelSideKey, null) == "left" }.getOrDefault(false)
        ) {
            view.value = View.WheelLeft
        }
        showHints.value = runCatching { MainActivityRuntime.prefs.getBoolean(HintsKey, true) }.getOrDefault(true)
        showLogos.value = runCatching { MainActivityRuntime.prefs.getBoolean(LogosKey, true) }.getOrDefault(true)
        Ps1Logos.preload()
        discCovers.value = runCatching { MainActivityRuntime.prefs.getString(CoversKey, null) == "disc" }.getOrDefault(false)
        Ps1Discs.preload()
        coverSize.intValue = runCatching { MainActivityRuntime.prefs.getInt(CoverSizeKey, 100) }.getOrDefault(100)
            .coerceIn(SIZES.first(), SIZES.last())
        logoSize.intValue = runCatching { MainActivityRuntime.prefs.getInt(LogoSizeKey, 100) }.getOrDefault(100)
            .coerceIn(SIZES.first(), SIZES.last())
        look.intValue = savedLook()
        refreshHoliday()
        BigPictureLooks.shown.value = BigPictureLooks.all[look.intValue]
        BigPictureMusic.load()
    }

    /**
     * Put today's holiday look up (or take it down once the holiday is over), unless a look was
     * picked by hand this session. Called at start and whenever Big Picture opens, so a holiday
     * that begins while the app stays open is picked up.
     */
    fun refreshHoliday() {
        if (pickedByHand) return
        val today = LocalDate.now()
        val holiday = (if (holidayLooks.value) BigPictureHolidays.lookFor(today) else null)
            ?.takeUnless { holidaySkipped(it, today) }
        holidayToday.value = holiday
        look.intValue = holiday?.let { BigPictureLooks.indexOf(it) } ?: savedLook()
    }

    fun setHolidayLooks(on: Boolean) {
        load()
        holidayLooks.value = on
        runCatching { MainActivityRuntime.prefs.edit { putBoolean(HolidayKey, on); remove(HolidaySkipKey) } }
        pickedByHand = false
        refreshHoliday()
        BigPictureLooks.shown.value = BigPictureLooks.all[look.intValue]
    }

    fun cycleLook(step: Int) {
        load()
        if (!pickedByHand) skipTodaysHoliday()
        pickedByHand = true
        holidayToday.value = null
        val count = BigPictureLooks.all.size
        look.intValue = (look.intValue + step).mod(count)
        runCatching { MainActivityRuntime.prefs.edit { putString(LookKey, BigPictureLooks.all[look.intValue].key) } }
    }

    /**
     * Settings > Themes: choose a look directly. It shows at once (no blend), so Settings opened
     * from Big Picture recolours straight away; Big Picture, when it next opens, is already on it.
     */
    fun selectLook(index: Int) {
        load()
        val target = index.coerceIn(BigPictureLooks.all.indices)
        if (target == look.intValue) return
        if (!pickedByHand) skipTodaysHoliday()
        pickedByHand = true
        holidayToday.value = null
        MenuSfx.play(MenuSfx.Event.NAV)
        look.intValue = target
        BigPictureLooks.shown.value = BigPictureLooks.all[target]
        runCatching { MainActivityRuntime.prefs.edit { putString(LookKey, BigPictureLooks.all[target].key) } }
    }

    fun setStartIn(value: Boolean) {
        load()
        startIn.value = value
        runCatching { MainActivityRuntime.prefs.edit { putBoolean(StartKey, value) } }
    }

    /** Big Picture was in use when the app last closed (left with Exit Big Picture, it is not). */
    private const val OpenKey = "ui.bigPicture.wasOpen"

    /** The saved [OpenKey] as state, so the screen can follow it. */
    val wasOpen = mutableStateOf(false)

    fun rememberOpen(open: Boolean) {
        wasOpen.value = open
        runCatching { MainActivityRuntime.prefs.edit { putBoolean(OpenKey, open) } }
    }

    /** The next cold start opens on Big Picture (set as the start screen, or in use now). */
    fun opensOnStart(): Boolean = startIn.value || wasOpen.value

    /**
     * Once per process, before the first frame, so the library never flashes up first. Opens Big
     * Picture when it is set as the start screen, or when the app was closed while in it.
     */
    fun applyAtStartup() {
        if (applied) return
        applied = true
        load()
        wasOpen.value = runCatching { MainActivityRuntime.prefs.getBoolean(OpenKey, false) }.getOrDefault(false)
        if (opensOnStart() && UiNavigator.route.value == AppRoute.Home) {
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
    val highlighted = mutableStateOf<GameInfo?>(null)
    val neighbours = mutableStateOf<List<GameInfo>>(emptyList())

    fun active(): Boolean = onMove != null
    fun move(dx: Int, dy: Int) { onMove?.invoke(dx, dy) }
    fun confirm() { onConfirm?.invoke() }
    fun options() { onOptions?.invoke() }

    /** Start (and Menu): the main settings, as full pages in the current look. */
    fun settings() {
        MenuSfx.play(MenuSfx.Event.SUBMENU)
        UiNavigator.navigate(AppRoute.Settings())
    }

    fun cycleLook(step: Int) {
        MenuSfx.play(MenuSfx.Event.NAV)
        BigPicturePreferences.cycleLook(step)
    }

    /** X: on to the next view (carousel, wheel on the right, wheel on the left, bottom row). */
    fun toggleView() {
        MenuSfx.play(MenuSfx.Event.SUBMENU)
        BigPicturePreferences.toggleView()
    }

    private var onLetter: ((Int) -> Unit)? = null
    private var lastLetterStep = 0
    private var lastLetterAt = 0L

    /**
     * To the first game of the next letter ([step] 1) or the previous one (-1). A pad can send a
     * trigger both as a key and as an axis; the second report of the same pull is dropped.
     */
    fun jumpLetter(step: Int) {
        val now = SystemClock.uptimeMillis()
        if (step == lastLetterStep && now - lastLetterAt < LETTER_DUPLICATE_MS) return
        lastLetterStep = step
        lastLetterAt = now
        onLetter?.invoke(step)
    }

    private const val LETTER_DUPLICATE_MS = 120L

    internal fun bind(move: (Int, Int) -> Unit, confirm: () -> Unit, options: () -> Unit, letter: (Int) -> Unit) {
        onMove = move
        onConfirm = confirm
        onOptions = options
        onLetter = letter
    }

    internal fun unbind() {
        onMove = null
        onConfirm = null
        onOptions = null
        onLetter = null
        highlighted.value = null
        neighbours.value = emptyList()
    }
}

// The palette comes from the look on screen (see BigPictureLooks). These read Compose state, so
// whatever uses them, in composition or in drawing, follows a change of look.
private val look: Look get() = BigPictureLooks.shown.value
private val SkyTop: Color get() = look.skyTop
private val SkyMid: Color get() = look.skyMid
private val SkyLow: Color get() = look.skyLow
private val PanelLight: Color get() = look.panelLight
private val PanelDark: Color get() = look.panelDark
private val PanelEdge: Color get() = look.panelEdge
private val PanelFill: Color get() = look.panelFill
private val PanelInk: Color get() = look.panelInk
private val Ink: Color get() = look.ink
private val InkSoft: Color get() = look.inkSoft
private val Glow: Color get() = look.glow
private val TextDrop: Shadow get() = Shadow(look.shadow, Offset(0f, 4f), 6f)

/** The L2 / R2 letter panel. */
private val LETTER_BADGE = 72.dp

/** The hint bar's one fixed line. */
private val HINT_HEIGHT = 28.dp

/** How long the selection rests on a game before the logos and discs around it are fetched. */
private const val LOGO_PREFETCH_DELAY_MS = 350L

/**
 * The request for a LaunchBox logo or disc picture: one size per kind for every view, so the
 * prefetched image is the one shown. Loaded with [launchBoxLoader].
 */
private fun launchBoxRequest(context: Context, url: String, disc: Boolean) =
    ImageRequest.Builder(context).data(url)
        .size(if (disc) DISC_PX else 1000, if (disc) DISC_PX else 500)
        .precision(Precision.INEXACT).scale(Scale.FIT)
        .listener(onError = { _, result ->
            Log.w("Ps1Logos", "${if (disc) "Disc" else "Logo"} failed: $url", result.throwable)
        })
        .build()

/** Disc pictures are decoded at this size (LaunchBox's are about 1,600 px and 3 MB). */
private const val DISC_PX = 600

/**
 * LaunchBox logos and discs are large downloads (logos up to about 0.7 MB, discs about 3 MB), so
 * they go through the fan art loader, whose disk cache is its own: they never push box art out.
 */
private fun launchBoxLoader(context: Context) =
    Ps1GameMedia.fanArtImageLoader(context)

/**
 * The game's name, or its logo instead where it has one and logos are on (Settings >
 * Customisation > Big Picture screen). The name shows while the logo loads, and when it fails.
 * [logoHeight] is the logo's height at the default Logo size; with [fixedHeight] the name gets
 * that height too, so the layout around it stays the same either way.
 */
@Composable
private fun GameTitle(
    game: GameInfo,
    englishTitles: Boolean,
    style: TextStyle,
    maxLines: Int,
    logoHeight: Dp,
    alignment: Alignment.Horizontal,
    fixedHeight: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val logosReady by Ps1Logos.ready.collectAsState()
    val url = if (BigPicturePreferences.showLogos.value && logosReady) {
        remember(game) { Ps1Logos.urlFor(game) }
    } else {
        null
    }
    val context = LocalContext.current
    val painter = url?.let {
        rememberAsyncImagePainter(
            remember(it) { launchBoxRequest(context, it, disc = false) },
            imageLoader = remember { launchBoxLoader(context) },
        )
    }
    val loaded = painter?.state is AsyncImagePainter.State.Success
    // Logo size scales the logo's room both ways; a bigger one may reach past the space the name
    // has, on the side away from its alignment.
    val logoScale = BigPicturePreferences.logoSize.intValue / 100f
    val logoBoxHeight = logoHeight * logoScale
    val textAlign = when (alignment) {
        Alignment.End -> TextAlign.End
        Alignment.CenterHorizontally -> TextAlign.Center
        else -> TextAlign.Start
    }
    val boxAlign = when (alignment) {
        Alignment.End -> Alignment.CenterEnd
        Alignment.CenterHorizontally -> Alignment.Center
        else -> Alignment.CenterStart
    }
    Box(
        modifier.fillMaxWidth().then(if (fixedHeight || loaded) Modifier.height(logoBoxHeight) else Modifier),
        contentAlignment = boxAlign,
    ) {
        if (painter != null) {
            // Laid out (and so loading) even before it has arrived; shown once it has.
            Image(
                painter = painter,
                contentDescription = game.displayTitle(englishTitles),
                contentScale = ContentScale.Fit,
                alignment = boxAlign,
                modifier = Modifier
                    .layout { measurable, constraints ->
                        val room = constraints.maxWidth
                        val width = (room * logoScale).roundToInt()
                        val height = logoBoxHeight.roundToPx()
                        val image = measurable.measure(Constraints.fixed(width, height))
                        layout(room, height) {
                            val x = when (alignment) {
                                Alignment.End -> room - width
                                Alignment.CenterHorizontally -> (room - width) / 2
                                else -> 0
                            }
                            image.place(x, 0)
                        }
                    }
                    .graphicsLayer { alpha = if (loaded) 1f else 0f },
            )
        }
        if (!loaded) {
            Text(
                game.displayTitle(englishTitles),
                maxLines = maxLines,
                overflow = TextOverflow.Ellipsis,
                textAlign = textAlign,
                style = style,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

/** How far Up/Down jump (Left/Right step one game). */
private const val JUMP = 5

@Composable
fun BigPictureScreen(viewModel: HomeViewModel = viewModel()) {
    // Always laid out left-to-right. Big Picture is positioned in screen space: the wheel's
    // side, the row's left edge and every cover's offset are absolute, while the titles
    // beside them use Start/End. Under a right-to-left language (Arabic, Persian) the two
    // disagree and the titles land on top of the covers. Text itself still shapes
    // right-to-left; only the layout direction is pinned.
    CompositionLocalProvider(
        LocalLayoutDirection provides LayoutDirection.Ltr,
    ) {
        BigPictureContent(viewModel)
    }
}

@Composable
private fun BigPictureContent(viewModel: HomeViewModel) {
    val directories = MainActivityRuntime.romsDirs.value
    val nativeReady = MainActivityRuntime.nativeReady.value
    // The saved game list is read before the first frame, so Big Picture opens on its games (and on
    // the game last chosen) instead of a "Loading library" frame. Later changes reload as before.
    val firstLoad = remember {
        viewModel.load(directories, nativeReady)
        directories to nativeReady
    }
    LaunchedEffect(directories, nativeReady) {
        if ((directories to nativeReady) != firstLoad) viewModel.load(directories, nativeReady)
    }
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
            // finally: `launching` drives the full-screen fade to black and blocks all input,
            // so it has to clear even if the launch throws, or the screen stays black.
            try {
                delay(520)
                viewModel.launch(game)
                delay(400)
            } finally {
                launching = null
            }
        }
    }

    // The letter just jumped to, shown large for a moment; the tick restarts the timer on each jump.
    // The letter stays set after the badge hides, so it reads correctly while fading out.
    var letterShown by remember { mutableStateOf('#') }
    var letterVisible by remember { mutableStateOf(false) }
    var letterTick by remember { mutableIntStateOf(0) }
    LaunchedEffect(letterTick) {
        if (letterTick == 0) return@LaunchedEffect
        delay(750)
        letterVisible = false
    }

    fun jumpLetter(step: Int) {
        val list = latestGames
        if (list.isEmpty() || launching != null) return
        val english = EnglishTitles.enabled.value
        val letters = list.map { indexLetter(it, english) }.distinct().sorted()
        val current = list.getOrNull(selected)?.let { indexLetter(it, english) } ?: return
        val next = letters[(letters.indexOf(current) + step).mod(letters.size)]
        // The first game with that letter in the list's own order: the top of the group when the
        // library is sorted by title, and still the right letter under any other sort.
        val target = list.indexOfFirst { indexLetter(it, english) == next }
        if (target >= 0) select(target)
        letterShown = next
        letterVisible = true
        letterTick++
    }

    DisposableEffect(Unit) {
        BigPictureInput.bind(
            // The carousel and the bottom row step with Left / Right and jump with Up / Down; the
            // wheel, which runs up and down, the other way round.
            move = { dx, dy ->
                val step = if (BigPicturePreferences.view.value.isWheel) { if (dy != 0) dy else dx * JUMP }
                else { if (dy != 0) dy * JUMP else dx }
                select(selected + step)
            },
            confirm = { launch(selected) },
            options = {
                // Not while a game is starting: opening its settings mid-launch left the launch
                // to fire half a second later, underneath the settings screen.
                if (launching == null) latestGames.getOrNull(selected)?.let {
                    MenuSfx.play(MenuSfx.Event.SUBMENU)
                    // The cover flies into the settings (when that animation is on).
                    CoverFlight.begin(it)
                    UiNavigator.navigate(AppRoute.Settings(game = it))
                }
            },
            letter = { step -> jumpLetter(step) },
        )
        onDispose { BigPictureInput.unbind() }
    }
    // Tell the second screen which game to show (and which to decode ahead) as the selector moves.
    SideEffect {
        BigPictureInput.highlighted.value = games.getOrNull(selected)
        BigPictureInput.neighbours.value = listOf(selected + 1, selected - 1, selected + JUMP, selected - JUMP)
            .mapNotNull { games.getOrNull(it) }
    }

    // Download the logos of the games either side ahead, so moving on shows the logo straight away.
    val logoContext = LocalContext.current
    val showLogos = BigPicturePreferences.showLogos.value
    val discCovers = BigPicturePreferences.discCovers.value
    LaunchedEffect(showLogos) { if (showLogos) Ps1Logos.preload(logoContext) }
    LaunchedEffect(discCovers) { if (discCovers) Ps1Discs.preload(logoContext) }
    val logosReady by Ps1Logos.ready.collectAsState()
    val discsReady by Ps1Discs.ready.collectAsState()
    LaunchedEffect(selected, games, showLogos, logosReady, discCovers, discsReady) {
        val logos = showLogos && logosReady
        val discs = discCovers && discsReady
        if (!logos && !discs) return@LaunchedEffect
        delay(LOGO_PREFETCH_DELAY_MS) // not for every game skimmed past
        val loader = launchBoxLoader(logoContext)
        val near = listOf(selected, selected + 1, selected - 1, selected + 2, selected + JUMP, selected - JUMP)
            .mapNotNull { games.getOrNull(it) }
        if (logos) near.mapNotNull(Ps1Logos::urlFor)
            .forEach { loader.enqueue(launchBoxRequest(logoContext, it, disc = false)) }
        if (discs) near.mapNotNull(Ps1Discs::urlFor)
            .forEach { loader.enqueue(launchBoxRequest(logoContext, it, disc = true)) }
    }

    // Holiday looks: each time Big Picture opens, put today's holiday look up (or take it down).
    LaunchedEffect(Unit) { BigPicturePreferences.refreshHoliday() }
    // A new look blends in from whatever is on screen (even mid-blend, when L/R are pressed quickly).
    val lookIndex = BigPicturePreferences.look.intValue
    LaunchedEffect(lookIndex) {
        val from = BigPictureLooks.shown.value
        val to = BigPictureLooks.all[lookIndex]
        if (from == to) return@LaunchedEffect
        animate(0f, 1f, animationSpec = tween(450)) { v, _ ->
            BigPictureLooks.shown.value = lerpLook(from, to, v)
        }
        BigPictureLooks.shown.value = to
    }
    // The music is played from AppNavigation (BigPictureMusicHost), so it carries on through the
    // pages opened from Big Picture, not just this screen.
    val appContext = LocalContext.current.applicationContext
    // Remember the covers around the selection, so the next cold start decodes them at Big
    // Picture's size during the boot splash and it opens with them already drawn.
    LaunchedEffect(selected, games) {
        if (games.isEmpty()) return@LaunchedEffect
        delay(1_200)
        withContext(Dispatchers.IO) {
            val around = ((selected - 5)..(selected + 5)).mapNotNull { games.getOrNull(it) }
            CoverArtCache.rememberBigPictureSet(appContext, around.map { game ->
                listOfNotNull(CustomCovers.fileFor(appContext, game)) + game.coverUrls
            })
        }
    }
    // The look's name shows for a moment after L/R, not when the screen first opens.
    var lookBanner by remember { mutableStateOf(false) }
    var lookSeen by remember { mutableStateOf(false) }
    LaunchedEffect(lookIndex) {
        if (!lookSeen) { lookSeen = true; return@LaunchedEffect }
        lookBanner = true
        delay(1500)
        lookBanner = false
    }

    val fade by animateFloatAsState(if (launching != null) 1f else 0f, tween(480), label = "bp-fade")

    Box(Modifier.fillMaxSize().drawBehind { drawRect(SkyTop) }) {
        BigPictureBackdrop()
        Column(
            Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)
                .padding(horizontal = 28.dp, vertical = 18.dp),
        ) {
            Header(count = games.size, position = if (games.isEmpty()) 0 else selected + 1)
            Spacer(Modifier.weight(0.6f))
            when {
                games.isNotEmpty() && BigPicturePreferences.view.value == BigPicturePreferences.View.Row -> BottomRow(
                    games = games,
                    selected = selected,
                    englishTitles = englishTitles,
                    onTap = { i -> if (i == selected) launch(i) else select(i) },
                    onStep = { step -> select(selected + step) },
                    letter = letterShown,
                    letterVisible = letterVisible,
                    modifier = Modifier.fillMaxWidth().weight(5f),
                )
                games.isNotEmpty() && BigPicturePreferences.view.value.isWheel -> Wheel(
                    games = games,
                    selected = selected,
                    englishTitles = englishTitles,
                    onTap = { i -> if (i == selected) launch(i) else select(i) },
                    onStep = { step -> select(selected + step) },
                    letter = letterShown,
                    letterVisible = letterVisible,
                    onLeft = BigPicturePreferences.view.value == BigPicturePreferences.View.WheelLeft,
                    modifier = Modifier.fillMaxWidth().weight(5f),
                )
                games.isNotEmpty() -> {
                    Carousel(
                        games = games,
                        selected = selected,
                        launching = launching,
                        onTap = { i -> if (i == selected) launch(i) else select(i) },
                        onStep = { step -> select(selected + step) },
                        letter = letterShown,
                        letterVisible = letterVisible,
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
            // Settings > Customisation can hide the hints; the covers then take the room. With no
            // controller connected they show anyway: they are the only buttons a touch user has.
            if (BigPicturePreferences.showHints.value || !rememberGamepadConnected()) HintBar()
        }
        AnimatedVisibility(
            visible = lookBanner,
            enter = fadeIn(tween(160)),
            exit = fadeOut(tween(320)),
            modifier = Modifier.align(Alignment.TopCenter).windowInsetsPadding(WindowInsets.safeDrawing)
                .padding(top = 78.dp),
        ) {
            LookBanner(BigPictureLooks.all[lookIndex])
        }
        if (fade > 0f) Box(Modifier.fillMaxSize().graphicsLayer { alpha = fade }.background(Color.Black))
    }
}

/**
 * The look's sky, its moving layer (cross-fading when the look changes), a soft glow behind the
 * cases, and scanlines on the looks that have them. All drawn; no image assets.
 */
@Composable
internal fun BigPictureBackdrop() {
    Canvas(Modifier.fillMaxSize()) {
        drawRect(Brush.verticalGradient(0f to SkyTop, 0.55f to SkyMid, 1f to SkyLow))
    }
    val current = look
    Crossfade(current.decor, animationSpec = tween(450), label = "bp-decor") { decor ->
        DecorLayer(decor, current.decorTint)
    }
    Canvas(Modifier.fillMaxSize()) {
        // A soft glow behind where the cases sit.
        drawRect(
            Brush.radialGradient(
                listOf(Glow.copy(alpha = 0.16f), Color.Transparent),
                center = Offset(size.width / 2f, size.height * 0.52f),
                radius = size.width * 0.45f,
            ),
        )
    }
    if (current.scanlines) {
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

/**
 * The letter a game files under for L2 / R2: the first letter of its shown title, ignoring leading
 * punctuation; titles starting with a digit or anything else go under '#', which sorts first.
 */
private fun indexLetter(game: GameInfo, englishTitles: Boolean): Char {
    val first = game.displayTitle(englishTitles).trimStart { !it.isLetterOrDigit() }.firstOrNull() ?: return '#'
    val upper = first.uppercaseChar()
    return if (upper in 'A'..'Z') upper else '#'
}

/** The letter just jumped to, in a panel just above the highlighted cover. */
/**
 * Dragging across a view steps the selection: one step each time the finger has travelled
 * [thresholdPx], towards the cover being dragged into the middle. Shared by the carousel and the
 * bottom row (horizontal) and the wheel (vertical), which differ only in axis and distance.
 */
@Composable
private fun stepDrag(vertical: Boolean, thresholdPx: Float, onStep: (Int) -> Unit): Modifier {
    val latestStep by rememberUpdatedState(onStep)
    return Modifier.pointerInput(vertical, thresholdPx) {
        // Never zero: the loop below would not end on a view that has not been measured yet.
        val threshold = thresholdPx.coerceAtLeast(1f)
        var travelled = 0f
        val onDrag: (PointerInputChange, Float) -> Unit = { change, amount ->
            change.consume()
            travelled += amount
            while (abs(travelled) >= threshold) {
                latestStep(if (travelled > 0) -1 else 1)
                travelled -= threshold * sign(travelled)
            }
        }
        if (vertical) {
            detectVerticalDragGestures(onDragStart = { travelled = 0f }, onVerticalDrag = onDrag)
        } else {
            detectHorizontalDragGestures(onDragStart = { travelled = 0f }, onHorizontalDrag = onDrag)
        }
    }
}

/** The letter shown for a moment after a jump by letter; each view passes where it goes. */
@Composable
private fun LetterPopup(visible: Boolean, letter: Char, modifier: Modifier) {
    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(tween(90)) +
            scaleIn(tween(160), initialScale = 0.8f),
        exit = fadeOut(tween(260)),
        modifier = modifier,
    ) {
        LetterBadge(letter)
    }
}

@Composable
private fun LetterBadge(letter: Char) {
    Box(
        Modifier.size(LETTER_BADGE).bevel(radius = 14.dp, depth = 4.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            letter.toString(),
            style = TextStyle(
                fontSize = 42.sp, fontWeight = FontWeight.Black, color = PanelInk,
                shadow = Shadow(Color.White.copy(alpha = 0.6f), Offset(0f, 3f), 0f),
            ),
        )
    }
}

/** The look's name in a panel, with which shoulder goes which way. */
@Composable
private fun LookBanner(target: Look) {
    Row(
        Modifier.bevel(radius = 10.dp).padding(horizontal = 22.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val side = TextStyle(fontSize = 16.sp, fontWeight = FontWeight.Black, letterSpacing = 2.sp,
            color = PanelInk.copy(alpha = 0.7f))
        Text("◀ L", style = side)
        Spacer(Modifier.width(18.dp))
        Text(
            str(target.nameKey).uppercase(),
            style = TextStyle(fontSize = 22.sp, fontWeight = FontWeight.Black, letterSpacing = 4.sp, color = PanelInk),
        )
        Spacer(Modifier.width(18.dp))
        Text("R ▶", style = side)
    }
}

/** A raised panel: light upper-left edges, dark lower-right ones, like moulded plastic. */
private fun Modifier.bevel(radius: Dp = 10.dp, depth: Dp = 3.dp, fill: Brush? = null): Modifier = drawBehind {
    val r = CornerRadius(radius.toPx())
    val d = depth.toPx()
    drawRoundRect(PanelEdge, cornerRadius = r)
    drawRoundRect(PanelLight, Offset.Zero, Size(size.width - d, size.height - d), r)
    drawRoundRect(
        fill ?: Brush.linearGradient(listOf(PanelFill, PanelDark), Offset.Zero, Offset(size.width, size.height)),
        Offset(d, d), Size(size.width - d * 2, size.height - d * 2), r,
    )
}

@Composable
private fun Header(count: Int, position: Int) {
    // In the language picked in the app (not the system's), and 12/24-hour as the system clock is
    // set. Restarted when the language changes so the clock follows a live switch.
    val clockContext = LocalContext.current
    val language = I18n.current
    var clock by remember { mutableStateOf(currentTime(clockContext, language)) }
    LaunchedEffect(language) {
        while (true) {
            clock = currentTime(clockContext, language)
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
                    color = PanelInk,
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

private fun currentTime(context: Context, language: String): String {
    val locale = Locale.forLanguageTag(language)
    val pattern = if (DateFormat.is24HourFormat(context)) "HH:mm" else "h:mm a"
    return SimpleDateFormat(pattern, locale).format(Date())
}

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
    letter: Char,
    letterVisible: Boolean,
    modifier: Modifier = Modifier,
) {
    val position by animateFloatAsState(
        selected.toFloat(), spring(dampingRatio = 0.86f, stiffness = 420f), label = "bp-position",
    )
    BoxWithConstraints(modifier, contentAlignment = Alignment.Center) {
        val density = LocalDensity.current
        val caseSize = minOf(
            minOf(maxHeight * 0.80f, maxWidth * 0.30f) * (BigPicturePreferences.coverSize.intValue / 100f),
            maxHeight * 0.95f,
        )
        val casePx = with(density) { caseSize.toPx() }
        val dragModifier = stepDrag(vertical = false, thresholdPx = casePx * 0.45f, onStep = onStep)
        // Settings > Customisation > Animations > Big Picture cover effects: off, the side cases face
        // straight on.
        val tilt = AnimationPreferences.coverEffects.value
        Box(Modifier.fillMaxSize().then(dragModifier), contentAlignment = Alignment.Center) {
            val first = (position - 5).roundToInt().coerceAtLeast(0)
            val last = (position + 5).roundToInt().coerceAtMost(games.lastIndex)
            for (index in first..last) {
                // key: the window of covers slides as the selection moves, and without a key
                // each slot is matched by position, so every cover would take over its
                // neighbour's remembered image and gesture state on every step.
                androidx.compose.runtime.key(index) {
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
                                rotationY = if (tilt) -distance.coerceIn(-1f, 1f) * 22f else 0f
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
        // The L2 / R2 letter, just above the highlighted cover (over its top edge if there is no
        // room above it).
        LetterPopup(
            visible = letterVisible,
            letter = letter,
            modifier = Modifier.align(Alignment.TopCenter).zIndex(10f)
                .padding(top = ((maxHeight - caseSize) / 2 - LETTER_BADGE - 6.dp).coerceAtLeast(0.dp)),
        )
    }
}

/**
 * The wheel view (X steps to it from the carousel): covers on a great arc curving down the right of
 * the screen, the highlighted one large at the middle of the arc and the rest shrinking and fading
 * as they turn away round it; the game's details sit large on the left. Up / Down spin the wheel.
 * [onLeft] mirrors it: the arc down the left, the details on the right.
 */
@Composable
private fun Wheel(
    games: List<GameInfo>,
    selected: Int,
    englishTitles: Boolean,
    onTap: (Int) -> Unit,
    onStep: (Int) -> Unit,
    letter: Char,
    letterVisible: Boolean,
    onLeft: Boolean,
    modifier: Modifier = Modifier,
) {
    val position by animateFloatAsState(
        selected.toFloat(), spring(dampingRatio = 0.86f, stiffness = 420f), label = "bp-wheel",
    )
    BoxWithConstraints(modifier) {
        val density = LocalDensity.current
        val coverSize = minOf(
            minOf(maxHeight * 0.62f, maxWidth * 0.26f) * (BigPicturePreferences.coverSize.intValue / 100f),
            maxHeight * 0.85f,
        )
        val coverPx = with(density) { coverSize.toPx() }
        val widthPx = with(density) { maxWidth.toPx() }
        val heightPx = with(density) { maxHeight.toPx() }
        // The arc: a circle whose centre lies off the right edge, so its left-most point (where the
        // highlighted cover sits) is about two-thirds of the way across. On the left, the mirror:
        // the centre off the left edge, its right-most point about a third of the way across.
        val radius = heightPx * 0.95f
        val side = if (onLeft) -1f else 1f // which way the circle's centre lies from the arc
        val centreX = if (onLeft) widthPx * 0.30f - radius else widthPx * 0.70f + radius
        val highlightX = centreX - side * radius // where the highlighted cover's centre sits
        val centreY = heightPx / 2f
        val stepAngle = 0.30f // radians between neighbours
        val dragModifier = stepDrag(vertical = true, thresholdPx = coverPx * 0.4f, onStep = onStep)
        // The game's details, large on the side away from the arc.
        games.getOrNull(selected)?.let { game ->
            Column(
                Modifier.align(if (onLeft) Alignment.CenterEnd else Alignment.CenterStart).fillMaxWidth(0.5f)
                    .padding(start = if (onLeft) 0.dp else 8.dp, end = if (onLeft) 8.dp else 0.dp),
                horizontalAlignment = if (onLeft) Alignment.End else Alignment.Start,
            ) {
                GameTitle(
                    game, englishTitles,
                    style = TextStyle(fontSize = 34.sp, fontWeight = FontWeight.ExtraBold, letterSpacing = 1.sp,
                        lineHeight = 40.sp, color = Ink, shadow = TextDrop),
                    maxLines = 3,
                    logoHeight = 130.dp,
                    alignment = if (onLeft) Alignment.End else Alignment.Start,
                )
                // The serial, where known; not the file type.
                game.serial?.takeIf { it.isNotBlank() }?.let { serial ->
                    Text(
                        serial,
                        maxLines = 1,
                        style = TextStyle(fontSize = 16.sp, fontWeight = FontWeight.Bold, letterSpacing = 3.sp,
                            color = InkSoft, shadow = TextDrop),
                        modifier = Modifier.padding(top = 6.dp),
                    )
                }
            }
        }
        Box(Modifier.fillMaxSize().then(dragModifier)) {
            val first = (position - 6).roundToInt().coerceAtLeast(0)
            val last = (position + 6).roundToInt().coerceAtMost(games.lastIndex)
            for (index in first..last) {
                // key: the window of covers slides as the selection moves, and without a key
                // each slot is matched by position, so every cover would take over its
                // neighbour's remembered image and gesture state on every step.
                androidx.compose.runtime.key(index) {
                    val game = games[index]
                    val distance = index - position
                    val far = abs(distance)
                    val angle = distance * stepAngle
                    val x = centreX - side * radius * cos(angle)
                    val y = centreY + radius * sin(angle)
                    val scale = (1f - 0.42f * minOf(far, 1f) - 0.08f * maxOf(far - 1f, 0f)).coerceAtLeast(0.2f)
                    val highlighted = index == selected
                    Box(
                        Modifier.zIndex(-far)
                            .graphicsLayer {
                                translationX = x - coverPx / 2f
                                translationY = y - coverPx / 2f
                                scaleX = scale
                                scaleY = scale
                                alpha = (1f - 0.2f * maxOf(far - 0.5f, 0f)).coerceIn(0f, 1f)
                            }
                            .pointerInput(index) { detectTapGestures { onTap(index) } },
                    ) {
                        WheelCover(game, coverSize, highlighted)
                    }
                }
            }
        }
        // The L2 / R2 letter, beside the highlighted cover on the details' side.
        LetterPopup(
            visible = letterVisible,
            letter = letter,
            modifier = Modifier.zIndex(10f).graphicsLayer {
                val gap = coverPx / 2f + with(density) { 16.dp.toPx() }
                translationX = if (onLeft) highlightX + gap else highlightX - gap - with(density) { LETTER_BADGE.toPx() }
                translationY = centreY - with(density) { LETTER_BADGE.toPx() } / 2f
            },
        )
    }
}

/**
 * The bottom-row view (X steps to it after the wheel): the covers in one row along the bottom of
 * the screen, the highlighted one large at the left end and the rest smaller behind it, scrolling
 * left past it as the selection moves on; the game's details sit large above the row. Left / Right
 * step, Up / Down jump.
 */
@Composable
private fun BottomRow(
    games: List<GameInfo>,
    selected: Int,
    englishTitles: Boolean,
    onTap: (Int) -> Unit,
    onStep: (Int) -> Unit,
    letter: Char,
    letterVisible: Boolean,
    modifier: Modifier = Modifier,
) {
    val position by animateFloatAsState(
        selected.toFloat(), spring(dampingRatio = 0.86f, stiffness = 420f), label = "bp-row",
    )
    BoxWithConstraints(modifier) {
        val density = LocalDensity.current
        val coverSize = minOf(
            minOf(maxHeight * 0.50f, maxWidth * 0.19f) * (BigPicturePreferences.coverSize.intValue / 100f),
            maxHeight * 0.62f,
        )
        val coverPx = with(density) { coverSize.toPx() }
        val heightPx = with(density) { maxHeight.toPx() }
        val widthPx = with(density) { maxWidth.toPx() }
        val glowRoom = with(density) { 14.dp.toPx() } // so the highlighted cover's glow is not clipped
        // The highlighted cover's left edge, and the row's baseline the covers all stand on.
        val startX = glowRoom
        val bottomY = heightPx - glowRoom
        val small = 0.72f // the other covers' size, against the highlighted one
        val gap = coverPx * 0.07f
        val dragModifier = stepDrag(vertical = false, thresholdPx = coverPx * small * 0.5f, onStep = onStep)
        // The game's details, large above the row and lined up with the highlighted cover.
        games.getOrNull(selected)?.let { game ->
            Column(
                Modifier.align(Alignment.TopStart).fillMaxWidth(0.8f)
                    .padding(start = with(density) { startX.toDp() } + 4.dp, top = 8.dp),
            ) {
                GameTitle(
                    game, englishTitles,
                    style = TextStyle(fontSize = 38.sp, fontWeight = FontWeight.ExtraBold, letterSpacing = 1.sp,
                        lineHeight = 44.sp, color = Ink, shadow = TextDrop),
                    maxLines = 2,
                    logoHeight = 96.dp,
                    alignment = Alignment.Start,
                    modifier = Modifier.fillMaxWidth(0.6f),
                )
                // The serial, where known; not the file type.
                game.serial?.takeIf { it.isNotBlank() }?.let { serial ->
                    Text(
                        serial,
                        maxLines = 1,
                        style = TextStyle(fontSize = 16.sp, fontWeight = FontWeight.Bold, letterSpacing = 3.sp,
                            color = InkSoft, shadow = TextDrop),
                        modifier = Modifier.padding(top = 6.dp),
                    )
                }
            }
        }
        Box(Modifier.fillMaxSize().then(dragModifier)) {
            // Enough covers to fill the width to the right, and two leaving off the left.
            val across = (widthPx / (coverPx * small + gap)).toInt() + 2
            val first = (position - 2).roundToInt().coerceAtLeast(0)
            val last = (position + across).roundToInt().coerceAtMost(games.lastIndex)
            for (index in first..last) {
                // key: the window of covers slides as the selection moves, and without a key
                // each slot is matched by position, so every cover would take over its
                // neighbour's remembered image and gesture state on every step.
                androidx.compose.runtime.key(index) {
                    val game = games[index]
                    val distance = index - position
                    val near = minOf(abs(distance), 1f) // 0 for the highlighted cover, 1 for the rest
                    val scale = 1f - (1f - small) * near
                    // Covers past the highlighted one follow on at the small size; the one moving into
                    // (or out of) the big slot grows (or shrinks) as it goes.
                    val left = if (distance >= 0f) {
                        startX + minOf(distance, 1f) * (coverPx + gap) + maxOf(distance - 1f, 0f) * (coverPx * small + gap)
                    } else {
                        startX + distance * (coverPx * small + gap)
                    }
                    val highlighted = index == selected
                    Box(
                        Modifier.zIndex(-abs(distance))
                            .graphicsLayer {
                                transformOrigin = TransformOrigin(0f, 1f)
                                translationX = left
                                translationY = bottomY - coverPx
                                scaleX = scale
                                scaleY = scale
                                // Covers scrolling off to the left fade out as they go.
                                alpha = if (distance < 0f) (1f + distance * 0.9f).coerceIn(0f, 1f) else 1f
                            }
                            .pointerInput(index) { detectTapGestures { onTap(index) } },
                    ) {
                        WheelCover(game, coverSize, highlighted)
                    }
                }
            }
        }
        // The L2 / R2 letter, just right of the highlighted cover, over the smaller covers (above
        // them there is only the title).
        LetterPopup(
            visible = letterVisible,
            letter = letter,
            modifier = Modifier.zIndex(10f).graphicsLayer {
                translationX = startX + coverPx + gap
                translationY = bottomY - (coverPx * small + with(density) { LETTER_BADGE.toPx() }) / 2f
            },
        )
    }
}

/**
 * One cover on the wheel and the bottom row: just the box art, with no tile around it. The
 * highlighted one carries the game-settings cover flight.
 */
@Composable
private fun WheelCover(game: GameInfo, size: Dp, highlighted: Boolean) {
    Box(Modifier.size(size)) {
        val flying = highlighted && CoverFlight.hides(game)
        CoverImage(
            game,
            highlighted,
            Modifier.fillMaxSize()
                .then(
                    if (highlighted) Modifier.onGloballyPositioned { CoverFlight.reportCase(game, it.boundsInRoot()) }
                    else Modifier,
                )
                .graphicsLayer { alpha = if (flying) 0f else 1f },
        )
    }
}

/**
 * A game's box art, or with Settings > Customisation > Big Picture screen > Covers on Disc, its
 * disc where LaunchBox has a picture of it (the box shows while that loads, and for games without
 * one). With Animations > Spin the selected disc, the highlighted disc turns.
 */
@Composable
private fun CoverImage(game: GameInfo, highlighted: Boolean, modifier: Modifier) {
    val discsReady by Ps1Discs.ready.collectAsState()
    val url = if (BigPicturePreferences.discCovers.value && discsReady) {
        remember(game) { Ps1Discs.urlFor(game) }
    } else {
        null
    }
    val context = LocalContext.current
    val painter = url?.let {
        rememberAsyncImagePainter(
            remember(it) { launchBoxRequest(context, it, disc = true) },
            imageLoader = remember { launchBoxLoader(context) },
        )
    }
    if (painter != null && painter.state is AsyncImagePainter.State.Success) {
        val spinning = highlighted && AnimationPreferences.spinDiscs.value
        val angle = if (spinning) {
            rememberInfiniteTransition(label = "bp-disc-spin").animateFloat(
                0f, 360f, infiniteRepeatable(tween(DISC_TURN_MS, easing = LinearEasing)), label = "bp-disc-angle",
            )
        } else {
            null
        }
        Image(
            painter = painter,
            contentDescription = game.title,
            contentScale = ContentScale.Fit,
            modifier = modifier.graphicsLayer { rotationZ = angle?.value ?: 0f },
        )
    } else {
        GameCoverArt(
            game,
            modifier,
            size = CoverArtCache.BIG_PICTURE_SIZE,
            shape = RoundedCornerShape(6.dp),
        )
    }
}

/** One turn of a spinning disc. */
private const val DISC_TURN_MS = 3000

@Composable
private fun GameCase(game: GameInfo, size: Dp, highlighted: Boolean, launching: Boolean) {
    // The disc slides out from behind the case to the right when the case is highlighted.
    val slide by animateFloatAsState(
        if (highlighted) 1f else 0f, spring(dampingRatio = 0.8f, stiffness = 260f), label = "bp-slide",
    )
    val lift by animateFloatAsState(if (launching) 1.08f else 1f, tween(420), label = "bp-lift")
    // Settings > Customisation > Animations > Big Picture cover effects: off, no disc.
    val effects = AnimationPreferences.coverEffects.value
    Box(Modifier.size(size).graphicsLayer { scaleX = lift; scaleY = lift }, contentAlignment = Alignment.Center) {
        // Not with discs for covers: the cover is already the disc.
        if (effects && slide > 0.01f && !BigPicturePreferences.discCovers.value) {
            Disc(
                spinning = highlighted,
                fast = launching,
                modifier = Modifier.size(size * 0.9f)
                    .graphicsLayer { translationX = size.toPx() * 0.34f * slide; alpha = slide },
            )
        }
        // Just the box art, with no tile around it.
        Box(Modifier.size(size)) {
            // The highlighted cover reports where it is (the game-settings flight starts and lands
            // here), and leaves its case empty while that flight carries it.
            val flying = highlighted && CoverFlight.hides(game)
            CoverImage(
                game,
                highlighted,
                Modifier.fillMaxSize()
                    .then(
                        if (highlighted) Modifier.onGloballyPositioned { CoverFlight.reportCase(game, it.boundsInRoot()) }
                        else Modifier,
                    )
                    .graphicsLayer { alpha = if (flying) 0f else 1f },
            )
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
        // With logos on, the name has the logo's height too, so the cases above never change size
        // between a game with a logo and one without.
        GameTitle(
            game, englishTitles,
            style = TextStyle(fontSize = 34.sp, fontWeight = FontWeight.ExtraBold, letterSpacing = 1.sp,
                color = Ink, shadow = TextDrop),
            maxLines = 1,
            logoHeight = 64.dp,
            alignment = Alignment.CenterHorizontally,
            fixedHeight = BigPicturePreferences.showLogos.value,
            modifier = Modifier.widthIn(max = 720.dp),
        )
        // The serial, where known; not the file type. The line is always there (blank when there is
        // nothing to say), so the caption is the same height for every game and the cases above it
        // never change size between games.
        run {
            Text(
                game.serial?.takeIf { it.isNotBlank() } ?: " ",
                maxLines = 1,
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
                style = TextStyle(fontSize = 24.sp, fontWeight = FontWeight.ExtraBold, color = PanelInk),
            )
            if (!loading) {
                Text(
                    str("bigPicture.empty.hint"),
                    style = TextStyle(fontSize = 16.sp, fontWeight = FontWeight.Bold, color = PanelInk.copy(alpha = 0.82f)),
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
        }
    }
}

/** Whether a game controller is connected, updated as one is plugged in or taken away. */
@Composable
private fun rememberGamepadConnected(): Boolean {
    val context = LocalContext.current
    val manager = remember(context) { context.getSystemService(InputManager::class.java) }
    fun anyPad(): Boolean = (manager?.inputDeviceIds ?: IntArray(0)).any { id ->
        val device = InputDevice.getDevice(id) ?: return@any false
        !device.isVirtual && (device.sources and InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD
    }
    var connected by remember { mutableStateOf(anyPad()) }
    DisposableEffect(manager) {
        val listener = object : InputManager.InputDeviceListener {
            override fun onInputDeviceAdded(deviceId: Int) { connected = anyPad() }
            override fun onInputDeviceRemoved(deviceId: Int) { connected = anyPad() }
            override fun onInputDeviceChanged(deviceId: Int) { connected = anyPad() }
        }
        manager?.registerInputDeviceListener(listener, null)
        onDispose { manager?.unregisterInputDeviceListener(listener) }
    }
    return connected
}

/**
 * The button hints along the bottom. Each is also a button for touch, doing what its pad button
 * does, so Big Picture can be used with no controller: they were only labels, and someone without
 * a pad could not reach Settings, change view or even leave. One line where there is room (as
 * landscape always has, so the covers keep their size); on a narrow screen, held upright, they
 * wrap onto a second line instead of running off the edge.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun HintBar() {
    FlowRow(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterHorizontally),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Hint("A", Color(0xFF6FD08C), str("bigPicture.hint.play")) { BigPictureInput.confirm() }
        Hint("Y", Color(0xFF7FB2FF), str("bigPicture.hint.settings")) { BigPictureInput.options() }
        Hint("X", Color(0xFF8FD3FF), str("bigPicture.hint.view")) { BigPictureInput.toggleView() }
        Hint("START", Color(0xFFE6A6FF), str("bigPicture.hint.system")) { BigPictureInput.settings() }
        Hint("L2 R2", Color(0xFF7FE0D0), str("bigPicture.hint.letter")) { BigPictureInput.jumpLetter(1) }
        Hint("L R", Color(0xFFC9A6FF), str("bigPicture.hint.look")) { BigPictureInput.cycleLook(1) }
    }
}

@Composable
private fun Hint(button: String, color: Color, label: String, onTap: () -> Unit) {
    Row(
        Modifier.clip(RoundedCornerShape(14.dp))
            .clickable(onClick = onTap)
            .padding(end = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            // A circle for one letter, a pill for "L R".
            Modifier.height(HINT_HEIGHT).widthIn(min = HINT_HEIGHT)
                .background(PanelInk, RoundedCornerShape(14.dp))
                .border(2.dp, color, RoundedCornerShape(14.dp))
                .padding(horizontal = if (button.length > 1) 8.dp else 0.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(button, style = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.Black, color = color))
        }
        Spacer(Modifier.width(7.dp))
        Text(
            label.uppercase(),
            maxLines = 1,
            softWrap = false,
            style = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.5.sp,
                color = Ink, shadow = TextDrop),
        )
    }
}
