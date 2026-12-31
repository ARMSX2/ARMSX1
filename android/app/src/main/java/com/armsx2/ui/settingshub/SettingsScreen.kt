package com.armsx2.ui.settingshub

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.key
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.launch
import com.armsx2.GameInfo
import com.armsx2.i18n.str
import com.armsx2.navigation.SettingsCategory
import com.armsx2.ui.common.ArmsBackdrop
import com.armsx2.ui.common.ArmsTopBar
import com.armsx2.ui.common.GlassPanel
import com.armsx2.ui.common.RoundAction
import com.armsx2.ui.common.SectionTitle
import com.armsx2.ui.settings.controllerFocusable
import com.armsx2.ui.settings.AppTab
import com.armsx2.ui.settings.HotkeysTab
import com.armsx2.ui.settings.OverlayTab
import com.armsx2.ui.settings.PadTab
import com.armsx2.ui.settings.Ps1AdvancedTab
import com.armsx2.ui.settings.Ps1AudioTab
import com.armsx2.ui.settings.Ps1BiosTab
import com.armsx2.ui.settings.Ps1LibraryTab
import com.armsx2.ui.settings.Ps1VideoTab
import com.armsx2.ui.settings.SegmentedRow
import com.armsx2.ui.settings.LocalSettingsScrollState

/**
 * Tabs are still keyed by the [SettingsCategory] enum (it lives in `navigation/`, which this port
 * does not own), so a few of the enum names no longer describe what the tab shows: the PS1 core has
 * no audio or network settings, and those two slots now host BIOS and Library. The user-facing name
 * comes from [categoryTitle], never from the enum, so the mismatch is internal only.
 */
private data class SettingsSection(val category: SettingsCategory, val glyph: String)

/**
 * Lets L1/R1 flick between settings tabs, the way the old Refresh UI did.
 *
 * The callback is registered by [SettingsScreen] while it is composed and cleared on dispose,
 * so in-game shoulder presses still reach the pad untouched. It lives here rather than in
 * Compose focus handling because a shoulder button never reaches a Composable — the overlay
 * nav in MainActivityRuntime.dispatchKeyEvent consumes gamepad keys first, which is the same
 * reason hotkey and pad-bind capture are handled there.
 */
object SettingsCategoryNav {
    /** -1 = previous tab, +1 = next. Null whenever the settings screen isn't showing. */
    @Volatile
    var cycle: ((Int) -> Unit)? = null
    var reorderKey: ((Int, Boolean) -> Boolean)? = null
    var reorderMove: ((Int) -> Boolean)? = null
    /** Big Picture's tile grid moving a picked-up tile, given (dx, dy); true when it took the press. */
    var reorderGridMove: ((Int, Int) -> Boolean)? = null
    /**
     * D-pad handling for the vertical tab list (wide screens), given (dx, dy); true when it took the
     * press. Null when the tabs are a horizontal strip, where the plain spatial nav already works.
     */
    var railMove: ((Int, Int) -> Boolean)? = null
    /** A direction is being held (D-pad, stick or key), so the tab list is still travelling. */
    @Volatile
    var navHeld: Boolean = false
    /**
     * Big Picture's full-page settings: Back on a category's page returns to the category menu
     * rather than leaving Settings. True when it took the Back; null when no page is open.
     */
    var pageBack: (() -> Boolean)? = null
}

/** Behind Settings opened from Big Picture: the current look's sky and moving background. */
private val BigPictureBackground: @Composable BoxScope.() -> Unit = { com.armsx2.ui.bigpicture.BigPictureBackdrop() }

/** From this width the tabs are a vertical list down the left instead of a strip along the top. */
private val SettingsRailMinWidth = 600.dp
private val SettingsRailWidth = 240.dp
/** How long the highlight must rest on a tab in the list before that tab opens. */
private const val RAIL_SETTLE_MS = 180L

private object SettingsTabOrder {
    private const val KEY_CUSTOMISATION_MIGRATED = "ui.settingsTabOrder.customisationAboveVideo.migrated"
    val order = mutableStateOf(settingsSections().map { it.category })
    private var loaded = false
    fun load(context: android.content.Context) {
        if (loaded) return
        val defaults = settingsSections().map { it.category }
        val prefs = context.getSharedPreferences("ARMSX2", 0)
        val stored = prefs.getString("ui.settingsTabOrder", "").orEmpty().split(',')
            .mapNotNull { name -> defaults.find { it.name == name } }.distinct()
        // A tab missing from a saved order (new, or renamed: Skins became Customisation) goes in
        // its default place, ahead of the next default tab the order has, not at the very end.
        val merged = stored.toMutableList()
        for ((index, category) in defaults.withIndex()) {
            if (category in merged) continue
            val next = defaults.drop(index + 1).firstOrNull { it in merged }
            if (next == null) merged.add(category) else merged.add(merged.indexOf(next), category)
        }
        // Once: Customisation moves up to sit just above Video, even in a saved order.
        if (!prefs.getBoolean(KEY_CUSTOMISATION_MIGRATED, false)) {
            merged.remove(SettingsCategory.Customisation)
            val video = merged.indexOf(SettingsCategory.Graphics)
            merged.add(if (video < 0) merged.size else video, SettingsCategory.Customisation)
            prefs.edit().putBoolean(KEY_CUSTOMISATION_MIGRATED, true)
                .apply { if (stored.isNotEmpty()) putString("ui.settingsTabOrder", merged.joinToString(",") { it.name }) }
                .apply()
        }
        order.value = merged
        loaded = true
    }
    fun move(category: SettingsCategory, target: SettingsCategory) {
        val current = order.value
        val from = current.indexOf(category)
        val to = current.indexOf(target)
        if (from < 0 || to < 0 || from == to) return
        val next = current.toMutableList()
        next.remove(category)
        val targetIndex = next.indexOf(target)
        next.add(targetIndex + if (from < to) 1 else 0, category)
        order.value = next
    }
    fun save(context: android.content.Context) {
        context.getSharedPreferences("ARMSX2", 0).edit()
            .putString("ui.settingsTabOrder", order.value.joinToString(",") { it.name }).apply()
    }
}

/** Retains the settings page's scroll offset across close/reopen. The selected category already
 *  persists in the view-model, so restoring this one offset returns you to where you were (esp.
 *  useful in long lists like Fixes) instead of snapping to the top every time. */
private object SettingsScrollMemory {
    var lastOffset = 0
    /** The row the pad had highlighted, so a controller comes back on that row rather than on the
     *  tab strip (whose first Down would scroll the page back to the top of the tab). */
    var lastControl: String? = null
    var lastControlCategory: SettingsCategory? = null
}

