package com.armsx2.ui.settings

import com.armsx2.ui.common.padFocusRing

import androidx.compose.foundation.BorderStroke
import android.content.SharedPreferences
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.graphics.Color
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import android.widget.Toast
import com.armsx2.i18n.I18n
import com.armsx2.data.library.RecentGamesAccess
import com.armsx2.data.library.RecentGamesContentProvider
import com.armsx2.i18n.str
import com.armsx2.navigation.AppRoute
import com.armsx2.navigation.UiNavigator
import com.armsx2.runtime.MainActivityRuntime
import com.armsx2.ui.theme.BootLogoPreferences
import com.armsx2.ui.theme.LauncherOrientationPreferences
import com.armsx2.ui.theme.ToolbarPositionPreferences
import com.armsx2.ui.theme.LibraryChromePreferences
import java.io.File

@Composable
fun AppTab() {
    val currentLanguage = I18n.languages.firstOrNull { it.code == I18n.current }
    val appContext = LocalContext.current

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        // In-app GitHub-release updater. Github (sideload) flavor only: the play flavor's
        // UpdaterEntry is a no-op stub and IN_APP_UPDATER is false, so no updater code or
        // REQUEST_INSTALL_PACKAGES ships in the AAB (:app:verifyPlayFlavorClean* and
        // build-play-aab.sh both fail closed if that ever stops being true).
        if (com.armsx2.BuildConfig.IN_APP_UPDATER) {
            com.armsx2.update.UpdaterEntry()
        }
        // Same setup editor as onboarding; only its returning-user entry point moved.
        BackupActionRow(
            "📂", "games.overflow.setup", "app.setup.description", "", false,
            MainActivityRuntime::reopenSetup,
            controllerId = "segmented:${str("games.overflow.setup")}",
        )
        // Appearance: interface style, UI colours, and the library background (waves, RGB
        // cycling, custom image and the fallbacks), as in ARMSX2/ARMSX3. This is their only home:
        // the sidebar Customisation page that duplicated them is gone, and controller skins have
        // their own Skins tab.
        CollapsibleSection(str("app.interface.style")) {
            InterfaceStyleSection(showTitle = false)
        }
        // PS one style ships a fixed palette, so the colour picker would be inert under it.
        if (!com.armsx2.ui.theme.InterfacePreferences.psOne) {
            CollapsibleSection(str("app.theme")) {
                ThemeAppearanceSection(showTitle = false)
            }
        }
        CollapsibleSection(str("app.bg.style")) {
            LibraryAppearanceSection()
        }
        // Moved here when the Emulation tab went: its other rows are on Performance and BIOS.
        CollapsibleSection(str("perf.rewind.label")) {
            Ps1RewindSettings()
        }

        Surface(
            onClick = { UiNavigator.navigate(AppRoute.Language) },
            modifier = Modifier.fillMaxWidth()
                .controllerFocusable("app.language", RoundedCornerShape(20.dp), onConfirm = { UiNavigator.navigate(AppRoute.Language) }),
            shape = RoundedCornerShape(20.dp),
            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.72f),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.46f)),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Surface(
                    modifier = Modifier.size(46.dp),
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.primaryContainer,
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center) {
                        Text("◎", color = MaterialTheme.colorScheme.primary, fontSize = 23.sp, fontWeight = FontWeight.Bold)
                    }
                }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(str("app.language"), style = MaterialTheme.typography.titleMedium)
                    Text(
                        if (I18n.selected == I18n.SYSTEM_CODE) str("app.language.system") else currentLanguage?.nativeName ?: "English",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Text("›", color = MaterialTheme.colorScheme.primary, fontSize = 26.sp)
            }
        }

        ToggleRow(
            label = str("app.bootLogo"),
            value = BootLogoPreferences.enabled.value,
            description = str("app.bootLogo.desc"),
            onChange = { BootLogoPreferences.set(it) },
        )

        BackupRestoreRows()

        run {
            val prefs = MainActivityRuntime.prefs
            var shareRecent by remember(prefs) { mutableStateOf(RecentGamesAccess.isSharing(prefs)) }
            DisposableEffect(prefs) {
                val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
                    if (key == null || key == RecentGamesContentProvider.KEY_SHARE_ENABLED ||
                        key == RecentGamesAccess.KEY_GRANTED_PACKAGES
                    ) {
                        shareRecent = RecentGamesAccess.isSharing(prefs)
                    }
                }
                prefs.registerOnSharedPreferenceChangeListener(listener)
                shareRecent = RecentGamesAccess.isSharing(prefs)
                onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
            }
            ToggleRow(
                label = str("app.shareRecentGames"),
                value = shareRecent,
                description = str("app.shareRecentGames.desc"),
            ) { on ->
                RecentGamesAccess.setSharingEnabled(prefs, on)
            }
        }

        ToggleRow(
            label = str("app.blockHome"),
            value = com.armsx2.ui.ScreenPinning.enabled.value,
            description = str("app.blockHome.desc"),
            onChange = { com.armsx2.ui.ScreenPinning.set(it) },
        )

        ToggleRow(
            label = str("app.libraryMusic"),
            value = com.armsx2.LibraryMusic.enabled.value,
            description = str("app.libraryMusic.desc"),
            onChange = { com.armsx2.LibraryMusic.set(appContext, it) },
        )
        if (com.armsx2.LibraryMusic.enabled.value) {
            IntSliderRow(
                label = str("app.libraryMusic.volume"),
                value = com.armsx2.LibraryMusic.volumePercent.value,
                min = 0,
                max = 100,
                valueFormatter = { "$it%" },
                onChange = { com.armsx2.LibraryMusic.setVolume(it) },
            )
            // Custom track: plays a file the user picked from their own device. The app never
            // ships or redistributes it — same model as importing a texture pack or skin.
            val musicPicker = rememberLauncherForActivityResult(
                ActivityResultContracts.OpenDocument()
            ) { uri ->
                if (uri != null) {
                    val name = androidx.documentfile.provider.DocumentFile
                        .fromSingleUri(appContext, uri)?.name ?: "Custom track"
                    com.armsx2.LibraryMusic.setCustomTrack(appContext, uri, name)
                }
            }
            val custom = com.armsx2.LibraryMusic.customName.value
            Text(
                if (custom != null) str("app.libraryMusic.current").format(custom)
                else str("app.libraryMusic.default"),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 4.dp, top = 2.dp),
            )
            Row(
                Modifier.fillMaxWidth().padding(top = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                val pick = { musicPicker.launch(arrayOf("audio/*")) }
                OutlinedButton(
                    onClick = pick,
                    modifier = Modifier.controllerFocusable("app.libraryMusic.choose", onConfirm = pick),
                ) { Text(str("app.libraryMusic.choose")) }
                if (custom != null) {
                    val reset = { com.armsx2.LibraryMusic.clearCustomTrack(appContext) }
                    OutlinedButton(
                        onClick = reset,
                        modifier = Modifier.controllerFocusable("app.libraryMusic.reset", onConfirm = reset),
                    ) { Text(str("app.libraryMusic.reset")) }
                }
            }
        }

        // In-game pause music. Separate track and separate toggle from the library's: the pause
        // menu was silent, and people sit in it browsing settings mid-game. Off by default —
        // audio starting when you open a menu is startling if you didn't ask for it.
        ToggleRow(
            label = str("app.pauseMusic"),
            value = com.armsx2.PauseMusic.enabled.value,
            description = str("app.pauseMusic.desc"),
            onChange = { com.armsx2.PauseMusic.set(appContext, it) },
        )
        if (com.armsx2.PauseMusic.enabled.value) {
            IntSliderRow(
                label = str("app.pauseMusic.volume"),
                value = com.armsx2.PauseMusic.volumePercent.value,
                min = 0,
                max = 100,
                valueFormatter = { "$it%" },
                onChange = { com.armsx2.PauseMusic.setVolume(it) },
            )
            val pausePicker = rememberLauncherForActivityResult(
                ActivityResultContracts.OpenDocument()
            ) { uri ->
                if (uri != null) {
                    val name = androidx.documentfile.provider.DocumentFile
                        .fromSingleUri(appContext, uri)?.name ?: "Custom track"
                    com.armsx2.PauseMusic.setCustomTrack(appContext, uri, name)
                }
            }
            val pauseCustom = com.armsx2.PauseMusic.customName.value
            Text(
                if (pauseCustom != null) str("app.pauseMusic.current").format(pauseCustom)
                else str("app.pauseMusic.default"),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 4.dp, top = 2.dp),
            )
            Row(
                Modifier.fillMaxWidth().padding(top = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                val pickPause = { pausePicker.launch(arrayOf("audio/*")) }
                OutlinedButton(
                    onClick = pickPause,
                    modifier = Modifier.controllerFocusable("app.pauseMusic.choose", onConfirm = pickPause),
                ) { Text(str("app.pauseMusic.choose")) }
                if (pauseCustom != null) {
                    val resetPause = { com.armsx2.PauseMusic.clearCustomTrack(appContext) }
                    OutlinedButton(
                        onClick = resetPause,
                        modifier = Modifier.controllerFocusable("app.pauseMusic.reset", onConfirm = resetPause),
                    ) { Text(str("app.pauseMusic.reset")) }
                }
            }
        }

        // Menu sound effects. User-provided like the custom track above — the app ships no sounds;
        // the user imports a folder of named clips (select/back/menu/toggle_on/toggle_off/reset/
        // slider). Opt-in (off by default) since there are no bundled defaults to fall back on.
        ToggleRow(
            label = str("app.menuSfx"),
            value = com.armsx2.MenuSfx.enabled.value,
            description = str("app.menuSfx.desc"),
            onChange = { com.armsx2.MenuSfx.set(appContext, it) },
        )
        if (com.armsx2.MenuSfx.enabled.value) {
            IntSliderRow(
                label = str("app.menuSfx.volume"),
                value = com.armsx2.MenuSfx.volumePercent.value,
                min = 0,
                max = 100,
                valueFormatter = { "$it%" },
                onChange = { com.armsx2.MenuSfx.setVolume(it) },
            )
            val sfxPicker = rememberLauncherForActivityResult(
                ActivityResultContracts.OpenDocumentTree()
            ) { uri ->
                if (uri != null) {
                    val n = com.armsx2.MenuSfx.importFromTree(appContext, uri)
                    Toast.makeText(
                        appContext,
                        if (n > 0) I18n.get("app.menuSfx.imported").format(n)
                        else I18n.get("app.menuSfx.importNone"),
                        Toast.LENGTH_LONG,
                    ).show()
                }
            }
            val pack = com.armsx2.MenuSfx.packName.value
            Text(
                if (pack != null) str("app.menuSfx.current").format(pack) else str("app.menuSfx.none"),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 4.dp, top = 2.dp),
            )
            Row(
                Modifier.fillMaxWidth().padding(top = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                val pick = { sfxPicker.launch(null) }
                OutlinedButton(
                    onClick = pick,
                    modifier = Modifier.controllerFocusable("app.menuSfx.choose", onConfirm = pick),
                ) { Text(str("app.menuSfx.choose")) }
                if (pack != null) {
                    val clear = { com.armsx2.MenuSfx.clear(appContext) }
                    OutlinedButton(
                        onClick = clear,
                        modifier = Modifier.controllerFocusable("app.menuSfx.reset", onConfirm = clear),
                    ) { Text(str("app.menuSfx.reset")) }
                }
            }
        }

        SegmentedRow(
            label = str("app.toolbarPosition"),
            options = listOf(str("app.toolbarPosition.top"), str("app.toolbarPosition.bottom")),
            selectedIndex = if (ToolbarPositionPreferences.atBottom.value) 1 else 0,
            onChange = { ToolbarPositionPreferences.set(it == 1) },
        )

        // Launcher/library rotation — independent of the per-game renderer rotation (Renderer tab).
        SegmentedRow(
            label = str("app.launcherRotation"),
            options = listOf(
                str("app.launcherRotation.device"),
                str("app.launcherRotation.landscape"),
                str("app.launcherRotation.portrait"),
                str("app.launcherRotation.auto"),
            ),
            selectedIndex = LauncherOrientationPreferences.mode.value.coerceIn(0, 3),
            description = str("app.launcherRotation.desc"),
            onChange = {
                LauncherOrientationPreferences.set(it)
                MainActivityRuntime.instance?.applyEmulationOrientation()  // live-apply (no game running)
            },
        )

        ToggleRow(
            label = str("app.library.search"),
            value = LibraryChromePreferences.showSearch.value,
            description = str("app.library.search.desc"),
            onChange = LibraryChromePreferences::setShowSearch,
        )

        // Text entry: our own on-screen keyboard (default, gamepad-navigable) vs the Android IME.
        // Seeded via refreshUseSystemIme() because this row can compose before the keyboard has
        // ever been opened, which is the only other place the preference gets read.
        run {
            remember { com.armsx2.ui.home.LibraryKeyboard.refreshUseSystemIme() }
            ToggleRow(
                label = str("app.keyboard.systemIme"),
                value = com.armsx2.ui.home.LibraryKeyboard.useSystemIme.value,
                description = str("app.keyboard.systemIme.desc"),
                onChange = com.armsx2.ui.home.LibraryKeyboard::setUseSystemIme,
            )
        }

        ToggleRow(
            label = str("app.library.recents"),
            value = LibraryChromePreferences.showRecents.value,
            description = str("app.library.recents.desc"),
            onChange = LibraryChromePreferences::setShowRecents,
        )

        ToggleRow(
            label = str("app.library.collections"),
            value = LibraryChromePreferences.showCollections.value,
            description = str("app.library.collections.desc"),
            onChange = LibraryChromePreferences::setShowCollections,
        )

        com.armsx2.ui.bigpicture.BigPicturePreferences.load()
        ToggleRow(
            label = str("bigPicture.startIn"),
            value = com.armsx2.ui.bigpicture.BigPicturePreferences.startIn.value,
            description = str("bigPicture.startIn.desc"),
            onChange = com.armsx2.ui.bigpicture.BigPicturePreferences::setStartIn,
        )
        com.armsx2.ui.bigpicture.BigPictureMusic.load()
        ToggleRow(
            label = str("bigPicture.music"),
            value = com.armsx2.ui.bigpicture.BigPictureMusic.enabled.value,
            description = str("bigPicture.music.desc"),
            onChange = com.armsx2.ui.bigpicture.BigPictureMusic::setEnabled,
        )
        if (com.armsx2.ui.bigpicture.BigPictureMusic.enabled.value) {
            IntSliderRow(
                label = str("bigPicture.music.volume"),
                value = com.armsx2.ui.bigpicture.BigPictureMusic.volumePercent.value,
                min = 0,
                max = 100,
                valueFormatter = { "$it%" },
                onChange = com.armsx2.ui.bigpicture.BigPictureMusic::setVolume,
            )
        }

        // Moved off the library overflow menu, where it was the odd one out: every other
        // library-appearance preference already lives here beside cover size and opacity.
        ToggleRow(
            label = str("games.overflow.gridNames"),
            value = com.armsx2.GridLabels.show.value,
            description = str("app.library.gridNames.desc"),
            onChange = { com.armsx2.GridLabels.set(it) },
        )

        IntSliderRow(
            label = str("app.library.coverSize"),
            value = (com.armsx2.ui.UiScale.coverScale.value * 100f).toInt().coerceIn(75, 250),
            min = 75,
            max = 250,
            valueFormatter = { "$it%" },
            onChange = { com.armsx2.ui.UiScale.setCoverScale(it / 100f) },
        )

        IntSliderRow(
            label = str("app.library.opacity"),
            value = LibraryChromePreferences.libraryOpacity.value,
            min = 20,
            max = 100,
            valueFormatter = { "$it%" },
            onChange = LibraryChromePreferences::setLibraryOpacity,
        )

        ClearCacheRow()
        ResetAllSettingsRow()
    }
}

