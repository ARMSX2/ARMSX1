package com.armsx2.ui.cheats
import com.armsx2.ui.common.padFocusRing

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.armsx2.GameInfo
import com.armsx2.cheats.Ps1CheatEntry
import com.armsx2.cheats.Ps1Cheats
import com.armsx2.cheats.Ps1CheatDatabase
import com.armsx2.cheats.Ps1CheatDatabaseIndex
import com.armsx2.cheats.Ps1CheatDatabaseItem
import com.armsx2.cheats.Ps1CheatIdentity
import com.armsx2.cheats.Ps1CheatSearch
import com.armsx2.i18n.str
import com.armsx2.runtime.MainActivityRuntime
import com.armsx2.ui.common.ArmsBackdrop
import com.armsx2.ui.common.ArmsTopBar
import com.armsx2.ui.common.GlassPanel
import com.armsx2.ui.common.RoundAction
import com.armsx2.ui.common.SectionTitle
import com.armsx2.ui.common.StatusChip
import com.armsx2.ui.home.LibraryKeyboard
import com.armsx2.ui.settings.LocalPs1SettingsScope
import com.armsx2.ui.settings.Ps1ActionRow
import com.armsx2.ui.settings.Ps1InfoRow
import com.armsx2.ui.settings.SettingsDivider
import com.armsx2.ui.settings.ToggleRow
import kr.co.iefriends.pcsx2.NativeApp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.ensureActive

/**
 * Cheats for one PS1 game.
 *
 * ## What replaced what
 *
 * This replaces the lifted PS2 Patch Manager, which was PNACH-shaped end to end — files named
 * `<SERIAL>_<CRC>.pnach`, an online browser keyed by PS2 serials, and five NativeApp calls
 * (`setEnabledPatches`, `reloadPatches`, `getGameCRC`, `getGameSerial`, `getGameSerialFromFd`)
 * that were every one of them EMPTY STUBS. It was reachable from the drawer and from the pause
 * menu, so a user could tick a patch, watch the UI say it was on, and have nothing whatsoever
 * happen. Both of those entry points now come here, and every control on this screen reaches a
 * real native or a real file.
 *
 * ## The one rule this screen enforces
 *
 * A cheat is per-GAME. There is no global cheat list and no way to make one — every write goes
 * through [Ps1Cheats.setEnabled], which writes at the game's tier of the per-game settings layer.
 * The PS2 project stored enablement by NAME somewhere that could be global, and the result was
 * that arming "Infinite Health" in one game armed the identically-named group in every other
 * game the user owned.
 */

// ---- the shared body -------------------------------------------------------------------------

/**
 * The whole feature, minus chrome. Used by both the settings-hub tab and the full screen so the
 * two can never drift.
 *
 * Without a game, browse the bundled database read-only. Enabling or importing
 * cheats still requires an explicit per-game target.
 */
