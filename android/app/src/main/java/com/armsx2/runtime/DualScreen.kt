package com.armsx2.runtime

import android.app.Presentation
import android.content.Context
import android.graphics.Color
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Display
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.activity.setViewTreeOnBackPressedDispatcherOwner
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.unit.LayoutDirection
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner

/**
 * Dual-screen play for handhelds with a second built-in panel (AYN Thor) or an attached display.
 *
 * The Activity, the VM and the single [EmulationSurface] never move or multiply. A [Presentation]
 * on the other display hosts the touch controls (game stays on the Activity's screen), the running
 * game's fan art or dashboard (likewise), or the game's SurfaceView itself (controls stay with the
 * Activity). Until a mode is picked, a handheld with a built-in second screen uses the dashboard and
 * everything else is Off. When Off, and any time no second display is attached, nothing here creates
 * a window, so single-screen play is unchanged.
 */
object DualScreen {
    enum class Mode(val key: String) {
        OFF("off"),
        /** Game on the screen the app is on, touch controls on the other one. */
        GAME_MAIN("game_main"),
        /** Game on the other screen, touch controls with the app. */
        GAME_SECOND("game_second"),
        /** Game and touch controls on the screen the app is on, the game's fan art on the other one. */
        GAME_MAIN_ART("game_main_art"),
        /** Game and touch controls on the screen the app is on, a dashboard for it on the other one. */
        GAME_MAIN_DASH("game_main_dash");

        companion object {
            fun fromKey(key: String?): Mode = entries.firstOrNull { it.key == key } ?: OFF
        }
    }

    /** HELP_ON_SECOND: Settings is open on the main screen; the second names the highlighted setting. */
    enum class Placement {
        NONE, CONTROLS_ON_SECOND, GAME_ON_SECOND, ART_ON_SECOND, LIBRARY_ON_SECOND, SETTINGS_ON_SECOND, HELP_ON_SECOND,
        DASH_ON_SECOND,
    }

    private const val KEY_MODE = "ui.dualScreenMode"
    private const val KEY_INFO_PANEL = "ui.dualScreenInfoPanel"
    private const val KEY_LIBRARY_ART = "ui.dualScreenLibraryArt"
    /** Old on/off pref, read once so a player who had box art centred keeps it. */
    private const val KEY_LIBRARY_ART_FILL = "ui.dualScreenLibraryArtFill"
    private const val KEY_LIBRARY_ART_STYLE = "ui.dualScreenLibraryArtStyle"
    private const val KEY_Y_SETTINGS = "ui.dualScreenYSettings"

    val mode = mutableStateOf(Mode.OFF)

    /** A mode has been picked (Off included), so the default no longer applies. True until loaded. */
    private var chosen = true

    /** The mode to use until one is picked. An attached TV or monitor normally mirrors the screen,
     *  so only a second screen built into the device gets the dashboard by itself. */
    internal fun defaultMode(secondIsBuiltIn: Boolean): Mode =
        if (secondIsBuiltIn) Mode.GAME_MAIN_DASH else Mode.OFF

    /** Whether a display is part of the device, from [Display.toString]: the type itself is not in
     *  the public API. Android 10 and older call it BUILT_IN. */
    internal fun isBuiltIn(description: String): Boolean =
        Regex("""(^|[ ,])type (INTERNAL|BUILT_IN)([ ,}]|$)""").containsMatchIn(description)

    /** Called with the second display, or null when there is none, before the mode is used. */
    internal fun applyDefault(second: Display?) {
        if (!chosen) mode.value = defaultMode(second != null && isBuiltIn(second.toString()))
    }

    /** Game info drawn between the touch controls when they are on the second screen. */
    val infoPanel = mutableStateOf(true)

    /** Out of a game: the library's highlighted game's box art on the second screen. */
    val libraryArt = mutableStateOf(true)

    /** What that art is: fan art full screen (the default), box art full screen, or box art centred over the media slideshow. */
    val libraryArtStyle = mutableStateOf(LibraryArtStyle.FAN_ART)

