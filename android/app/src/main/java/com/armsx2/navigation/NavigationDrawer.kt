package com.armsx2.navigation

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.EaseIn
import androidx.compose.animation.core.EaseOut
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.ui.res.painterResource
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import android.content.res.Configuration
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.armsx2.runtime.MainActivityRuntime
import com.armsx2.i18n.I18n
import com.armsx2.i18n.str
import com.armsx2.ui.common.ArmsLogo
import com.armsx2.ui.common.StatusChip
import com.armsx2.ui.settings.controllerFocusable

// Warm gold for the RetroAchievements trophy, matching the old (refresh) UI's
// gold trophy rather than the flat monochrome nav glyphs.
private val TrophyGold = Color(0xFFFFC93C)

// Exit is the only row here that ends your session, so it gets the standard power-red rather
// than the neutral row tint — the same reason the trophy keeps its gold.
private val ExitRed = Color(0xFFE60012)

// Community/project links for the drawer's About section. Plain https on purpose: Android App
// Links hand these to the Discord/GitHub apps when they're installed and fall back to the
// browser when they aren't, so there's no app-specific scheme to special-case.
private const val DiscordUrl = "https://discord.gg/2Tynvwhc4A"
// This app is ARMSX1; ARMSX2 is the PS2 sibling repo.
private const val GithubUrl = "https://github.com/ARMSX2/ARMSX1"
private const val WebsiteUrl = "https://armsx2.net/"

/**
 * Opens an external link, telling the user when nothing on the device can handle it.
 *
 * Deliberately NOT Compose's LocalUriHandler.openUri(): AndroidUriHandler catches
 * ActivityNotFoundException internally and rethrows it as IllegalArgumentException, so a
 * try/catch on the documented type catches nothing and a browser-less device takes an
 * uncaught crash instead of a Toast (the existing AboutScreen links have that hole).
 *
 * Equally deliberate: no resolveActivity()/queryIntentActivities() pre-check. Those ARE subject
 * to Android 11+ package-visibility filtering (we declare no <queries>), so a "can anything
 * handle this?" guard can read null for a link that would in fact open — turning a working row
 * into a silent no-op. startActivity() is NOT filtered, so launch it and catch the real miss.
 */
private fun openExternalUrl(context: Context, url: String) {
    try {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
    } catch (_: ActivityNotFoundException) {
        // Built outside composition, so I18n.get rather than str().
        Toast.makeText(context, I18n.get("about.openFailed"), Toast.LENGTH_LONG).show()
    }
}

private data class DrawerItem(
    val titleKey: String,
    val glyph: String,
    // A nav destination OR an action (onAction). Action rows (e.g. Boot BIOS) run onAction and
    // close the drawer instead of navigating to a screen.
    val destination: AppRoute? = null,
    val iconRes: Int? = null,
    // Null = tint the icon like the row's text. Only the trophy pins a fixed colour.
    val iconTint: Color? = null,
    val onAction: (() -> Unit)? = null,
    // Overlay the live "friends online" count on this row's glyph. Only Friends uses it — the
    // point is to be visible from the drawer without opening the screen.
    val friendsBadge: Boolean = false,
)

@Composable
fun NavigationDrawer(
    visible: Boolean,
    selected: AppRoute,
    onDismiss: () -> Unit,
    onNavigate: (AppRoute) -> Unit,
) {
    BackHandler(enabled = visible, onBack = onDismiss)
    // Drive visibility directly so a Start release does not need another
    // coroutine/recomposition before the menu begins responding.
    Box(Modifier.fillMaxSize()) {
        AnimatedVisibility(
            visible = visible,
            enter = fadeIn(tween(210, easing = EaseOut)),
            exit = fadeOut(tween(250, easing = EaseIn)),
        ) {
            Box(
                Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.54f))
                    .clickable(onClick = onDismiss),
            )
        }
        AnimatedVisibility(
            visible = visible,
            enter = slideInHorizontally(tween(320, easing = EaseOut)) { -it },
            exit = slideOutHorizontally(tween(220, easing = EaseIn)) { -it },
            modifier = Modifier.align(Alignment.CenterStart),
        ) {
            Surface(
                modifier = Modifier
                    .fillMaxHeight()
                    .widthIn(min = 286.dp, max = 340.dp)
                    .fillMaxWidth(0.42f),
                shape = RoundedCornerShape(topEnd = 30.dp, bottomEnd = 30.dp),
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.55f)),
                shadowElevation = 18.dp,
            ) {
                DrawerContent(selected, onNavigate, onDismiss)
            }
        }
    }
}