@Composable
fun Ps1CheatsPanel(gameKey: String?, gameTitle: String?, gameUri: String? = null) {
    val context = LocalContext.current.applicationContext

    if (gameKey.isNullOrBlank()) {
        Ps1CheatDatabaseBrowser()
        return
    }

    // Bumped whenever the file or the selection changes, to re-read both. The file is on disk and
    // the selection is in prefs; neither is something Compose can observe on its own.
    var revision by remember(gameKey) { mutableIntStateOf(0) }

    val settings = remember(gameKey, revision) { Ps1Cheats.settingsFor(context, gameKey) }
    val entries = remember(gameKey, revision) { Ps1Cheats.entriesFor(context, gameKey) }
    val file = remember(gameKey, revision) { Ps1Cheats.fileFor(context, gameKey) }
    val running = remember(gameKey, revision) { Ps1Cheats.isRunning(gameKey) }
    var armed by remember(gameKey, revision) { mutableIntStateOf(if (running) Ps1Cheats.armedCount() else -1) }
    // What the EMULATOR parsed out of the same file. Only asked for while this game is the one
    // running, because the core holds one catalogue at a time and it belongs to that game.
    // Listing an entry the engine never saw is a lie the user cannot detect on their own, so it
    // is checked rather than assumed — see the mismatch notice below.
    val coreEntries = remember(gameKey, revision) {
        if (running) Ps1Cheats.coreCatalogue() else emptyList()
    }
    val hardcore = remember(revision) { runCatching { NativeApp.isHardcoreMode() }.getOrDefault(false) }

    val coroutineScope = rememberCoroutineScope()
    var database by remember(gameKey) { mutableStateOf<Ps1CheatDatabaseIndex?>(null) }
    var databaseBusy by remember(gameKey) { mutableStateOf(true) }
    var databaseFailed by remember(gameKey) { mutableStateOf(false) }
    var matchedCatalogues by remember(gameKey) { mutableStateOf<List<Ps1CheatDatabaseItem>>(emptyList()) }
    var verifiedSerial by remember(gameKey) { mutableStateOf<String?>(null) }
    var browsingDatabase by remember(gameKey) { mutableStateOf(false) }
    var browseAllGames by remember(gameKey) { mutableStateOf(false) }
    var pendingCatalogue by remember(gameKey) { mutableStateOf<Ps1CheatDatabaseItem?>(null) }
    var databaseQuery by remember(gameKey) { mutableStateOf("") }
    var databaseRevision by remember(gameKey) { mutableIntStateOf(0) }
    var cheatQuery by remember(gameKey) { mutableStateOf("") }
    var showTools by remember(gameKey) { mutableStateOf(false) }
    var otherDisc by remember(gameKey) { mutableStateOf<Set<String>>(emptySet()) }
    // Every row is laid out at once inside the page's scroll, so long lists are shown in parts.
    var cheatLimit by remember(gameKey, cheatQuery) { mutableIntStateOf(CHEATS_SHOWN) }
    var resultLimit by remember(gameKey, databaseQuery) { mutableIntStateOf(30) }
    var searching by remember(gameKey) { mutableStateOf<String?>(null) }

    LaunchedEffect(gameKey, gameUri, databaseRevision) {
        databaseBusy = true
        val result = withContext(Dispatchers.IO) {
            val lookupContext = currentCoroutineContext()
            runCatching {
                val index = Ps1CheatDatabase.index(context)
                // Never use the filename/cover-art guess as a running game's identity.
                val serial = if (Ps1Cheats.isRunning(gameKey))
                    Ps1CheatDatabaseIndex.normaliseSerial(runCatching { NativeApp.getGameSerial() }.getOrNull())
                else if (gameUri != null) Ps1CheatIdentity.resolve(context, gameUri) { !lookupContext.isActive }
                else Ps1CheatDatabaseIndex.normaliseSerial(gameKey)
                lookupContext.ensureActive()
                val matches = index.automaticCatalogues(serial)
                val installed = runCatching {
                    if (matches.isNotEmpty()) {
                        val catalogues = Ps1CheatDatabase.catalogues(context, matches)
                        lookupContext.ensureActive()
                        Ps1Cheats.addDatabaseCatalogues(context, gameKey, catalogues)
                    }
                }.isSuccess
                otherDisc = runCatching { Ps1Cheats.otherDiscCheats(context, gameKey, serial) }.getOrDefault(emptySet())
                Triple(index, serial, matches to installed)
            }
        }
        result.onSuccess { (index, serial, installation) ->
            database = index
            verifiedSerial = serial
            matchedCatalogues = if (installation.second) installation.first else emptyList()
            // A candidate list must not look like an empty database just because
            // its region/revision needs confirmation rather than blind auto-import.
            browsingDatabase = matchedCatalogues.isEmpty() && Ps1Cheats.entriesFor(context, gameKey).isEmpty()
            revision++
        }
        databaseFailed = result.isFailure || result.getOrNull()?.third?.second == false
        databaseBusy = false
    }

    fun loadCatalogue(item: Ps1CheatDatabaseItem) {
        if (databaseBusy) return
        if (database?.isIncompatible(item, verifiedSerial) == true) {
            pendingCatalogue = item
            return
        }
        databaseBusy = true
        databaseFailed = false
        coroutineScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    Ps1Cheats.addDatabaseCatalogues(context, gameKey, Ps1CheatDatabase.catalogues(context, listOf(item)))
                }
            }
            if (result.isSuccess) {
                matchedCatalogues = (matchedCatalogues + item).distinctBy { it.id }
                pendingCatalogue = null
                browsingDatabase = false
                revision++
            }
            databaseFailed = result.isFailure
            databaseBusy = false
        }
    }

    // Shown at once; the file work follows in the background.
    var selection by remember(gameKey, revision) { mutableStateOf(settings.cheatsEnabled to settings.cheatsEnabledCodes) }
    val (master, enabled) = selection
    val enabledNames = remember(enabled) { enabled.mapTo(HashSet()) { it.trim().lowercase() } }
    val suggestedCatalogues = remember(database, verifiedSerial, gameTitle) {
        database?.suggestions(verifiedSerial, gameTitle).orEmpty()
    }
    val otherRegionCatalogues = remember(database, verifiedSerial, gameTitle) {
        val index = database
        index?.suggestions(null, gameTitle).orEmpty().filter { index?.isIncompatible(it, verifiedSerial) == true }
    }

    fun commit(nextMaster: Boolean, nextEnabled: List<String>) {
        selection = nextMaster to nextEnabled
        val write = Ps1Cheats.setEnabledAsync(context, gameKey, nextMaster, nextEnabled)
        coroutineScope.launch {
            write.join()
            if (running) armed = Ps1Cheats.armedCount()
        }
    }

    // Text entry hands off to LibraryKeyboard, not a Compose AlertDialog: a modal Dialog owns its
    // own focused window and swallows gamepad keys, so a pad user could open the paste box and
    // then be unable to type in it. The keyboard's CLOSING is the commit signal — it has no
    // "done" callback, same as the rename row on the Info tab.
    var pasting by remember { mutableStateOf(false) }
    // Resolved out here: str() is @Composable, so it cannot be called from inside the effect
    // below or from the row's onClick lambda.
    val pastedGroupName = str("cheats.pastedGroup")
    val pastePlaceholder = str("cheats.action.paste.placeholder")
    val strSearchGames = str("cheats.database.search")
    val strSearchCheats = str("cheats.database.searchCheats")
    LaunchedEffect(LibraryKeyboard.visible.value) {
        if (searching != null && !LibraryKeyboard.visible.value) {
            if (searching == "database") databaseQuery = LibraryKeyboard.text.value.trim()
            else cheatQuery = LibraryKeyboard.text.value.trim()
            searching = null
        } else if (pasting && !LibraryKeyboard.visible.value) {
            pasting = false
            val text = LibraryKeyboard.text.value.trim()
            if (text.isNotEmpty()) {
                // A bare paste with no header still becomes a selectable entry (the parser calls
                // it "Unnamed codes"), but naming it is what makes a list of five cheats usable,
                // so wrap anything that does not already carry one.
                val body = if (text.contains('[')) text else "[$pastedGroupName]\n$text"
                Ps1Cheats.appendText(context, gameKey, body)
                revision++
            }
        }
    }

    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            val text = runCatching {
                context.contentResolver.openInputStream(uri)?.use { it.readBytes().decodeToString() }
            }.getOrNull()
            if (!text.isNullOrEmpty()) {
                Ps1Cheats.appendText(context, gameKey, text)
                revision++
            }
        }
    }

    // Names the selection holds that the file no longer has. This is the failure a user cannot
    // diagnose on their own — the switch is on and nothing happens — and it is exactly what
    // renaming a group in the .cht produces, so it is stated rather than left to be discovered.
    val known = remember(entries) { entries.mapTo(HashSet()) { it.name.trim().lowercase() } }
    val orphans = enabled.filter { it.trim().lowercase() !in known }

    Column(Modifier.fillMaxWidth()) {
        GlassPanel(Modifier.fillMaxWidth()) {
            Column {
                SectionTitle(gameTitle ?: gameKey,
                    verifiedSerial ?: str(if (databaseBusy) "cheats.database.loading" else "games.unknownSerial"))
                Spacer(Modifier.height(8.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    StatusChip(str("cheats.ui.available").format(entries.size))
                    StatusChip(str("cheats.ui.selected").format(entries.count { it.name.trim().lowercase() in enabledNames }))
                    // Real core count, not the number of selected switches.
                    if (running && armed >= 0) StatusChip(str("cheats.ui.active").format(armed))
                }
                if (matchedCatalogues.size > 1) {
                    Spacer(Modifier.height(6.dp))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        matchedCatalogues.map { Ps1CheatDatabaseIndex.formatLabel(it.title) }.distinct().forEach { StatusChip(it) }
                    }
                }
                Text(
                    when {
                        databaseBusy -> str("cheats.database.loading")
                        databaseFailed -> str("cheats.database.failed")
                        matchedCatalogues.size > 1 -> str("cheats.ui.matchedLists").format(matchedCatalogues.size)
                        matchedCatalogues.size == 1 -> str("cheats.ui.matched").format(matchedCatalogues.single().title)
                        suggestedCatalogues.isNotEmpty() -> str("cheats.database.candidates").format(suggestedCatalogues.size)
                        otherRegionCatalogues.isNotEmpty() -> str("cheats.database.otherRegionOnly")
                        else -> str("cheats.database.missing").format(verifiedSerial ?: gameKey)
                    },
                    color = if (databaseFailed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 13.sp,
                    modifier = Modifier.padding(vertical = 8.dp),
                )
            }
        }

        Spacer(Modifier.height(10.dp))

        if (hardcore) {
            Notice(
                title = str("cheats.hardcore.title"),
                body = str("cheats.hardcore.body"),
                tint = MaterialTheme.colorScheme.error,
            )
        }

        ToggleRow(
            label = str("cheats.master.label"),
            value = master && !hardcore,
            description = str("cheats.ui.masterHint"),
            idSuffix = "cheats.master",
        ) { on ->
            if (!hardcore) commit(on, enabled)
        }
        Spacer(Modifier.height(12.dp))
        SectionTitle(str("cheats.ui.list"))

        if (entries.isNotEmpty()) {
            CheatSearchBar(
                query = cheatQuery, placeholder = str("cheats.database.searchCheats"),
                controllerId = "ps1.cheats.search", onClear = { cheatQuery = "" },
            ) {
                searching = "cheats"
                LibraryKeyboard.open(initial = cheatQuery, onChange = { cheatQuery = it }, placeholder = strSearchCheats)
            }
        }

        if (entries.isEmpty()) {
            Text(
                str("cheats.empty.body"),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 13.sp,
                lineHeight = 18.sp,
                modifier = Modifier.padding(vertical = 10.dp),
            )
        } else {
            // Cheats for another disc go last: at the top they looked like the ones to use.
            val visibleEntries = entries.filter { Ps1CheatSearch.matches(it.name, cheatQuery) }.sortedBy { it.name in otherDisc }
            if (visibleEntries.isEmpty()) Text(str("cheats.database.noResults"), color = MaterialTheme.colorScheme.onSurfaceVariant)
            visibleEntries.take(cheatLimit).forEach { entry ->
                CheatRow(
                    entry = entry,
                    checked = master && entry.name.trim().lowercase() in enabledNames,
                    otherDisc = entry.name in otherDisc,
                    locked = hardcore,
                ) { on ->
                    val next = enabled.filterNot { it.equals(entry.name, ignoreCase = true) }
                    // Turning a cheat on turns the master switch on with it. A row that ticks
                    // and does nothing because a switch further up is off is the same bug as a
                    // row wired to a stub, from the user's side of the screen.
                    commit(if (on) true else master, if (on) next + entry.name else next)
                }
            }
            if (visibleEntries.size > cheatLimit) Ps1ActionRow(
                label = str("cheats.database.start.moreCheats"), controllerId = "ps1.cheats.more",
                description = "$cheatLimit / ${visibleEntries.size}",
            ) { cheatLimit += CHEATS_SHOWN }
        }

        // The app's reader and the core's parser disagreeing means this list is not describing
        // what will actually run. It should be impossible; saying so out loud is what makes it a
        // bug report instead of a mystery.
        if (running && coreEntries.isNotEmpty() && coreEntries.size != entries.size) {
            Notice(
                title = str("cheats.mismatch.title"),
                body = str("cheats.mismatch.body").format(entries.size, coreEntries.size),
                tint = MaterialTheme.colorScheme.error,
            )
        }

        if (orphans.isNotEmpty()) {
            Notice(
                title = str("cheats.orphans.title"),
                body = str("cheats.orphans.body").format(orphans.joinToString(", ")),
                tint = MaterialTheme.colorScheme.tertiary,
                actionLabel = str("cheats.orphans.clear"),
                onAction = { commit(master, enabled.filterNot { it in orphans }) },
            )
        }

        if (!running && master && enabled.isNotEmpty()) {
            Text(
                str("cheats.note.nextLaunch"),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 13.sp,
                lineHeight = 18.sp,
                modifier = Modifier.padding(vertical = 8.dp),
            )
        }

        Spacer(Modifier.height(12.dp))
        Ps1ActionRow(
            label = str(if (browsingDatabase) "cheats.database.close" else "cheats.database.browse"),
            controllerId = "ps1.cheats.database",
        ) { browsingDatabase = !browsingDatabase }

        key(gameKey) {
            CheatDownloadButton(blocked = databaseBusy, onBusyChanged = { databaseBusy = it }) {
                pendingCatalogue = null
                databaseRevision++
            }
        }

        if (browsingDatabase && database != null) {
            val index = database!!
            val results = remember(database, databaseQuery, suggestedCatalogues, browseAllGames) {
                if (databaseQuery.isBlank()) {
                    if (browseAllGames) index.items else suggestedCatalogues
                } else index.search(databaseQuery)
            }
            Ps1ActionRow(
                label = str(if (browseAllGames) "cheats.database.thisGame" else "cheats.database.allGames"),
                controllerId = "ps1.cheats.database.scope",
            ) { browseAllGames = !browseAllGames }
            CheatSearchBar(
                query = databaseQuery,
                placeholder = str("cheats.database.search"),
                controllerId = "ps1.cheats.database.search",
                onClear = { databaseQuery = "" },
            ) {
                searching = "database"
                LibraryKeyboard.open(initial = databaseQuery, onChange = { databaseQuery = it }, placeholder = strSearchGames)
            }
            if (pendingCatalogue != null) {
                val selected = pendingCatalogue!!
                val incompatible = index.isIncompatible(selected, verifiedSerial)
                Notice(
                    title = selected.title,
                    body = str(if (incompatible) "cheats.database.regionBlocked" else "cheats.database.confirm")
                        .format(verifiedSerial ?: gameKey),
                    tint = if (incompatible) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.tertiary,
                )
                if (!incompatible) Ps1ActionRow(
                    label = str("cheats.database.load"), controllerId = "ps1.cheats.database.load",
                ) { loadCatalogue(selected) }
                Ps1ActionRow(
                    label = str("action.cancel"), controllerId = "ps1.cheats.database.cancel",
                ) { pendingCatalogue = null }
            }
            results.take(resultLimit).forEach { item ->
                Ps1ActionRow(
                    label = item.title,
                    controllerId = "ps1.cheats.database.${item.id}",
                    description = catalogueCount(item) +
                        if (index.isIncompatible(item, verifiedSerial)) " · " + str("cheats.database.wrongRegion") else "",
                ) { if (!databaseBusy) pendingCatalogue = item }
            }
            if (results.isEmpty()) Text(str("cheats.database.noResults"), color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (results.size > resultLimit) Ps1ActionRow(
                label = str("cheats.database.more"), controllerId = "ps1.cheats.database.more",
            ) { resultLimit += 30 }
            CheatDatabaseAttribution()
        }

        Ps1ActionRow(
            label = str(if (showTools) "cheats.ui.tools.close" else "cheats.ui.tools"),
            controllerId = "ps1.cheats.tools",
        ) { showTools = !showTools }
        if (showTools) {
            Ps1ActionRow(
                label = str("cheats.action.paste"),
                controllerId = "ps1.cheats.paste",
            ) {
                pasting = true
                LibraryKeyboard.open(initial = "", onChange = {}, placeholder = pastePlaceholder)
            }
            SettingsDivider()
            Ps1ActionRow(
                label = str("cheats.action.import"),
                controllerId = "ps1.cheats.import",
            ) {
                // Community .cht/.txt lists can have generic provider MIME types.
                importer.launch(arrayOf("*/*"))
            }
            SettingsDivider()
            Ps1ActionRow(
                label = str("cheats.action.reload"),
                controllerId = "ps1.cheats.reload",
            ) { revision++ }
            Ps1InfoRow(str("cheats.info.file"), file.absolutePath)
            if (running) Ps1InfoRow(str("cheats.info.armed"), if (armed >= 0) armed.toString() else "-")
            Ps1InfoRow(str("cheats.database.source"), "Libretro contributors · CC BY-SA 4.0",
                "https://github.com/libretro/libretro-database · https://creativecommons.org/licenses/by-sa/4.0/")
        }
    }
}

private const val CHEATS_SHOWN = 60

@Composable
private fun CheatRow(
    entry: Ps1CheatEntry,
    checked: Boolean,
    otherDisc: Boolean,
    locked: Boolean,
    onChange: (Boolean) -> Unit,
) {
    val details = buildString {
        // Generated catalogue provenance repeats the same long game title on
        // every switch. The matched header/file tools retain it; custom notes
        // and unsupported-code warnings still belong on their individual rows.
        if (entry.description.isNotEmpty() && !entry.description.startsWith("Libretro: ")) {
            append(entry.description)
        }
        if (otherDisc) {
            if (isNotEmpty()) append(" · ")
            append(str("cheats.row.otherDisc"))
        }
        if (entry.hasUnsupported) {
            if (isNotEmpty()) append(" · ")
            append(str("cheats.row.unsupported"))
        }
    }
    ToggleRow(
        label = entry.name,
        value = checked && !locked,
        idSuffix = "ps1.cheat." + entry.name,
        status = details.takeIf(String::isNotBlank),
    ) { on -> if (!locked || !on) onChange(on) }
}

@Composable
private fun Notice(
    title: String,
    body: String,
    tint: androidx.compose.ui.graphics.Color,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
) {
    Column(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(tint.copy(alpha = 0.10f))
            .border(1.dp, tint.copy(alpha = 0.42f), RoundedCornerShape(16.dp))
            .padding(horizontal = 14.dp, vertical = 12.dp),
    ) {
        Text(title, color = tint, fontSize = 15.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(4.dp))
        Text(
            body,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            fontSize = 13.sp,
            lineHeight = 18.sp,
        )
        if (actionLabel != null && onAction != null) {
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    actionLabel,
                    color = tint,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .background(tint.copy(alpha = 0.16f))
                        .padFocusRing().clickable {
                            com.armsx2.MenuSfx.play(com.armsx2.MenuSfx.Event.RESET)
                            onAction()
                        }
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                )
            }
        }
    }
}