@Composable
fun SettingsScreen(
    initialCategory: SettingsCategory,
    game: GameInfo?,
    onBack: () -> Unit,
    onOpenAbout: () -> Unit = {},
    /**
     * Big Picture's layout: a full-screen menu of category tiles, each opening as a full-width page
     * (Back returns to the menu), instead of the tab list down the side.
     */
    pages: Boolean = false,
    viewModel: SettingsViewModel = viewModel(),
) {
    // Big Picture pages: whether a category's page is open (else the category menu shows). Opened
    // for a particular page (the Themes hotkey), it starts on that page; plain Settings starts on
    // the menu.
    var pageOpen by remember { mutableStateOf(initialCategory != SettingsCategory.General) }
    // Effective settings scope. Starts on the scope we were opened for (per-game when a game was
    // passed, else global). A running game — even when opened from the global entry — becomes the
    // per-game target so the top toggle can switch between Global and that game. Switching just
    // re-load()s the ViewModel, which re-hydrates settingsState/scope/serial together (no bleed).
    val scopeContext = game ?: com.armsx2.runtime.MainActivityRuntime.currentGame.value
    var scopeGame by remember(game?.uri) { mutableStateOf(game) }
    // Launch the game whose per-game settings are on screen (the "Play" action in the top bar).
    // Return home first so the settings route isn't left on the back stack behind the game. Home
    // is Big Picture while that is in use; going to the library here switched it off.
    val playScoped: (com.armsx2.GameInfo) -> Unit = { g ->
        com.armsx2.navigation.UiNavigator.home()
        // Match the working library cover-tap launch: a file:// game must be passed as a
        // bare filesystem path, not "file:///…", or the native boot rejects the path and
        // kicks straight back to the library (the flash-then-library symptom). Same
        // conversion HomeViewModel.launch / HomeShortcuts use.
        val launchPath = if (g.uri.scheme == "file") g.uri.path ?: g.uri.toString() else g.uri.toString()
        com.armsx2.runtime.MainActivityRuntime.launchGame(launchPath, g)
    }
    var showReset by remember { mutableStateOf(false) }
    // Settings-search "jump to control": holds the resolved label of the target row while the
    // freshly-switched tab composes + lays out, then selects it (highlight + scroll into view).
    var pendingJump by remember { mutableStateOf<String?>(null) }
    val openSearch = {
        SettingsSearch.open { category, label ->
            viewModel.selectCategory(category)
            if (pages) pageOpen = true
            pendingJump = label
        }
    }
    val screenScroll = rememberScrollState(initial = SettingsScrollMemory.lastOffset)
    androidx.compose.runtime.DisposableEffect(Unit) {
        onDispose {
            SettingsScrollMemory.lastOffset = screenScroll.value
            SettingsScrollMemory.lastControl = com.armsx2.ui.settings.SettingsControllerNav.currentSelectedId()
                ?.takeUnless { it.startsWith("settings.chip.") || it.startsWith("settings.action.") }
            SettingsScrollMemory.lastControlCategory = viewModel.uiState.value.category
        }
    }
    LaunchedEffect(initialCategory, game?.uri) { viewModel.load(initialCategory, game) }
    // When the controller focus returns to the category-chip row (the top-most
    // navigable element), snap the whole page back to the top so the title bar +
    // chips are fully visible — per-row bringIntoView otherwise leaves the header
    // scrolled off after diving deep into a tab and coming back up.
    // Skip the FIRST run. A LaunchedEffect also fires on initial composition, and on open the
    // selected item IS the chip row, so this snapped straight back to the top and threw away the
    // offset SettingsScrollMemory had just restored: "settings do not remember where I was". Only
    // an actual selection CHANGE, once the screen is up, should pull the header back into view.
    // Same fix as ARMSX3's.
    // Big Picture's category menu scrolls on its own (the pages use screenScroll).
    val menuScroll = rememberScrollState()
    // Up onto the top bar, or Up / Down with nothing further that way, takes the page all the way
    // to that end, past the heading above the first control or the space below the last one.
    // Each bump is a count; the first run only takes the starting value.
    val pageScroll = if (pages && !pageOpen) menuScroll else screenScroll
    val controllerNav = com.armsx2.ui.settings.SettingsControllerNav
    val topBump = controllerNav.topBump.intValue
    val bottomBump = controllerNav.bottomBump.intValue
    val bumpStart = remember { intArrayOf(topBump, bottomBump) }
    val onTopBar = controllerNav.currentSelectedId()?.startsWith("settings.action.") == true
    LaunchedEffect(topBump, onTopBar) {
        if (onTopBar || topBump != bumpStart[0]) pageScroll.animateScrollTo(0)
    }
    LaunchedEffect(bottomBump) {
        if (bottomBump != bumpStart[1]) pageScroll.animateScrollTo(pageScroll.maxValue)
    }
    val chipSnapArmed = remember { mutableStateOf(false) }
    LaunchedEffect(com.armsx2.ui.settings.SettingsControllerNav.selectedIndex.intValue) {
        if (!chipSnapArmed.value) {
            chipSnapArmed.value = true
            return@LaunchedEffect
        }
        // Only with the tab strip, which scrolls with the page. Beside the vertical tab list the
        // settings scroll on their own: going back to the list keeps their place, and a newly
        // opened tab starts at its top (below).
        if (SettingsCategoryNav.railMove == null &&
            com.armsx2.ui.settings.SettingsControllerNav.currentSelectedId()?.startsWith("settings.chip.") == true) {
            screenScroll.animateScrollTo(0)
        }
    }
    // Beside the vertical tab list, a different tab opening starts at its top. Not on the first
    // composition, which restores where the page was left.
    val shownCategory = viewModel.uiState.value.category
    var lastShownCategory by remember { mutableStateOf(shownCategory) }
    LaunchedEffect(shownCategory) {
        if (shownCategory == lastShownCategory) return@LaunchedEffect
        lastShownCategory = shownCategory
        if (SettingsCategoryNav.railMove != null) screenScroll.scrollTo(0)
    }
    // Search-jump: after selectCategory swaps the tab, retry selecting the target row until its
    // tab has composed + registered (rows self-register via controllerFocusable), opening the
    // drop-down section it is in; the row's own
    // bringIntoView then scrolls it on-screen and draws the focus ring.
    LaunchedEffect(pendingJump) {
        val anchor = pendingJump ?: return@LaunchedEffect
        com.armsx2.ui.settings.SettingsJump.go(anchor)
        pendingJump = null
    }
    val tabContext = LocalContext.current
    remember(tabContext) { SettingsTabOrder.load(tabContext) }
    val tabOrder = SettingsTabOrder.order.value
    val ui = viewModel.uiState.value
    val contentReady = ui.game?.uri?.toString() == scopeGame?.uri?.toString()
    val displayedCategory = visibleSettingsCategory(ui.category, scopeGame != null)
    // A per-game page composes its tab only once the scope has loaded, and the offset restored
    // above is clamped to the little that was on screen before that. Put the page back where it
    // was once the tab is up (unless it has already moved), and the pad back on its row.
    val restoreOffset = remember { SettingsScrollMemory.lastOffset }
    val restoreControl = remember { SettingsScrollMemory.lastControl }
    LaunchedEffect(contentReady) {
        // Big Picture pages open on the category menu, so there is no row to go back to.
        if (!contentReady || pages) return@LaunchedEffect
        if (restoreOffset > 0 && screenScroll.value == 0) {
            androidx.compose.runtime.withFrameNanos { }
            if (screenScroll.value == 0) screenScroll.scrollTo(restoreOffset)
        }
        // Only on the tab it was on: opened for another tab, that row is not on screen to go back to.
        restoreControl?.takeIf { viewModel.uiState.value.category == SettingsScrollMemory.lastControlCategory }?.let { id ->
            val nav = com.armsx2.ui.settings.SettingsControllerNav
            if (nav.currentSelectedId() == null && !nav.selectById(id)) nav.focusWhenRegistered(null, id)
        }
    }

    // L1/R1 tab cycling — registered only while this screen is composed. The visible-tab
    // filter has to match SettingsCategoryBar's, or the shoulders would land on a tab the
    // chip row doesn't show. About is always skipped: it navigates to another screen, which
    // is not what flicking a shoulder button should do.
    val gameSpecific = scopeGame != null
    DisposableEffect(displayedCategory, gameSpecific, tabOrder, pageOpen) {
        // On Big Picture's category menu there is no open tab to flick between (the shoulders are
        // still taken, so they reach nothing behind Settings).
        SettingsCategoryNav.cycle = { direction ->
            if (!pages || pageOpen) {
                val tabs = tabOrder.filter {
                    it != SettingsCategory.About && if (pages) bigPictureCategoryVisible(it, gameSpecific)
                    else settingsCategoryVisible(it, gameSpecific)
                }
                val current = tabs.indexOf(displayedCategory)
                if (current >= 0 && tabs.isNotEmpty()) {
                    viewModel.selectCategory(tabs[(current + direction + tabs.size) % tabs.size])
                }
            }
        }
        onDispose { SettingsCategoryNav.cycle = null }
    }

    // Big Picture pages: Back on a page returns to the menu; the pad lands on the first setting of
    // a page that opens, and back on that category's tile when it closes.
    val closePage: () -> Unit = { pageOpen = false }
    DisposableEffect(pages, pageOpen) {
        SettingsCategoryNav.pageBack = if (pages && pageOpen) { { closePage(); true } } else null
        onDispose { SettingsCategoryNav.pageBack = null }
    }
    LaunchedEffect(pages, pageOpen, contentReady) {
        if (!pages || !contentReady) return@LaunchedEffect
        val nav = com.armsx2.ui.settings.SettingsControllerNav
        if (pageOpen) screenScroll.scrollTo(0)
        // Opened by a search result: the pad goes to that setting instead.
        if (pageOpen && pendingJump != null) return@LaunchedEffect
        repeat(20) {
            androidx.compose.runtime.withFrameNanos { }
            val target = if (pageOpen) {
                nav.firstId { !it.startsWith("settings.action.") && !it.startsWith("settings.tile.") }
            } else {
                "settings.tile.${displayedCategory.name}"
            }
            if (target != null && nav.selectById(target)) return@LaunchedEffect
        }
    }
    val pagesBackground: (@Composable BoxScope.() -> Unit)? = if (pages) BigPictureBackground else null

    // The second screen names and explains the highlighted setting while this is open (SettingsHelp).
    com.armsx2.ui.settings.SettingsHelp.Open()
    val helpPage = if (!pages || pageOpen) categoryTitle(displayedCategory) else str("action.settings")
    androidx.compose.runtime.SideEffect { com.armsx2.ui.settings.SettingsHelp.page.value = helpPage }

    ArmsBackdrop(backgroundLayer = pagesBackground) {
        CompositionLocalProvider(LocalSettingsScrollState provides screenScroll) {
            // On a Big Picture page the bar names the category; on its menu (and everywhere else
            // the tabs are beside the settings) it names the game or "Settings".
            val onPage = pages && pageOpen
            val showingTab = !pages || pageOpen
            // A game's cover flown in from Big Picture docks in the top bar beside Back; the slot
            // reports where it is, so the cover lands exactly there.
            val coverDocked = pages && com.armsx2.ui.bigpicture.CoverFlight.docks(scopeGame)
            // The page's own frame, for measuring the slot within it.
            val pageFrame = remember { arrayOfNulls<androidx.compose.ui.layout.LayoutCoordinates>(1) }
            val coverSlot: @Composable () -> Unit = {
                Box(
                    Modifier
                        .size(com.armsx2.ui.bigpicture.CoverFlight.DOCK_SIZE)
                        .onGloballyPositioned { slot ->
                            // Relative to the page, which slides as a whole, so the slide does not
                            // move it (see CoverFlight.dockRect).
                            pageFrame[0]?.takeIf { it.isAttached }?.let { page ->
                                val at = page.localPositionOf(slot, androidx.compose.ui.geometry.Offset.Zero)
                                com.armsx2.ui.bigpicture.CoverFlight.dockRect.value = androidx.compose.ui.geometry.Rect(
                                    at, androidx.compose.ui.geometry.Size(slot.size.width.toFloat(), slot.size.height.toFloat()),
                                )
                            }
                        },
                )
            }
            // Back does what B does: from a Big Picture page to its category menu, else out of Settings.
            val barBack: () -> Unit = {
                if (onPage) {
                    com.armsx2.MenuSfx.play(com.armsx2.MenuSfx.Event.BACK)
                    closePage()
                } else onBack()
            }
            // Hidden in Settings > Customisation > Windows: only the status-bar room is kept, and the
            // slot a game's flown-in cover docks in.
            val hiddenBar: @Composable () -> Unit = {
                val topInset = maxOf(
                    WindowInsets.statusBars.asPaddingValues().calculateTopPadding(),
                    WindowInsets.displayCutout.asPaddingValues().calculateTopPadding(),
                )
                Box(Modifier.fillMaxWidth().padding(start = 18.dp, top = topInset + 8.dp)) {
                    if (coverDocked) coverSlot()
                }
            }
            val topBar: @Composable () -> Unit = {
                if (!com.armsx2.ui.theme.InterfacePreferences.settingsTopBar.value) hiddenBar()
                else ArmsTopBar(
                    leading = {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            // The bar's buttons are registered in the settings nav so a controller
                            // can reach them (up from the settings), not just touch.
                            Box(Modifier.controllerFocusable("settings.action.back", CircleShape, onConfirm = barBack)) {
                                RoundAction("←", str("action.back"), barBack)
                            }
                            if (coverDocked) {
                                Spacer(Modifier.width(12.dp))
                                coverSlot()
                            }
                        }
                    },
                    // Big Picture's game settings: no bar behind the title, so the game's cover sits
                    // in the corner straight on the background.
                    bare = pages && scopeGame != null,
                    title = if (onPage) categoryTitle(displayedCategory) else scopeGame?.title ?: str("action.settings"),
                    subtitle = when {
                        onPage -> scopeGame?.title ?: str("scope.global")
                        scopeGame == null -> str("scope.global")
                        else -> str("scope.game")
                    },
                    actions = {
                        // Play: only in per-game scope — launches the game these settings belong to.
                        // Not in Big Picture, where Start plays the game instead.
                        scopeGame?.takeIf { !pages }?.let { g ->
                            Box(Modifier.controllerFocusable("settings.action.play", CircleShape, onConfirm = { playScoped(g) })) {
                                RoundAction(
                                    "▶", str("action.play"), { playScoped(g) },
                                    glyphColor = androidx.compose.ui.graphics.Color(0xFF3DDC84),
                                )
                            }
                        }
                        Box(Modifier.controllerFocusable("settings.action.search", CircleShape, onConfirm = openSearch)) {
                            RoundAction("⌕", str("action.search"), openSearch)
                        }
                        // Only where there is something to reset. Controls owns no Settings fields
                        // (its state lives in ControllerMappings) but resets via resetAllControls.
                        if (showingTab && (categoryHasResettableSettings(displayedCategory) ||
                            displayedCategory == SettingsCategory.Controls)) {
                            Box(Modifier.controllerFocusable("settings.action.reset", CircleShape, onConfirm = { showReset = true })) {
                                RoundAction("↺", str("action.reset"), { showReset = true })
                            }
                        }
                    },
                )
            }
            val scopeSwitch: @Composable () -> Unit = {
                if (scopeContext != null && categorySupportsPerGame(displayedCategory)) {
                    // Global ↔ Per-Game switch. Re-load()s the ViewModel for the chosen scope, which
                    // re-hydrates the shared settingsState/scope/serial together (every tab follows).
                    // Only shown on tabs that actually resolve per-game — see the helper below.
                    Box(Modifier.padding(horizontal = 8.dp)) {
                        // Override count in the switch itself, so "This game" advertises that it
                        // HAS pins before the user goes looking for why a global edit did nothing.
                        val overrideCount =
                            com.armsx2.config.Ps1GameSettings.count(scopeContext.settingsKey)
                        SegmentedRow(
                            label = str("settings.scope.label"),
                            options = listOf(str("scope.global"), str("scope.game")),
                            selectedIndex = if (scopeGame == null) 0 else 1,
                            status = scopeContext.title +
                                if (overrideCount > 0) {
                                    " · $overrideCount setting" +
                                        (if (overrideCount == 1) "" else "s") + " pinned to this game"
                                } else {
                                    ""
                                },
                            onChange = { idx ->
                                val next = if (idx == 0) null else scopeContext
                                if ((next == null) != (scopeGame == null)) {
                                    scopeGame = next
                                    viewModel.load(ui.category, next)
                                }
                            },
                        )
                    }
                }
            }
            val categoryBar: @Composable (Boolean) -> Unit = { vertical ->
                SettingsCategoryBar(
                    selected = displayedCategory,
                    gameSpecific = scopeGame != null,
                    vertical = vertical,
                    onSelect = { category ->
                        if (category == SettingsCategory.About) onOpenAbout() else viewModel.selectCategory(category)
                    },
                )
            }
            BoxWithConstraints(Modifier.fillMaxSize().onGloballyPositioned { pageFrame[0] = it }) {
                if (pages) {
                    // Big Picture: a full-screen menu of categories, or one category's full page.
                    Column(Modifier.fillMaxSize()) {
                        topBar()
                        if (!pageOpen) {
                            // No Global / This game switch here: Y on a game opens its settings and
                            // Start the main ones, so each is only ever the one it was opened for.
                            Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(menuScroll).padding(bottom = 12.dp)) {
                                if (contentReady) {
                                    SettingsCategoryMenu(
                                        selected = displayedCategory,
                                        gameSpecific = scopeGame != null,
                                        onOpen = { category ->
                                            if (category == SettingsCategory.About) onOpenAbout()
                                            else {
                                                com.armsx2.MenuSfx.play(com.armsx2.MenuSfx.Event.SUBMENU)
                                                viewModel.selectCategory(category)
                                                pageOpen = true
                                            }
                                        },
                                        onExitBigPicture = {
                                            com.armsx2.MenuSfx.play(com.armsx2.MenuSfx.Event.BACK)
                                            com.armsx2.navigation.UiNavigator.navigate(com.armsx2.navigation.AppRoute.Home)
                                        },
                                    )
                                }
                            }
                        } else {
                            // The window reaches the bottom of the screen even on a short page.
                            BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
                                val screenLeft = maxHeight
                                Column(
                                    Modifier
                                        .fillMaxSize()
                                        .verticalScroll(screenScroll)
                                        .padding(bottom = 8.dp),
                                ) {
                                    if (contentReady) {
                                        SettingsPanel(
                                            displayedCategory, viewModel, scopeContext,
                                            Modifier.fillMaxWidth().heightIn(min = screenLeft - 8.dp),
                                        )
                                    }
                                }
                            }
                        }
                    }
                } else if (maxWidth >= SettingsRailMinWidth) {
                    // Wide screens: the tabs are a vertical list down the left, scrolled through like
                    // the library, and the chosen tab's settings scroll on their own beside it.
                    Column(Modifier.fillMaxSize()) {
                        topBar()
                        Row(Modifier.fillMaxWidth().weight(1f)) {
                            if (contentReady) {
                                Box(Modifier.width(SettingsRailWidth).fillMaxHeight()) { categoryBar(true) }
                            }
                            // The window reaches the bottom of the screen even on a short page: at
                            // least the height left below the Global / This game switch.
                            BoxWithConstraints(Modifier.weight(1f).fillMaxHeight()) {
                                val screenLeft = maxHeight
                                val density = androidx.compose.ui.platform.LocalDensity.current
                                var switchHeight by remember { mutableStateOf(0.dp) }
                                Column(
                                    Modifier
                                        .fillMaxSize()
                                        .verticalScroll(screenScroll)
                                        .padding(bottom = 8.dp),
                                ) {
                                    Box(Modifier.onGloballyPositioned { switchHeight = with(density) { it.size.height.toDp() } }) {
                                        scopeSwitch()
                                    }
                                    if (contentReady) {
                                        SettingsPanel(
                                            displayedCategory, viewModel, scopeContext,
                                            Modifier.fillMaxWidth().heightIn(min = (screenLeft - switchHeight - 8.dp).coerceAtLeast(0.dp)),
                                        )
                                    }
                                }
                            }
                        }
                    }
                } else {
                    // Narrow screens (a phone held upright): the tabs stay a strip along the top.
                    Column(
                        Modifier
                            .fillMaxSize()
                            .verticalScroll(screenScroll)
                            .padding(bottom = 8.dp),
                    ) {
                        topBar()
                        scopeSwitch()
                        if (contentReady) {
                            categoryBar(false)
                            Spacer(Modifier.height(10.dp))
                            SettingsPanel(displayedCategory, viewModel, scopeContext, Modifier.fillMaxWidth())
                            Spacer(Modifier.height(16.dp))
                        }
                    }
                }
            }
        }
        // Jump-to-top for long pages — a game's giant cheat list especially. Floats over the
        // content once you're well down the page and taps smooth-scroll home. Touch affordance;
        // controller users already get the chip-row snap-to-top + D-pad scrolling.
        SettingsScrollTopButton(screenScroll)
        // Controller-native search overlay (own keyboard + result nav); inside ArmsBackdrop's
        // BoxScope so its keyboard can dock to the bottom edge over everything.
        SettingsSearchOverlay(this, scopeGame != null, pages)
    }

    if (showReset) {
        // ConfirmOverlay, not AlertDialog: a Compose dialog is its own window and swallows
        // controller keys, so the old prompt could only be answered by touch.
        com.armsx2.ui.common.ConfirmOverlay(
            title = str("action.reset"),
            // Name the TAB being reset, so it is clear Reset applies to this page only.
            message = categoryTitle(displayedCategory) + " · " +
                (if (scopeGame == null) str("scope.global") else str("scope.game")),
            confirmLabel = str("action.reset"),
            destructive = true,
            idPrefix = "settings-reset",
            onConfirm = {
                if (displayedCategory == SettingsCategory.Controls) {
                    // Controls lives in ControllerMappings, outside the Settings object, so it
                    // resets through its own path. Per-game scope drops that game's overrides.
                    com.armsx2.input.ControllerMappings.resetAllControls(scopeGame?.settingsKey)
                    viewModel.resetCoreControls()
                } else {
                    viewModel.resetCurrentScope(displayedCategory)
                }
                showReset = false
            },
            onDismiss = { showReset = false },
        )
    }
}