@Composable
private fun DrawerContent(selected: AppRoute, onNavigate: (AppRoute) -> Unit, onDismiss: () -> Unit) {
    val controllerNav = com.armsx2.ui.settings.SettingsControllerNav
    DisposableEffect(Unit) {
        val previousLayer = controllerNav.activeLayer.value
        controllerNav.activeLayer.value = "drawer"
        controllerNav.clearSelection()
        onDispose {
            controllerNav.activeLayer.value = previousLayer
            controllerNav.clearSelection()
        }
    }
    LaunchedEffect(Unit) {
        var attempts = 0
        while (!controllerNav.selectById("drawer.Home") && attempts++ < 10) {
            withFrameNanos {}
        }
    }
    val scroll = rememberScrollState()
    // The first row brings the whole header back with it. Rows only scroll in with a little room
    // around them, less than the logo and heading above this one need.
    val onFirstRow = controllerNav.isSelected("drawer.Home")
    LaunchedEffect(onFirstRow) {
        if (onFirstRow) {
            // After the row's own scroll has begun, so that this one takes over from it.
            withFrameNanos {}
            scroll.animateScrollTo(0)
        }
    }
    val isLandscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    val context = LocalContext.current
    // Exit moved here from the library overflow menu; it keeps its confirmation, which is the whole
    // point of the row — quitting mid-session without one loses whatever is not saved.
    val exitConfirm = androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }
    if (exitConfirm.value) {
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { exitConfirm.value = false },
            title = { androidx.compose.material3.Text(str("games.exit.title")) },
            text = { androidx.compose.material3.Text(str("games.exit.message")) },
            confirmButton = {
                androidx.compose.material3.TextButton(onClick = {
                    exitConfirm.value = false
                    MainActivityRuntime.exitApp()
                }) { androidx.compose.material3.Text(str("games.toolbar.exit")) }
            },
            dismissButton = {
                androidx.compose.material3.TextButton(onClick = { exitConfirm.value = false }) {
                    androidx.compose.material3.Text(str("action.cancel"))
                }
            },
        )
    }
    // Intuitive glyphs that read as what they do — matching the in-game overlay's emoji-icon style
    // (the old box-drawing characters like ▦ ◉ ⌁ ✦ were unclear per tester feedback).
    val primary = listOf(
        DrawerItem("games.section.library", "🎮", AppRoute.Home),
        DrawerItem("bigPicture.title", "📺", AppRoute.BigPicture),
        // Boot straight into the PlayStation system BIOS with no disc — distinct from "BIOS
        // Location" in Game Manager, which manages the emulator's BIOS files.
        DrawerItem("bios.boot.title", "▶️", onAction = { MainActivityRuntime.startBios(); onDismiss() }),
        DrawerItem("ra.title", "🏆", AppRoute.Achievements, iconRes = com.armsx2.R.drawable.ic_trophy,
            iconTint = TrophyGold),
        // A shortcut straight to Settings > Performance, which also stays in Settings itself.
        DrawerItem("tab.performance", "⚡", AppRoute.Settings(SettingsCategory.Performance)),
        DrawerItem("action.settings", "⚙️", AppRoute.Settings()),
    )
    val managers = listOf(
        // Re-enter the setup wizard (BIOS and game folders). It lived only at the top of
        // Settings > App, so it was hard to find; ARMSX2/ARMSX3 put it here, first in the managers,
        // because it answers "where are my files". BIOS, saves and memory cards stay grouped
        // under Game Manager below rather than being repeated here.
        DrawerItem("games.overflow.setup", "📂", onAction = { MainActivityRuntime.reopenSetup(); onDismiss() }),
        DrawerItem("tab.controls", "🕹️", AppRoute.ControllerManager),
        DrawerItem("cheats.title", "🪄", AppRoute.PatchManager),
        DrawerItem("tab.gameManager", "🗂️", AppRoute.GameManager),
    )
    // Link-out rows: they reuse the existing onAction path (like Boot BIOS) rather than a
    // destination, so they leave the drawer via startActivity and close it behind them.
    val about = listOf(
        DrawerItem("about.discord", "💬", iconRes = com.armsx2.R.drawable.ic_discord,
            onAction = { openExternalUrl(context, DiscordUrl); onDismiss() }),
        DrawerItem("about.github", "🐙", iconRes = com.armsx2.R.drawable.ic_github,
            onAction = { openExternalUrl(context, GithubUrl); onDismiss() }),
        DrawerItem("about.website", "🌐", onAction = { openExternalUrl(context, WebsiteUrl); onDismiss() }),
        DrawerItem("friends.title", "👥", AppRoute.Friends, friendsBadge = true),
        DrawerItem("manual.title", "📖", AppRoute.Manual),
        // About left the settings tab strip: it is a read-only page, not a setting, and it sat in
        // the tab row costing a slot on every settings visit.
        DrawerItem("about.title", "ℹ️", AppRoute.About),
    )
    // Exit gets its own trailing section. It was briefly filed under ABOUT, next to the Discord and
    // GitHub links, where nobody would think to look for "quit".
    val session = listOf(
        DrawerItem("games.toolbar.exit", "⏻", iconRes = com.armsx2.R.drawable.ic_power,
            iconTint = ExitRed, onAction = { exitConfirm.value = true }),
    )

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(scroll)
            .windowInsetsPadding(
                WindowInsets.safeDrawing.only(
                    if (isLandscape) WindowInsetsSides.Bottom else WindowInsetsSides.Vertical,
                ),
            )
            .padding(horizontal = 8.dp, vertical = 16.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            ArmsLogo(Modifier.weight(1f))
            StatusChip(if (MainActivityRuntime.nativeReady.value) str("backend.driver.active") else str("memcard.status.coreStarting"))
        }
        Spacer(Modifier.height(20.dp))
        DrawerSection(str("games.section.library"), primary, selected, onNavigate, focusFirst = true)
        Spacer(Modifier.height(14.dp))
        HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.45f))
        Spacer(Modifier.height(14.dp))
        DrawerSection(str("ra.options.header"), managers, selected, onNavigate)
        Spacer(Modifier.height(14.dp))
        HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.45f))
        Spacer(Modifier.height(14.dp))
        DrawerSection(str("about.section.header"), about, selected, onNavigate)
        Spacer(Modifier.height(14.dp))
        HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.45f))
        Spacer(Modifier.height(14.dp))
        DrawerSection(str("games.section.app"), session, selected, onNavigate)
    }
}