    enum class LibraryArtStyle(val key: String) {
        FAN_ART("fanArt"),
        BOX_ART_FILL("boxArtFill"),
        BOX_ART_CENTRED("boxArtCentred");

        companion object {
            fun fromKey(key: String?): LibraryArtStyle? = entries.firstOrNull { it.key == key }
        }
    }

    /** Y in the library opens Settings on the second screen instead of the game's menu. */
    val ySettings = mutableStateOf(false)

    /** Settings is being shown on the second screen (asked for with Y); B or Back closes it. */
    val settingsOnSecondary = mutableStateOf(false)

    /** What the open second-screen window shows (any placement but GAME_ON_SECOND); set by the controller. */
    internal val secondPlacement = mutableStateOf(Placement.NONE)

    /** A second display is attached and usable; kept current by the controller. */
    val hasSecondDisplay = mutableStateOf(false)

    /** True when Y should open Settings on the other screen right now. */
    fun ySettingsAvailable(): Boolean =
        ySettings.value && mode.value != Mode.OFF && hasSecondDisplay.value

    /** The main window's copy of the touch controls stands down while this is true. */
    val controlsOnSecondary = mutableStateOf(false)

    /** The main window must not compose the game SurfaceView while this is true. */
    val gameOnSecondary = mutableStateOf(false)

    fun load() {
        runCatching { MainActivityRuntime.prefs.getString(KEY_MODE, null) }.onSuccess { saved ->
            chosen = saved != null
            if (saved != null) mode.value = Mode.fromKey(saved)
        }
        infoPanel.value = runCatching { MainActivityRuntime.prefs.getBoolean(KEY_INFO_PANEL, true) }
            .getOrDefault(true)
        libraryArt.value = runCatching { MainActivityRuntime.prefs.getBoolean(KEY_LIBRARY_ART, true) }
            .getOrDefault(true)
        libraryArtStyle.value = runCatching {
            val prefs = MainActivityRuntime.prefs
            LibraryArtStyle.fromKey(prefs.getString(KEY_LIBRARY_ART_STYLE, null))
                ?: if (prefs.contains(KEY_LIBRARY_ART_FILL) && !prefs.getBoolean(KEY_LIBRARY_ART_FILL, true)) {
                    LibraryArtStyle.BOX_ART_CENTRED
                } else {
                    LibraryArtStyle.FAN_ART
                }
        }.getOrDefault(LibraryArtStyle.FAN_ART)
        ySettings.value = runCatching { MainActivityRuntime.prefs.getBoolean(KEY_Y_SETTINGS, false) }
            .getOrDefault(false)
        com.armsx2.core.Ps1GameMedia.load()
    }

    fun setYSettings(enabled: Boolean) {
        ySettings.value = enabled
        if (!enabled) settingsOnSecondary.value = false
        runCatching { MainActivityRuntime.prefs.edit().putBoolean(KEY_Y_SETTINGS, enabled).apply() }
    }

    fun setLibraryArt(show: Boolean) {
        libraryArt.value = show
        runCatching { MainActivityRuntime.prefs.edit().putBoolean(KEY_LIBRARY_ART, show).apply() }
    }

    fun setLibraryArtStyle(style: LibraryArtStyle) {
        libraryArtStyle.value = style
        runCatching { MainActivityRuntime.prefs.edit().putString(KEY_LIBRARY_ART_STYLE, style.key).apply() }
    }

    fun setInfoPanel(show: Boolean) {
        infoPanel.value = show
        runCatching { MainActivityRuntime.prefs.edit().putBoolean(KEY_INFO_PANEL, show).apply() }
    }

    fun setMode(next: Mode) {
        chosen = true
        mode.value = next
        runCatching { MainActivityRuntime.prefs.edit().putString(KEY_MODE, next.key).apply() }
    }

