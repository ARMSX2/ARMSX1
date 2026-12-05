package com.armsx2.core

import android.util.Log
import androidx.compose.runtime.mutableStateOf
import com.armsx2.runtime.MainActivityRuntime
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Screenshots and fan art for the dual-screen library view.
 *
 * Screenshots come from RetroArch's libretro-thumbnails set, which is keyed by the Redump/No-Intro
 * dump name — the same name most users' files already carry — so no lookup service is involved.
 * Fan art comes from the LaunchBox Games Database, which needs no key or account: the app bundles
 * an index of each PS1 game's fan art file names (assets/ps1-fanart.tsv, built by
 * tools/fanart/build_ps1_fanart_index.py) and downloads the images from LaunchBox's image server.
 * A player who enters their own SteamGridDB API key also gets SteamGridDB "heroes" for the games
 * LaunchBox has no fan art for.
 */
object Ps1GameMedia {
    private const val TAG = "Ps1GameMedia"
    private const val THUMBNAILS =
        "https://raw.githubusercontent.com/libretro-thumbnails/Sony_-_PlayStation/master"
    private const val STEAMGRIDDB = "https://www.steamgriddb.com/api/v2"
    private const val LAUNCHBOX_IMAGES = "https://images.launchbox-app.com"
    private const val FAN_ART_INDEX = "ps1-fanart.tsv"
    private const val FAN_ART_CACHE_DIR = "fanart_cache"
    /** LaunchBox fan art is full HD, about 1-1.6 MB an image: room for a large library's worth. */
    private const val FAN_ART_CACHE_BYTES = 1024L * 1024L * 1024L
    private const val KEY_STEAMGRIDDB = "ui.steamGridDbKey"
    private const val KEY_SNAPS = "ui.dualScreenMediaSnaps"
    private const val KEY_TITLES = "ui.dualScreenMediaTitles"
    private const val KEY_FAN_ART = "ui.dualScreenMediaFanArt"
    private const val MAX_FAN_ART = 3

    /** The user's SteamGridDB API key; blank means no fan art is fetched at all. */
    val steamGridDbKey = mutableStateOf("")

    /** Shown under the key field: null when fine or untried. */
    val steamGridDbError = mutableStateOf<String?>(null)

    /** Which kinds of media the slideshow uses; each can be switched off on the Dual Screen tab. */
    val showSnaps = mutableStateOf(true)
    val showTitles = mutableStateOf(true)
    val showFanArt = mutableStateOf(true)

    private val fanArtCache = ConcurrentHashMap<String, List<String>>()

    /** Match key -> LaunchBox image file names; read from the APK on first use. */
    @Volatile private var fanArtIndex: Map<String, List<String>>? = null

    @Volatile private var fanArtLoader: coil.ImageLoader? = null
    private val prefetchScope = kotlinx.coroutines.CoroutineScope(
        kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO,
    )
    private var prefetchJob: kotlinx.coroutines.Job? = null

    /**
     * The image loader for fan art: the app's own (same memory cache and network client) with a
     * disk cache of its own, so a library's worth of large fan art never evicts the box art.
     */
    fun fanArtImageLoader(context: android.content.Context): coil.ImageLoader =
        fanArtLoader ?: synchronized(this) {
            fanArtLoader ?: coil.Coil.imageLoader(context).newBuilder()
                .diskCache {
                    coil.disk.DiskCache.Builder()
                        .directory(context.applicationContext.cacheDir.resolve(FAN_ART_CACHE_DIR))
                        .maxSizeBytes(FAN_ART_CACHE_BYTES)
                        .build()
                }
                .build()
                .also { fanArtLoader = it }
        }

    /**
     * Download, in the background, the fan art the second screen will show for each of [games]
     * (the first LaunchBox image), so a game's art appears instantly the first time it is
     * highlighted instead of after its download. One image at a time, skipping any already on
     * disk, only while the second screen is in use and fan art is on, and only on an unmetered
     * connection (it can come to hundreds of megabytes for a large library). A newer list
     * replaces a run still in progress.
     */
    fun prefetchFanArt(context: android.content.Context, games: List<com.armsx2.GameInfo>) {
        val app = context.applicationContext
        if (!showFanArt.value || games.isEmpty()) return
        if (com.armsx2.runtime.DualScreen.mode.value == com.armsx2.runtime.DualScreen.Mode.OFF) return
        prefetchJob?.cancel()
        prefetchJob = prefetchScope.launch {
            val index = loadFanArtIndex(app)
            val urls = games.asSequence().mapNotNull { game ->
                val fileName = game.uri.lastPathSegment?.substringAfterLast('/')?.substringAfterLast(':').orEmpty()
                launchBoxFanArt(index, game.title, fileName).firstOrNull()
            }.distinct().toList()
            val loader = fanArtImageLoader(app)
            var fetched = 0
            for (url in urls) {
                if (!isActive || !unmetered(app)) break
                val cached = loader.diskCache?.openSnapshot(url)?.use { true } ?: false
                if (cached) continue
                // Tiny decode: the point is the download into the disk cache, not a bitmap.
                val result = loader.execute(
                    coil.request.ImageRequest.Builder(app).data(url).size(16, 16)
                        .memoryCachePolicy(coil.request.CachePolicy.DISABLED)
                        .build(),
                )
                if (result is coil.request.SuccessResult) fetched++
            }
            Log.i(TAG, "Fan art prefetch: downloaded $fetched, ${urls.size} games with fan art in the library")
        }
    }