/** Floating "back to top" affordance for long settings pages — a game's giant cheat list is the
 *  worst case. Reads the scroll position through a derivedStateOf so only THIS button recomposes
 *  as you scroll (never the already-heavy page below it), and only appears once you're a good way
 *  down. Touch-only by design: controller users reach the top via the chip-row snap + D-pad. */
@Composable
private fun BoxScope.SettingsScrollTopButton(scroll: ScrollState) {
    val scope = rememberCoroutineScope()
    // ~1.5 screenfuls down before it shows, so short pages never get a floating button.
    val show by remember { derivedStateOf { scroll.value > 1500 } }
    if (show) {
        Box(Modifier.align(Alignment.BottomEnd).padding(end = 18.dp, bottom = 22.dp)) {
            RoundAction(
                glyph = "↑",
                description = str("action.scrollTop"),
                onClick = { scope.launch { scroll.animateScrollTo(0) } },
                buttonSize = 52.dp,
            )
        }
    }
}

@Composable
private fun SettingsPanel(
    category: SettingsCategory,
    viewModel: SettingsViewModel,
    contextGame: GameInfo?,
    modifier: Modifier,
) {
    GlassPanel(modifier = modifier.padding(horizontal = 8.dp), contentPadding = 16.dp) {
        // No fill of its own: the panel's (Settings > Customisation > Windows) shows through.
        Column(Modifier.fillMaxWidth()) {
            SectionTitle(categoryTitle(category))
            Spacer(Modifier.height(12.dp))
            Box(Modifier.fillMaxWidth()) {
                CategoryContent(category, viewModel, contextGame)
            }
        }
    }
}

