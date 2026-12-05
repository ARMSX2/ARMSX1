package com.armsx2.ui.common

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import coil.imageLoader
import coil.memory.MemoryCache
import coil.request.ImageRequest
import coil.request.SuccessResult
import coil.request.CachePolicy
import coil.size.Precision
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.io.File
import java.io.FileNotFoundException
import java.util.concurrent.ConcurrentHashMap

/** Keep successful fallback choices across recycled tiles and app restarts. */
internal object CoverArtCache {
    private var preferences: SharedPreferences? = null
    private var resetPending = false
    private val missing = ConcurrentHashMap.newKeySet<String>()
    private val prefetching = ConcurrentHashMap.newKeySet<String>()

    @Synchronized private fun preferences(context: Context): SharedPreferences {
        val prefs = preferences ?: context.applicationContext
            .getSharedPreferences("cover-art-sources", Context.MODE_PRIVATE).also { preferences = it }
        if (resetPending) {
            prefs.edit().clear().apply()
            resetPending = false
        }
        return prefs
    }

    @Synchronized fun refresh() {
        missing.clear()
        if (preferences == null) resetPending = true else preferences!!.edit().clear().apply()
    }

    private fun identity(model: Any): String {
        val file = when {
            model is File -> model
            model is String && model.startsWith("file:") -> Uri.parse(model).path?.let(::File)
            else -> null
        }
        return if (file == null) model.toString()
        else "${file.absolutePath}:${file.lastModified()}:${file.length()}"
    }

    fun memoryKey(model: Any, size: Int = 256): MemoryCache.Key =
        MemoryCache.Key("armsx-cover:$size:${identity(model)}")

    fun ordered(context: Context, models: List<Any>): List<Any> {
        val sources = models.map(::identity)
        val preferred = preferences(context).getString(CoverSourcePolicy.key(sources), null)
        return CoverSourcePolicy.order(sources, preferred).map { models[it] }
            .filterNot { identity(it) in missing }
    }

    fun succeeded(context: Context, models: List<Any>, model: Any) {
        val sources = models.map(::identity)
        val winner = identity(model)
        val prefs = preferences(context)
        val key = CoverSourcePolicy.key(sources)
        if (prefs.getString(key, null) != winner) prefs.edit().putString(key, winner).apply()
    }

    fun failed(model: Any?, cause: Throwable) {
        if (model != null && (cause is FileNotFoundException ||
                cause is coil.network.HttpException && cause.response.code in setOf(404, 410))) {
            missing.add(identity(model))
        }
    }

    fun request(context: Context, model: Any?, crossfade: Boolean = false, size: Int = 256): ImageRequest =
        ImageRequest.Builder(context).data(model).size(size, size)
            .memoryCacheKey(model?.let { memoryKey(it, size).key })
            .precision(Precision.INEXACT).allowHardware(true).crossfade(crossfade).build()

    suspend fun prefetch(context: Context, models: List<Any>): Boolean {
        if (models.isEmpty()) return false
        val key = CoverSourcePolicy.key(models.map(::identity))
        if (!prefetching.add(key)) return false
        try {
            val loader = context.imageLoader
            for (model in ordered(context, models)) {
                if (loader.memoryCache?.get(memoryKey(model)) != null) return true
                when (val result = loader.execute(request(context, model))) {
                    is SuccessResult -> { succeeded(context, models, model); return true }
                    is coil.request.ErrorResult -> failed(model, result.throwable)
                }
            }
            return false
        } finally {
            prefetching.remove(key)
        }
    }

    /** Covers decoded during the boot splash so the library's first screen draws from memory. */
    private const val WARM_FILE = "cover-warm-list.txt"
    private const val WARM_LIMIT = 160
    @Volatile private var lastWarmList: String? = null

    /**
     * Record the source each game will load first, in display order. Called off the main thread
     * whenever the library order or cover preferences change; rewrites only when the list differs.
     */
    fun rememberWarmSet(context: Context, games: List<List<Any>>) {
        val firstChoices = games.asSequence().mapNotNull { ordered(context, it).firstOrNull() }
            .take(WARM_LIMIT).toList()
        val text = CoverSourcePolicy.encodeWarmList(firstChoices)
        if (text == lastWarmList) return
        if (writeWarmFile(context, WARM_FILE, text)) lastWarmList = text
    }

    /**
     * Big Picture shows its covers larger than the library does, at [BIG_PICTURE_SIZE], which the
     * library's warm list never decodes, so its covers used to appear only after it had opened. It
     * records the covers around its selection here, and the boot splash decodes them at that size.
     */
    private const val BIG_PICTURE_WARM_FILE = "cover-warm-bigpicture.txt"
    const val BIG_PICTURE_SIZE = 500
    @Volatile private var lastBigPictureList: String? = null

    /** Like [rememberWarmSet], for the covers Big Picture will open on. Off the main thread. */
    fun rememberBigPictureSet(context: Context, games: List<List<Any>>) {
        val firstChoices = games.mapNotNull { ordered(context, it).firstOrNull() }
        val text = CoverSourcePolicy.encodeWarmList(firstChoices)
        if (text == lastBigPictureList) return
        if (writeWarmFile(context, BIG_PICTURE_WARM_FILE, text)) lastBigPictureList = text
    }

    private fun writeWarmFile(context: Context, name: String, text: String): Boolean = runCatching {
        val target = File(context.filesDir, name)
        if (target.exists() && target.readText() == text) return@runCatching true
        val temp = File(context.filesDir, "$name.tmp")
        temp.writeText(text)
        if (!temp.renameTo(target)) { target.delete(); temp.renameTo(target) }
        true
    }.getOrDefault(false)

    /**
     * Decode the recorded thumbnails from the disk cache into Coil's memory cache. Runs on a worker
     * at process start; never touches the network and stops before crowding the memory cache.
     */
    fun warmFromDisk(context: Context) {
        // Big Picture's few covers first, at its size, so it opens with them drawn.
        runCatching { File(context.filesDir, BIG_PICTURE_WARM_FILE).readText() }.getOrNull()?.let { text ->
            lastBigPictureList = text
            warm(context, CoverSourcePolicy.decodeWarmList(text), BIG_PICTURE_SIZE, "cover-warm-bigpicture")
        }
        val text = runCatching { File(context.filesDir, WARM_FILE).readText() }.getOrNull() ?: return
        lastWarmList = text
        warm(context, CoverSourcePolicy.decodeWarmList(text), 256, "cover-warm")
    }

    private fun warm(context: Context, models: List<Any>, size: Int, label: String) {
        if (models.isEmpty()) return
        val loader = context.imageLoader
        val cache = loader.memoryCache ?: return
        val started = System.nanoTime()
        val permits = Semaphore(4)
        val ready = runBlocking {
            models.map { model ->
                async {
                    permits.withPermit {
                        if (cache.get(memoryKey(model, size)) != null) return@withPermit true
                        if (cache.size > cache.maxSize * 3 / 4) return@withPermit false
                        val request = request(context, model, size = size).newBuilder()
                            .networkCachePolicy(CachePolicy.DISABLED).build()
                        loader.execute(request) is SuccessResult
                    }
                }
            }.awaitAll().count { it }
        }
        println("@@LAUNCH@@ $label $ready/${models.size} in ${(System.nanoTime() - started) / 1_000_000}ms")
    }
}
