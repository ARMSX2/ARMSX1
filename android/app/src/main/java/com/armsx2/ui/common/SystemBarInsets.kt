package com.armsx2.ui.common

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.union
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf

/**
 * Whether this window keeps the system bars hidden.
 *
 * Android still shows them for a moment when the user swipes out to another app, or opens a sheet,
 * and reports them as insets while it does. Following those moves the whole page down and back up,
 * so a window that hides its bars lays out as if they never appear.
 */
internal val LocalSystemBarsHidden = staticCompositionLocalOf { false }

/** In split screen or a floating window Android decides about the bars, so their insets count. */
internal fun systemBarsStayHidden(showSystemBars: Boolean, multiWindow: Boolean): Boolean =
    !showSystemBars && !multiWindow

@Composable
internal fun pageStatusBars(): WindowInsets =
    if (LocalSystemBarsHidden.current) WindowInsets(0) else WindowInsets.statusBars

@Composable
internal fun pageNavigationBars(): WindowInsets =
    if (LocalSystemBarsHidden.current) WindowInsets(0) else WindowInsets.navigationBars

@Composable
internal fun pageSafeDrawing(): WindowInsets =
    if (LocalSystemBarsHidden.current) WindowInsets.displayCutout.union(WindowInsets.ime) else WindowInsets.safeDrawing