@Composable
private fun DrawerSection(
    title: String,
    items: List<DrawerItem>,
    selected: AppRoute,
    onNavigate: (AppRoute) -> Unit,
    focusFirst: Boolean = false,
) {
    Text(
        title.uppercase(),
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        letterSpacing = 1.2.sp,
        modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
    )
    items.forEachIndexed { index, item ->
        DrawerRow(
            controllerId = drawerControllerId(item),
            title = str(item.titleKey),
            glyph = item.glyph,
            iconRes = item.iconRes,
            iconTint = item.iconTint,
            friendsBadge = item.friendsBadge,
            selected = item.destination != null && sameDestination(selected, item.destination),
            onClick = { item.onAction?.invoke() ?: item.destination?.let(onNavigate) },
        )
    }
}

@Composable
private fun DrawerRow(
    controllerId: String,
    title: String,
    glyph: String,
    iconRes: Int? = null,
    // Null tints the icon like the row's text. Only the trophy wants a fixed brand colour;
    // the About rows' marks must follow the row so they don't render gold.
    iconTint: Color? = null,
    friendsBadge: Boolean = false,
    selected: Boolean,
    onClick: () -> Unit,
) {
    // The fill moves with the pad's outline, as on the settings tiles; with nothing highlighted
    // (touch) it marks the screen that is open.
    val nav = com.armsx2.ui.settings.SettingsControllerNav
    val filled = if (nav.hasSelection()) nav.isSelected(controllerId) else selected
    val contentColor = when {
        filled -> MaterialTheme.colorScheme.onPrimaryContainer
        else -> MaterialTheme.colorScheme.onSurface
    }
    Surface(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)
            .controllerFocusable(controllerId, RoundedCornerShape(18.dp), onConfirm = onClick, layer = "drawer"),
        shape = RoundedCornerShape(18.dp),
        color = if (filled) MaterialTheme.colorScheme.primaryContainer else Color.Transparent,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (iconRes != null) {
                Box(Modifier.width(32.dp), contentAlignment = Alignment.Center) {
                    Icon(painterResource(iconRes), contentDescription = null, tint = iconTint ?: contentColor, modifier = Modifier.size(24.dp))
                }
            } else if (friendsBadge) {
                Box(Modifier.width(32.dp)) {
                    Text(glyph, color = contentColor, fontSize = 22.sp, fontWeight = FontWeight.Bold)
                    com.armsx2.ui.friends.FriendsCountBadge(
                        Modifier.align(Alignment.TopEnd).offset(x = 4.dp, y = (-6).dp),
                    )
                }
            } else {
                Text(glyph, color = contentColor, fontSize = 22.sp, fontWeight = FontWeight.Bold, modifier = Modifier.width(32.dp))
            }
            Text(title, color = contentColor, style = MaterialTheme.typography.titleMedium)
        }
    }
}

