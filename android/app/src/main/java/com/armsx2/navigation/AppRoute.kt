package com.armsx2.navigation

import androidx.compose.runtime.mutableStateOf
import com.armsx2.GameInfo

sealed interface AppRoute {
    data object Home : AppRoute
    /** The full-screen, pad-first library: one big row of discs in a late-90s console style. */
    data object BigPicture : AppRoute
    data class Settings(
        val category: SettingsCategory = SettingsCategory.General,
        val game: GameInfo? = null,
    ) : AppRoute
    // Carries an optional game so the per-game BIOS picker can key on it directly
    // (from the library long-press) without the game being loaded; null = global,
    // opened from the drawer (falls back to the currently loaded game if any).
    data class BiosManager(val game: GameInfo? = null) : AppRoute
    data object MemoryCardManager : AppRoute
    data object SaveManager : AppRoute
    data object GameManager : AppRoute
    data object ControllerManager : AppRoute
    data object PatchManager : AppRoute
    data object Achievements : AppRoute
    data object Language : AppRoute
    data object Friends : AppRoute
    data object About : AppRoute
    data object Manual : AppRoute
}

enum class SettingsCategory {
    General,
    Info,
    Performance,
    Graphics,
    Audio,
    // Split out of Audio, which used to host the BIOS tab because there was no audio surface to
    // put there. There is one now ([audio] in settings.toml), so the two are separate chips.
    Bios,
    MemoryCards,
    Controls,
    Hotkeys,
    Network,
    OnScreen,
    DualScreen,
    // The Customisation tab (it was the Skins tab; skins are now one of its sections).
    Customisation,
    // Big Picture's looks, chosen from a grid of previews.
    Themes,
    Advanced,
    Patches,
    About,
}

object UiNavigator {
    val route = mutableStateOf<AppRoute>(AppRoute.Home)
    val drawerOpen = mutableStateOf(false)
    /**
     * Big Picture stands in for the library while it is in use: a screen opened from it (game
     * settings, the drawer's destinations) returns to it, not to the library. Choosing Library
     * leaves it. Saved as it changes, so an app closed in Big Picture opens in it again.
     */
    var bigPictureHome = false
        set(value) {
            if (field == value) return
            field = value
            com.armsx2.ui.bigpicture.BigPicturePreferences.rememberOpen(value)
        }

    /**
     * Where Back from About returns: the settings it was opened from (Big Picture's settings has an
     * About tile), or null when it came from the side menu, so Back goes home like the side menu's
     * other pages instead of through Settings.
     */
    private var aboutReturn: AppRoute? = null

    fun navigate(destination: AppRoute) {
        if (destination == AppRoute.About && route.value != AppRoute.About) {
            aboutReturn = route.value.takeIf { it is AppRoute.Settings }
        }
        if (destination == AppRoute.BigPicture) bigPictureHome = true
        if (destination == AppRoute.Home) bigPictureHome = false
        val changed = route.value != destination
        route.value = destination
        drawerOpen.value = false
        // "Entering a settings menu / sub-screen" blip — but not for just returning Home.
        if (changed && destination != AppRoute.Home) {
            com.armsx2.MenuSfx.play(com.armsx2.MenuSfx.Event.SUBMENU)
        }
    }

    fun home() = navigate(if (bigPictureHome) AppRoute.BigPicture else AppRoute.Home)

    fun back(): Boolean {
        if (drawerOpen.value) {
            drawerOpen.value = false
            return true
        }
        if (route.value == AppRoute.Manual && ManualReaderNavigation.back()) return true
        // Big Picture's settings: a category's page goes back to the category menu first.
        if (route.value is AppRoute.Settings &&
            com.armsx2.ui.settingshub.SettingsCategoryNav.pageBack?.invoke() == true) return true
        when (route.value) {
            is AppRoute.BiosManager -> {
                route.value = if ((route.value as AppRoute.BiosManager).game == null)
                    AppRoute.GameManager else AppRoute.Home
                return true
            }
            AppRoute.MemoryCardManager, AppRoute.SaveManager -> {
                route.value = AppRoute.GameManager
                return true
            }
            AppRoute.Language -> {
                route.value = AppRoute.Settings(SettingsCategory.General)
                return true
            }
            AppRoute.About -> {
                route.value = aboutReturn ?: if (bigPictureHome) AppRoute.BigPicture else AppRoute.Home
                aboutReturn = null
                return true
            }
            AppRoute.Home -> Unit
            // Back does not leave Big Picture: the Exit Big Picture tile in its settings does.
            AppRoute.BigPicture -> return true
            else -> {
                route.value = if (bigPictureHome) AppRoute.BigPicture else AppRoute.Home
                return true
            }
        }
        drawerOpen.value = true
        return true
    }
}
