package com.armsx2.ui.bigpicture

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.compose.runtime.mutableStateOf
import androidx.core.content.edit
import com.armsx2.runtime.MainActivityRuntime
import java.util.concurrent.Executors
import kotlin.math.max
import kotlin.math.min

/**
 * While Big Picture mode is on (Big Picture and every page opened from it), play the current
 * look's music in place of the library music. Composed by AppNavigation, which is only up while no
 * game runs, so a game starting stops it and returning from one brings it back. Leaving Big Picture
 * (Exit Big Picture) hands back to the library music.
 */
@androidx.compose.runtime.Composable
internal fun BigPictureMusicHost(inBigPicture: Boolean) {
    val context = androidx.compose.ui.platform.LocalContext.current.applicationContext
    BigPicturePreferences.load()
    val lookKey = BigPictureLooks.all[BigPicturePreferences.look.intValue].key
    val musicOn = BigPictureMusic.enabled.value
    androidx.compose.runtime.LaunchedEffect(inBigPicture, lookKey, musicOn) {
        if (inBigPicture) {
            BigPictureMusic.play(lookKey)
            // With Big Picture music switched off, the library music plays here as anywhere else.
            if (BigPictureMusic.active()) com.armsx2.LibraryMusic.pause()
            else runCatching { com.armsx2.LibraryMusic.start(context) }
        } else if (BigPictureMusic.active()) {
            BigPictureMusic.play(null)
            // Forced: Big Picture's own loop is still fading out, and the library music's "is
            // something else playing?" check took that for another app and stayed silent.
            runCatching { com.armsx2.LibraryMusic.start(context, force = true) }
        }
    }
    androidx.compose.runtime.DisposableEffect(Unit) {
        onDispose { BigPictureMusic.play(null) }
    }
}

/**
 * Big Picture's background music: each look has its own loop (see [BigPictureSongs]), rendered on
 * the device by [BigPictureSynth] the first time it is needed and kept for a while after.
 *
 * It plays while Big Picture mode is on (see [BigPictureMusicHost]), and in its place the library
 * music ([com.armsx2.LibraryMusic]) stands aside; leaving Big Picture hands back to it. Changing
 * look cross-fades from one loop to the next. Main thread only, apart from the render and output
 * threads it owns.
 */
object BigPictureMusic {
    private const val TAG = "BigPictureMusic"
    private const val EnabledKey = "ui.bigPicture.music"
    private const val VolumeKey = "ui.bigPicture.music.volume"
    private const val DefaultVolumePercent = 30

    /** Rendered loops kept in memory (about 2-3 MB each). */
    private const val CACHE_SIZE = 3

    val enabled = mutableStateOf(true)
    val volumePercent = mutableStateOf(DefaultVolumePercent)
    private var loaded = false

    fun load() {
        if (loaded) return
        loaded = true
        enabled.value = runCatching { MainActivityRuntime.prefs.getBoolean(EnabledKey, true) }.getOrDefault(true)
        volumePercent.value = runCatching { MainActivityRuntime.prefs.getInt(VolumeKey, DefaultVolumePercent) }
            .getOrDefault(DefaultVolumePercent)
    }

    fun setEnabled(on: Boolean) {
        enabled.value = on
        runCatching { MainActivityRuntime.prefs.edit { putBoolean(EnabledKey, on) } }
    }

    fun setVolume(percent: Int) {
        volumePercent.value = percent.coerceIn(0, 100)
        runCatching { MainActivityRuntime.prefs.edit { putInt(VolumeKey, volumePercent.value) } }
        current?.master = gain()
    }

    private fun gain(): Float = volumePercent.value.coerceIn(0, 100) / 100f

    private val main = Handler(Looper.getMainLooper())
    private val renderer = Executors.newSingleThreadExecutor { task ->
        Thread(task, "armsx-bp-music").apply { isDaemon = true; priority = Thread.MIN_PRIORITY }
    }
    private val cache = LinkedHashMap<String, ShortArray>(CACHE_SIZE + 1, 0.75f, true)
    private val rendering = HashSet<String>()

    /** The look whose music should be playing, or null for none. Read by the render thread. */
    @Volatile private var wanted: String? = null
    private var foreground = true
    private var current: Player? = null

    /** True while Big Picture's music has the floor (so the library music stays quiet). */
    fun active(): Boolean = wanted != null

    /** Big Picture is showing [lookKey]'s look, or (null) has left the screen. */
    fun play(lookKey: String?) {
        load()
        wanted = if (enabled.value) lookKey else null
        refresh()
    }