    /**
     * What the second display should carry right now. Pure so it can be unit-tested.
     *
     * The CTR race companion owns the second screen whenever it is up; dual-screen yields to it
     * rather than stacking a second Presentation on the same display.
     */
    fun placement(
        mode: Mode,
        hasSecondDisplay: Boolean,
        inGame: Boolean,
        touchEditMode: Boolean,
        companionShowing: Boolean,
        libraryArt: Boolean = false,
        settingsOpen: Boolean = false,
        settingsOnMain: Boolean = false,
    ): Placement = when {
        mode == Mode.OFF || !hasSecondDisplay || companionShowing -> Placement.NONE
        !inGame && settingsOpen -> Placement.SETTINGS_ON_SECOND
        !inGame && !touchEditMode && settingsOnMain -> Placement.HELP_ON_SECOND
        mode == Mode.GAME_MAIN && (inGame || touchEditMode) -> Placement.CONTROLS_ON_SECOND
        mode == Mode.GAME_SECOND && inGame -> Placement.GAME_ON_SECOND
        mode == Mode.GAME_MAIN_ART && inGame -> Placement.ART_ON_SECOND
        mode == Mode.GAME_MAIN_DASH && inGame -> Placement.DASH_ON_SECOND
        !inGame && !touchEditMode && libraryArt -> Placement.LIBRARY_ON_SECOND
        else -> Placement.NONE
    }
}

/** Owns the second-screen [Presentation]; one per Activity, main thread only. */
class DualScreenController(private val activity: ComponentActivity) : DisplayManager.DisplayListener {
    private val displays = activity.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
    private val main = Handler(Looper.getMainLooper())
    private var started = false
    private var closed = false

    private var presentation: Presentation? = null
    private var placement = DualScreen.Placement.NONE
    private var displayId: Int? = null
    private var surfaceHost: FrameLayout? = null
    private var hostedSurface: EmulationSurface? = null

    private var inGame = false
    private var touchEditMode = false
    private var companionShowing = false

    fun start() {
        if (started || closed) return
        started = true
        displays.registerDisplayListener(this, main)
        refresh()
    }

    fun stop() {
        if (!started) return
        started = false
        runCatching { displays.unregisterDisplayListener(this) }
        teardown()
    }

    fun close() {
        if (closed) return
        stop()
        closed = true
    }

    /** Fed from the Activity's composition whenever one of these inputs changes. */
    fun update(inGame: Boolean, touchEditMode: Boolean, companionShowing: Boolean) {
        this.inGame = inGame
        this.touchEditMode = touchEditMode
        this.companionShowing = companionShowing
        // Settings on the second screen belongs to the library; a game starting closes it.
        if (inGame) DualScreen.settingsOnSecondary.value = false
        refresh()
    }

    /**
     * Called by the composition once it has stopped composing the SurfaceView itself (it does
     * that while [DualScreen.gameOnSecondary] is true), so the view is free to move here.
     */
    fun hostSurface(surface: EmulationSurface) {
        val host = surfaceHost
        if (host == null || placement != DualScreen.Placement.GAME_ON_SECOND) return
        if (surface.parent === host) { hostedSurface = surface; return }
        hostedSurface?.let { old -> if (old.parent === host) host.removeView(old) }
        (surface.parent as? ViewGroup)?.removeView(surface)
        host.addView(surface, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        hostedSurface = surface
    }

    fun releaseSurface(surface: EmulationSurface) {
        val host = surfaceHost
        if (host != null && surface.parent === host) host.removeView(surface)
        if (hostedSurface === surface) hostedSurface = null
    }

    private fun activityDisplayId(): Int? = runCatching {
        activity.window?.decorView?.display?.displayId
            ?: if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) activity.display?.displayId
            else @Suppress("DEPRECATION") activity.windowManager.defaultDisplay?.displayId
    }.getOrNull()

    private fun secondDisplay(): Display? = runCatching {
        val own = activityDisplayId() ?: Display.DEFAULT_DISPLAY
        displays.getDisplays(DisplayManager.DISPLAY_CATEGORY_PRESENTATION)
            .firstOrNull { it.displayId != own && it.isValid && it.state != Display.STATE_OFF }
    }.getOrNull()