/**
 * The App tab's last row: every setting in the app back to default ([com.armsx2.config.SettingsReset]).
 * Two steps, inline rather than a dialog so the pad drives it like any other row: the first press
 * says what will and will not be reset, and only "Yes, reset everything" does it.
 */
@Composable
private fun ResetAllSettingsRow() {
    val context = LocalContext.current
    InlineResetRow(
        label = str("app.resetAll.label"),
        description = str("app.resetAll.description"),
        warning = str("app.resetAll.confirm"),
        confirmLabel = str("app.resetAll.yes"),
        controllerId = "app.resetAll",
    ) {
        // On success the app restarts, so a message only ever shows when nothing was reset.
        if (com.armsx2.config.SettingsReset.resetAll(context)) null else I18n.get("app.resetAll.gameRunning")
    }
}

/** Clear cached, regenerable data: compiled shader/pipeline caches (Vulkan + GL) and
 *  the cover-art image cache. All of it rebuilds automatically, so this only frees space
 *  and forces a clean rebuild — handy after a driver change or if a cache looks corrupt. */
@Composable
private fun ClearCacheRow() {
    val context = LocalContext.current
    var status by remember { mutableStateOf("") }
    Surface(
        onClick = { status = clearAppCaches(context) },
        modifier = Modifier.fillMaxWidth()
            .controllerFocusable("app.clearCache", RoundedCornerShape(20.dp), onConfirm = { status = clearAppCaches(context) }),
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.72f),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.46f)),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Surface(
                modifier = Modifier.size(46.dp),
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.primaryContainer,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center) {
                    Text("🧹", fontSize = 21.sp)
                }
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(str("app.clearCache"), style = MaterialTheme.typography.titleMedium)
                Text(
                    status.ifEmpty { str("app.clearCache.desc") },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/** Export / import everything a reinstall would destroy: save states, memory cards, artwork,
 *  per-game settings, controller profiles, patches and every preference. ROMs and BIOS are left
 *  out — those live outside the app and survive on their own. See [com.armsx2.BackupManager]. */
@Composable
private fun BackupRestoreRows() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("") }

    // Both directions run on IO: a full data root is tens to hundreds of MB and would jank (or ANR)
    // on the main thread. `busy` blocks a second tap while one is in flight.
    val exporter = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/zip")
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        busy = true
        status = I18n.get("app.backup.working")
        scope.launch(Dispatchers.IO) {
            val r = runCatching {
                context.contentResolver.openOutputStream(uri)?.use {
                    com.armsx2.BackupManager.export(context, it)
                } ?: com.armsx2.BackupManager.BackupResult(false, "could not open destination")
            }.getOrElse { com.armsx2.BackupManager.BackupResult(false, it.message ?: "failed") }
            withContext(Dispatchers.Main) {
                busy = false
                status = if (r.ok) I18n.get("app.backup.exported").replace("%s", r.detail)
                         else I18n.get("app.backup.failed").replace("%s", r.detail)
                Toast.makeText(context, status, Toast.LENGTH_LONG).show()
            }
        }
    }
    val importer = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        busy = true
        status = I18n.get("app.backup.working")
        scope.launch(Dispatchers.IO) {
            val r = runCatching {
                context.contentResolver.openInputStream(uri)?.use {
                    com.armsx2.BackupManager.restore(context, it)
                } ?: com.armsx2.BackupManager.BackupResult(false, "could not open file")
            }.getOrElse { com.armsx2.BackupManager.BackupResult(false, it.message ?: "failed") }
            withContext(Dispatchers.Main) {
                busy = false
                status = if (r.ok) I18n.get("app.backup.imported").replace("%s", r.detail)
                         else I18n.get("app.backup.failed").replace("%s", r.detail)
                Toast.makeText(context, status, Toast.LENGTH_LONG).show()
                // Preferences are read once at startup, so this process would keep serving the old
                // values and then overwrite the restored XML on its next write. Restart to adopt.
                if (r.ok) MainActivityRuntime.restartApp(context)
            }
        }
    }

    val doExport = { if (!busy) exporter.launch(com.armsx2.BackupManager.suggestedName(context)) }
    val doImport = {
        if (!busy) importer.launch(arrayOf("application/zip", "application/octet-stream"))
    }

    BackupActionRow("💾", "app.backup.export", "app.backup.export.desc", status, busy, doExport)
    BackupActionRow("📥", "app.backup.import", "app.backup.import.desc", "", busy, doImport)

    /*
        Fetch every missing cover up front, into <DataRoot>/covers.

        Coil already pulls a cover when a tile scrolls into view, but that is lazy and lives in a
        cache: art does not exist until you have looked at the game, never appears offline, and
        vanishes on a cache clear. This walks the whole library once and writes real files, so the
        grid is populated before it is scrolled and stays populated afterwards.
    */
    var coverStatus by remember { mutableStateOf("") }
    val doCovers = {
        if (!busy) {
            busy = true
            coverStatus = ""
            scope.launch {
                val result = withContext(Dispatchers.IO) {
                    com.armsx2.CoverCatalogue.load(context)
                    // The library rows, not a raw re-walk: their serials come from the disc for
                    // POSIX and SAF alike (descriptor-lease probe), and coverSerial adds the same
                    // filename fallbacks the grid itself renders with — so this fetches exactly
                    // the covers the shelves will ask for.
                    val repo = com.armsx2.data.library.GameLibraryRepository(context)
                    val games = repo.loadCached().games.ifEmpty {
                        runCatching { repo.scan(com.armsx2.runtime.MainActivityRuntime.romsDirs.value) }
                            .getOrDefault(emptyList())
                    }
                    val serials = games.mapNotNull { it.coverSerial }
                    if (serials.isEmpty()) return@withContext null
                    com.armsx2.core.Ps1Covers.downloadMissing(serials) { done, total ->
                        coverStatus = "$done / $total"
                    }
                }
                coverStatus = when {
                    // No serial anywhere usually means the library itself is empty — which on
                    // Android 11+ is the all-files-access case, not a cover problem.
                    result == null -> I18n.get("app.covers.none")
                    result.failed > 0 -> I18n.get("app.covers.incomplete")
                        .replace("%d", result.downloaded.toString()).replace("%s", result.failed.toString())
                    result.downloaded == 0 -> I18n.get("app.covers.upToDate")
                    else -> I18n.get("app.covers.done").replace("%d", result.downloaded.toString())
                }
                busy = false
                com.armsx2.CoverCatalogue.refreshImages()
                com.armsx2.core.Ps1Library.rescan.intValue++
            }
        }
    }
    BackupActionRow("🖼️", "app.covers", "app.covers.desc", coverStatus, busy, doCovers)

    // Capture writes bounded private logs; only explicit export opens the document picker.
    var logCapture by remember { mutableStateOf(com.armsx2.DiagnosticsReport.isEnabled(context)) }
    val logPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("text/plain"),
    ) { uri ->
        if (uri != null) {
            com.armsx2.DiagnosticsReport.setExportDestination(context, uri)
            scope.launch {
                val result = withContext(Dispatchers.IO) { com.armsx2.DiagnosticsReport.refresh(context) }
                val message = when (result) {
                    com.armsx2.DiagnosticExportGate.Result.SUCCESS -> "app.logs.saved"
                    com.armsx2.DiagnosticExportGate.Result.FAILED -> "app.logs.failed"
                    com.armsx2.DiagnosticExportGate.Result.BUSY -> "app.logs.busy"
                }
                android.widget.Toast.makeText(
                    context,
                    I18n.get(message),
                    android.widget.Toast.LENGTH_LONG,
                ).show()
            }
        }
    }
    ToggleRow(
        label = str("app.logs"),
        value = logCapture,
        description = str("app.logs.desc"),
    ) { v ->
        if (v) {
            com.armsx2.DiagnosticsReport.enable(context)
            logCapture = true
        } else {
            com.armsx2.DiagnosticsReport.disable(context)
            logCapture = false
        }
    }
    OutlinedButton(
        onClick = { logPicker.launch("armsx-report-${com.armsx2.BuildConfig.VERSION_NAME}.txt") },
        modifier = Modifier.fillMaxWidth().padFocusRing(),
    ) {
        Text(str("app.logs.export"))
    }
    if (com.armsx2.BuildConfig.DIAGNOSTIC_BUILD) {
        Text(str("app.logs.diagnostic"), style = MaterialTheme.typography.bodySmall)
    }

    // Factory reset. Sits with Backup/Restore because Export is the thing to do first — the
    // prompt says so. Routed through GlobalConfirm rather than a local overlay: this row is
    // inside a scrolling tab, so a scrim drawn here would clip to the row's bounds.
    val doReset = {
        if (!busy) {
            com.armsx2.ui.common.GlobalConfirm.ask(
                title = I18n.get("app.reset.title"),
                message = I18n.get("app.reset.message"),
                confirmLabel = I18n.get("app.reset.confirm"),
                destructive = true,
            ) { MainActivityRuntime.resetAppToDefaults(context) }
        }
    }
    BackupActionRow("♻️", "app.reset", "app.reset.desc", "", busy, doReset)
}

