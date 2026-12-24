package com.armsx2.runtime

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.hardware.display.DisplayManager
import android.os.Build
import android.view.Display
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.Window
import android.view.WindowManager
import com.armsx2.config.ConfigStore
import kr.co.iefriends.pcsx2.NativeApp
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs
import kotlin.math.roundToInt

class EmulationSurface(context: Context) :
    SurfaceView(context),
    SurfaceHolder.Callback,
    DisplayManager.DisplayListener {
    val ownerToken: Long = nextOwnerToken.getAndIncrement()
    private val initialSurfaceReady = CountDownLatch(1)
    private var viewWidth = 0
    private var viewHeight = 0
    private var gameActive = false
    private var lastRequestedFrameRate = Float.NaN
    private var pinnedModeId = 0
    private val displayManager =
        context.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
    private val frameRateMonitor = object : Runnable {
        override fun run() {
            if (!gameActive || !isAttachedToWindow) return
            applyFrameRatePreference()
            // The VM's nominal rate becomes available after the Surface. Keep this
            // cheap poll alive so PAL/NTSC changes and disc swaps are picked up too.
            postDelayed(this, FRAME_RATE_MONITOR_MS)
        }
    }

    init {
        holder.addCallback(this)
        isFocusable = true
        isFocusableInTouchMode = true
        defaultFocusHighlightEnabled = false
        keepScreenOn = true
    }

    private fun hostWindow(): Window? {
        var current: Context? = context
        while (current is ContextWrapper) {
            if (current is Activity) return current.window
            current = current.baseContext
        }
        return null
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        hostWindow()?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        displayManager.registerDisplayListener(this, null)
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(frameRateMonitor)
        clearFrameRatePreference()
        displayManager.unregisterDisplayListener(this)
        hostWindow()?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        super.onDetachedFromWindow()
    }

    override fun surfaceCreated(holder: SurfaceHolder) {
        requestFocus()
        NativeApp.onNativeSurfaceCreated(ownerToken)
    }

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
        reportActualDisplayRefreshRate()
        applyFrameRatePreference()
        pushDisplayCutoutInset(width, height)
        NativeApp.onNativeSurfaceChanged(holder.surface, width, height, ownerToken)
        initialSurfaceReady.countDown()
    }

    /**
     * Tell the GS how much room a punch-hole/notch camera needs at the top.
     *
     * Portrait top-aligns the render so the bottom is free for touch controls, which put the image
     * directly under the camera — it sat on the game, reported by Isshin. Sent from here because
     * this is the one place that runs on creation AND on every rotation and resize, and the value
     * has to be in the same surface pixels the renderer works in.
     *
     * Landscape sends 0: the cutout is then on a side, and shifting vertically would not help.
     */
    private fun pushDisplayCutoutInset(width: Int, height: Int) {
        val inset = if (height > width && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            runCatching { rootWindowInsets?.displayCutout?.safeInsetTop ?: 0 }.getOrDefault(0)
        } else {
            0
        }
        runCatching { NativeApp.setPortraitRenderTopInset(inset) }
    }

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        lastRequestedFrameRate = Float.NaN
        // ★ onNativeSurfaceDestroyed(), NOT onNativeSurfaceChanged(null, 0, 0). Both null s_window,
        // but the latter gates its MTGS::UpdateDisplayWindow() repost on `width > 0 && height > 0`
        // — false here — so the GS thread was NEVER told the surface died. It could then sit in
        // vkAcquireNextImageKHR with a UINT64_MAX timeout on a swapchain whose window is no longer
        // composited, and because every Java->GS route is marshalled through the CPU thread, the
        // only code that could rebuild the swapchain was queued behind the CPU thread that the GS
        // thread was blocking. Nothing times out — that is the "sometimes it never unpauses" case.
        // The correct entry point existed and was fully implemented; it just had no caller.
        NativeApp.onNativeSurfaceDestroyed(ownerToken)
    }

    /** Wait off the UI thread until this view has published its first real Surface. */
    fun awaitInitialSurface(timeoutMs: Long): Boolean =
        initialSurfaceReady.await(timeoutMs, TimeUnit.MILLISECONDS)

    override fun onDisplayAdded(displayId: Int) = Unit

    override fun onDisplayRemoved(displayId: Int) = Unit

    override fun onDisplayChanged(displayId: Int) {
        if (displayId != currentDisplay()?.displayId) return
        reportActualDisplayRefreshRate()
    }

    /**
     * Called from the Activity's VM-state effect. The high-refresh vote only
     * exists during gameplay; menus and the library remain under Android's
     * normal power-saving policy.
     */
    fun setGameActive(active: Boolean) {
        if (gameActive == active) {
            if (active) applyFrameRatePreference()
            return
        }
        gameActive = active
        removeCallbacks(frameRateMonitor)
        if (active) {
            applyFrameRatePreference()
            postDelayed(frameRateMonitor, FRAME_RATE_RETRY_MS)
        } else {
            clearFrameRatePreference()
        }
    }

    /**
     * Low Latency Mode asks Android 11+ for a high-refresh mode which is an
     * integer multiple of the emulated game's nominal rate. Thus ~60 fps picks
     * 120 Hz and PAL 50 fps prefers 100 Hz, while a 90 Hz-only panel falls back
     * to its ~60 Hz mode instead of introducing 3:2 cadence.
     */
    fun applyFrameRatePreference() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R ||
            !gameActive ||
            !holder.surface.isValid ||
            (!lowLatencyEnabled() && displayRefreshPreference() == 0 && presentationMultiple() == 1 &&
                !frameGenerationEnabled())
        ) {
            clearFrameRatePreference()
            return
        }

        val nominalRate = runCatching { NativeApp.getNominalFrameRate() }
            .getOrDefault(0f)
            .takeIf { it in MIN_GAME_RATE..MAX_GAME_RATE }
            ?: DEFAULT_GAME_RATE
        val requestedRate = preferredDisplayRefreshRate(nominalRate)
        if (requestedRate.isFinite() && requestedRate > 0f) pinDisplayMode(requestedRate)
        if (!requestedRate.isFinite() || requestedRate <= 0f ||
            abs(requestedRate - lastRequestedFrameRate) < RATE_EPSILON
        ) return

        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                holder.surface.setFrameRate(
                    requestedRate,
                    Surface.FRAME_RATE_COMPATIBILITY_DEFAULT,
                    Surface.CHANGE_FRAME_RATE_ALWAYS,
                )
            } else {
                @Suppress("DEPRECATION")
                holder.surface.setFrameRate(
                    requestedRate,
                    Surface.FRAME_RATE_COMPATIBILITY_DEFAULT,
                )
            }
            lastRequestedFrameRate = requestedRate
        }
    }

    /**
     * The Surface vote above is only a hint, and the AYN Thor (Snapdragon 8 Gen 2, Android 13) drops back to
     * 60 Hz within half a second of switching to 120 while the game still draws 60 times a second. A window
     * preferred mode is a DisplayManager vote instead, so the panel stays at the mode we chose; frame
     * generation and the presentation multiplier then fill every refresh themselves.
     */
    private fun pinDisplayMode(rate: Float) {
        val window = hostWindow() ?: return
        val display = currentDisplay() ?: return
        // In dual-screen play this view can sit in a Presentation on the other panel; the Activity's
        // window preference would then move the wrong screen.
        if (window.decorView.display?.displayId != display.displayId) return
        val current = display.mode
        val mode = display.supportedModes.firstOrNull {
            it.physicalWidth == current.physicalWidth &&
                it.physicalHeight == current.physicalHeight &&
                abs(it.refreshRate - rate) < 1f
        } ?: return
        if (mode.modeId == pinnedModeId) return
        runCatching {
            val attributes = window.attributes
            attributes.preferredDisplayModeId = mode.modeId
            window.attributes = attributes
            pinnedModeId = mode.modeId
        }
    }

    private fun unpinDisplayMode() {
        if (pinnedModeId == 0) return
        pinnedModeId = 0
        val window = hostWindow() ?: return
        runCatching {
            val attributes = window.attributes
            attributes.preferredDisplayModeId = 0
            window.attributes = attributes
        }
    }

    private fun clearFrameRatePreference() {
        unpinDisplayMode()
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R ||
            !holder.surface.isValid ||
            lastRequestedFrameRate.isNaN()
        ) return
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                holder.surface.setFrameRate(
                    0f,
                    Surface.FRAME_RATE_COMPATIBILITY_DEFAULT,
                    Surface.CHANGE_FRAME_RATE_ONLY_IF_SEAMLESS,
                )
            } else {
                @Suppress("DEPRECATION")
                holder.surface.setFrameRate(0f, Surface.FRAME_RATE_COMPATIBILITY_DEFAULT)
            }
        }
        lastRequestedFrameRate = Float.NaN
    }

    private fun displayRefreshPreference(): Int = runCatching {
        val settingsKey = MainActivityRuntime.currentGame.value?.settingsKey
            ?: NativeApp.getGameSerial().takeIf { it.isNotBlank() }
        ConfigStore.resolveForGame(settingsKey).displayRefreshRate
    }.getOrDefault(0)

    private fun presentationMultiple(): Int = runCatching {
        val s = com.armsx2.config.Ps1SettingsStore.active(context)
        if (s.framePresentation == "off") 1 else s.presentationMultiplier.coerceIn(2, 4)
    }.getOrDefault(1)

    // Frame generation fills a 120 Hz refresh too, so it asks for the highest whole multiple like Low Latency Mode.
    private fun frameGenerationEnabled(): Boolean = runCatching {
        com.armsx2.config.Ps1SettingsStore.active(context).frameGeneration
    }.getOrDefault(false)

    /** The chosen multiplier while frame generation is on; 0 = no limit, also when Low Latency Mode wants the top rate. */
    private fun frameGenerationMultiplier(): Int = runCatching {
        val s = com.armsx2.config.Ps1SettingsStore.active(context)
        if (s.frameGeneration && !lowLatencyEnabled()) s.frameGenerationMultiplier else 0
    }.getOrDefault(0)

    private fun lowLatencyEnabled(): Boolean = runCatching {
        val settingsKey = MainActivityRuntime.currentGame.value?.settingsKey
            ?: NativeApp.getGameSerial().takeIf { it.isNotBlank() }
        ConfigStore.resolveForGame(settingsKey)
            .vsyncQueueSize == 0
    }.getOrDefault(false)

    private fun preferredDisplayRefreshRate(nominalRate: Float): Float {
        val current = currentDisplay() ?: return 0f
        val rates = current.supportedModes
            .asSequence()
            // Avoid a refresh vote which also asks Android to change resolution.
            .filter {
                it.physicalWidth == current.mode.physicalWidth &&
                    it.physicalHeight == current.mode.physicalHeight
            }
            .map { it.refreshRate }
            .filter { it > 0f }
            .distinct()
            .toList()
        if (rates.isEmpty()) return current.refreshRate

        val multiple = presentationMultiple()
        if (multiple > 1) {
            return rates.minByOrNull { abs(it - nominalRate * multiple) }
                ?.takeIf { abs(it - nominalRate * multiple) <= RATE_MATCH_TOLERANCE_HZ }
                ?: current.refreshRate
        }

        val explicit = displayRefreshPreference()
        if (explicit != 0) {
            rates.minByOrNull { abs(it - explicit) }
                ?.takeIf { abs(it - explicit) < 1f }
                ?.let { return it }
            // Unsupported 120 Hz requests fall back to the nearest 60 Hz mode.
            return rates.minByOrNull { abs(it - 60f) } ?: current.refreshRate
        }

        val integerMultiples = rates.filter { rate ->
            val multiple = (rate / nominalRate).roundToInt()
            multiple >= 2 && abs(rate - nominalRate * multiple) <= RATE_MATCH_TOLERANCE_HZ
        }
        // A frame generation multiplier never needs more refreshes per field than itself.
        val limit = frameGenerationMultiplier()
        val preferred = if (limit == 0) integerMultiples else integerMultiples
            .filter { (it / nominalRate).roundToInt() <= limit }
            .ifEmpty { listOfNotNull(integerMultiples.minOrNull()) }
        preferred.maxOrNull()?.let { return it }

        // No clean high-refresh multiple (for example 60 fps on a 90 Hz-only
        // panel): preserve even pacing by choosing the closest native-rate mode.
        return rates.minBy { abs(it - nominalRate) }
    }

    private fun reportActualDisplayRefreshRate() {
        NativeApp.setDisplayRefreshRate(currentDisplayRefreshHz())
    }

    override fun onSizeChanged(width: Int, height: Int, oldWidth: Int, oldHeight: Int) {
        super.onSizeChanged(width, height, oldWidth, oldHeight)
        viewWidth = width
        viewHeight = height
        applyOutputScale()
    }

    fun applyOutputScale() {
        if (viewWidth <= 0 || viewHeight <= 0) return
        // Scoped, not a raw pref: both of these are per-game overridable, so resolve the
        // effective Settings for whatever is running. Reading prefs here would ignore a
        // per-game value (and writing them there was the bug that made a Game-scope
        // change also move Global).
        //
        // Resolved from ConfigStore rather than InGameOverlay.settingsState on purpose:
        // that state is only populated when the overlay OPENS, so at game-boot layout it
        // still holds the previous game's (or global) values and the new game's override
        // would not apply until you opened the menu.
        val effective = runCatching {
            com.armsx2.config.ConfigStore.resolveForGame(MainActivityRuntime.currentGame.value?.settingsKey)
        }.getOrElse { com.armsx2.ui.InGameOverlay.settingsState.value }
        val multiplier = effective.hwScaler

        // Base output resolution: an explicit "WxH" override when set (fixes wrong panel detection,
        // e.g. a 1920x1080 panel mis-reported as 1920x1200 which squishes 16:9 games — issue #398),
        // otherwise the SurfaceView's laid-out size.
        val override = parseResOverride(effective.screenResOverride)
        val baseW = override?.first ?: viewWidth
        val baseH = override?.second ?: viewHeight

        // hwScaler (if > 0) downscales the short side to a multiple of the console's NATIVE
        // vertical resolution for weak GPUs, applied to whatever base we picked above.
        //
        // 240, not the 448 this arrived with. That constant is the PlayStation 2's native height
        // and came over with the lifted UI; on a PS1 whose native frame is 240 lines it made
        // "1× native" mean 448 — nearly 2× — so the lowest setting still asked the GPU for almost
        // twice the pixels the option claimed, and the whole control was compressed into a range
        // that never reached native at all.
        val shortSide = minOf(baseW, baseH)
        val targetShortSide = if (multiplier > 0) PS1_NATIVE_HEIGHT * multiplier else shortSide
        val scale = if (targetShortSide in 1 until shortSide) targetShortSide.toFloat() / shortSide else 1f

        // With no override and no downscale, let the surface track the layout (native panel size) —
        // the original behavior. Otherwise pin an explicit buffer size and let the compositor scale.
        if (override == null && scale == 1f) {
            holder.setSizeFromLayout()
            return
        }
        holder.setFixedSize(
            (baseW * scale).toInt().coerceAtLeast(1),
            (baseH * scale).toInt().coerceAtLeast(1),
        )
    }

    /** Parse a "WIDTHxHEIGHT" override pref (e.g. "1920x1080") to a size, or null for "auto"/unset/bad. */
    private fun parseResOverride(value: String?): Pair<Int, Int>? {
        if (value.isNullOrBlank() || value == "auto") return null
        val m = Regex("^\\s*(\\d{2,5})\\s*[xX]\\s*(\\d{2,5})\\s*$").find(value) ?: return null
        val w = m.groupValues[1].toIntOrNull() ?: return null
        val h = m.groupValues[2].toIntOrNull() ?: return null
        return if (w in 64..8192 && h in 64..8192) Pair(w, h) else null
    }

    // The attached window's display first: in dual-screen play this view can sit in a
    // Presentation on another panel than the Activity's, and the refresh vote is for that panel.
    private fun currentDisplay(): Display? =
        display ?: if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) context.display else null

    private fun currentDisplayRefreshHz(): Float =
        runCatching { currentDisplay()?.refreshRate ?: 0f }.getOrDefault(0f)

    private companion object {
        val nextOwnerToken = AtomicLong(1L)
        /** PlayStation native frame height. The HW-scaler steps are multiples of this. */
        const val PS1_NATIVE_HEIGHT = 240
        const val DEFAULT_GAME_RATE = 59.94f
        const val MIN_GAME_RATE = 20f
        const val MAX_GAME_RATE = 125f
        const val RATE_EPSILON = 0.05f
        const val RATE_MATCH_TOLERANCE_HZ = 0.6f
        const val FRAME_RATE_RETRY_MS = 500L
        const val FRAME_RATE_MONITOR_MS = 5_000L
    }
}