    private fun refresh() {
        if (!started || closed || activity.isFinishing || activity.isDestroyed) { teardown(); return }
        val display = secondDisplay()
        DualScreen.hasSecondDisplay.value = display != null
        if (display == null) DualScreen.settingsOnSecondary.value = false
        DualScreen.applyDefault(display)
        val wanted = DualScreen.placement(
            DualScreen.mode.value, display != null, inGame, touchEditMode, companionShowing,
            DualScreen.libraryArt.value, DualScreen.settingsOnSecondary.value,
            com.armsx2.ui.settings.SettingsHelp.openOnMain.intValue > 0)
        if (wanted == DualScreen.Placement.NONE || display == null) { teardown(); return }
        val current = presentation
        val sameWindow = current?.isShowing == true && display.displayId == displayId
        if (wanted == placement && sameWindow) return
        // Swap what an open window shows rather than closing it and opening another: between the
        // two the second screen has no window of ours, and the device shows its own placeholder
        // there (the app's logo on the AYN Thor), which flashed on every library/game/settings
        // change. Moving the game's SurfaceView in or out still takes the full rebuild.
        if (sameWindow && current != null && placement != DualScreen.Placement.GAME_ON_SECOND &&
            wanted != DualScreen.Placement.GAME_ON_SECOND
        ) {
            // Only the state moves: the view and its composition stay, so the art layer keeps
            // its image (the library's fan art carries straight into the game).
            DualScreen.secondPlacement.value = wanted
            placement = wanted
            DualScreen.controlsOnSecondary.value = wanted == DualScreen.Placement.CONTROLS_ON_SECOND
            if (wanted == DualScreen.Placement.CONTROLS_ON_SECOND)
                com.armsx2.ui.touch.TouchControls.onMovedToSecondScreen()
            return
        }
        teardown()
        show(display, wanted)
    }