    private fun unmetered(context: android.content.Context): Boolean = runCatching {
        val connectivity = context.getSystemService(android.net.ConnectivityManager::class.java)
        connectivity.activeNetwork != null && !connectivity.isActiveNetworkMetered
    }.getOrDefault(false)

    fun load() {
        val prefs = runCatching { MainActivityRuntime.prefs }.getOrNull() ?: return
        steamGridDbKey.value = runCatching { prefs.getString(KEY_STEAMGRIDDB, "").orEmpty() }.getOrDefault("")
        showSnaps.value = runCatching { prefs.getBoolean(KEY_SNAPS, true) }.getOrDefault(true)
        showTitles.value = runCatching { prefs.getBoolean(KEY_TITLES, true) }.getOrDefault(true)
        showFanArt.value = runCatching { prefs.getBoolean(KEY_FAN_ART, true) }.getOrDefault(true)
        // Read the fan art index now, off the main thread, so the first highlighted game can be
        // answered without waiting for it.
        if (fanArtIndex == null) Thread({ loadFanArtIndex() }, "armsx-fanart-index").start()
    }

    fun setShowSnaps(show: Boolean) = store(showSnaps, KEY_SNAPS, show)
    fun setShowTitles(show: Boolean) = store(showTitles, KEY_TITLES, show)
    fun setShowFanArt(show: Boolean) = store(showFanArt, KEY_FAN_ART, show)

    private fun store(state: androidx.compose.runtime.MutableState<Boolean>, key: String, value: Boolean) {
        state.value = value
        runCatching { MainActivityRuntime.prefs.edit().putBoolean(key, value).apply() }
    }

    fun setSteamGridDbKey(key: String) {
        val trimmed = key.trim()
        steamGridDbKey.value = trimmed
        steamGridDbError.value = null
        fanArtCache.clear()
        runCatching { MainActivityRuntime.prefs.edit().putString(KEY_STEAMGRIDDB, trimmed).apply() }
    }

    /**
     * The libretro-thumbnails file name for a game file: the dump name without its extension, with
     * each character libretro cannot use in a file name (ampersand, asterisk, slash, colon,
     * backtick, angle brackets, question mark, backslash, pipe, double quote) turned into `_`.
     */
    fun libretroName(fileName: String): String =
        fileName.substringBeforeLast('.', fileName).replace(Regex("[&*/:`<>?\\\\|\"]"), "_").trim()

    /** In-game snaps first, then the title screen, for the dump name and its disc-less form. */
    fun snapUrls(fileName: String, snaps: Boolean = true, titles: Boolean = true): List<String> {
        val name = libretroName(fileName).takeIf { it.isNotEmpty() } ?: return emptyList()
        // libretro paths are case-sensitive and use Redump capitalisation; a lowercased file name
        // ("007 - the world is not enough (usa)") also tries its title-cased forms.
        val names = listOf(name, titleCase(name, smallWords = false), titleCase(name, smallWords = true))
            .flatMap { listOf(it, it.replace(Regex("\\s*\\(Disc \\d+\\)"), "")) }
            .distinct()
        val kinds = listOfNotNull("Named_Snaps".takeIf { snaps }, "Named_Titles".takeIf { titles })
        return kinds.flatMap { kind ->
            names.map { "$THUMBNAILS/$kind/${encodeSegment(it)}.png" }
        }
    }

    private val SMALL_WORDS = setOf("a", "an", "and", "at", "by", "for", "in", "of", "on", "or", "the", "to", "vs")
    private val REGION_TAGS = mapOf("usa" to "USA", "eu" to "EU", "uk" to "UK")

    /**
     * Redump-style capitalisation for a name that arrived lowercased: every word capitalised, tags
     * in parentheses capitalised too ("(usa)" → "(USA)"). With [smallWords], articles and short
     * prepositions after the first word stay lower-case, as Redump writes "Lord of the Rings".
     */
    internal fun titleCase(name: String, smallWords: Boolean): String {
        var first = true
        return name.split(' ').joinToString(" ") { word ->
            val bare = word.trimStart('(').trimEnd(')').lowercase()
            val out = when {
                REGION_TAGS.containsKey(bare) -> word.replace(bare, REGION_TAGS.getValue(bare), ignoreCase = true)
                smallWords && !first && bare in SMALL_WORDS && !word.startsWith("(") -> word.lowercase()
                else -> word.replaceFirstChar { if (it.isLowerCase()) it.titlecase() else it.toString() }
                    .let { w -> if (w.startsWith("(") && w.length > 1) "(" + w[1].uppercase() + w.substring(2) else w }
            }
            if (word.isNotBlank() && word != "-") first = false
            out
        }
    }