    /** The app went to the background (false) or came back (true). */
    fun setForeground(fg: Boolean) {
        foreground = fg
        current?.let { if (fg) it.resume() else it.pause() }
    }

    private fun refresh() {
        val key = wanted
        val playing = current
        if (playing?.key == key) return
        if (key == null) {
            playing?.fadeOut()
            current = null
            return
        }
        // Not rendered yet: keep the old loop going until the new one is ready.
        val pcm = cache[key] ?: run { request(key); return }
        playing?.fadeOut()
        current = runCatching { Player(key, pcm, gain()).also { it.start(paused = !foreground) } }
            .onFailure { Log.w(TAG, "could not start playback", it) }
            .getOrNull()
    }

    private fun request(key: String) {
        if (!rendering.add(key)) return
        renderer.execute {
            // Skip a look the player has already moved past (L / R pressed quickly).
            val pcm = if (wanted == key) {
                runCatching { BigPictureSynth.render(BigPictureSongs.style(key)) }
                    .onFailure { Log.w(TAG, "render failed for $key", it) }
                    .getOrNull()
            } else null
            main.post {
                rendering.remove(key)
                if (pcm != null) {
                    cache[key] = pcm
                    val iterator = cache.keys.iterator()
                    while (cache.size > CACHE_SIZE && iterator.hasNext()) {
                        val oldest = iterator.next()
                        if (oldest != wanted) iterator.remove()
                    }
                }
                refresh()
            }
        }
    }

    /**
     * One loop playing on its own stream. The volume ramps in software, so starting fades in and
     * [fadeOut] fades away, after which the output thread stops and releases the track itself.
     */
    private class Player(val key: String, private val pcm: ShortArray, initialMaster: Float) {
        private val track: AudioTrack = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build(),
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(BigPictureSynth.RATE)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build(),
            )
            .setTransferMode(AudioTrack.MODE_STREAM)
            .setBufferSizeInBytes(
                max(
                    AudioTrack.getMinBufferSize(BigPictureSynth.RATE, AudioFormat.CHANNEL_OUT_MONO,
                        AudioFormat.ENCODING_PCM_16BIT) * 2,
                    BigPictureSynth.RATE / 4 * 2,
                ),
            )
            .build()

        @Volatile var master = initialMaster
        @Volatile private var target = 1f
        @Volatile private var running = true
        @Volatile private var paused = false

        fun start(paused: Boolean) {
            this.paused = paused
            if (!paused) track.play()
            Thread({ pump() }, "armsx-bp-music-out").apply { isDaemon = true }.start()
        }

        fun pause() {
            paused = true
            runCatching { track.pause() }
        }

        fun resume() {
            paused = false
            runCatching { track.play() }
        }

        fun fadeOut() {
            target = 0f
            // A paused track would never play the fade out, and its writes would block.
            if (paused) {
                running = false
                runCatching { track.pause(); track.flush(); track.stop() }
            }
        }

        private fun pump() {
            val chunk = ShortArray(1024)
            val step = 1f / (BigPictureSynth.RATE * FADE_SECONDS)
            var gain = 0f
            var position = 0
            while (running) {
                // While paused the track takes no data: write() returns 0 at once, so this loop
                // used to spin a core flat out (and run the song on, unheard) for as long as the
                // app sat in the background. Wait instead, and pick up where it stopped.
                if (paused) {
                    try { Thread.sleep(PAUSED_POLL_MS) } catch (interrupted: InterruptedException) { break }
                    continue
                }
                val goal = target * master
                for (i in chunk.indices) {
                    gain = if (gain < goal) min(goal, gain + step) else max(goal, gain - step)
                    chunk[i] = (pcm[position] * gain).toInt().toShort()
                    position++
                    if (position >= pcm.size) position = 0
                }
                val written = runCatching { track.write(chunk, 0, chunk.size) }.getOrDefault(-1)
                if (written < 0) break
                // Paused between the check above and the write: nothing was taken.
                if (written == 0) {
                    try { Thread.sleep(PAUSED_POLL_MS) } catch (interrupted: InterruptedException) { break }
                }
                if (target == 0f && gain == 0f) break
            }
            runCatching { track.stop() }
            runCatching { track.release() }
        }

        private companion object {
            const val FADE_SECONDS = 0.6f
            const val PAUSED_POLL_MS = 40L
        }
    }
}