@Composable
private fun BackupActionRow(
    emoji: String,
    labelKey: String,
    descKey: String,
    status: String,
    busy: Boolean,
    onClick: () -> Unit,
    controllerId: String = labelKey,
) {
    Surface(
        onClick = onClick,
        enabled = !busy,
        modifier = Modifier.fillMaxWidth()
            .controllerFocusable(controllerId, RoundedCornerShape(20.dp), onConfirm = onClick),
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.72f),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.46f)),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Surface(
                modifier = Modifier.size(46.dp),
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.primaryContainer,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center) {
                    Text(emoji, fontSize = 21.sp)
                }
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(str(labelKey), style = MaterialTheme.typography.titleMedium)
                Text(
                    status.ifEmpty { str(descKey) },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/** Delete shader/pipeline caches (assetCopyRoot/cache) + the OS cache dir (Coil image
 *  cache, temp files). Returns a human-readable summary for the row + a toast. */
private fun clearAppCaches(context: android.content.Context): String {
    var removed = 0
    var bytes = 0L
    fun wipe(dir: File?) {
        val entries = dir?.listFiles() ?: return
        for (f in entries) {
            val size = if (f.isFile) f.length() else 0L
            val ok = if (f.isDirectory) f.deleteRecursively() else runCatching { f.delete() }.getOrDefault(false)
            if (ok) { removed++; bytes += size }
        }
    }
    // Compiled shader / pipeline caches live under the app-private asset-copy root.
    wipe(File(MainActivityRuntime.assetCopyRoot(context), "cache"))
    // Coil cover-art cache + any transient files in the OS-managed cache dir.
    wipe(context.cacheDir)
    val summary = if (removed > 0) {
        val mb = bytes / (1024.0 * 1024.0)
        if (mb >= 0.1) I18n.get("app.clearCache.done").replace("%s", String.format("%.1f MB", mb))
        else I18n.get("app.clearCache.doneSmall")
    } else {
        I18n.get("app.clearCache.empty")
    }
    Toast.makeText(context, summary, Toast.LENGTH_SHORT).show()
    return summary
}