/**
 * Big Picture's settings menu: every category as a large tile in a grid, in the user's tab order.
 * A plain Column of Rows, not a lazy grid, so every tile registers with the controller nav.
 */
@Composable
private fun SettingsCategoryMenu(
    selected: SettingsCategory,
    gameSpecific: Boolean,
    onOpen: (SettingsCategory) -> Unit,
    onExitBigPicture: () -> Unit,
) {
    val context = LocalContext.current
    val sections = SettingsTabOrder.order.value.mapNotNull { category ->
        settingsSections().find { it.category == category }
    }.filter { bigPictureCategoryVisible(it.category, gameSpecific) }
    val visible = sections.map { it.category }
    // Y on a tile picks it up; the D-pad moves it through the grid (a row at a time up and down);
    // A or Y puts it down and B puts everything back. The order is the same one the settings tabs
    // use, saved when the tile is put down.
    var moving by remember { mutableStateOf<SettingsCategory?>(null) }
    var originalOrder by remember { mutableStateOf<List<SettingsCategory>?>(null) }
    // Y also opens a game's settings from Big Picture; that same press must not pick a tile up the
    // moment the menu appears (seen on the Thor), so Y only starts a move a little after opening.
    val openedAt = remember { android.os.SystemClock.uptimeMillis() }
    fun begin(category: SettingsCategory) {
        originalOrder = SettingsTabOrder.order.value
        moving = category
        com.armsx2.MenuSfx.play(com.armsx2.MenuSfx.Event.SUBMENU)
    }
    fun finish(save: Boolean) {
        if (save) SettingsTabOrder.save(context) else originalOrder?.let { SettingsTabOrder.order.value = it }
        moving = null
        originalOrder = null
        com.armsx2.MenuSfx.play(if (save) com.armsx2.MenuSfx.Event.SELECT else com.armsx2.MenuSfx.Event.BACK)
    }
    fun step(delta: Int) {
        val category = moving ?: return
        val from = visible.indexOf(category)
        val to = (from + delta).coerceIn(0, visible.lastIndex)
        if (from < 0 || to == from) return
        SettingsTabOrder.move(category, visible[to])
        com.armsx2.MenuSfx.play(com.armsx2.MenuSfx.Event.NAV)
    }
    // An interrupted move must not leave an unsaved order behind.
    DisposableEffect(Unit) { onDispose { originalOrder?.let { SettingsTabOrder.order.value = it } } }
    // Every category, then the way out of Big Picture (B no longer leaves it), which stays put.
    val tiles = sections.map { section ->
        MenuTile("settings.tile.${section.category.name}", section.glyph, categoryTitle(section.category),
            section.category == selected, moving = section.category == moving) { onOpen(section.category) }
    } + MenuTile("settings.tile.exitBigPicture", "⏏", str("bigPicture.exit"), false, onClick = onExitBigPicture)
    Text(
        moving?.let { str("settings.tiles.moving").format(categoryTitle(it)) }
            ?: str(if (gameSpecific) "settings.tiles.hintGame" else "settings.tiles.hint"),
        color = if (moving != null) Color(0xFFFFC93C) else MaterialTheme.colorScheme.onSurfaceVariant,
        style = MaterialTheme.typography.labelLarge,
        modifier = Modifier.padding(start = 16.dp, top = 6.dp),
    )
    BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp)) {
        val columns = (maxWidth / 230.dp).toInt().coerceIn(2, 5)
        DisposableEffect(visible, moving, columns) {
            SettingsCategoryNav.reorderKey = { code, down ->
                if (moving == null) {
                    val focused = com.armsx2.ui.settings.SettingsControllerNav.currentSelectedId()
                    val tile = visible.find { focused == "settings.tile.${it.name}" }
                    val settled = android.os.SystemClock.uptimeMillis() - openedAt > TILE_MOVE_SETTLE_MS
                    if (code == android.view.KeyEvent.KEYCODE_BUTTON_Y && tile != null) {
                        if (down && settled) begin(tile)
                        true
                    } else false
                } else {
                    if (down) when (code) {
                        android.view.KeyEvent.KEYCODE_DPAD_LEFT -> step(-1)
                        android.view.KeyEvent.KEYCODE_DPAD_RIGHT -> step(1)
                        android.view.KeyEvent.KEYCODE_DPAD_UP -> step(-columns)
                        android.view.KeyEvent.KEYCODE_DPAD_DOWN -> step(columns)
                        android.view.KeyEvent.KEYCODE_BUTTON_Y,
                        android.view.KeyEvent.KEYCODE_BUTTON_A,
                        android.view.KeyEvent.KEYCODE_DPAD_CENTER,
                        android.view.KeyEvent.KEYCODE_ENTER -> finish(true)
                        android.view.KeyEvent.KEYCODE_BUTTON_B,
                        android.view.KeyEvent.KEYCODE_BACK -> finish(false)
                    }
                    true
                }
            }
            // The D-pad on handhelds like the Thor arrives as motion, not keys.
            SettingsCategoryNav.reorderGridMove = { dx, dy ->
                if (moving == null) false else {
                    if (dx != 0) step(dx) else if (dy != 0) step(dy * columns)
                    true
                }
            }
            onDispose {
                SettingsCategoryNav.reorderKey = null
                SettingsCategoryNav.reorderGridMove = null
            }
        }
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            tiles.chunked(columns).forEach { row ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    row.forEach { tile ->
                        key(tile.id) { SettingsMenuTile(tile, Modifier.weight(1f)) }
                    }
                    repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
    }
}

