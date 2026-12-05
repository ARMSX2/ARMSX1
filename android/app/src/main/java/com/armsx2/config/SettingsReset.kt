package com.armsx2.config

import android.content.Context
import com.armsx2.EmuState
import com.armsx2.runtime.MainActivityRuntime

/**
 * "Reset all settings" on the App tab: every setting in the app back to its default, then a restart.
 *
 * A setting is anything that changes how the app behaves or looks. Reset are: the PS1 core's global
 * settings, every game's own settings, the app-wide settings, controller mappings, hotkeys, touch
 * layouts, skins choice, appearance, dual screen, achievements options and the rest.
 *
 * Kept are things that are the player's data or their setup rather than a preference: games and game
 * folders (with their scan-subfolders choice), the library cache, hidden games, custom names,
 * collections, recents, play time and achievement figures, cheats chosen per game, BIOS and data
 * folder locations, logins and keys (RetroAchievements, Discord, SteamGridDB), and the one-shot
 * migration markers, which must not run again. Saves, memory cards, covers and imported skins are
 * files, which this never touches.
 *
 * The app restarts afterwards because many settings live in memory as well as in storage, and those
 * copies would otherwise write the old values back.
 */
object SettingsReset {
    /** Stored values that are data, not settings, by exact key. */
    private val KEEP = setOf(
        "setupComplete", "bios", "biosDir", "biosFilename", "system", "systemDir", "roms", "romsDirs",
        "gamesCache", "gamesCacheDir", "gamesCacheKey", "lastPlayed", "recentGameUris", "lastRunVersionCode",
        "freshToken", "token",
        "library.folders", "library.hiddenGames", "library.customNames",
        "library.customCollections.v1", "library.customCollections.homeOrder.v1", "library.customCollection.selected",
        "library.shareRecentGames", "library.shareRecentGames.declined", "library.shareRecentGames.packages",
        "ra.webApiKey", "ra.webUserName", "ra.catalogFetchedAt", "ra.lastLibraryAttempt.v2", "ra.lastLibrarySync.v2",
        "discord.token", "ui.steamGridDbKey",
    )

    /** Data stored under one key per game. Per-game settings are handled on their own, keeping cheats. */
    private val KEEP_PREFIXES = listOf("playtime.", "ach.", "library.customName.", "ps1.settings.game.")

    /** Markers that a one-time migration has run; clearing them would run it again on old data. */
    private fun isMigrationMarker(key: String) = key.contains("migrated", ignoreCase = true)

    private fun keep(key: String) =
        key in KEEP || KEEP_PREFIXES.any(key::startsWith) || isMigrationMarker(key)

    /** True while a game is running or still shutting down, when a reset (and restart) must wait. */
    fun gameActive(): Boolean =
        MainActivityRuntime.eState.value != EmuState.STOPPED ||
            runCatching { kr.co.iefriends.pcsx2.NativeApp.hasActiveVM() }.getOrDefault(true)

    /**
     * Reset every setting and restart the app. Returns false, changing nothing, while a game is
     * running.
     */
    fun resetAll(context: Context): Boolean {
        if (gameActive()) return false
        val app = context.applicationContext

        // PS1 core, global layer: defaults, except the locations and choices that are setup or data.
        val current = Ps1SettingsStore.load(app, null)
        Ps1SettingsStore.save(
            app,
            Ps1Settings().copy(
                biosSearchPath = current.biosSearchPath,
                biosOverrideFile = current.biosOverrideFile,
                expansionRom = current.expansionRom,
                defaultPsxExe = current.defaultPsxExe,
                textureDir = current.textureDir,
                folders = current.folders,
                recursiveFolders = current.recursiveFolders,
                cheatsEnabled = current.cheatsEnabled,
                cheatsFile = current.cheatsFile,
                cheatsEnabledCodes = current.cheatsEnabledCodes,
            ),
        )

        // Every game's own settings go, except its cheat selection, which belongs to that disc.
        for (game in Ps1GameSettings.gamesWithOverrides()) {
            val cheats = Ps1GameSettings.overridesFor(game).filterKeys { it.startsWith("cheats.") }
            Ps1GameSettings.clearAll(game)
            if (cheats.isNotEmpty()) Ps1GameSettings.putOverrides(game, cheats)
        }

        // Every other stored setting. commit(), not apply(): the process is about to exit, and a
        // commit also writes out the per-game edits above, which went through apply().
        val prefs = MainActivityRuntime.prefs
        val editor = prefs.edit()
        for (key in prefs.all.keys) if (!keep(key)) editor.remove(key)
        editor.commit()

        Ps1SettingsStore.render(app)
        if (!MainActivityRuntime.restartAppIfIdle(app)) MainActivityRuntime.restartApp(app)
        return true
    }
}