// ---- entry points ------------------------------------------------------------------------------

/**
 * The Settings-hub tab.
 *
 * Cheats are per-game by nature, so this resolves the game from the hub's scope: the per-game
 * scope's key when the switch is on "This game", otherwise the game the screen is ABOUT (opened
 * from a library long-press), otherwise the one currently running. It never shows a global list,
 * because there is deliberately no such thing.
 */
@Composable
fun Ps1CheatsTab() {
    val scope = LocalPs1SettingsScope.current
    val runningGame = MainActivityRuntime.currentGame.value
    val key = scope?.gameKey ?: scope?.contextKey ?: runningGame?.settingsKey
    val title = scope?.gameTitle ?: scope?.contextTitle ?: runningGame?.title
    Ps1CheatsPanel(key, title, scope?.gameUri ?: scope?.contextUri ?: runningGame?.uri?.toString())
}

/**
 * The full screen, for the drawer and the in-game pause menu.
 *
 * [game] is the game the caller is talking about; with none, it falls back to whatever is
 * running, which is what the pause menu wants.
 */
@Composable
fun Ps1CheatsScreen(onBack: () -> Unit, game: GameInfo? = null) {
    val target = game ?: MainActivityRuntime.currentGame.value
    ArmsBackdrop {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
            ArmsTopBar(
                title = str("cheats.title"),
                subtitle = target?.title ?: str("cheats.database.browse"),
                leading = { RoundAction("←", str("action.back"), onBack) },
            )
            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
                Ps1CheatsPanel(target?.settingsKey, target?.title, target?.uri?.toString())
                Spacer(Modifier.height(24.dp))
            }
        }
    }
}