/** How long after the settings menu opens before Y can pick a tile up. */
private const val TILE_MOVE_SETTLE_MS = 600L

private class MenuTile(
    val id: String,
    val glyph: String,
    val title: String,
    val current: Boolean,
    /** Picked up with Y and being moved. */
    val moving: Boolean = false,
    val onClick: () -> Unit,
)

@Composable
private fun SettingsMenuTile(tile: MenuTile, modifier: Modifier) {
    val shape = RoundedCornerShape(18.dp)
    val colors = MaterialTheme.colorScheme
    // The fill follows the pad's highlight, so it moves with the outline; with nothing highlighted
    // (touch) it marks the category last opened.
    val nav = com.armsx2.ui.settings.SettingsControllerNav
    val current = if (nav.hasSelection()) nav.isSelected(tile.id) else tile.current
    com.armsx2.ui.settings.SettingsHelp.Register(tile.id, tile.title, null)
    Column(
        modifier
            .height(128.dp)
            // A picked-up tile is lifted a little and ringed in gold, as the settings tabs are.
            .graphicsLayer { val s = if (tile.moving) 1.05f else 1f; scaleX = s; scaleY = s }
            .controllerFocusable(tile.id, shape, onConfirm = tile.onClick)
            // Unhighlighted, the tile follows Settings > Customisation > Windows.
            .background(if (current) colors.primaryContainer else com.armsx2.ui.common.windowTileColor(colors.surface), shape)
            .border(
                when {
                    tile.moving -> androidx.compose.foundation.BorderStroke(3.dp, Color(0xFFFFC93C))
                    current -> androidx.compose.foundation.BorderStroke(1.dp, colors.primary)
                    else -> com.armsx2.ui.common.windowTileBorder()
                },
                shape,
            )
            .clickable(onClick = tile.onClick)
            .padding(14.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(tile.glyph, fontSize = 38.sp, color = colors.primary)
        Spacer(Modifier.height(8.dp))
        Text(
            tile.title,
            style = MaterialTheme.typography.titleMedium,
            color = if (current) colors.onPrimaryContainer else colors.onSurface,
            maxLines = 1,
            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
        )
    }
}

@Composable
private fun SettingsCategoryBar(
    selected: SettingsCategory,
    gameSpecific: Boolean,
    onSelect: (SettingsCategory) -> Unit,
    vertical: Boolean = false,
) {
    // Row + horizontalScroll (NOT LazyRow): controllerFocusable registers each tab via a
    // SideEffect that only runs for COMPOSED children. A LazyRow leaves every off-screen
    // tab (Skins / Advanced, past On-Screen) unregistered and unreachable, so
    // the controller got stuck at the last visible tab. A plain Row composes them all;
    // each selected chip's bringIntoView then scrolls it into view as the selector moves.
    val sections = SettingsTabOrder.order.value.mapNotNull { category ->
        settingsSections().find { it.category == category }
    }.filter {
        // Global controls live in the library sidebar; retain game-specific overrides here.
        settingsCategoryVisible(it.category, gameSpecific)
    }
    val context = LocalContext.current
    val scroll = rememberScrollState()
    val scope = rememberCoroutineScope()
    val bounds = remember { mutableMapOf<SettingsCategory, Rect>() }
    var viewportBounds by remember { mutableStateOf<Rect?>(null) }
    var moving by remember { mutableStateOf<SettingsCategory?>(null) }
    // Vertical list: each tab's centre within the scrolled content, and the scroll the list glides
    // toward to keep the highlighted tab centred. A bringIntoView per step restarted its animation
    // from rest on every repeat, so a held direction moved the list in jerks.
    val railCentres = remember { mutableMapOf<SettingsCategory, Float>() }
    var railTarget by remember { mutableStateOf(-1f) }
    LaunchedEffect(vertical, railTarget) {
        val target = railTarget
        if (!vertical || target < 0f) return@LaunchedEffect
        var last = 0L
        while (true) {
            val now = androidx.compose.runtime.withFrameNanos { it }
            val dt = if (last == 0L) 16f else (now - last) / 1_000_000f
            last = now
            val remaining = target.coerceIn(0f, scroll.maxValue.toFloat()) - scroll.value
            if (kotlin.math.abs(remaining) < 1f) break
            // Eases out over roughly a tenth of a second, and frame-rate independent. Raw deltas
            // rather than scrollBy, so a row's own bringIntoView cannot cancel the glide.
            scroll.dispatchRawDelta(remaining * (1f - kotlin.math.exp(-dt / 45f)))
        }
    }
    var originalOrder by remember { mutableStateOf<List<SettingsCategory>?>(null) }
    val visibleTabs = sections.map { it.category }
    fun begin(category: SettingsCategory) {
        originalOrder = SettingsTabOrder.order.value
        moving = category
        com.armsx2.ui.settings.SettingsControllerNav.selectById("settings.chip.${category.name}")
    }
    fun finish(save: Boolean) {
        if (save) SettingsTabOrder.save(context)
        else originalOrder?.let { SettingsTabOrder.order.value = it }
        moving = null
        originalOrder = null
    }
    fun move(direction: Int) {
        val category = moving ?: return
        val current = visibleTabs.indexOf(category)
        visibleTabs.getOrNull(current + direction)?.let {
            SettingsTabOrder.move(category, it)
            com.armsx2.MenuSfx.play(com.armsx2.MenuSfx.Event.NAV)
        }
    }
    DisposableEffect(visibleTabs, moving) {
        SettingsCategoryNav.reorderKey = { code, down ->
            if (moving == null) {
                val focused = com.armsx2.ui.settings.SettingsControllerNav.currentSelectedId()
                val tab = visibleTabs.find { focused == "settings.chip.${it.name}" }
                if (code == android.view.KeyEvent.KEYCODE_BUTTON_Y && tab != null) {
                    if (down) begin(tab)
                    true
                } else false
            } else {
                if (down) when (code) {
                    android.view.KeyEvent.KEYCODE_DPAD_LEFT,
                    android.view.KeyEvent.KEYCODE_DPAD_UP -> move(-1)
                    android.view.KeyEvent.KEYCODE_DPAD_RIGHT,
                    android.view.KeyEvent.KEYCODE_DPAD_DOWN -> move(1)
                    android.view.KeyEvent.KEYCODE_BUTTON_Y,
                    android.view.KeyEvent.KEYCODE_BUTTON_A,
                    android.view.KeyEvent.KEYCODE_DPAD_CENTER,
                    android.view.KeyEvent.KEYCODE_ENTER -> finish(true)
                    android.view.KeyEvent.KEYCODE_BUTTON_B,
                    android.view.KeyEvent.KEYCODE_BACK -> finish(false)
                }
                true
            }
        }
        SettingsCategoryNav.reorderMove = { direction ->
            if (moving != null) { if (direction != 0) move(direction); true } else false
        }
        onDispose {
            SettingsCategoryNav.reorderKey = null
            SettingsCategoryNav.reorderMove = null
        }
    }
    DisposableEffect(Unit) {
        onDispose {
            // An interrupted drag/move must not leave an unsaved order behind.
            originalOrder?.let { SettingsTabOrder.order.value = it }
        }
    }
    fun chipId(category: SettingsCategory) = "settings.chip.${category.name}"
    // Smooth scrolling through the list: the highlight moves on every press, but a tab only opens
    // once the highlight rests on it for [RAIL_SETTLE_MS]. Opening each one on the way past
    // rebuilt a whole settings page per press, which is what made a run of presses stutter.
    var pendingTab by remember { mutableStateOf<SettingsCategory?>(null) }
    var enterAfterSwitch by remember { mutableStateOf(false) }
    // The setting the pad was on when it went back to the list, so Right returns to it (and the
    // page stays where it was) instead of jumping to the tab's first setting at the top.
    var lastRow by remember { mutableStateOf<Pair<SettingsCategory, String>?>(null) }
    val latestSelected by androidx.compose.runtime.rememberUpdatedState(selected)
    LaunchedEffect(pendingTab) {
        val target = pendingTab ?: return@LaunchedEffect
        kotlinx.coroutines.delay(RAIL_SETTLE_MS)
        // Not while a direction is held: a held direction first repeats after a pause, so the tab
        // under the highlight used to open in that gap, and building its page stalled the list
        // for a moment (a flash) before the repeat carried on scrolling.
        // Capped, so a release that never arrived (the screen changed mid-hold) cannot leave it waiting.
        var waited = 0L
        while (SettingsCategoryNav.navHeld && waited < 5_000L) { kotlinx.coroutines.delay(30); waited += 30 }
        if (target != latestSelected) onSelect(target)
        pendingTab = null
    }
    // Right on a tab that has not opened yet opens it at once; step into its settings once they
    // have composed and registered.
    LaunchedEffect(selected, enterAfterSwitch) {
        if (!enterAfterSwitch) return@LaunchedEffect
        repeat(2) { androidx.compose.runtime.withFrameNanos { } }
        val nav = com.armsx2.ui.settings.SettingsControllerNav
        nav.firstId { !it.startsWith("settings.chip.") && !it.startsWith("settings.action.") }?.let(nav::selectById)
        enterAfterSwitch = false
    }
    // The vertical list's own D-pad handling. The plain spatial nav moves by on-screen rows, which
    // beside a list that has an item at every height would keep stepping between list and rows.
    //  - On a tab: Up/Down move through the tabs and open each one as they go (like scrolling the
    //    library), Right steps into its settings, Left does nothing. Up off the first tab is left
    //    to the plain nav, which reaches the top bar.
    //  - In the settings: Up/Down move through them without touching the list; Left goes to a
    //    control beside this one, or from the first in its row back to the list (the arrows never
    //    change a value; A does).
    //  - In the top bar: Down goes to the current tab.
    DisposableEffect(vertical, visibleTabs, moving, selected) {
        SettingsCategoryNav.railMove = if (!vertical) null else railMove@{ dx, dy ->
            val nav = com.armsx2.ui.settings.SettingsControllerNav
            if (moving != null || nav.activeLayer.value != null ||
                com.armsx2.navigation.UiNavigator.drawerOpen.value) return@railMove false
            val current = nav.currentSelectedId() ?: return@railMove false
            val isTab: (String) -> Boolean = { it.startsWith("settings.chip.") }
            when {
                isTab(current) -> when {
                    dy != 0 -> {
                        val next = visibleTabs.getOrNull(visibleTabs.indexOfFirst { chipId(it) == current } + dy)
                            ?: return@railMove dy > 0
                        nav.selectById(chipId(next))
                        com.armsx2.MenuSfx.play(com.armsx2.MenuSfx.Event.NAV)
                        pendingTab = next
                        true
                    }
                    dx > 0 -> {
                        val focused = visibleTabs.firstOrNull { chipId(it) == current }
                        com.armsx2.MenuSfx.play(com.armsx2.MenuSfx.Event.NAV)
                        if (focused != null && focused != selected) {
                            pendingTab = null
                            onSelect(focused)
                            enterAfterSwitch = true
                        } else {
                            val back = lastRow?.takeIf { it.first == selected }?.second
                            if (back == null || !nav.selectById(back))
                                nav.firstId { !isTab(it) && !it.startsWith("settings.action.") }?.let(nav::selectById)
                        }
                        true
                    }
                    else -> true
                }
                current.startsWith("settings.action.") ->
                    if (dy > 0) { nav.selectById(chipId(selected)); true } else false
                dy != 0 -> { nav.moveSpatial(0, dy, exclude = isTab); true }
                dx < 0 -> {
                    if (!nav.adjust(-1) && !nav.moveSpatial(-1, 0, exclude = isTab, wrap = false)) {
                        lastRow = selected to current
                        nav.selectById(chipId(selected))
                        com.armsx2.MenuSfx.play(com.armsx2.MenuSfx.Event.NAV)
                    }
                    true
                }
                else -> false
            }
        }
        onDispose { SettingsCategoryNav.railMove = null }
    }
    // L1/R1 change the tab without moving the pad; with the pad on the list, keep it on the tab
    // that is now open. Not while the highlight is still travelling through the list.
    LaunchedEffect(vertical, selected) {
        val nav = com.armsx2.ui.settings.SettingsControllerNav
        if (vertical && pendingTab == null && nav.currentSelectedId()?.startsWith("settings.chip.") == true)
            nav.selectById(chipId(selected))
    }
    val chips: @Composable () -> Unit = {
                sections.forEach { section ->
                    key(section.category) {
                        // The fill follows the highlight straight away: while the highlight travels
                        // through the list the tab it rests on is drawn as chosen, even though it
                        // only opens once the highlight settles (see pendingTab).
                        val active = section.category == (pendingTab ?: selected)
                        // Keep the SELECTED chip on-screen. controllerFocusable's bringIntoView
                        // fires on FOCUS, but L1/R1 changes the selection without moving focus —
                        // so past roughly Network the active tab scrolled off the right edge and
                        // you were flicking blind. Requesting it whenever selection lands here
                        // covers both the shoulder path and a touch tap.
                        val bringIntoView = remember { BringIntoViewRequester() }
                        LaunchedEffect(active, moving, visibleTabs) {
                            if (moving == section.category || (active && moving == null)) {
                                val centre = railCentres[section.category]
                                val viewport = viewportBounds
                                if (vertical && moving == null && centre != null && viewport != null)
                                    railTarget = centre - viewport.height / 2f
                                else runCatching { bringIntoView.bringIntoView() }
                            }
                        }
                        val dragPosition = remember { floatArrayOf(0f) }
                        FilterChip(
                            // In the vertical list, the same size as the side menu's rows.
                            modifier = Modifier.height(if (vertical) 56.dp else 36.dp)
                                .then(if (vertical) Modifier.fillMaxWidth() else Modifier)
                                .onGloballyPositioned {
                                    val rect = it.boundsInRoot()
                                    bounds[section.category] = rect
                                    viewportBounds?.let { viewport ->
                                        railCentres[section.category] = rect.center.y - viewport.top + scroll.value
                                    }
                                }
                                .pointerInput(section.category) {
                                    detectDragGesturesAfterLongPress(
                                        onDragStart = { offset ->
                                            begin(section.category)
                                            dragPosition[0] = if (vertical) (bounds[section.category]?.top ?: 0f) + offset.y
                                                else (bounds[section.category]?.left ?: 0f) + offset.x
                                        },
                                        onDragEnd = { finish(true) },
                                        onDragCancel = { finish(false) },
                                        onDrag = { change, amount ->
                                            change.consume()
                                            val step = if (vertical) amount.y else amount.x
                                            dragPosition[0] += step
                                            val target = visibleTabs.filter { it != section.category }
                                                .firstOrNull { bounds[it]?.let { rect ->
                                                    if (vertical) dragPosition[0] >= rect.top && dragPosition[0] <= rect.bottom
                                                    else dragPosition[0] >= rect.left && dragPosition[0] <= rect.right
                                                } == true }
                                            target?.let { SettingsTabOrder.move(section.category, it) }
                                            // Keep dragging at the viewport edge to reach off-screen tabs.
                                            val edge = 48.dp.toPx()
                                            viewportBounds?.let { viewport ->
                                                val start = if (vertical) viewport.top else viewport.left
                                                val end = if (vertical) viewport.bottom else viewport.right
                                                if (dragPosition[0] < start + edge || dragPosition[0] > end - edge) {
                                                    scope.launch { scroll.scrollBy(step) }
                                                }
                                            }
                                        },
                                    )
                                }
                                .then(if (moving == section.category)
                                    Modifier.border(3.dp, Color(0xFFFFC93C), RoundedCornerShape(11.dp))
                                    else Modifier)
                                .bringIntoViewRequester(bringIntoView)
                                .controllerFocusable(
                                    "settings.chip.${section.category.name}",
                                    RoundedCornerShape(11.dp),
                                    onConfirm = { if (moving == null) onSelect(section.category) },
                                ),
                            selected = active,
                            onClick = {
                                if (moving == null) {
                                    // A tap moves the pad's highlight here too, so the two never part.
                                    pendingTab = null
                                    com.armsx2.ui.settings.SettingsControllerNav.selectById(chipId(section.category))
                                    onSelect(section.category)
                                }
                            },
                            label = {
                                Text(
                                    categoryTitle(section.category),
                                    maxLines = 1,
                                    style = if (vertical) MaterialTheme.typography.titleMedium
                                    else MaterialTheme.typography.labelLarge,
                                )
                            },
                            leadingIcon = {
                                Box(Modifier.size(if (vertical) 30.dp else 17.dp), contentAlignment = Alignment.Center) {
                                    Text(
                                        section.glyph,
                                        fontSize = if (vertical) 22.sp else 13.sp,
                                        color = if (active) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            },
                            shape = RoundedCornerShape(11.dp),
                            colors = FilterChipDefaults.filterChipColors(
                                containerColor = Color.Transparent,
                                labelColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                iconColor = MaterialTheme.colorScheme.primary,
                                selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                                selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer,
                                selectedLeadingIconColor = MaterialTheme.colorScheme.onPrimaryContainer,
                            ),
                        )
                    }
                }
    }
    Column(if (vertical) Modifier.fillMaxSize() else Modifier.fillMaxWidth()) {
        if (moving != null) Text(str("settings.tabs.moving"), Modifier.padding(horizontal = 12.dp),
            style = MaterialTheme.typography.labelMedium)
        if (vertical) {
            Column(
                modifier = Modifier.fillMaxSize()
                    .onGloballyPositioned { viewportBounds = it.boundsInRoot() }
                    .verticalScroll(scroll)
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                chips()
                Spacer(Modifier.size(8.dp))
            }
        } else {
            Row(
                modifier = Modifier.onGloballyPositioned { viewportBounds = it.boundsInRoot() }
                    .horizontalScroll(scroll).padding(vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // Edge spacing belongs to the scrollable CONTENT, not its viewport. This
                // lets the final chip scroll fully into view before the trailing inset.
                Spacer(Modifier.size(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) { chips() }
                Spacer(Modifier.size(8.dp))
            }
        }
    }
}

/**
 * Whether a tab's values can differ per game.
 *
 * Controls always could: its binds and tunables live in `ControllerMappings`, keyed by the game's
 * settings key. The emulator tabs now can too — [com.armsx2.config.Ps1GameSettings] holds a SPARSE
 * set of `settings.toml` keys per game and [com.armsx2.config.Ps1SettingsStore.load] resolves
 * `defaults < global < per-game` before the one file the core reads is generated.
 *
 * This used to return Controls only, and the comment here explained that the emulator tabs had no
 * per-game layer — while the game's detail screen happily showed Video / Emulation / Audio / BIOS
 * under the game's own title and wrote every edit straight to the global file. That is the failure
 * this switch now describes accurately rather than hiding.
 *
 * The Library tab is deliberately NOT per-game: the ROM folder list is a property of the install.
 */
private fun categorySupportsPerGame(category: SettingsCategory): Boolean =
    category == SettingsCategory.Controls ||
        com.armsx2.ui.settings.ps1CategoryIsPerGameCapable(category)

private fun settingsSections() = listOf(
    SettingsSection(SettingsCategory.General, "⌂"),
    SettingsSection(SettingsCategory.Info, "ⓘ"),
    SettingsSection(SettingsCategory.Customisation, "◈"), // Customisation — controller skins
    SettingsSection(SettingsCategory.Themes, "✿"),        // Themes — Big Picture's looks
    SettingsSection(SettingsCategory.Graphics, "◫"),      // Video   — [video] + display_scale
    SettingsSection(SettingsCategory.Performance, "↯"),   // Performance — speed, [cpu], GPU worker, device
    SettingsSection(SettingsCategory.Audio, "♫"),         // Audio   — [audio]
    SettingsSection(SettingsCategory.Bios, "▣"),          // BIOS    — [bios]
    SettingsSection(SettingsCategory.MemoryCards, "▤"),
    // No Library tab: game folders are added and removed in the setup wizard (side menu).
    SettingsSection(SettingsCategory.Controls, "⌁"),
    SettingsSection(SettingsCategory.Hotkeys, "⌘"),
    SettingsSection(SettingsCategory.OnScreen, "⊕"),      // Interface — app chrome scaling
    SettingsSection(SettingsCategory.DualScreen, "⧉"),    // Second display (AYN Thor) — app-wide
    SettingsSection(SettingsCategory.Advanced, "⌥"),      // [runtime] logging + [paths]
    // Cheats — [cheats] in settings.toml, applied by psx/cheats.c. The enum value is still
    // called Patches because renaming it would touch every exhaustive `when` over
    // SettingsCategory for no user-visible gain; the tab, the title and everything behind it
    // are PS1 GameShark codes, NOT the PS2 PNACH machinery that used to sit here (that was
    // removed — every native it called was an empty stub).
    SettingsSection(SettingsCategory.Patches, "✦"),
)

/**
 * [contextGame] is the game the screen is ABOUT, which is not the same as the scope: it stays set
 * while the Global/Game switch is on Global, and that is what lets a global row warn that this very
 * game pins its own value (see `PerGameMarker`). The scope itself is `uiState.game`, which the
 * view-model re-loads whenever the switch moves.
 */
@Composable
private fun CategoryContent(
    category: SettingsCategory,
    viewModel: SettingsViewModel,
    contextGame: GameInfo?,
) {
    // The PS1 emulator tabs are wrapped so that the per-game layer, the badges and the override
    // panel are provided in ONE place — a tab (or a row inside one) needs no change of its own to
    // participate.
    @Composable
    fun ps1(content: @Composable () -> Unit) = com.armsx2.ui.settings.Ps1Scoped(
        category = category,
        scopeGame = viewModel.uiState.value.game,
        contextGame = contextGame,
        content = content,
    )
    when (category) {
        SettingsCategory.General -> AppTab()
        SettingsCategory.Info -> com.armsx2.ui.settings.InfoTab(viewModel.uiState.value.game)
        SettingsCategory.Graphics -> ps1 { Ps1VideoTab() }
        SettingsCategory.Performance -> ps1 { com.armsx2.ui.settings.Ps1PerformanceTab() }
        SettingsCategory.Audio -> ps1 { Ps1AudioTab() }
        SettingsCategory.Bios -> ps1 { Ps1BiosTab() }
        SettingsCategory.MemoryCards -> com.armsx2.ui.memorycards.MemoryCardScreen(
            onBack = {}, game = contextGame, embedded = true,
        )
        SettingsCategory.Network -> Ps1LibraryTab()
        SettingsCategory.Controls -> ps1 { PadTab(viewModel.settings) }
        SettingsCategory.Hotkeys -> HotkeysTab(viewModel.settings)
        SettingsCategory.OnScreen -> OverlayTab(viewModel.uiState.value.game?.settingsKey, contextGame?.settingsKey)
        SettingsCategory.DualScreen -> com.armsx2.ui.settings.DualScreenTab()
        // Global scope edits the app-wide skin even with a game running behind the menu.
        SettingsCategory.Customisation -> com.armsx2.ui.settings.CustomisationTab(
            viewModel.settings, forceGlobal = viewModel.uiState.value.game == null,
        )
        SettingsCategory.Themes -> com.armsx2.ui.bigpicture.ThemesTab()
        SettingsCategory.Advanced -> ps1 { Ps1AdvancedTab() }
        // Keep game context/settings storage, without generic override UI:
        // cheats are always game-local and identify their target in their header.
        SettingsCategory.Patches -> ps1 { com.armsx2.ui.cheats.Ps1CheatsTab() }
        // Not reachable: the About chip is not listed in settingsSections().
        SettingsCategory.About -> Unit
    }
}

/**
 * User-facing tab names. The PS1 tabs use literals rather than `str(...)`: `I18n.EN` is the
 * canonical key set and lives in a file this port does not own, so inventing keys here would only
 * render the raw key back (`I18n.get` falls through to the key when it is unknown).
 */
@Composable
internal fun categoryTitle(category: SettingsCategory): String = when (category) {
    SettingsCategory.General -> str("tab.app")
    SettingsCategory.Info -> str("tab.info")
    SettingsCategory.Graphics -> str("tab.video")
    SettingsCategory.Performance -> str("tab.performance")
    SettingsCategory.Audio -> str("tab.audio")
    SettingsCategory.Bios -> str("tab.bios")
    SettingsCategory.MemoryCards -> str("memcard.title")
    SettingsCategory.Network -> str("tab.library")
    SettingsCategory.Controls -> str("tab.controls")
    SettingsCategory.Hotkeys -> str("tab.hotkeys")
    SettingsCategory.OnScreen -> str("tab.interface")
    SettingsCategory.DualScreen -> str("tab.dualScreen")
    SettingsCategory.Customisation -> str("tab.customisation")
    SettingsCategory.Themes -> str("tab.themes")
    SettingsCategory.Advanced -> str("tab.fixes") // "Advanced"
    SettingsCategory.Patches -> str("cheats.title")
    SettingsCategory.About -> str("about.title")
}