    private fun show(display: Display, wanted: DualScreen.Placement) {
        val host = if (wanted == DualScreen.Placement.GAME_ON_SECOND)
            FrameLayout(activity).apply { setBackgroundColor(Color.BLACK) } else null
        val next = object : Presentation(activity, display) {
            override fun onCreate(savedInstanceState: Bundle?) {
                super.onCreate(savedInstanceState)
                // Keys stay with the Activity; this window only takes touches.
                window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON or
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE)
                @Suppress("DEPRECATION")
                window?.decorView?.systemUiVisibility = View.SYSTEM_UI_FLAG_FULLSCREEN or
                    View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                window?.decorView?.let { attachOwners(it) }
                DualScreen.secondPlacement.value = wanted
                setContentView(host ?: secondScreenView(context))
            }
        }
        next.setOnDismissListener { if (presentation === next) onLost() }
        try {
            next.show()
        } catch (_: RuntimeException) {
            // InvalidDisplayException / BadTokenException: the display left mid-show, or the
            // Activity is going away. Single-screen play simply continues.
            runCatching { next.dismiss() }
            return
        }
        presentation = next
        placement = wanted
        displayId = display.displayId
        surfaceHost = host
        // Flip these only once the window exists: the composition reacts by dropping its own copy.
        when (wanted) {
            DualScreen.Placement.CONTROLS_ON_SECOND -> {
                DualScreen.controlsOnSecondary.value = true
                com.armsx2.ui.touch.TouchControls.onMovedToSecondScreen()
            }
            DualScreen.Placement.LIBRARY_ON_SECOND, DualScreen.Placement.SETTINGS_ON_SECOND,
            DualScreen.Placement.ART_ON_SECOND, DualScreen.Placement.HELP_ON_SECOND,
            DualScreen.Placement.DASH_ON_SECOND -> Unit
            DualScreen.Placement.GAME_ON_SECOND -> {
                DualScreen.gameOnSecondary.value = true
                // A surface with no parent was freed by an earlier teardown that the composition
                // never saw (the flag went false and back to true between frames), so nothing
                // will ask for it again. One still inside AndroidView is handed over by the
                // composition instead.
                MainActivityRuntime.surface.value?.let { if (it.parent == null) hostSurface(it) }
            }
            DualScreen.Placement.NONE -> Unit
        }
    }

    /**
     * The one view of an open second-screen window (any placement but GAME_ON_SECOND). Its content
     * follows [DualScreen.secondPlacement], so changing between library art, a game's art or
     * controls, and Settings never replaces the view. The art layer sits at one call site for the
     * library and for a game, so its image survives a game starting.
     */
    private fun secondScreenView(context: Context): View = composeView(context) {
        val shown = DualScreen.secondPlacement.value
        if (shown == DualScreen.Placement.SETTINGS_ON_SECOND) {
            // The pad drives this Settings through the Activity's key routing, but the
            // window itself is never focused, so the selection outline (which hides in
            // unfocused windows) must be told it is the one being driven.
            val base = androidx.compose.ui.platform.LocalWindowInfo.current
            val driven = androidx.compose.runtime.remember(base) {
                object : androidx.compose.ui.platform.WindowInfo by base {
                    override val isWindowFocused: Boolean get() = true
                }
            }
            CompositionLocalProvider(
                androidx.compose.ui.platform.LocalWindowInfo provides driven,
                com.armsx2.ui.settings.LocalOnSecondScreen provides true,
            ) {
                com.armsx2.ui.settingshub.SettingsScreen(
                    initialCategory = com.armsx2.navigation.SettingsCategory.General,
                    game = null,
                    onBack = { DualScreen.settingsOnSecondary.value = false },
                )
            }
        } else if (shown == DualScreen.Placement.HELP_ON_SECOND) {
            com.armsx2.ui.settings.SettingsHelpPanel()
        } else {
            com.armsx2.ui.DualScreenArt(inGame = shown != DualScreen.Placement.LIBRARY_ON_SECOND)
            if (shown == DualScreen.Placement.CONTROLS_ON_SECOND) {
                // Under the controls, and out of the way while the layout is being edited.
                if (DualScreen.infoPanel.value && !com.armsx2.ui.touch.TouchControls.editMode.value) {
                    com.armsx2.ui.DualScreenInfoPanel()
                }
                com.armsx2.ui.touch.TouchControlsOverlay()
            } else if (shown == DualScreen.Placement.DASH_ON_SECOND) {
                com.armsx2.ui.DualScreenDashboard()
            }
        }
    }

    private fun attachOwners(view: View) {
        view.setViewTreeLifecycleOwner(activity)
        view.setViewTreeViewModelStoreOwner(activity)
        view.setViewTreeSavedStateRegistryOwner(activity)
        view.setViewTreeOnBackPressedDispatcherOwner(activity)
    }

    private fun composeView(context: Context, content: @androidx.compose.runtime.Composable () -> Unit): View =
        ComposeView(context).apply {
            attachOwners(this)
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
            setContent {
                com.armsx2.ui.theme.Armsx2Theme(forceDark = true) {
                    CompositionLocalProvider(
                    LocalLayoutDirection provides LayoutDirection.Ltr,
                    // This window's context is a display context, not the Activity: file pickers and
                    // back handlers in Settings must still reach the Activity's registries.
                    androidx.activity.compose.LocalActivityResultRegistryOwner provides activity,
                    androidx.activity.compose.LocalOnBackPressedDispatcherOwner provides activity,
                ) {
                        Box(Modifier.fillMaxSize().background(androidx.compose.ui.graphics.Color.Black)) {
                            content()
                        }
                    }
                }
            }
        }

    /** The display went away (or Android dismissed the window): hand everything back, then retry. */
    private fun onLost() {
        teardown()
        main.post { refresh() }
    }

    private fun teardown() {
        val p = presentation
        presentation = null
        // Free the SurfaceView BEFORE the composition is told it may compose it again: a view that
        // still has a parent would make AndroidView throw when it re-adds it.
        surfaceHost?.removeAllViews()
        surfaceHost = null
        hostedSurface = null
        placement = DualScreen.Placement.NONE
        displayId = null
        if (p != null) runCatching { p.dismiss() }
        DualScreen.controlsOnSecondary.value = false
        DualScreen.gameOnSecondary.value = false
    }

    override fun onDisplayAdded(displayId: Int) = refresh()

    override fun onDisplayRemoved(displayId: Int) {
        if (displayId == this.displayId) teardown()
        refresh()
    }

    override fun onDisplayChanged(displayId: Int) {
        if (displayId == this.displayId || displayId == activityDisplayId()) refresh()
    }
}