/**
 * The row's controller-focus id, unique per row. Named after the screen it opens, but Performance
 * and Settings both open Settings: sharing "drawer.Settings" made the pad treat them as one item,
 * lighting both and confirming Settings, so a Settings row opened on another tab adds that tab.
 */
private fun drawerControllerId(item: DrawerItem): String {
    val destination = item.destination ?: return "drawer.${item.titleKey}"
    val name = destination::class.simpleName
    return if (destination is AppRoute.Settings && destination.category != SettingsCategory.General) {
        "drawer.$name.${destination.category.name}"
    } else {
        "drawer.$name"
    }
}

private fun sameDestination(current: AppRoute, target: AppRoute): Boolean = when (target) {
    AppRoute.Home -> current is AppRoute.Home
    AppRoute.BigPicture -> current is AppRoute.BigPicture
    // Performance and Settings both open Settings; light the one whose tab it was opened on.
    is AppRoute.Settings -> current is AppRoute.Settings &&
        (current.category == SettingsCategory.Performance) == (target.category == SettingsCategory.Performance)
    is AppRoute.BiosManager -> current is AppRoute.BiosManager
    AppRoute.MemoryCardManager -> current is AppRoute.MemoryCardManager
    AppRoute.SaveManager -> current is AppRoute.SaveManager
    AppRoute.GameManager -> current is AppRoute.GameManager ||
        current is AppRoute.MemoryCardManager || current is AppRoute.SaveManager ||
        (current is AppRoute.BiosManager && current.game == null)
    AppRoute.ControllerManager -> current is AppRoute.ControllerManager
    AppRoute.PatchManager -> current is AppRoute.PatchManager
    AppRoute.Achievements -> current is AppRoute.Achievements
    AppRoute.Language -> current is AppRoute.Language
    AppRoute.Friends -> current is AppRoute.Friends
    AppRoute.About -> current is AppRoute.About
    AppRoute.Manual -> current is AppRoute.Manual
}
