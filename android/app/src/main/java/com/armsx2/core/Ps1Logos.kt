package com.armsx2.core

import android.util.Log
import com.armsx2.GameInfo
import com.armsx2.runtime.MainActivityRuntime
import java.net.URLEncoder

/**
 * Game logos ("marquees") for Big Picture, from RetroArch's libretro-thumbnails set (its
 * Named_Logos folder: a transparent logo per game, named by Redump dump name).
 *
 * The app bundles an index of which logo images exist (assets/ps1-logos.tsv, built by
 * tools/logos/build_ps1_logo_index.py), keyed like the fan art index, so a game is matched by
 * title even when its file name differs from the dump name, and no request is made for the many
 * games that have no logo. The images themselves are downloaded when first shown and kept in the
 * image loader's disk cache.
 */
object Ps1Logos {
    private const val TAG = "Ps1Logos"
    private const val BASE =
        "https://raw.githubusercontent.com/libretro-thumbnails/Sony_-_PlayStation/master/Named_Logos"
    private const val INDEX = "ps1-logos.tsv"

    /** Match key -> logo file names (no extension), most widely useful first. */
    @Volatile private var index: Map<String, List<String>>? = null

    /**
     * Turns true once the index has been read, so screens asking before then ask again. A flow,
     * not Compose state: it is set from the loading thread, and this object is first touched
     * while Big Picture is being composed, where a Compose state made then and written from
     * another thread could stay false for the screen reading it.
     */
    val ready: kotlinx.coroutines.flow.StateFlow<Boolean> get() = readyFlow
    private val readyFlow = kotlinx.coroutines.flow.MutableStateFlow(false)

    @Volatile private var loading = false

    /**
     * Read the index now, off the main thread, so the first highlighted game can be answered.
     * Safe to call often: it reads the file once. Big Picture calls it with its own context, so it
     * never depends on which activity happens to exist.
     */
    fun preload(context: android.content.Context? = MainActivityRuntime.instance) {
        if (index != null || loading) return
        val app = context?.applicationContext ?: return
        loading = true
        Thread({ load(app) }, "armsx-logo-index").start()
    }

    /**
     * The logo image URL for [game], or null when it has none or the index is still being read
     * (watch [ready] to ask again). No network; safe on the main thread. Of a game's logos, the one from its own region (the
     * first tag in its dump name, "(USA)", "(Japan)") is preferred.
     */
    fun urlFor(game: GameInfo): String? {
        val index = index ?: return null
        val dumpName = Ps1GameMedia.libretroName(
            game.uri.lastPathSegment?.substringAfterLast('/')?.substringAfterLast(':').orEmpty(),
        )
        val files = sequenceOf(game.title, game.titleEn, dumpName)
            .filter { it.isNotBlank() }
            .map(Ps1GameMedia::fanArtKey).filter { it.isNotEmpty() }
            .firstNotNullOfOrNull { index[it] }
            ?: return null
        val region = regionOf(dumpName) ?: regionOf(game.title)
        val file = files.firstOrNull { it == dumpName }
            ?: region?.let { r -> files.firstOrNull { regionOf(it) == r } }
            ?: files.first()
        return "$BASE/${URLEncoder.encode("$file.png", "UTF-8").replace("+", "%20")}"
    }

    private fun regionOf(name: String): String? = Regex("""\(([^)]*)\)""").find(name)?.groupValues?.get(1)

    private fun load(context: android.content.Context) {
        val loaded = runCatching {
            context.assets.open(INDEX).bufferedReader().useLines { lines ->
                lines.filter { it.isNotBlank() && !it.startsWith("#") }
                    .mapNotNull { line ->
                        val tab = line.indexOf('\t')
                        if (tab <= 0) null
                        else line.substring(0, tab) to line.substring(tab + 1).split('|').filter { it.isNotBlank() }
                    }
                    .toMap()
            }
        }.onFailure { Log.w(TAG, "Logo index unreadable", it) }.getOrDefault(emptyMap())
        Log.i(TAG, "Logo index: ${loaded.size} games")
        index = loaded
        loading = false
        readyFlow.value = true
    }
}
