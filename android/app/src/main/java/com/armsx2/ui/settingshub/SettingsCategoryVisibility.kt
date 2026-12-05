package com.armsx2.ui.settingshub

import com.armsx2.navigation.SettingsCategory

/**
 * Big Picture's game settings (Y on a game) have no Global / This game switch, so they show only
 * the tabs that hold something for that game: the ones whose values can differ per game, and the
 * game's own (Info, Cheats, its skin, cards and overlay). The app-wide Hotkeys and Second Screen
 * tabs, which would change every game from one game's page, stay in the main settings (Start), and
 * so does BIOS, which is set once there.
 */
internal fun bigPictureCategoryVisible(category: SettingsCategory, gameSpecific: Boolean): Boolean =
    settingsCategoryVisible(category, gameSpecific) &&
        !(gameSpecific && category in setOf(SettingsCategory.Hotkeys, SettingsCategory.DualScreen, SettingsCategory.Bios))

/** Keep the tab strip, shoulder navigation and search on the same visible categories. */
internal fun settingsCategoryVisible(category: SettingsCategory, gameSpecific: Boolean): Boolean =
    when (category) {
        // Hotkeys and Skins show in both, as in ARMSX2/ARMSX3: they are app-wide, and the sidebar
        // pages that used to be their only global home are gone.
        SettingsCategory.Controls, SettingsCategory.Patches, SettingsCategory.Info -> gameSpecific
        SettingsCategory.General, SettingsCategory.Themes, SettingsCategory.About -> !gameSpecific
        else -> true
    }

/** Old global manager routes must not reopen duplicate settings pages. */
internal fun visibleSettingsCategory(category: SettingsCategory, gameSpecific: Boolean): SettingsCategory =
    if (settingsCategoryVisible(category, gameSpecific)) category
    else if (gameSpecific) SettingsCategory.Performance else SettingsCategory.General