    /** Search term for SteamGridDB: the title without region / disc / revision tags. */
    fun searchTerm(title: String): String = title.replace(Regex("\\s*\\([^)]*\\)"), "").trim()

    /**
     * The LaunchBox index's match key: the title without region / disc tags, with a trailing
     * ", The" style article moved to the front, "&" as "and", and only letters and digits left,
     * lower-cased. Must stay identical to fan_art_key() in tools/fanart/build_ps1_fanart_index.py.
     */
    internal fun fanArtKey(title: String): String {
        var t = title.replace(Regex("""\s*[(\[][^)\]]*[)\]]"""), "").trim().lowercase()
        Regex("""^(.*?),\s*(the|a|an)(\s*-\s*.*|\s*:\s*.*)?$""").matchEntire(t)?.let { m ->
            t = "${m.groupValues[2]} ${m.groupValues[1]}${m.groupValues[3]}"
        }
        return t.replace("&", " and ").replace(Regex("[^a-z0-9]"), "")
    }

    /**
     * Fan art image URLs for a game: LaunchBox's, looked up by [title] and then by its [fileName],
     * else SteamGridDB's when the player has entered a key. Empty with fan art switched off.
     * **Blocking.** Call from an IO dispatcher.
     */
    fun fanArt(title: String, fileName: String = ""): List<String> {
        if (!showFanArt.value) return emptyList()
        return launchBoxFanArt(loadFanArtIndex(), title, fileName).ifEmpty { steamGridDbFanArt(title) }
    }

    /**
     * LaunchBox fan art URLs for a game straight from the bundled index, with no network: null
     * while the index is still being read, else the URLs (empty when LaunchBox has none). Safe on
     * the main thread, so a screen can show the right picture on its first frame.
     */
    fun launchBoxFanArtIfReady(title: String, fileName: String = ""): List<String>? {
        val index = fanArtIndex ?: return null
        return launchBoxFanArt(index, title, fileName)
    }

    private fun launchBoxFanArt(index: Map<String, List<String>>, title: String, fileName: String): List<String> =
        sequenceOf(title, libretroName(fileName))
            .map(::fanArtKey).filter { it.isNotEmpty() }
            .firstNotNullOfOrNull { index[it] }
            ?.map { "$LAUNCHBOX_IMAGES/$it" }
            .orEmpty()

    private fun loadFanArtIndex(context: android.content.Context? = null): Map<String, List<String>> {
        fanArtIndex?.let { return it }
        val loaded = runCatching {
            val assets = (context ?: MainActivityRuntime.instance?.applicationContext)?.assets ?: return emptyMap()
            assets.open(FAN_ART_INDEX).bufferedReader().useLines { lines ->
                lines.filter { it.isNotBlank() && !it.startsWith("#") }
                    .mapNotNull { line ->
                        val tab = line.indexOf('\t')
                        if (tab <= 0) null
                        else line.substring(0, tab) to line.substring(tab + 1).split('|').filter { it.isNotBlank() }
                    }
                    .toMap()
            }
        }.onFailure { Log.w(TAG, "Fan art index unreadable: ${it.message}") }.getOrDefault(emptyMap())
        fanArtIndex = loaded
        return loaded
    }

    /** SteamGridDB hero image URLs for [title], or empty without the player's key or on any failure. */
    private fun steamGridDbFanArt(title: String): List<String> {
        val key = steamGridDbKey.value
        val term = searchTerm(title)
        if (key.isBlank() || term.isEmpty()) return emptyList()
        fanArtCache[term]?.let { return it }
        val urls = runCatching {
            val search = org.json.JSONObject(get("$STEAMGRIDDB/search/autocomplete/${encodeSegment(term)}", key))
            val gameId = search.optJSONArray("data")?.optJSONObject(0)?.optLong("id", -1L) ?: -1L
            if (gameId < 0) return@runCatching emptyList()
            val heroes = org.json.JSONObject(get("$STEAMGRIDDB/heroes/game/$gameId", key)).optJSONArray("data")
            (0 until (heroes?.length() ?: 0)).mapNotNull { heroes?.optJSONObject(it)?.optString("url") }
                .filter { it.startsWith("https://") }
                .take(MAX_FAN_ART)
        }.onFailure { failure ->
            Log.w(TAG, "SteamGridDB lookup failed: ${failure.message}")
            if (failure is KeyRejected) steamGridDbError.value = "SteamGridDB rejected this key."
        }.getOrDefault(emptyList())
        fanArtCache[term] = urls
        return urls
    }

    private class KeyRejected : Exception("HTTP 401")

    private fun get(url: String, key: String): String {
        val connection = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 10_000
            readTimeout = 10_000
            setRequestProperty("Authorization", "Bearer $key")
        }
        try {
            val code = connection.responseCode
            if (code == 401 || code == 403) throw KeyRejected()
            if (code != 200) throw IllegalStateException("HTTP $code")
            steamGridDbError.value = null
            return connection.inputStream.bufferedReader().use { it.readText() }
        } finally {
            connection.disconnect()
        }
    }

    private fun encodeSegment(value: String): String =
        URLEncoder.encode(value, "UTF-8").replace("+", "%20")
}
