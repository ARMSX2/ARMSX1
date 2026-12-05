package com.armsx2.core

import android.util.Log
import androidx.compose.runtime.mutableStateOf
import com.armsx2.runtime.MainActivityRuntime
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap

/**
 * Screenshots and fan art for the dual-screen library view.
 *
 * Screenshots come from RetroArch's libretro-thumbnails set, which is keyed by the Redump/No-Intro
 * dump name — the same name most users' files already carry — so no lookup service is involved.
 * Fan art comes from SteamGridDB "heroes". The app carries its own API key (BuildConfig, set at build
 * time) so this works for every player with no setup; a key the player enters takes its place.
 * Every player shares the built-in key's rate limit, so each game's lookup is kept on the phone
 * ([FAN_ART_CACHE_FILE]) and repeated at most every [FAN_ART_CACHE_DAYS] days.
 */
object Ps1GameMedia {
    private const val TAG = "Ps1GameMedia"
    private const val THUMBNAILS =
        "https://raw.githubusercontent.com/libretro-thumbnails/Sony_-_PlayStation/master"
    private const val STEAMGRIDDB = "https://www.steamgriddb.com/api/v2"
    private const val KEY_STEAMGRIDDB = "ui.steamGridDbKey"
    private const val KEY_SNAPS = "ui.dualScreenMediaSnaps"
    private const val KEY_TITLES = "ui.dualScreenMediaTitles"
    private const val KEY_FAN_ART = "ui.dualScreenMediaFanArt"
    private const val MAX_FAN_ART = 3
    private const val FAN_ART_CACHE_FILE = "steamgriddb_fan_art"
    private const val FAN_ART_CACHE_DAYS = 30L
    private val BUILT_IN_KEY: String = com.armsx2.BuildConfig.STEAMGRIDDB_KEY.trim()

    /** The player's own SteamGridDB API key; blank means the app's built-in key is used. */
    val steamGridDbKey = mutableStateOf("")

    /** True when this build carries a key, so fan art needs no setup. */
    val hasBuiltInKey: Boolean get() = BUILT_IN_KEY.isNotEmpty()

    private fun activeKey(): String = steamGridDbKey.value.ifBlank { BUILT_IN_KEY }

    /** Shown under the key field: null when fine or untried. */
    val steamGridDbError = mutableStateOf<String?>(null)

    /** Which kinds of media the slideshow uses; each can be switched off on the Dual Screen tab. */
    val showSnaps = mutableStateOf(true)
    val showTitles = mutableStateOf(true)
    val showFanArt = mutableStateOf(true)

    private val fanArtCache = ConcurrentHashMap<String, List<String>>()

    fun load() {
        val prefs = runCatching { MainActivityRuntime.prefs }.getOrNull() ?: return
        steamGridDbKey.value = runCatching { prefs.getString(KEY_STEAMGRIDDB, "").orEmpty() }.getOrDefault("")
        showSnaps.value = runCatching { prefs.getBoolean(KEY_SNAPS, true) }.getOrDefault(true)
        showTitles.value = runCatching { prefs.getBoolean(KEY_TITLES, true) }.getOrDefault(true)
        showFanArt.value = runCatching { prefs.getBoolean(KEY_FAN_ART, true) }.getOrDefault(true)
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
        // A different key can see different art (or none, if it is wrong), so forget what the old
        // one found.
        runCatching { fanArtStore()?.edit()?.clear()?.apply() }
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
     * SteamGridDB hero image URLs for [title], or empty without a key or on any failure.
     * **Blocking.** Call from an IO dispatcher.
     */
    fun fanArt(title: String): List<String> {
        val key = activeKey()
        val term = searchTerm(title)
        if (!showFanArt.value || key.isBlank() || term.isEmpty()) return emptyList()
        fanArtCache[term]?.let { return it }
        storedFanArt(term)?.let { fanArtCache[term] = it; return it }
        var looked = false
        val urls = runCatching {
            val search = org.json.JSONObject(get("$STEAMGRIDDB/search/autocomplete/${encodeSegment(term)}", key))
            val gameId = search.optJSONArray("data")?.optJSONObject(0)?.optLong("id", -1L) ?: -1L
            if (gameId < 0) return@runCatching emptyList()
            val heroes = org.json.JSONObject(get("$STEAMGRIDDB/heroes/game/$gameId", key)).optJSONArray("data")
            (0 until (heroes?.length() ?: 0)).mapNotNull { heroes?.optJSONObject(it)?.optString("url") }
                .filter { it.startsWith("https://") }
                .take(MAX_FAN_ART)
        }.onSuccess { looked = true }.onFailure { failure ->
            Log.w(TAG, "SteamGridDB lookup failed: ${failure.message}")
            // Only the player's own key is theirs to fix; a rejected built-in key is logged only.
            if (failure is KeyRejected && steamGridDbKey.value.isNotBlank()) {
                steamGridDbError.value = "SteamGridDB rejected this key."
            }
        }.getOrDefault(emptyList())
        fanArtCache[term] = urls
        // Only a finished lookup is kept (including "this game has no fan art"); a network error
        // or rate limit is tried again next session.
        if (looked) storeFanArt(term, urls)
        return urls
    }

    private fun fanArtStore(): android.content.SharedPreferences? =
        MainActivityRuntime.instance?.applicationContext
            ?.getSharedPreferences(FAN_ART_CACHE_FILE, android.content.Context.MODE_PRIVATE)

    /** A stored lookup for [term] younger than [FAN_ART_CACHE_DAYS], or null. */
    private fun storedFanArt(term: String): List<String>? = runCatching {
        val stored = fanArtStore()?.getString(term, null) ?: return null
        val lines = stored.split('\n')
        val age = System.currentTimeMillis() - lines.first().toLong()
        if (age < 0 || age > java.util.concurrent.TimeUnit.DAYS.toMillis(FAN_ART_CACHE_DAYS)) return null
        lines.drop(1).filter { it.isNotBlank() }
    }.getOrNull()

    private fun storeFanArt(term: String, urls: List<String>) {
        runCatching {
            fanArtStore()?.edit()
                ?.putString(term, (listOf(System.currentTimeMillis().toString()) + urls).joinToString("\n"))
                ?.apply()
        }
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
