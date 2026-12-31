package com.armsx2.runtime

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.res.Configuration
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.MotionEvent
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.addCallback
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.ActivityResult
import androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult
import androidx.compose.foundation.Image
import androidx.compose.ui.platform.createLifecycleAwareWindowRecomposer
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.ViewCompat
import androidx.lifecycle.lifecycleScope
import com.armsx2.BuildConfig
import com.armsx2.EmuState
import com.armsx2.FilenameParser
import com.armsx2.GameInfo
import com.armsx2.PlayTime
import com.armsx2.input.ControllerHoldTracker
import com.armsx2.input.ControllerMappings
import com.armsx2.input.ControllerMotion
import com.armsx2.input.SoftKeyboard
import com.armsx2.runtime.MainActivityRuntime.Companion.internalBiosDir
import com.armsx2.runtime.MainActivityRuntime.Companion.romsDirs
import com.armsx2.ui.Colors
import com.armsx2.ui.InGameOverlay
import com.armsx2.ui.WindowImpl
import compose.icons.LineAwesomeIcons
import compose.icons.lineawesomeicons.Android
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch
import kr.co.iefriends.pcsx2.MainActivity
import kr.co.iefriends.pcsx2.NativeApp
import org.libsdl.app.HIDDeviceManager
import org.libsdl.app.SDLControllerManager
import java.io.File
import java.io.IOException
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.min
import androidx.core.net.toUri
import androidx.core.content.edit

private const val LIGHT_NAVIGATION_BAR_SCRIM = 0x04000000
private const val DARK_NAVIGATION_BAR_SCRIM = 0x0A000000

private const val STICK_DEAD = 0.15f
// Trigger (L2/R2) dead-low: much smaller than the stick deadzone — triggers want fine
// control and full range. Just enough to swallow resting-axis noise on cheaper / non-Xbox
// pads; the value is re-normalized past it (see sendTrigger) so pressure ramps smoothly
// from 0 instead of flickering on/off at a hard threshold — the jitter those pads showed.
private const val TRIGGER_DEAD = 0.06f
// Threshold past which a stick remapped to D-pad / face buttons registers as a
// digital press. Higher than STICK_DEAD so a resting/wobbling stick doesn't fire.
private const val STICK_DIGITAL_THRESHOLD = 0.5f
// Off-axis bleed gate for the RADIAL analog path (accumStickRadial): the minor axis is
// dropped when it's below this fraction of the major axis, so a near-cardinal push on a
// stick that isn't perfectly centered on the other axis doesn't leak a phantom second
// direction ("up also presses right"). 0.15 ≈ snaps only ~<9° diagonals to the cardinal;
// genuine diagonals (minor axis well above this) pass through untouched.
private const val STICK_CROSS_GATE = 0.15f
private const val UI_NAV_DEAD = 0.20f
private const val UI_NAV_RELEASE_DEAD = 0.06f
private const val UI_HAT_DEAD = 0.50f
private const val UI_NAV_DOMINANCE = 1.35f
private const val UI_OVERLAY_RELEASE_MS = 80L
private const val UI_KEY_AXIS_SUPPRESS_MS = 220L
// Hold-to-repeat cadence for controller menu navigation: first auto-repeat
// after the initial hold, then steady repeats while the stick/dpad is held.
private const val NAV_REPEAT_INITIAL_MS = 340L
private const val NAV_REPEAT_INTERVAL_MS = 110L
/** Up/Down on the settings screen with its vertical tab list: quicker, so a held direction sweeps the list. */
private const val SETTINGS_REPEAT_INITIAL_MS = 240L
private const val SETTINGS_REPEAT_INTERVAL_MS = 70L
/** How long after letting go of a direction a move straight back the other way is taken as a stick rebound. */
private const val NAV_REBOUND_MS = 140L
/**
 * How soon after letting go of a direction the same direction coming back is taken as the same
 * press: a D-pad switch can flicker open and shut as it closes, and a stick can dip back under the
 * threshold, which read as two presses and moved the selection two steps. Far shorter than a
 * deliberate re-press.
 */
private const val NAV_BOUNCE_MS = 45L

open class MainActivityRuntime : ComponentActivity() {
    private var lastUiNavCode = 0
    private var lastUiNavAt = 0L
    private var lastUiNavWasAxis = false
    private var overlayAxisX = 0
    private var overlayAxisY = 0
    private var overlayHorizontalReleaseAt = 0L
    private var libraryAxisX = 0
    private var libraryReleasedX = 0
    private var libraryReleasedY = 0
    private var libraryReleasedAt = 0L
    /** A stick push back the other way held through the rebound moment starts moving when it ends. */
    private var libraryReboundJob: kotlinx.coroutines.Job? = null
    private var libraryAxisY = 0

    companion object {
        /** Logcat tag for the physical-pad plumbing trace. Enable at runtime with
         *  `adb shell setprop log.tag.ARMSX-PAD DEBUG`; silent otherwise. */
        internal const val PAD_TRACE_TAG = "ARMSX-PAD"
        var instance: MainActivityRuntime? = null
        lateinit var prefs: SharedPreferences
        /** The animation-speed recomposer factory is process-wide; installed once. */
        private var animationSpeedInstalled = false
        val setupComplete = mutableStateOf(false)
        // Set at launch when a restored-but-unusable setup is detected (Auto Backup
        // brought back prefs incl. setupComplete, but the ROMs folder permission
        // didn't survive the reinstall). Drives a one-time explanatory toast; the
        // wizard is re-shown so the user can re-grant folder access.
        val setupRecoveryNeeded = mutableStateOf(false)
        val setupEditorVisible = mutableStateOf(false)
        val nativeReady = mutableStateOf(false)
        // Tree URI of the user-picked PCSX2 system folder (where bios/,
        // memcards/, etc. should live). Persisted as `systemDir` pref.
        // When unset, emucore falls back to getExternalFilesDir(null)
        // (Android/data/<package>/files).
        val systemDir = mutableStateOf<String?>(null)
        val bios = mutableStateOf<String?>(null)
        // Tree URI of the folder the user picked their BIOS from. Persisted
        // separately from `bios` (the path of the copied private file) so
        // re-entering setup can re-scan the original folder without
        // forcing the user to re-pick.
        val biosDir = mutableStateOf<String?>(null)

        /** Persisted list of ROM-folder tree URIs. Replaces the legacy
         *  single-folder `romsDir` pref (kept readable as a one-element
         *  list at load time). The setup wizard's ROMs page lets the user
         *  add/remove entries; the library scans every entry and merges
         *  results de-duplicated by URI. Empty list = no library. */
        val romsDirs = mutableStateOf<List<String>>(emptyList())

        /** Update [romsDirs] state and persist as JSON. Drops the legacy
         *  single-string pref so we don't keep two views in sync forever. */
        fun setRomsDirs(dirs: List<String>) {
            romsDirs.value = dirs
            val arr = org.json.JSONArray()
            for (d in dirs) arr.put(d)
            prefs.edit {
                putString("romsDirs", arr.toString())
                    .remove("roms")
            }
        }

        // Default backend is "auto" — emucore's GSUtil::GetPreferredRenderer
        // picks at runtime per device. The setup wizard no longer asks; the
        // in-game overlay's Renderer tab is where users override (OpenGL /
        // Software cycle, plus Mali/Adreno-specific paths once those land).
        // `upscale` (1.0..5.0) still persists; it's exposed in the in-game
        // overlay's Renderer tab.
        val renderer = mutableStateOf("auto")
        val upscale = androidx.compose.runtime.mutableFloatStateOf(1.0f)

        /** Active custom Vulkan driver id (matches `CustomDriver.InstalledDriver.id`).
         *  Null = system Vulkan loader. Set from the setup wizard's driver
         *  chip. Applied to native via CustomDriver.applyToNative inside
         *  applyRendererPrefs BEFORE runVMThread enters MTGS::Open, which
         *  is when Vulkan::LoadVulkanLibrary reads the pinned path. */
        val customDriverId = mutableStateOf<String?>(null)

        private val eDispatcher = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        private val eScope = CoroutineScope(eDispatcher)

        /**
         * Scope for boot-time synthetic input that must run WHILE the VM is booting.
         *
         * It cannot be [eScope]: [eDispatcher] is a single thread, and start()'s `invoke { }` block
         * occupies it with the BLOCKING `NativeApp.runVMThread()` for the entire game session.
         * Coroutine dispatch is cooperative, so a job launched on [eScope] during boot is starved
         * until the game EXITS and the thread frees — which is exactly why the Auto-Progressive-Scan
         * Triangle+Cross hold never fired for anyone (it "released" 15 s after a long-dead VM). Run it
         * on an independent pool instead — the same shape EmuCoreX uses (`Dispatchers.Default`). Every
         * JNI it touches (setPadButton/hasActiveVM/getGameCRC) is already thread-safe.
         */
        private val auxScope = CoroutineScope(kotlinx.coroutines.SupervisorJob() + Dispatchers.Default)

        /**
         * Resolve the user-chosen system folder (a SAF tree URI persisted
         * as `systemDir`) to a POSIX path emucore can use as
         * `EmuFolders::DataRoot`. Memcards / savestates / configs land
         * under it.
         *
         * Tree URIs from OpenDocumentTree look like
         *   content://com.android.externalstorage.documents/tree/primary%3APCSX2
         * The "primary:" prefix means the volume is the primary external
         * storage (`/storage/emulated/0`); other prefixes are SD-card or
         * removable volume IDs which mount under `/storage/<volumeId>`.
         *
         * Returns null when systemDir is unset, malformed, or this
         * Android build can't translate the tree URI (rare). Caller
         * falls back to the app's externalFilesDir in that case.
         *
         * Caveat: emucore's POSIX FileSystem APIs require the resolved path to
         * be writable without broad shared-storage privileges. On modern
         * Android, that generally means app-private storage.
         */
        fun systemDirPosix(): String? {
            val v = systemDir.value ?: return null
            // Volume-choice model stores an absolute app-specific path directly
            // (e.g. the SD card's Android/data/<pkg>/files). Legacy installs may
            // still hold a SAF tree-URI string; resolve those the old way.
            return if (v.startsWith("content://")) resolveTreeUriToPosix(v) else v
        }

        /** `<DataRoot>/inputprofiles/` — the portable folder both touch-layout and
         *  controller-mapping profiles mirror themselves into, so they survive a
         *  data-folder move and can be shared or hand-dropped. Null when no system
         *  dir is configured yet; created on demand.
         *
         *  Lives here rather than in either profile store because BOTH need it and
         *  the fallback below is the subtle part: systemDirPosix() is null for the
         *  DEFAULT (private app folder), so it falls back to getExternalFilesDir,
         *  which is exactly where the native core puts EmuFolders::InputProfiles.
         *  Two copies of that reasoning would be one copy too many. */
        fun inputProfilesDir(): File? {
            val root = systemDirPosix()
                ?: instance?.applicationContext?.getExternalFilesDir(null)?.absolutePath
                ?: return null
            val dir = File(root, "inputprofiles")
            if (!dir.exists()) runCatching { dir.mkdirs() }
            return if (dir.isDirectory) dir else null
        }

        /** App-specific data dir on a removable/secondary volume (SD card),
         *  e.g. /storage/<volId>/Android/data/<pkg>/files. Always raw-writable
         *  by the native core with NO permission under scoped storage, which is
         *  why it works on the Play build where arbitrary folders cannot.
         *  getExternalFilesDirs()[0] is primary/internal; [1..] are removable
         *  volumes (entries may be null while a card is unmounting). Returns the
         *  first usable secondary path, or null when no SD card is present. */
        fun sdCardDataDir(context: Context): String? {
            val dirs = context.getExternalFilesDirs(null)
            for (i in 1 until dirs.size) {
                val d = dirs[i] ?: continue
                return d.absolutePath
            }
            return null
        }

        /** Directory holding the configured BIOS file, used by
         *  NativeApp.initializeOnce to point EmuFolders::Bios at the real
         *  BIOS location. Null when no BIOS is configured yet —
         *  initializeOnce then falls back to [internalBiosDir]. */
        fun biosFolderPosix(): String? =
            bios.value?.takeIf { it.isNotEmpty() }?.let { File(it).parent }

        /** App-private BIOS folder, ALWAYS readable by the native core regardless
         *  of the chosen data root. The BIOS must live here (NOT under a custom /
         *  SD systemDir): on Android 11+ the native FileSystem APIs can't reliably
         *  open a BIOS that sits on a removable volume or a SAF-picked folder, so a
         *  game booted with the data root on SD failed VM init (BIOS load) and
         *  bounced back to the library. This mirrors the backendumented in
         *  native-lib initialize() ("p_szbiosfolder is always externalFilesDir/bios").
         *  Memcards / saves / configs still follow the chosen data root. */
        fun internalBiosDir(context: Context): File =
            File(context.getExternalFilesDir(null) ?: context.dataDir, "bios")

        /** URI-string-independent POSIX resolver. Pulled out of
         *  systemDirPosix so the setup wizard can probe a freshly-picked
         *  URI for writability before persisting it. Returns null if the
         *  URI is malformed or its volume ID isn't translatable. */
        fun resolveTreeUriToPosix(uriString: String?): String? {
            val raw = uriString ?: return null
            val uri = try {
                raw.toUri() } catch (_: Exception) { return null }
            val docId = try {
                android.provider.DocumentsContract.getTreeDocumentId(uri)
            } catch (_: Exception) { null } ?: return null
            val parts = docId.split(":", limit = 2)
            if (parts.size != 2) return null
            val (volumeId, relPath) = parts
            return when (volumeId) {
                "primary" -> "/storage/emulated/0/$relPath"
                else -> "/storage/$volumeId/$relPath"
            }
        }

        /**
         * Probe the resolved POSIX path for emucore-compatible write
         * access. Creates a `.armsx2-write-probe` file, deletes it,
         * returns true on success.
         *
         * Catches the scoped-storage trap: Android lets the SAF tree-URI
         * permission survive the picker, so reads work, but raw `fopen`/`mkdir`
         * from emucore can still fail with EACCES during memcard / savestate /
         * config generation. We probe up-front so the wizard can refuse to
         * advance and keep writable emulator data in app-private storage.
         */
        fun validateSystemDirWritable(posixPath: String): Boolean {
            return try {
                val dir = File(posixPath)
                if (!dir.exists() && !dir.mkdirs()) return false
                if (!dir.isDirectory) return false
                val probe = File(dir, ".armsx2-write-probe")
                val ok = probe.createNewFile()
                if (ok) probe.delete()
                ok
            } catch (_: Exception) {
                false
            }
        }

        private const val SURFACE_ASSIGN_TIMEOUT_MS = 5_000L
        private const val SURFACE_READY_TIMEOUT_MS = 10_000L
        val surface = mutableStateOf<EmulationSurface?>(null)

        @JvmField
        val eState = mutableStateOf(EmuState.STOPPED)

        // Active quick save/load slot (0-9), cycled by the "Cycle Save Slot"
        // hotkey. Quick Save/Load State hotkeys read this so users aren't pinned
        // to slot 0.
        val currentSaveSlot = androidx.compose.runtime.mutableIntStateOf(0)

        // ★ The fast-forward SPEED used to live here, as a SharedPreferences int ("ff.speed",
        // 2..11) feeding ffLimiterMode() → NativeApp.setTurboScalar() / speedhackLimitermode() —
        // both PCSX2 entry points, both empty stubs in this port. It moved to `[runtime]
        // fast_forward_speed` in settings.toml, which the PS1 core genuinely reads, and is owned
        // by com.armsx2.core.Ps1Pacing. Do not reintroduce a second store for it here.

        // Latched state for the "Fast Forward (toggle)" hotkey: each press flips between
        // fast-forward and the base limiter mode (vs. the hold variant which is momentary).
        // Reset to false whenever a game starts.
        @Volatile var fastForwardToggleActive = false

        // Latched state for the "Slow Down (toggle)" hotkey (LimiterModeType::Slomo).
        // Mutually exclusive with the fast-forward latch; blocked in RA hardcore.
        @Volatile var slowDownToggleActive = false

        // Runtime gyro enable (issue #337), driven by the GYRO_TOGGLE / GYRO_HOLD hotkeys.
        // Session-only by design — a mid-game silence, not a persisted preference, so it
        // never contradicts the Gyro Mode setting the user chose. Compose state:
        // TouchControlsOverlay's DisposableEffect keys on it and starts/stops the sensor.
        // Stopping emits (0,0), which releases the gyro's contribution to the merged
        // stick, so the physical stick is left driving on its own.
        val gyroActive = mutableStateOf(true)

        // Bridge to the live AndroidGyroscopeInput's recenter(). The sensor instance is
        // remembered inside TouchControlsOverlay, so the runtime (which owns hotkey
        // dispatch) has no other handle on it. Set while a gyro session is registered and
        // nulled on dispose, so GYRO_RECENTER can tell "no motion running" from a real
        // recenter instead of silently doing nothing.
        @Volatile var gyroRecenterHook: (() -> Unit)? = null

        // #254: whether the emulated USB keyboard is attached for the running
        // game (resolved Settings.usbKeyboard, cached at launch in
        // applyRendererPrefs). Read hot in dispatchKeyEvent to decide whether a
        // physical keyboard's key events should be forwarded to the USB device
        // instead of driving the pad / frontend. Cheap flag so the per-event
        // path doesn't touch ConfigStore.
        @Volatile var usbKeyboardActive = false

        /** TOGGLE_KEYBOARD hotkey: raise or drop the Android IME that feeds the emulated USB
         *  keyboard. Bound to a spare pad button so chat can be opened mid-game without
         *  pausing — which is the whole point, and why this isn't a settings toggle.
         *
         *  Reports instead of silently doing nothing when the USB keyboard isn't attached:
         *  the keystrokes would go nowhere and the user would have no way to tell why. */
        fun toggleSoftKeyboard() {
            val act = instance ?: return
            if (eState.value == EmuState.STOPPED) return
            if (!usbKeyboardActive) {
                act.runOnUiThread {
                    android.widget.Toast.makeText(
                        act,
                        "Turn on Emulate USB Keyboard (Network settings) first",
                        android.widget.Toast.LENGTH_SHORT,
                    ).show()
                }
                return
            }
            act.runOnUiThread { SoftKeyboard.toggle(act) }
        }

        // Cached metadata for the currently-running game. Populated when
        // The library opens a card (so we have title, serial, compatibility,
        // extension and the cover URL ready), cleared when the user
        // launches via paths that don't have a GameInfo handy (Swap/Boot Disc
        // file picker, BIOS-only boot). InGameOverlay reads this for its
        // top-left game info block — falls back to NativeApp.getPause* +
        // a runtime compat lookup when it's null.
        val currentGame = mutableStateOf<GameInfo?>(null)

        val focusRequester = FocusRequester()

        private var m_szGamefile = ""

        /** The .m3u this session was launched from, or "" when the game is a plain image. Drives
         *  the Swap Disc picker so a multi-disc game offers its own discs instead of a raw file
         *  browser. */
        private var m_szPlaylist = ""
        private val sessionDiscs = mutableStateOf<List<com.armsx2.core.Ps1Playlist.Disc>>(emptyList())
        private val embeddedDiscs = mutableStateOf<List<com.armsx2.core.Ps1Playlist.Disc>>(emptyList())
        private val embeddedCurrentIndex = mutableStateOf(-1)
        val currentDiscPath = mutableStateOf("")
        val discSwapInProgress = mutableStateOf(false)
        private val discSessionLock = Any()
        private var discSessionToken: Any? = null
        private val swapSessions = mutableListOf<com.armsx2.core.Ps1SafAccess.Session>()

        /**
         * A .m3u is a playlist, not an image — the core must never be handed one. Resolves it to
         * the first disc that actually exists (so a playlist whose disc 1 is missing still starts
         * on disc 2) and remembers the playlist for Swap Disc. Anything else passes through.
         */
        private fun resolveLaunchPath(pathOrUri: String): String {
            m_szPlaylist = ""
            sessionDiscs.value = emptyList()
            embeddedDiscs.value = emptyList()
            embeddedCurrentIndex.value = -1
            discSwapInProgress.value = false
            currentDiscPath.value = pathOrUri
            if (pathOrUri.startsWith("content://")) return pathOrUri

            // ★ The two call sites do NOT agree on form: one passes a filesystem path, the other a
            // percent-encoded file:// URI ("file:///storage/.../Crash%20Bandicoot.m3u"). Handing
            // that string to File() yields a path that cannot exist, so the playlist resolved to
            // nothing and the CORE was handed the .m3u — which it cannot boot, and the game just
            // sat there. Normalise to a real path, resolve, then hand back the SAME form that
            // came in, because everything downstream (recents, per-game settings keys, covers)
            // keys off it.
            val isUri = pathOrUri.startsWith("file://")
            // Uri.path percent-DECODES; a raw substringAfter("file://") would leave "%20" in place
            // and fail on every game with a space in its name.
            val fsPath = if (isUri) {
                android.net.Uri.parse(pathOrUri).path ?: return pathOrUri
            } else {
                pathOrUri
            }

            val file = java.io.File(fsPath)
            currentDiscPath.value = file.absolutePath
            val playlist = com.armsx2.core.Ps1Playlist.isPlaylist(file)
            sessionDiscs.value = if (playlist) com.armsx2.core.Ps1Playlist.parse(file)
                else com.armsx2.core.Ps1Playlist.discsForImage(file)
            if (!playlist) return pathOrUri
            val boot = sessionDiscs.value.firstOrNull { it.exists }?.file ?: return pathOrUri
            m_szPlaylist = fsPath
            currentDiscPath.value = boot.absolutePath

            return if (isUri) android.net.Uri.fromFile(boot).toString() else boot.absolutePath
        }

        /** Discs of the playlist this session came from; empty for a single-disc game. */
        fun playlistDiscs(): List<com.armsx2.core.Ps1Playlist.Disc> =
            embeddedDiscs.value.ifEmpty { sessionDiscs.value }

        fun isCurrentDisc(disc: com.armsx2.core.Ps1Playlist.Disc): Boolean =
            if (disc.embeddedIndex != null) disc.embeddedIndex == embeddedCurrentIndex.value
            else disc.path == currentDiscPath.value

        /** Swap to a disc of the current playlist. Same native path the file picker uses. */
        fun swapToPlaylistDisc(disc: com.armsx2.core.Ps1Playlist.Disc) {
            if (!disc.exists) return
            if (disc.embeddedIndex != null) {
                swapEmbeddedDisc(disc)
                return
            }
            swapDiscPath(disc.path)
        }

        private fun swapEmbeddedDisc(disc: com.armsx2.core.Ps1Playlist.Disc) {
            if (discSwapInProgress.value || vmStopInProgress) return
            val index = disc.embeddedIndex ?: return
            val run = disc.embeddedSession ?: return
            val activity = instance ?: return
            val token = synchronized(discSessionLock) { discSessionToken } ?: return
            discSwapInProgress.value = true
            kotlin.concurrent.thread(name = "armsx-pbp-disc-swap") {
                val accepted = runCatching {
                    !vmStopInProgress && synchronized(discSessionLock) { discSessionToken === token } &&
                        NativeApp.changeSwanEmbeddedDisc(index, run)
                }.getOrDefault(false)
                activity.runOnUiThread {
                    if (synchronized(discSessionLock) { discSessionToken !== token }) return@runOnUiThread
                    discSwapInProgress.value = false
                    if (accepted) {
                        embeddedCurrentIndex.value = index
                        discPickerOpen.value = false
                        WindowImpl.overlayVisible.value = false
                        com.armsx2.ui.GameOsd.toast("Disc changed to Disc ${index + 1}")
                        resume()
                    } else android.widget.Toast.makeText(activity,
                        "Unable to switch embedded disc. Check the game and try again.",
                        android.widget.Toast.LENGTH_LONG).show()
                }
            }
        }

        /** Keep SAF copies alive until the native session ends, not just until the swap is queued. */
        private fun swapDiscPath(path: String) {
            if (discSwapInProgress.value) return
            val context = instance?.applicationContext ?: return
            val token = synchronized(discSessionLock) { discSessionToken } ?: return
            discSwapInProgress.value = true
            kotlin.concurrent.thread(name = "armsx-disc-swap") {
                var prepared: com.armsx2.core.Ps1SafAccess.Session? = null
                val accepted = runCatching {
                    prepared = com.armsx2.core.Ps1SafAccess.prepare(context, path) {
                        vmStopInProgress || synchronized(discSessionLock) { discSessionToken !== token }
                    }
                    NativeApp.registerDiscSource(prepared!!.launchPath, path)
                    synchronized(discSessionLock) {
                        if (discSessionToken !== token || vmStopInProgress || !NativeApp.hasActiveVM()) false
                        else if (NativeApp.changeDisc(prepared!!.launchPath)) {
                            swapSessions += prepared!!
                            prepared = null // owned by the running session now
                            true
                        } else false
                    }
                }.getOrDefault(false)
                prepared?.close()
                instance?.runOnUiThread {
                    if (synchronized(discSessionLock) { discSessionToken !== token }) return@runOnUiThread
                    discSwapInProgress.value = false
                    if (accepted) {
                        currentDiscPath.value = path
                        discPickerOpen.value = false
                        WindowImpl.overlayVisible.value = false
                        resume()
                    } else {
                        android.widget.Toast.makeText(context, "Unable to prepare this disc. The current session was kept.",
                            android.widget.Toast.LENGTH_LONG).show()
                    }
                }
            }
        }
        private val pendingExternalLaunch = mutableStateOf<String?>(null)
        // A library game tapped before native init finished — deferred and fired once
        // nativeReady. Fixes the first-cold-launch / DeX crash: applyRendererPrefs
        // pushed GS settings before the base settings layer existed → native SIGSEGV.
        private val pendingLaunch = mutableStateOf<Pair<String, GameInfo?>?>(null)

        fun invoke(task: suspend () -> Unit) {
            eScope.launch {
                task()
            }
        }

        /**
         * Replace the SurfaceView before every native session.
         *
         * Android's public ANativeWindow software path connects a BufferQueue to the CPU producer
         * on its first lock and does not expose a matching NDK disconnect. EGL correctly refuses
         * that same queue later. A fresh SurfaceView is therefore the public, lifecycle-safe handoff
         * between software and EGL sessions; the Activity and VM process remain alive.
         */
        private fun freshSessionSurface(): EmulationSurface? {
            val activity = instance ?: return null
            if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) {
                println("@@ARMSX_SURFACE_ERROR@@ session surface requested on UI thread")
                return null
            }

            val assigned = java.util.concurrent.CountDownLatch(1)
            val result = java.util.concurrent.atomic.AtomicReference<EmulationSurface?>()
            activity.runOnUiThread {
                val replacement = EmulationSurface(activity)
                result.set(replacement)
                surface.value = replacement
                assigned.countDown()
            }
            if (!assigned.await(SURFACE_ASSIGN_TIMEOUT_MS, java.util.concurrent.TimeUnit.MILLISECONDS)) {
                println("@@ARMSX_SURFACE_ERROR@@ timed out assigning session surface")
                return null
            }
            return result.get()
        }

        /** Run the blocking native session and make a rejected launch visible to the user.
         *  A clean game exit returns true; false means surface, native initialization, or boot failed. */
        private fun runVmThreadChecked(path: String, kind: String): Boolean {
            // File URIs may be normalized to plain paths for boot. Bind the card to the
            // library identity captured now, not a different selection made during shutdown.
            val cardSource = currentGame.value?.uri?.toString()?.takeIf { it.isNotBlank() } ?: path
            val sessionSurface = freshSessionSurface()
            val surfaceReady = sessionSurface != null && runCatching {
                sessionSurface.awaitInitialSurface(SURFACE_READY_TIMEOUT_MS)
            }.getOrDefault(false)
            if (!surfaceReady) {
                println("@@ARMSX_SURFACE_ERROR@@ timed out waiting for $kind surface")
            }
            var grantRevoked = false
            var preparationError: String? = null
            val launchSession = if (surfaceReady) runCatching {
                val context = instance?.applicationContext
                    ?: throw IllegalStateException("No Android context is active")
                com.armsx2.core.Ps1SafAccess.prepare(context, path) { vmStopInProgress }
            }.onFailure { failure ->
                preparationError = failure.message
                println("@@ARMSX_SAF_LAUNCH_FAILED@@ kind=$kind error=${failure.message}")
                // A persisted grant can remain listed after its provider stops honoring it. That
                // is only what happened when the file is addressed through one of OUR grants. A
                // file another app handed over (ES-DE and other frontends) that we were never
                // given access to is refused in exactly the same way, and used to be reported as
                // "Couldn't open your saved game folder" and send the user back through setup.
                val refused = failure is SecurityException ||
                    failure.message?.contains("Permission Denial") == true
                val ours = !path.startsWith("content://") ||
                    (instance?.applicationContext?.let { com.armsx2.core.Ps1SafAccess.underOwnGrant(it, path) } ?: true)
                grantRevoked = refused && ours
                if (refused && !ours) {
                    preparationError = "ARMSX1 has no access to this game file. Add the folder that " +
                        "contains it as a game folder in ARMSX1, then launch it again."
                }
            }.getOrNull() else null
            val launched = launchSession?.use { prepared ->
                val discToken = Any()
                synchronized(discSessionLock) { discSessionToken = discToken }
                instance?.runOnUiThread {
                    if (synchronized(discSessionLock) { discSessionToken !== discToken }) return@runOnUiThread
                    if (prepared.discs.isNotEmpty()) {
                        sessionDiscs.value = prepared.discs
                        currentDiscPath.value = prepared.discs.firstOrNull { it.exists }?.path ?: path
                    }
                }
                if (prepared.launchPath != path) {
                    println(
                        "@@ARMSX_SAF_LAUNCH@@ kind=$kind uri=${path.take(160)} " +
                            "bridge=${prepared.launchPath.take(160)}",
                    )
                }
                try {
                    com.armsx2.core.Ps1MemoryCards.runSession({ vmStopInProgress }) {
                        val token = synchronized(vmLifecycleLock) {
                            if (vmStopInProgress) 0L else NativeApp.prepareVMRun().also { vmNativeRunToken = it }
                        }
                        if (token == 0L) false else try {
                            // Every launch path reaches this gate, including the normal PS1
                            // library/SAF path, restart and Swap Game. Apply the resolved host
                            // scheduling policy before the native emulation thread begins.
                            val scheduling = com.armsx2.config.ConfigStore.resolveForGame(
                                if (kind == "BIOS") null else currentGame.value?.settingsKey,
                            )
                            // The PS1 launch path bypasses Settings.applyTo(). Restore the
                            // global + explicit per-game shader choice on every session.
                            com.armsx2.core.Ps1Shaders.push(scheduling)
                            NativeApp.setAffinityMode(scheduling.affinityMode)
                            NativeApp.configureSwanSession(
                                if (kind == "BIOS") "BIOS" else currentGame.value?.settingsKey.orEmpty(),
                                path,
                                arrayOf(cardSource, prepared.discs.firstOrNull { it.exists }?.path ?: path),
                            )
                            com.armsx2.core.Ps1MemoryCards.configureImported(
                                checkNotNull(instance?.applicationContext), if (kind == "BIOS") "" else cardSource,
                            )
                            NativeApp.runVMThreadForSession(prepared.launchPath, token).also { booted ->
                                if (booted && kind != "BIOS") runCatching {
                                    instance?.applicationContext?.let { context ->
                                        com.armsx2.core.Ps1MemoryCards.rememberSession(context, cardSource)
                                    }
                                }.onFailure { println("@@CARD_BINDING_FAILED@@ ${it.message}") }
                            }
                        } finally {
                            NativeApp.releaseVMRun(token)
                            synchronized(vmLifecycleLock) {
                                if (vmNativeRunToken == token) vmNativeRunToken = 0L
                            }
                        }
                    }
                } finally {
                    val retained = synchronized(discSessionLock) {
                        if (discSessionToken === discToken) discSessionToken = null
                        swapSessions.toList().also { swapSessions.clear() }
                    }
                    retained.forEach { it.close() }
                    instance?.runOnUiThread {
                        if (synchronized(discSessionLock) { discSessionToken != null }) return@runOnUiThread
                        discSwapInProgress.value = false
                        discPickerOpen.value = false
                        embeddedDiscs.value = emptyList()
                        embeddedCurrentIndex.value = -1
                    }
                }
            } ?: false
            if (vmStopInProgress) return false
            if (!launched) {
                println("@@ARMSX_VM_LAUNCH_FAILED@@ kind=$kind path=${path.take(240)}")
                instance?.let { activity ->
                    activity.runOnUiThread {
                        if (grantRevoked) {
                            setupComplete.value = false
                            setupRecoveryNeeded.value = true
                        } else {
                            android.widget.Toast.makeText(
                                activity,
                                preparationError ?: "Unable to start $kind. Open Diagnostics for the native launch error.",
                                android.widget.Toast.LENGTH_LONG,
                            ).show()
                        }
                    }
                }
            }
            return launched
        }

        private val vmLifecycleLock = Any()
        private var vmRunGeneration = 0L
        private var vmNativeRunToken = 0L
        private val vmUiHandler = android.os.Handler(android.os.Looper.getMainLooper())
        private fun dispatchVmUi(action: () -> Unit): Boolean {
            if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) return false
            vmUiHandler.post { action() }
            return true
        }
        @Volatile private var vmStopInProgress = false
        @Volatile private var vmRestartAfterStop = false
        @Volatile private var vmRunLoopActive = false

        /** The most recent launchGame() that was DEFERRED behind a stop of the running VM.
         *  The old VM thread's relaunch used to reboot its own closure-captured game, so
         *  tapping game B while game A ran booted A again. Guarded by [vmLifecycleLock];
         *  null means "relaunch the same game" (the restart() contract). */
        private data class DeferredLaunch(val uri: String, val info: GameInfo?, val external: Boolean)
        private var vmNextLaunch: DeferredLaunch? = null

        // Quit-after-the-VM-stops latch — set by the "Close Game & Quit" hotkey, or by
        // a frontend-launched game's Close Game. One-shot: read+cleared by
        // finishToLauncherIfRequested in whichever terminal STOPPED branch fires first.
        @Volatile var quitAfterStop = false
        // True while the CURRENT game was launched from an external frontend intent.
        @Volatile var launchedExternally = false

        /** Terminal (non-restart) STOPPED branches call this: if a quit was requested,
         *  finish the Activity back to the launcher/frontend AFTER the VM has fully
         *  unwound and flushed (memcards/savestate). Marshalled to the UI thread. */
        private fun finishToLauncherIfRequested() {
            if (quitAfterStop) {
                quitAfterStop = false
                instance?.runOnUiThread { instance?.finishAndRemoveTask() }
            }
        }

        /** Close the running game the way the user asked for. When the game came from an
         *  external frontend (ES-DE / Cocoon / Daijishō) and the opt-in is on, finish the
         *  app so the frontend regains focus instead of dropping the user into the ARMSX2
         *  library.
         *
         *  EVERY close route must come through here. The hotkeys used to inline this check
         *  while the in-game menu's Close action called stop() directly, so the menu
         *  silently ignored "Exit to launcher on close" and users had to bind a hotkey to
         *  work around it. One chokepoint means the two can't drift apart again. */
        @JvmStatic
        fun closeGame(saveAutosave: Boolean = false) {
            if (SessionExitPolicy.closeExitsApp(launchedExternally, prefs.getBoolean("ui.exitToLauncherExternal", true)))
                quitAfterStop = true
            stop(saveAutosave = saveAutosave)
        }

        /** Fully exit the app (the library Exit button and hold-back gesture route
         *  here). VM-safe: if a game is running, flush it first (quitAfterStop +
         *  async stop(), which finishes once the VM unwinds via the STOPPED branch);
         *  if already stopped, finish immediately. Never finish inline on a running
         *  VM — stop() is async and inline finish would skip the memcard/savestate
         *  flush (the same reason QUIT_APP uses the latch). */
        @JvmStatic
        fun exitApp() {
            if (eState.value == EmuState.STOPPED && !vmStopInProgress && !vmRunLoopActive) {
                instance?.runOnUiThread { instance?.finishAndRemoveTask() }
            } else {
                quitAfterStop = true
                stop()
            }
        }

        @JvmStatic
        fun isVmStopInProgress(): Boolean = vmStopInProgress

        /** True from game/BIOS boot until we are back in the library. This — not currentGame —
         *  decides which rotation tier applyEmulationOrientation() uses: a BIOS boot has no
         *  GameInfo yet is still emulation, so keying on currentGame made the BIOS follow the
         *  LAUNCHER rotation (reported as "BIOS ignores the Renderer rotation and goes portrait"). */
        private var emulationOwnsOrientation = false

        /** The single "we're back in the library" cleanup: drop the current-game pointer (so
         *  Settings reverts to Global scope) and hand the Activity's rotation back to the
         *  launcher preference.
         *
         *  This MUST run on every terminal path out of the VM. It used to live only inside
         *  stop()'s post-shutdown branch, which is guarded on `!vmRunLoopActive` — a flag the
         *  VM thread clears from its own finally. stop() usually evaluates that guard first, so
         *  the block was skipped and the surviving path never reverted anything: the launcher
         *  stayed locked in the game's landscape until the process was killed. Idempotent. */
        private fun onReturnedToLibrary() {
            currentGame.value = null
            launchedExternally = false
            emulationOwnsOrientation = false
            // Never leave the device pinned once the game is gone (#425).
            com.armsx2.ui.ScreenPinning.stop()
            stopAutoProgressiveScanHold()
            instance?.runOnUiThread { instance?.applyEmulationOrientation() }
        }

        // ---- Auto Progressive Scan -------------------------------------------------------
        // Some PS2 titles (Tekken 4, a number of Criterion games) offer 480p progressive output
        // only if Triangle+Cross are held while the game boots — on real hardware you hold them
        // from power-on. We reproduce that as a synthetic pad hold; games without the prompt
        // simply ignore it. Codes match applyPadButton()'s switch in native-lib.cpp.
        private const val PAD_CODE_TRIANGLE = 100
        private const val PAD_CODE_CROSS = 96

        /** How long to keep the combo held. Titles probe it at very different points — some well
         *  after the PS2 logo — so this deliberately spans the whole boot sequence. */
        private const val AUTO_PROGRESSIVE_HOLD_MS = 30_000L
        /// How often the synthetic Triangle+Cross hold is re-pressed. Must be well under a frame
        /// budget's worth of pad polling so the game never samples a gap, and short enough that a
        /// pad re-init can't swallow the whole hold.
        // Achievement-progress capture cadence. The first wait lets RetroAchievements resolve the
        // set over the network after boot; the poll only exists so a process killed mid-session
        // still leaves a recent figure in the library. Neither is latency-sensitive.
        private const val ACHIEVEMENT_SNAPSHOT_FIRST_MS = 15_000L
        private const val ACHIEVEMENT_SNAPSHOT_POLL_MS = 120_000L

        private const val AUTO_PROGRESSIVE_REASSERT_MS = 200L
        /// Keep holding this long after the game's ELF starts, then let go — the 480p prompt is
        /// checked at game start, and holding into the menus would fight the player. 8 s (up from 4)
        /// gives margin for titles that probe a few seconds into the ELF, once past the intro logos;
        /// a continuously-held button presents no fresh press edge, so it won't drive early menus.
        private const val AUTO_PROGRESSIVE_POST_ELF_MS = 8_000L

        /** Pad writes are dropped while no VM exists (applyPadButton bails on !HasValidVM), so
         *  wait for boot rather than pressing into the void. Bounded so a failed boot can't spin. */
        private const val AUTO_PROGRESSIVE_VM_WAIT_MS = 15_000L

        private var autoProgressiveScanJob: Job? = null

        private fun startAutoProgressiveScanHold() {
            stopAutoProgressiveScanHold()
            // ★ auxScope, NOT eScope. The old eScope.launch was the whole bug: eScope's single thread
            // is held by the blocking runVMThread() for the entire session, so this coroutine never
            // got to run during boot — it did nothing for anyone (the "fix" that added re-assertion
            // couldn't run either). On the independent auxScope it runs alongside the booting VM.
            autoProgressiveScanJob = auxScope.launch {
                var held = false
                try {
                    var waited = 0L
                    while (!NativeApp.hasActiveVM() && waited < AUTO_PROGRESSIVE_VM_WAIT_MS) {
                        delay(100)
                        waited += 100
                    }
                    if (!NativeApp.hasActiveVM())
                        return@launch
                    held = true
                    // Re-assert on a short interval rather than pressing once. The state itself
                    // persists (Pad::SetControllerState), so a single press would mostly work — but
                    // re-pressing cheaply survives the pad (re)init during boot ("Pad: DS2 Config
                    // Finished" lands after the VM goes active) with no gap for the game to sample.
                    //
                    // Release shortly after the game's own ELF starts rather than blocking for the
                    // full timeout: the 480p prompt is checked at game start, and continuing to jam
                    // Triangle+Cross into a booted game would fight the player in the menus. CRC
                    // goes non-zero exactly when the ELF is running, so it is the right edge to
                    // watch. AUTO_PROGRESSIVE_HOLD_MS remains the hard ceiling.
                    var elapsed = 0L
                    var sinceElf = -1L
                    while (elapsed < AUTO_PROGRESSIVE_HOLD_MS) {
                        if (!NativeApp.hasActiveVM())
                            return@launch
                        NativeApp.setPadButton(PAD_CODE_TRIANGLE, 0, true)
                        NativeApp.setPadButton(PAD_CODE_CROSS, 0, true)
                        delay(AUTO_PROGRESSIVE_REASSERT_MS)
                        elapsed += AUTO_PROGRESSIVE_REASSERT_MS
                        val elfRunning = runCatching { NativeApp.getGameCRC() }.getOrNull()
                            ?.let { it.length == 8 && it != "00000000" } ?: false
                        if (elfRunning) {
                            if (sinceElf < 0) sinceElf = 0
                            else sinceElf += AUTO_PROGRESSIVE_REASSERT_MS
                            if (sinceElf >= AUTO_PROGRESSIVE_POST_ELF_MS)
                                break
                        }
                    }
                } finally {
                    // Release on every exit path, cancellation included — a stuck Triangle+Cross
                    // would make the game unplayable. These are plain JNI calls, not suspends, so
                    // they still run in a cancelled coroutine.
                    if (held && NativeApp.hasActiveVM()) {
                        NativeApp.setPadButton(PAD_CODE_TRIANGLE, 0, false)
                        NativeApp.setPadButton(PAD_CODE_CROSS, 0, false)
                    }
                }
            }
        }

        private fun stopAutoProgressiveScanHold() {
            autoProgressiveScanJob?.cancel()
            autoProgressiveScanJob = null
        }

        fun start() {
            if (dispatchVmUi { start() }) return
            var runGeneration = 0L
            synchronized(vmLifecycleLock) {
                if (vmStopInProgress || vmRunLoopActive || eState.value != EmuState.STOPPED) {
                    vmRestartAfterStop = true
                    return
                }
                vmRunLoopActive = true
                vmRunGeneration++
                runGeneration = vmRunGeneration
                // start() boots m_szGamefile, which launchGame already switched to the newest
                // request — a parked switch is satisfied here and must not fire again later
                // from some future session's exit path.
                vmNextLaunch = null
            }

            invoke {
                try {
                    eState.value = EmuState.RUNNING
                    println("@@ANDROID_START_VM@@ kind=game path=${m_szGamefile.take(240)}")
                    // Local co-op: re-pair controllers each session (first pad = P1,
                    // next = P2) so player slots are deterministic per boot.
                    com.armsx2.input.PadRouter.reset()
                    // Fresh session: drop any pad bit / stick deflection left over from the
                    // last game, and re-sync the app-side change-tracking shadows.
                    instance?.resetPadState()
                    WindowImpl.showLibrary.value = false
                    WindowImpl.overlayVisible.value = false
                    WindowImpl.toolbarVisible.value = false
                    emulationOwnsOrientation = true
                    // Opt-in only: blocks a controller's Home button from minimising the game,
                    // which the app cannot do any other way — HOME never reaches us (#425).
                    instance?.let { com.armsx2.ui.ScreenPinning.start(it) }
                    applyRendererPrefs()
                    // Both of these are consumed by native when the VM boots, so they must be
                    // pushed BEFORE runVMThread (which blocks until the VM exits). One resolve,
                    // per-game ∘ global.
                    val bootCfg = com.armsx2.config.ConfigStore
                        .resolveForGame(currentGame.value?.settingsKey)
                    // The hold itself waits for the VM to come up. BIOS boots skip it.
                    if (bootCfg.autoProgressiveScan)
                        startAutoProgressiveScanHold()
                    runVmThreadChecked(m_szGamefile, "game")
                } finally {
                    vmUiHandler.post {
                        if (vmRunGeneration != runGeneration) return@post
                        eState.value = EmuState.STOPPED
                        instance?.resetPadState()
                        val restartNow = synchronized(vmLifecycleLock) {
                            vmRunLoopActive = false
                            vmStopInProgress = false
                            vmRestartAfterStop.also { vmRestartAfterStop = false }
                        }
                        if (restartNow) {
                            start()
                        } else {
                            WindowImpl.toolbarVisible.value = true
                            WindowImpl.showLibrary.value = false
                            WindowImpl.overlayVisible.value = false
                            onReturnedToLibrary()
                            finishToLauncherIfRequested()
                        }
                    }
                }
            }
        }

        /** Push setup-wizard renderer/upscale choices into emucore's
         *  EmuConfig before runVMThread. ApplySettings inside Initialize
         *  picks them up; if a VM is already up, the JNI helpers also
         *  call MTGS::ApplySettings inline.
         *
         *  Also resolves and applies the per-game / global Settings from
         *  ConfigStore (MTVU and friends) — currentGame.serial picks the
         *  right override tier; null falls back to global. Resolution
         *  order: per-game JSON overlay → global → hardcoded defaults. */
        /** Number of distinct physical gamepads/joysticks connected right now
         *  (excludes virtual devices). Drives the boot-time PS2-port-2 enable for
         *  local co-op — 2+ pads → connect Player 2's controller at VM init. */
        private fun connectedGamepadCount(): Int {
            var n = 0
            var sawJoyCon = false
            for (id in InputDevice.getDeviceIds()) {
                val dev = InputDevice.getDevice(id) ?: continue
                if (dev.isVirtual) continue
                val s = dev.sources
                val isPad = (s and InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD ||
                    (s and InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK
                if (!isPad) continue
                // Nintendo Joy-Cons (vendor 0x057E) enumerate as two InputDevices per pair
                // but are combined onto ONE PS2 port (see PadRouter.portForDevice), so count
                // ALL Nintendo pads as a SINGLE logical controller — a lone pair must not
                // auto-enable PS2 port 2. Every other vendor is still counted per device.
                if (dev.vendorId == 0x057E) { sawJoyCon = true; continue }
                n++
            }
            return n + (if (sawJoyCon) 1 else 0)
        }

        private fun applyRendererPrefs() {
            // Resolve per-game (∘ global) settings up front so the renderer backend
            // and internal resolution come from THIS title's tier, not a stale
            // global value. Sync the session state the Renderer UI reads, too.
            // Resolve via settingsKey (serial for discs, filename stem for
            // serial-less ELF/homebrew) so ELF per-game settings survive a reboot
            // instead of falling back to global (issue #253).
            var resolved = com.armsx2.config.ConfigStore.resolveForGame(currentGame.value?.settingsKey)
            // Build immutable input maps before the VM starts so the first ABXY
            // edge never pays SharedPreferences parsing on the UI thread.
            ControllerMappings.warmRuntimeCaches()
            // Per-game memory cards (NetherSX2-style): when the global toggle is
            // on, point Slot 1 at a serial-named card (the core auto-creates +
            // formats it at boot) — but ONLY for games still on the factory-default
            // card. A user who assigned a real card (imported/created, globally OR
            // per-game) has a non-default filename, so we must NOT clobber it with a
            // blank serial card. (Bug: the old guard compared against the current
            // global, which a global assignment always equals, so it wiped it.)
            currentGame.value?.serial?.takeIf { it.isNotBlank() }?.let { serial ->
                if (prefs.getBoolean("memcard.perGame", false) &&
                    resolved.memoryCardSlot1Filename.equals("mcd001.ps2", ignoreCase = true)) {
                    resolved = resolved.copy(
                        memoryCardSlot1Filename = "$serial.ps2",
                        memoryCardSlot1Enabled = true,
                    )
                }
            }
            // Per-game BIOS: boot with the game's chosen BIOS if it set one, else fall
            // back to the global BIOS — so a previous game's per-game pick never sticks.
            // The file is in the same app-private BIOS dir as the global one, so only the
            // Filenames/BIOS *filename* changes; commit before the VM's LoadBIOS runs.
            run {
                val effectiveBios = resolved.biosFilename.takeIf { it.isNotBlank() }
                    ?: bios.value?.takeIf { it.isNotEmpty() }?.let { File(it).name }
                if (!effectiveBios.isNullOrBlank()) {
                    NativeApp.setSetting("Filenames", "BIOS", "string", effectiveBios)
                    NativeApp.commitSettings()
                }
            }
            upscale.value = resolved.upscaleFloat
            renderer.value = resolved.renderer
            NativeApp.renderUpscalemultiplier(upscale.value)
            // Pin custom Vulkan driver (if any) BEFORE the renderer write —
            // the renderer JNI may trigger MTGS::ApplySettings which can
            // re-open the GS device and run Vulkan::LoadVulkanLibrary. The
            // VK loader reads the pinned path lazily so the order matters.
            val ctx = instance?.applicationContext
            // Per-game GPU driver: pin THIS title's resolved driver (blank = system). Keep the
            // session mirror in sync so the picker UI + delete/reselect logic stay correct.
            val pickedId = resolved.customDriverId.takeIf { it.isNotBlank() }
            customDriverId.value = pickedId
            val picked: com.armsx2.CustomDriver.InstalledDriver? =
                if (ctx != null) pickedId?.let { id ->
                    com.armsx2.CustomDriver.listInstalled(ctx).firstOrNull { it.id == id }
                } else null
            if (ctx != null) com.armsx2.CustomDriver.applyToNative(ctx, picked)
            when (renderer.value) {
                "vulkan" -> NativeApp.renderVulkan()
                "opengl" -> NativeApp.renderOpenGL()
                "software" -> NativeApp.renderSoftware()
                else -> NativeApp.renderAuto()
            }
            resolved.applyTo()
            if (com.armsx2.BuildConfig.DIAGNOSTIC_BUILD) {
                android.util.Log.i("ARMSX-PAD", "effective ${ControllerMappings.diagnosticStickSettings()}")
            }
            // applyTo() pushed the per-stat OSD flags (= "Custom"); re-assert the stored OSD
            // mode on top so a Full / Min / Off choice from the menu or hotkey survives a
            // relaunch instead of snapping back to the per-stat selection every boot.
            InGameOverlay.applyStoredOsdMode()
            // Per-game screen orientation: apply THIS title's rotation now that currentGame is
            // set. requestedOrientation is an Activity property → hop to the UI thread (we're on
            // the VM launch thread here). Reverts to global on exit-to-library (see stop()).
            instance?.runOnUiThread { instance?.applyEmulationOrientation() }
            // #254: cache whether this title runs with the emulated USB keyboard so
            // dispatchKeyEvent can forward physical-keyboard keys to it. applyTo()
            // already pushed [USB1] Type + the live attach (usbSetKeyboardEnabled).
            usbKeyboardActive = resolved.usbKeyboard

            // Neutralize the NATIVE pad analog deadzone before the VM loads [Pad1].
            // A stale [Pad1]/Deadzone in an existing config (from the old, non-saving
            // deadzone slider) imposed a huge ~0.45 fake deadzone on BOTH physical and
            // on-screen sticks (they share PadDualshock2::Set). The app-side "Stick
            // Deadzone" (ControllerMappings.stickDeadzone, re-normalized in
            // shapeStickMag) is the single authority now, so keep the native radial
            // deadzone off so it can't re-deaden the already-shaped input. AxisScale
            // (1.33, helps small sticks reach full deflection) is left untouched.
            runCatching {
                NativeApp.setSetting("Pad1", "Deadzone", "float", "0")
                NativeApp.setSetting("Pad2", "Deadzone", "float", "0")
                // Local co-op: enable PS2 port 2 at BOOT (here, before runVMThread →
                // Pad::LoadConfig) when a second controller is already connected —
                // NOT by hot-plugging it mid-game, which rebuilt the live pad list and
                // crashed. Single controller → "None" (port 2 off; zero change for
                // solo play). So: connect BOTH controllers before launching the game.
                val twoPads = connectedGamepadCount() >= 2
                NativeApp.setSetting("Pad2", "Type", "string", if (twoPads) "DualShock2" else "None")
                if (twoPads) {
                    NativeApp.setSetting("Pad2", "AxisScale", "float", "1.33")
                    NativeApp.setSetting("Pad2", "ButtonDeadzone", "float", "0")
                }
                // PS2 Multitap: when enabled, arm BOTH ports as 4-slot multitaps at BOOT
                // (before runVMThread -> Pad::LoadConfig) so a game launched with 3-8
                // controllers sees them. Flag keys are off-by-one: [Pad] MultitapPort1 ->
                // physical port 0, MultitapPort2 -> port 1. Unified slots: [Pad2] = port-1
                // main, [Pad3..Pad5] = port-0 taps, [Pad6..Pad8] = port-1 taps. Force all
                // 8 slots on for a complete pair of taps; idle slots are harmless (games
                // ignore unused pads). Unconditional-when-ON so a pad joining after boot
                // still lands on a live slot; the Pad-tab toggle covers mid-session enable.
                if (ControllerMappings.multitapEnabled()) {
                    NativeApp.setSetting("Pad", "MultitapPort1", "bool", "true")
                    NativeApp.setSetting("Pad", "MultitapPort2", "bool", "true")
                    for (s in 2..8) {
                        NativeApp.setSetting("Pad$s", "Type", "string", "DualShock2")
                        NativeApp.setSetting("Pad$s", "Deadzone", "float", "0")
                        NativeApp.setSetting("Pad$s", "AxisScale", "float", "1.33")
                        NativeApp.setSetting("Pad$s", "ButtonDeadzone", "float", "0")
                    }
                }
            }

            // Frame pacing. This used to be setSetting("EmuCore/GS", "FrameLimitEnable", …) plus
            // speedhackLimitermode(), i.e. two PCSX2 stubs with empty bodies — the switch moved
            // and the emulation thread never heard about it. The PS1 core's pacing lives in
            // settings.toml's [runtime] table and reaches ArmsxSession::targetFrameRate() through
            // Ps1Pacing → NativeApp.setSpeedLimits(). Re-pushed here for the same reason the old
            // code re-asserted the limiter: a settings apply must not silently drop it.
            // Via `instance` — this block is in the companion object, so there is no
            // applicationContext in scope here. Null when no Activity is up, in which case
            // there is no running VM to re-push pacing to either.
            instance?.applicationContext?.let {
                com.armsx2.core.Ps1Pacing.push(it)
                // Same reasoning for multitap / rewind / runahead: they are live in the core
                // and a settings apply must not silently drop them either.
                com.armsx2.core.Ps1Emulation.push(it)
                com.armsx2.core.Ps1Audio.push(it)
                // And for texture dumping / replacement: the per-game folder depends on the
                // disc serial, which only becomes known once a game is running, so this push
                // is what points the core at the right pack rather than the boot-time default.
                com.armsx2.core.Ps1Textures.push(it)
            }
            // An active fast-forward latch has to survive that push, or fast-forward is
            // "forgotten" and the user has to toggle off and on again to resync.
            if (fastForwardToggleActive) {
                runCatching { NativeApp.setFastForward(true) }
            }
        }

        /**
         * Set the active game path/URI and restart the VM. Used by
         * Library card taps — the URI comes from the user's persisted
         * ROMs tree (already has read perm) so emucore's FileSystem
         * routines can open it via the content:// JNI bridge.
         *
         * `info` is the GameInfo from the library scan when available;
         * stored on MainActivityRuntime.currentGame so the in-game overlay can show
         * cover art / extension badge / pre-resolved compat stars
         * without re-querying gamedb. Pass null when launching from a
         * path that doesn't have a GameInfo (Swap/Boot Disc file picker).
         */
        fun launchGame(uri: String, info: GameInfo? = null, external: Boolean = false) {
            if (dispatchVmUi { launchGame(uri, info, external) }) return
            if (uri.isBlank()) {
                println("@@ANDROID_LAUNCH_REJECT@@ reason=blank_uri title=${info?.title ?: ""}")
                return
            }
            // ── ARMSX (PS1) ────────────────────────────────────────────────────────────────
            // The PS1 core now runs IN-PROCESS: frontend/android_jni.cpp exports a real
            // NativeApp.runVMThread(path) that boots the game and blocks until shutdown(), and
            // ARMSX2's EmulationSurface already forwards its Surface via onNativeSurfaceChanged
            // before we get here. Everything below this point is PCSX2's VM bring-up (MTGS, GS
            // settings, per-game INI) which has no PS1 equivalent, so we drive the core directly.
            run {
                val ctx: android.content.Context = instance ?: return
                if (info != null) contextGame.value = info
                currentGame.value = info
                val path = if (uri.startsWith("file://")) android.net.Uri.parse(uri).path ?: uri else uri
                println("@@ARMSX_LAUNCH_PS1@@ title=${info?.title ?: "<direct>"} path=${path.take(240)}")
                // eState drives the whole frontend (library visibility, pause overlay, music gate).
                runCatching { com.armsx2.LibraryMusic.stop(ctx) }
                // The core's SDL stream never asked for audio focus, so the system was never told
                // a game was playing. Taken here (the library track has just given it up) and
                // handed back in the finally below / on background.
                runCatching { com.armsx2.EmuAudioFocus.setForeground(true) }
                runCatching { com.armsx2.EmuAudioFocus.acquire(ctx) }
                // ★ bootPath, not `path`, is what the CORE must be given. resolveLaunchPath()
                // turns a .m3u into its first existing disc; assigning only m_szGamefile left
                // runVMThread() below still receiving the playlist, which the core cannot boot —
                // "Session launch failed kind=none". m_szGamefile is bookkeeping; this is the
                // value that actually launches.
                val bootPath = resolveLaunchPath(path)
                m_szGamefile = bootPath

                /*
                    ★ Generate settings.toml for THIS game before the core reads it.

                    The core reads one file, once, at session start. Per-game settings are a
                    Kotlin-side layer (defaults < global < per-game, resolved in
                    Ps1SettingsStore.load) and this is the point the winning merge becomes the
                    file on disk. Deliberately NOT a second file for the core to layer: that is
                    how the PS2 sibling ended up with a per-game INI invisibly shadowing a higher
                    layer, which is still its most common "this setting does nothing" report.

                    setActiveGame also keeps later writes honest — a settings edit made while this
                    game runs re-renders for this game instead of quietly reverting it to global.
                */
                runCatching {
                    com.armsx2.config.Ps1SettingsStore.setActiveGame(ctx, info?.settingsKey)
                    com.armsx2.core.Ps1Pacing.invalidate()
                }

                /*
                    Pin the custom Vulkan driver BEFORE the VM starts.

                    This used to happen only in applyRendererPrefs(), which is reached from
                    start() and startBios() — both PCSX2-era paths. The PS1 launch drives the
                    core directly and never calls it, so a driver picked in the UI was stored,
                    listed, and shown as active while NativeApp.setCustomVulkanDriver() was never
                    called even once. The app ran on the system blob every time, and the only
                    evidence was the Vulkan driverInfo matching the stock GL build string.

                    Order matters: the loader hook is read lazily when the Vulkan backend
                    initialises, which happens inside runVMThread() below.
                */
                runCatching {
                    val driverCtx = instance?.applicationContext

                    /* FIRST: if the previous launch died holding a custom driver, drop it. This
                       has to happen before resolving the selection, or we would re-arm the very
                       driver that just killed the process. */
                    if (driverCtx != null) {
                        com.armsx2.CustomDriver.consumeCrashedDriver(driverCtx)?.let { bad ->
                            /* Toast rather than the OSD: this fires at boot, possibly before any
                               frame exists, and the user needs to know WHY their driver silently
                               went back to system — otherwise the deselection looks like the app
                               forgetting their choice. */
                            instance?.runOnUiThread {
                                android.widget.Toast.makeText(
                                    driverCtx,
                                    "GPU driver \"$bad\" crashed on the last launch. " +
                                        "Reverted to the system driver.",
                                    android.widget.Toast.LENGTH_LONG,
                                ).show()
                            }
                        }
                    }

                    val pickedId = com.armsx2.config.ConfigStore
                        .resolveForGame(info?.settingsKey)
                        .customDriverId.takeIf { it.isNotBlank() }

                    customDriverId.value = pickedId

                    val picked = if (driverCtx != null && pickedId != null) {
                        com.armsx2.CustomDriver.listInstalled(driverCtx)
                            .firstOrNull { it.id == pickedId }
                    } else {
                        null
                    }

                    if (driverCtx != null) {
                        com.armsx2.CustomDriver.applyToNative(driverCtx, picked)
                    }
                }
                var runGeneration = 0L
                val launchNow = synchronized(vmLifecycleLock) {
                    if (vmStopInProgress || vmRunLoopActive || eState.value != EmuState.STOPPED ||
                        kr.co.iefriends.pcsx2.NativeApp.hasActiveVM()
                    ) {
                        vmRestartAfterStop = true
                        // Park THIS request so the relaunch boots the game the user just
                        // picked, not whatever game the dying VM thread's closure captured.
                        vmNextLaunch = DeferredLaunch(uri, info, external)
                        false
                    } else {
                        vmRunLoopActive = true
                        vmRunGeneration++
                        runGeneration = vmRunGeneration
                        // An actual boot supersedes any parked switch.
                        vmNextLaunch = null
                        true
                    }
                }
                if (!launchNow) {
                    stop(restartAfterStop = true)
                    // restart() arms this for the same racy gates; a deferred game switch
                    // deserves the same safety net when every other relauncher loses.
                    armRestartWatchdog()
                    return
                }
                // The PS1 path returns before the legacy launch code. Record the origin HERE,
                // only for an accepted session, so Close can return external launches to their caller.
                launchedExternally = external
                // Restore the saved OSD on this PS1 path, which bypasses applyRendererPrefs().
                InGameOverlay.applyStoredOsdMode()
                // Claim gameplay orientation independently of the launcher preference.
                emulationOwnsOrientation = true
                instance?.applyEmulationOrientation()
                // The PS1 path returns before the legacy launch code below.
                // Arm the saved preference here, once an actual boot is accepted.
                pendingAutoLoadOnBoot = pendingSlotLoadOnBoot == null &&
                    prefs.getBoolean("autoLoadOnBoot", false)
                eState.value = EmuState.RUNNING
                scheduleVmRunningCallback()
                Thread({
                    try {
                        // The core reads BIOS + resources from disk during boot; make sure the
                        // background prepare has finished before handing it a path.
                        check(awaitAssetsReady()) { "Startup preparation is still running. Please try the game again." }
                        // The engine reads settings.toml at boot, so wrong-disc cheats must be off by now.
                        if (runCatching { com.armsx2.cheats.Ps1Cheats.disarmOtherDiscCheats(ctx,
                                com.armsx2.config.Ps1SettingsStore.activeGameKey) }.getOrDefault(false)) {
                            instance?.runOnUiThread {
                                android.widget.Toast.makeText(ctx, com.armsx2.i18n.I18n.get("cheats.otherDisc.disabled"),
                                    android.widget.Toast.LENGTH_LONG).show()
                            }
                        }
                        runVmThreadChecked(bootPath, "game")
                    } catch (t: Throwable) {
                        println("@@ARMSX_VM_ERROR@@ ${t.message}")
                        instance?.runOnUiThread {
                            android.widget.Toast.makeText(ctx, t.message ?: "Unable to start the game.",
                                android.widget.Toast.LENGTH_LONG).show()
                        }
                    } finally {
                        // runVMThread blocks for the whole session; when it returns the game ended.
                        vmUiHandler.post {
                            if (vmRunGeneration != runGeneration) return@post
                            eState.value = EmuState.STOPPED
                            // ★ A pending restart is honoured HERE, and only here.
                            //
                            // restart() routes through stop(restartAfterStop = true), and that
                            // function's completion block — the one that calls start() — is gated on
                            // `!vmRunLoopActive && (eState == STOPPED || !hasActiveVM())`. On this
                            // core shutdown() RETURNS WHILE THE VM IS STILL UNWINDING, so the gate
                            // reads `active=true state=RUNNING` and the whole block is skipped:
                            // start() is never called and vmRestartAfterStop is left set. The user
                            // tapped "Apply & Restart" in the pause menu's Renderer pane and landed
                            // in the LIBRARY instead of a rebooted game — with the upscale they had
                            // just picked never applied, because it is read at session start.
                            //
                            // This thread's exit is the only point that reliably knows the session
                            // is over, so the relaunch belongs on it. vmRunLoopActive guards against
                            // a double boot: start() sets it before its own runVMThread, so if that
                            // path did win the race the relaunch is left to it. vmStopInProgress is
                            // cleared for the same reason it was stranded — the stop it was latched
                            // for has now definitively finished.
                            val (relaunch, next) = synchronized(vmLifecycleLock) {
                                vmRunLoopActive = false
                                val pending = vmRestartAfterStop
                                if (pending) vmRestartAfterStop = false
                                vmStopInProgress = false
                                val parked = if (pending) vmNextLaunch else null
                                if (pending) vmNextLaunch = null
                                Pair(pending, parked)
                            }
                            val destination = SessionExitPolicy.destination(quitAfterStop, relaunch)
                            if (destination == SessionExitPolicy.Destination.Restart) {
                                // Straight back into the same disc — or into the game the user
                                // picked while this one was still dying, if a switch was parked.
                                // Audio focus is kept rather than released and re-acquired —
                                // this is one session handing over to the next, not a return to
                                // the library.
                                if (next != null) launchGame(next.uri, next.info, next.external)
                                else launchGame(uri, info, external)
                            } else {
                                onReturnedToLibrary()
                                // Back to the library: settings.toml goes back to being the plain
                                // global render, so the next thing to read it (or to save into it)
                                // isn't looking at the last game's overrides.
                                runCatching {
                                    com.armsx2.config.Ps1SettingsStore.setActiveGame(ctx, null)
                                    com.armsx2.core.Ps1Pacing.invalidate()
                                }
                                runCatching { com.armsx2.EmuAudioFocus.release(ctx) }
                                if (destination == SessionExitPolicy.Destination.ExitApp) finishToLauncherIfRequested()
                                else runCatching { com.armsx2.LibraryMusic.start(ctx) }
                            }
                        }
                    }
                }, "armsx-vm").start()
                return
            }
            @Suppress("UNREACHABLE_CODE")
            // Remember the game for a post-exit re-launch from the Save Manager (#374).
            if (info != null) contextGame.value = info
            println(
                "@@ANDROID_LAUNCH_GAME@@ title=${info?.title ?: "<direct>"} " +
                    "uri=${uri.take(240)} state=${eState.value} runLoop=$vmRunLoopActive " +
                    "stopping=$vmStopInProgress nativeReady=${nativeReady.value}"
            )
            // Refresh the ANGLE EGL env before the GS thread opens the GL context, so a
            // just-changed AndroidUseAngleOpenGL / renderer choice takes effect on this boot.
            instance?.applicationContext?.let { applyAngleEnv(it) }
            // Native GS/settings calls in start()→applyRendererPrefs null-deref if the
            // base settings layer isn't installed yet (initialize() not finished). On a
            // cold first launch — reliably on Samsung DeX — a fast game tap races init
            // and crashes with no error. Defer until nativeReady; the LaunchedEffect
            // watching pendingLaunch fires it once init completes.
            if (!nativeReady.value) {
                println("@@ANDROID_LAUNCH_DEFER@@ nativeReady=false — queuing '${info?.title ?: uri.take(80)}'")
                pendingLaunch.value = uri to info
                return
            }
            currentGame.value = info
            launchedExternally = external
            // Arm a one-shot auto-load of the autosave state for this boot (fired by
            // onVmRunning once the game's CRC is set). Set here — not in start() — so
            // a manual Reset Game (which re-enters start() directly) doesn't re-load.
            pendingAutoLoadOnBoot = prefs.getBoolean("autoLoadOnBoot", false)
            m_szGamefile = resolveLaunchPath(uri)
            synchronized(vmLifecycleLock) {
                if (eState.value != EmuState.STOPPED || vmStopInProgress || vmRunLoopActive) {
                    vmRestartAfterStop = true
                }
            }
            if (eState.value == EmuState.STOPPED && !vmStopInProgress && !vmRunLoopActive)
                start()
            else
                stop(restartAfterStop = true)
        }

        private fun launchPendingExternalGameIfReady() {
            if (!setupComplete.value || !nativeReady.value) return
            // A deferred library launch (nativeReady-gated) fires first, keeping its
            // GameInfo so per-game settings / title still apply.
            pendingLaunch.value?.let { (u, i) ->
                pendingLaunch.value = null
                launchGame(u, i)
                return
            }
            val queued = pendingExternalLaunch.value
            if (queued.isNullOrEmpty()) return
            pendingExternalLaunch.value = null
            // Launching from a frontend (Cocoon/Daijisho/ES-DE) used to pass a null GameInfo,
            // so settingsKey was null and launchGame resolved GLOBAL settings — per-game
            // settings, per-game memory cards and per-game orientation all silently ignored,
            // while the same title launched from our own library applied them correctly.
            // Build a GameInfo for the incoming URI so the external path keys off the same
            // settingsKey the library path does (serial for discs, filename stem otherwise).
            // Identifying it reads the disc (a few sectors, through the frontend's grant for a
            // content URI), so that happens off the main thread and the launch comes back to it.
            Thread({
                // A frontend's Storage Access Framework address is built on the frontend's folder
                // grant, which this app does not hold, so it is refused here even for a file inside
                // one of our own game folders. Switch to our own address for the same document
                // first; identifying the disc and launching it both need to be able to open it.
                val reachable = instance?.applicationContext?.let { context ->
                    runCatching { com.armsx2.core.Ps1SafAccess.ownAddress(context, queued) }.getOrDefault(queued)
                } ?: queued
                val info = externalGameInfo(reachable)
                android.os.Handler(android.os.Looper.getMainLooper()).post {
                    launchGame(reachable, info, external = true)
                }
            }, "armsx-external-launch").start()
        }

        /**
         * The [GameInfo] for a URI arriving from outside the app (ES-DE, Daijisho, Beacon and the
         * like), as ARMSX3 builds it.
         *
         * The library's entry when it has the same file, or the same disc under another address:
         * a frontend hands over its own form of a path, and the library's entry carries the
         * serial, title, cover and memory-card identity a launch from the library would have.
         * Otherwise the serial comes off the disc itself, read the way the library scan reads it
         * ([com.armsx2.core.Ps1Covers]). This used to ask NativeApp.getGameSerialFromFd, which
         * PSX Lab does not implement, so every frontend launch came up with no serial: per-game
         * settings keyed by the file name, no cover, and Discord with nothing to show. With no
         * serial (ELF, homebrew) settingsKey still falls back to the filename stem, as in #253.
         *
         * Blocking: reads the disc. Call off the main thread.
         */
        private fun externalGameInfo(uriString: String): GameInfo? = runCatching {
            val uri = uriString.toUri()
            val name = uri.lastPathSegment?.substringAfterLast('/')?.substringAfterLast(':').orEmpty()
            val stem = name.substringBeforeLast('.').ifBlank { name }
            val ctx = instance?.applicationContext
            val library = ctx?.let {
                runCatching { com.armsx2.data.library.GameLibraryRepository(it).loadCached().games }.getOrNull()
            }.orEmpty()
            libraryGameAt(library, uri)?.let {
                android.util.Log.i("ARMSX-Launch", "external launch: '$name' is the library's '${it.title}'")
                return@runCatching it
            }
            val path = if (uri.scheme == null || uri.scheme == "file") uri.path?.takeIf { it.isNotBlank() } else null
            val probe = when {
                path != null -> runCatching { com.armsx2.core.Ps1Covers.probeForPath(path) }.getOrNull()
                uri.scheme == "content" && ctx != null ->
                    runCatching { com.armsx2.core.Ps1Covers.probeForDocument(ctx, uriString) }.getOrNull()
                else -> null
            }
            val serial = probe?.serial?.takeIf { it.isNotBlank() }
            // The same disc the library scanned under another address. A playlist entry carries
            // its first disc's serial, so a single disc is preferred when both match.
            serial?.let { s ->
                val matches = library.filter { it.serial.equals(s, ignoreCase = true) }
                (matches.firstOrNull { it.extension != "M3U" } ?: matches.firstOrNull())?.let {
                    android.util.Log.i("ARMSX-Launch", "external launch: '$name' is $s, the library's '${it.title}'")
                    return@runCatching it
                }
            }
            android.util.Log.i("ARMSX-Launch", "external launch: '$name' is ${serial ?: "a disc with no serial"}")
            val (fileTitle, fileSerial) = com.armsx2.FilenameParser.parse(name)
            GameInfo(
                uri = uri,
                title = fileTitle.ifBlank { stem },
                serial = serial ?: fileSerial,
                extension = name.substringAfterLast('.', "").uppercase(),
            )
        }.getOrNull()

        /** The library entry for the very file [uri] names: the same URI, the same file path
         *  (symlinks such as /sdcard resolved), or the same document under another grant. */
        private fun libraryGameAt(library: List<GameInfo>, uri: Uri): GameInfo? {
            library.firstOrNull { it.uri == uri }?.let { return it }
            if (uri.scheme == null || uri.scheme == "file") {
                val wanted = uri.path?.let { p -> runCatching { java.io.File(p).canonicalPath }.getOrDefault(p) }
                    ?: return null
                return library.firstOrNull { game ->
                    game.uri.scheme == "file" && game.uri.path?.let { p ->
                        runCatching { java.io.File(p).canonicalPath }.getOrDefault(p)
                    } == wanted
                }
            }
            fun documentKey(u: Uri): String? = runCatching {
                u.authority + "\u0000" + android.provider.DocumentsContract.getDocumentId(u)
            }.getOrNull()
            val wanted = documentKey(uri) ?: return null
            return library.firstOrNull { it.uri.scheme == "content" && documentKey(it.uri) == wanted }
        }

        /**
         * Boot to BIOS (no game disc). Unlike `start()` this does NOT
         * hide the toolbar — the BIOS action in the library wants the
         * library/toolbar to remain visible so the user can pick a game
         * once BIOS finishes booting.
         */
        fun startBios() {
            if (dispatchVmUi { startBios() }) return
            var runGeneration = 0L
            pendingAutoLoadOnBoot = false
            pendingSlotLoadOnBoot = null
            currentGame.value = null
            m_szGamefile = ""
            // ARMSX (PS1): boot the BIOS in the SDL runtime (see launchGame for why).
            run {
                val ctx: android.content.Context = instance ?: return
                runCatching { com.armsx2.LibraryMusic.stop(ctx) }
                // The core's SDL stream never asked for audio focus, so the system was never told
                // a game was playing. Taken here (the library track has just given it up) and
                // handed back in the finally below / on background.
                runCatching { com.armsx2.EmuAudioFocus.setForeground(true) }
                runCatching { com.armsx2.EmuAudioFocus.acquire(ctx) }
                val launchNow = synchronized(vmLifecycleLock) {
                    if (vmStopInProgress || vmRunLoopActive || eState.value != EmuState.STOPPED ||
                        kr.co.iefriends.pcsx2.NativeApp.hasActiveVM()
                    ) {
                        vmRestartAfterStop = true
                        false
                    } else {
                        vmRunLoopActive = true
                        vmRunGeneration++
                        runGeneration = vmRunGeneration
                        true
                    }
                }
                if (!launchNow) {
                    stop(restartAfterStop = true)
                    return
                }
                launchedExternally = false
                eState.value = EmuState.RUNNING
                scheduleVmRunningCallback()
                Thread({
                    try {
                        // The core reads BIOS + resources from disk during boot; make sure the
                        // background prepare has finished before handing it a path.
                        awaitAssetsReady()
                        // BIOS-only boot uses the global model choice, never the last game's layer.
                        com.armsx2.config.Ps1SettingsStore.setActiveGame(ctx, null)
                        com.armsx2.core.Ps1Pacing.invalidate()
                        runVmThreadChecked("", "BIOS")
                    } catch (t: Throwable) {
                        println("@@ARMSX_VM_ERROR@@ ${t.message}")
                    } finally {
                        vmUiHandler.post {
                            if (vmRunGeneration != runGeneration) return@post
                            eState.value = EmuState.STOPPED
                            val (restartNow, nextGame) = synchronized(vmLifecycleLock) {
                                vmRunLoopActive = false
                                vmStopInProgress = false
                                if (vmRestartAfterStop) {
                                    vmRestartAfterStop = false
                                    val parked = vmNextLaunch
                                    vmNextLaunch = null
                                    Pair(true, parked)
                                } else {
                                    Pair(false, null)
                                }
                            }
                            val destination = SessionExitPolicy.destination(quitAfterStop, restartNow)
                            if (destination == SessionExitPolicy.Destination.Restart) {
                                // A game launched while the BIOS session was dying wins over
                                // rebooting the BIOS — dropping it stranded the user's tap.
                                if (nextGame != null) launchGame(nextGame.uri, nextGame.info, nextGame.external)
                                else startBios()
                            } else {
                                onReturnedToLibrary()
                                runCatching { com.armsx2.EmuAudioFocus.release(ctx) }
                                if (destination == SessionExitPolicy.Destination.ExitApp) finishToLauncherIfRequested()
                                else runCatching { com.armsx2.LibraryMusic.start(ctx) }
                            }
                        }
                    }
                }, "armsx-vm-bios").start()
                return
            }
            @Suppress("UNREACHABLE_CODE")
            val shouldStart = synchronized(vmLifecycleLock) {
                if (vmStopInProgress || vmRunLoopActive || eState.value != EmuState.STOPPED) {
                    vmRestartAfterStop = true
                    false
                } else {
                    vmRunLoopActive = true
                    vmRunGeneration++
                    runGeneration = vmRunGeneration
                    true
                }
            }
            if (!shouldStart) {
                stop(restartAfterStop = true)
                return
            }
            invoke {
                try {
                    eState.value = EmuState.RUNNING
                    println("@@ANDROID_START_VM@@ kind=bios path=<empty>")
                    com.armsx2.input.PadRouter.reset()
                    // Fresh session: drop any pad bit / stick deflection left over from the
                    // last game, and re-sync the app-side change-tracking shadows.
                    instance?.resetPadState()
                    // The BIOS is emulation too: claim the renderer rotation tier so it honours the
                    // Renderer page (global, since there is no game) instead of the launcher's.
                    emulationOwnsOrientation = true
                    applyRendererPrefs()
                    runVmThreadChecked(m_szGamefile, "BIOS")
                } finally {
                    vmUiHandler.post {
                        if (vmRunGeneration != runGeneration) return@post
                        eState.value = EmuState.STOPPED
                        instance?.resetPadState()
                        val restartNow = synchronized(vmLifecycleLock) {
                            vmRunLoopActive = false
                            vmStopInProgress = false
                            vmRestartAfterStop.also { vmRestartAfterStop = false }
                        }
                        if (restartNow) {
                            start()
                        } else {
                            onReturnedToLibrary()
                        }
                    }
                }
            }
        }

        // pause/resume run on a dedicated serialized executor, NOT the UI
        // thread. The native side queues the real pause/resume onto the CPU
        // thread, so a fast open→close still lands in the right order without
        // making the Android UI wait for MTVU/MTGS to park.
        // eState is updated by Host::OnVMPaused/Resumed → vmSetPaused, so the
        // UI never claims PAUSED before the VM actually parked.
        private val vmControl = Executors.newSingleThreadExecutor { r ->
            Thread(r, "VMControl")
        }
        private val vmStopControl = Executors.newSingleThreadExecutor { r ->
            Thread(r, "VMStop")
        }

        /**
         * Reflect the VM's real paused state into the front-end.
         *
         * ★ In the PS1 port NOTHING ever calls [NativeApp.vmSetPaused]. That callback was PCSX2's
         * Host::OnVMPaused/OnVMResumed, and it is the ONLY thing that ever moved eState to PAUSED —
         * the ARMSX1 core (frontend/main.cpp) has no equivalent host hook. So eState sat on RUNNING
         * forever, and every backstop keyed on `eState == PAUSED` (the stuck-resume retry in
         * WindowImpl, TouchControls.exitEditMode's resume, PlayTime session accounting) was dead
         * code. The JNI pause itself is synchronous request-parking — psxe_host_set_paused() cannot
         * fail and the emulation loop drains it on its very next frame — so the front-end can
         * simply record the state itself.
         *
         * Always posted to the main looper: this runs on the VMControl executor, and
         * NativeApp.vmSetPaused did the same for the same reason.
         */
        private fun reflectVmPaused(paused: Boolean) {
            println("@@ARMSX_PAUSE@@ jni=${if (paused) "pause" else "resume"} eState=${eState.value} stopping=$vmStopInProgress")
            val apply = Runnable {
                if (vmStopInProgress) return@Runnable
                if (eState.value == EmuState.STOPPED) return@Runnable
                eState.value = if (paused) EmuState.PAUSED else EmuState.RUNNING
                com.armsx2.ui.GameOsd.setPaused(paused)
            }
            instance?.runOnUiThread(apply) ?: apply.run()
        }

        fun pause() {
            if (vmStopInProgress)
                return
            vmControl.execute {
                if (!vmStopInProgress) {
                    NativeApp.pause()
                    reflectVmPaused(true)
                }
            }
        }

        fun pauseForOverlay() {
            if (vmStopInProgress)
                return
            // Routed through vmControl exactly like resume(), NOT inline. The comment above the
            // executor claims pause and resume are serialised against each other; while this
            // bypassed it they were enqueued from two different Java threads, so a pause raised
            // while a resume was still in flight could be evaluated first and swallowed (native
            // pause() only acts when the VM is exactly Running, and never retries) — which leaves
            // the VM RUNNING in the background after the app is gone.
            vmControl.execute {
                if (vmStopInProgress)
                    return@execute
                pauseForOverlayOnVmThread()
            }
        }

        private fun pauseForOverlayOnVmThread() {
            // ★ Keep the audio device OPEN across an overlay pause. Otherwise SPU2::SetOutputPaused
            // pauses the Oboe stream, Android reclaims an idle low-latency stream after a few
            // seconds (#333), and then the RESUME has to Close/Open/Start it again — inline on the
            // CPU thread, inside the resume task, AHEAD of Host::OnVMResumed(). That is why coming
            // back from another app can sit "stuck on pause" for seconds before the game moves.
            // Suppressed, the stream underruns to silence instead: nothing to reclaim, nothing to
            // rebuild. native-lib.cpp has always documented pauseForOverlay as the caller that sets
            // this — it simply never called it.
            runCatching { NativeApp.setOutputPauseSuppressed(true) }
            NativeApp.pause()
            reflectVmPaused(true)
        }

        fun resume() {
            if (vmStopInProgress)
                return
            vmControl.execute {
                if (!vmStopInProgress) {
                    NativeApp.resume()
                    // Cleared only after the resume lands, so a later non-overlay pause (VM stop,
                    // shutdown) still releases the device normally.
                    runCatching { NativeApp.setOutputPauseSuppressed(false) }
                    reflectVmPaused(false)
                }
            }
        }

        fun stop(saveAutosave: Boolean = false, restartAfterStop: Boolean = false) {
            if (dispatchVmUi { stop(saveAutosave, restartAfterStop) }) return
            vmRunningCallbackGeneration++
            pendingAutoLoadOnBoot = false
            // Drop any latched fast-forward / slow-down toggle; the next game boots
            // at normal speed. Same for the gyro hotkey latch — a game left with gyro
            // toggled off must not silently start the next one with gyro dead.
            fastForwardToggleActive = false
            slowDownToggleActive = false
            instance?.let { activity ->
                activity.runOnUiThread {
                    activity.controllerHolds.cancel(ControllerHoldTracker.Action.GYRO)
                    gyroActive.value = true
                }
            } ?: run { gyroActive.value = true }
            // ...and tell the CORE, not just the latch. Otherwise the session that boots next
            // inherits ArmsxSession::fast_forward_enabled_ from the one that just closed.
            runCatching { NativeApp.setFastForward(false) }
            com.armsx2.ui.GameOsd.reset()
            val nativeActive = runCatching { NativeApp.hasActiveVM() }.getOrDefault(false)
            var stopGeneration = 0L
            var stopToken = 0L
            val shouldStop = synchronized(vmLifecycleLock) {
                stopGeneration = vmRunGeneration
                stopToken = vmNativeRunToken
                if (restartAfterStop)
                    vmRestartAfterStop = true
                else
                    vmRestartAfterStop = false

                if (vmStopInProgress) {
                    nativeActive
                } else if (eState.value == EmuState.STOPPED && !vmRunLoopActive && !nativeActive) {
                    false
                } else {
                    vmStopInProgress = true
                    true
                }
            }
            if (!shouldStop) {
                // A second Close can arrive after native shutdown starts but BEFORE the
                // run loop's finally. Leave the quit request latched until that completion.
                if (!SessionExitPolicy.fullyStopped(vmRunLoopActive, vmStopInProgress, nativeActive)) return
                // Nothing left to stop (the VM self-terminated). Still reconcile the library
                // state — this early return also used to leak a stale per-game rotation.
                onReturnedToLibrary()
                finishToLauncherIfRequested()
                return
            }

            WindowImpl.overlayVisible.value = false
            WindowImpl.showLibrary.value = false
            // Auto-save-on-exit: any normal close (not a reset/restart) writes the
            // autosave state when the user has the toggle on, so the next boot can
            // auto-load it. An explicit Save-and-Exit still forces it via saveAutosave.
            val doAutosave = saveAutosave ||
                (!restartAfterStop &&
                    runCatching { prefs.getBoolean("autoSaveOnExit", false) }.getOrDefault(false))
            vmStopControl.execute {
                println("@@ANDROID_STOP_JAVA@@ begin saveAutosave=$doAutosave forced=$saveAutosave restart=$restartAfterStop")
                synchronized(vmLifecycleLock) {
                    if (vmRunGeneration == stopGeneration && vmNativeRunToken == stopToken && stopToken != 0L) {
                        if (doAutosave) {
                            val saved = runCatching { NativeApp.saveAutosaveState() }.getOrDefault(false)
                            println("@@ANDROID_AUTOSAVE@@ exit saved=$saved")
                            if (!saved) reportAutoStateFailure(loading = false)
                        }
                        NativeApp.shutdownVMRun(stopToken)
                    }
                }
                println("@@ANDROID_STOP_JAVA@@ shutdown_return active=${NativeApp.hasActiveVM()} runLoop=$vmRunLoopActive state=${eState.value}")
                vmUiHandler.post { synchronized(vmLifecycleLock) {
                    if (vmRunGeneration != stopGeneration || vmRunLoopActive ||
                        (eState.value != EmuState.STOPPED && NativeApp.hasActiveVM())) return@synchronized
                    eState.value = EmuState.STOPPED
                    val restartNow = run {
                        vmStopInProgress = false
                        if (vmRestartAfterStop) {
                            vmRestartAfterStop = false
                            true
                        } else {
                            false
                        }
                    }
                    if (restartNow) {
                        start()
                    } else {
                        WindowImpl.toolbarVisible.value = true
                        WindowImpl.showLibrary.value = false
                        WindowImpl.overlayVisible.value = false
                        // Clear the current-game pointer (so Settings reverts to Global scope) and
                        // hand rotation back to the launcher. Shared with the other terminal paths.
                        onReturnedToLibrary()
                        finishToLauncherIfRequested()
                    }
                } }
            }
        }

        /** Full stop + relaunch of the VM. Use this ONLY when a setting genuinely needs the
         *  machine rebuilt (RA hardcore, texture manager). For the in-game "Restart" action
         *  use [resetGame] — see the note there. */
        fun restart() {
            if (dispatchVmUi { restart() }) return
            synchronized(vmLifecycleLock) {
                vmRestartAfterStop = true
            }
            if (eState.value == EmuState.STOPPED && !vmStopInProgress && !vmRunLoopActive)
                start()
            else {
                stop(restartAfterStop = true)
                armRestartWatchdog()
            }
        }

        /**
         * Guarantees the relaunch half of [restart] actually happens.
         *
         * The relaunch is supposed to be honoured by whichever teardown path completes — either
         * stop()'s completion block or the VM thread's own exit. Both are conditional, they race,
         * and on this core `NativeApp.shutdown()` RETURNS WHILE THE VM IS STILL UNWINDING, so
         * stop()'s gate reads `active=true runLoop=false state=RUNNING` and skips itself entirely.
         * When the thread-exit path also misses, `vmRestartAfterStop` is left set, nobody calls
         * start(), and the user lands in the LIBRARY — reported repeatedly, and the reason
         * "Apply & Restart" silently discarded the setting it was applying.
         *
         * Rather than add a third conditional to that race, this polls for the one fact that
         * actually matters — the VM is really gone — and relaunches if nothing else did. It is a
         * no-op when a normal path already consumed the flag, because that path clears it under
         * `vmLifecycleLock` first.
         */
        private fun armRestartWatchdog() {
            val handler = android.os.Handler(android.os.Looper.getMainLooper())
            val runGeneration = vmRunGeneration
            var attempts = 0
            handler.postDelayed(object : Runnable {
                override fun run() {
                    val stillPending = synchronized(vmLifecycleLock) {
                        vmRunGeneration == runGeneration && vmRestartAfterStop
                    }
                    if (!stillPending) return                       // someone else relaunched it
                    val vmGone = !vmRunLoopActive &&
                        runCatching { !NativeApp.hasActiveVM() }.getOrDefault(true)
                    if (vmGone) {
                        val claim = synchronized(vmLifecycleLock) {
                            if (vmRunGeneration != runGeneration || vmRunLoopActive || NativeApp.hasActiveVM())
                                return@synchronized false
                            val pending = vmRestartAfterStop
                            vmRestartAfterStop = false
                            vmStopInProgress = false
                            pending
                        }
                        if (claim) start()
                        return
                    }
                    // ~6s of headroom: a slow SD-card teardown takes a second or two, and giving
                    // up quietly is better than relaunching on top of a VM that is still alive.
                    if (++attempts < 24) handler.postDelayed(this, 250)
                }
            }, 250)
        }

        /**
         * Reset the running machine IN PLACE — the in-game menu's "Restart".
         *
         * This used to call [restart], which tears the VM down and relaunches it. On this port
         * that teardown lands the user back in the library instead of a freshly booted game,
         * which is the reported "restart just kicks me back to the library". Nothing about
         * restarting a game needs the VM rebuilt: the core already has a reset request
         * (`psxe_host_request_reset` → `deferred_reset_`, drained on the emulation thread), and
         * `NativeApp.resetGame()` is a real `native` that reaches it — it simply had ZERO
         * callers, the same failure shape as the pad, save-state, fast-forward and aspect bugs.
         *
         * Falls back to a full relaunch when there is no live VM to reset.
         */
        fun resetGame() {
            // The in-place core reset (NativeApp.resetGame -> session_.reset) is broken twice
            // over on device. First, nothing dismissed the pause menu — resume() only unpauses
            // the VM — so the machine rebooted invisibly BEHIND the still-open menu and the
            // button read as dead. Second, and worse: after the in-place reset the CD drive
            // often never reads again ("CD 0 sec" on the OSD), so the BIOS waits on the Sony
            // splash forever — the reported "restart freezes on boot". The full stop+relaunch
            // re-opens the disc image every time, closes the overlay on the way (stop()), and
            // armRestartWatchdog guarantees the relaunch half actually happens. Until the
            // core's reset path re-mounts the disc, restart means relaunch.
            restart()
        }

        /** Open a file picker to swap the mounted disc WITHOUT rebooting the VM.
         *  The picked URI is handed to NativeApp.changeDisc (see swapDiscAction),
         *  which parks the CPU thread and cycles the CDVD tray so the running game
         *  detects the new disc — needed for multi-disc titles and cheat discs
         *  (CodeBreaker/GameShark) that hand off to a game disc. Bridges Compose
         *  (the in-game menu) to the Activity-scoped ActivityResult launcher; the
         *  picker + native swap were intact but had no trigger after the monorepo
         *  UI migration, so Swap Disc silently did nothing. */
        /** Set when Swap Disc is pressed on a playlist game; the menu shows its disc list. */
        val discPickerOpen = androidx.compose.runtime.mutableStateOf(false)
        val discPickerSelection = androidx.compose.runtime.mutableStateOf(0)

        /** Open the current game's list, without changing the master switch or selected codes. */
        fun openCheatsForRunningGame() {
            if (vmStopInProgress || currentGame.value == null ||
                eState.value !in setOf(EmuState.RUNNING, EmuState.PAUSED) || !NativeApp.hasActiveVM()) return
            // The menu normally pauses first. A direct shortcut must take the same pause edge
            // before drawing its manager; Back already resumes through dismissInGameScreen().
            pauseForOverlay()
            WindowImpl.openInGameScreen(com.armsx2.ui.InGameScreen.Patches)
        }

        fun promptSwapDisc() {
            if (vmStopInProgress || discSwapInProgress.value || !NativeApp.hasActiveVM()) return
            val activity = instance ?: return
            val token = synchronized(discSessionLock) { discSessionToken } ?: return
            val run = synchronized(vmLifecycleLock) { vmNativeRunToken }
            if (run == 0L) return
            if (!WindowImpl.overlayVisible.value) InGameOverlay.open()
            val source = currentDiscPath.value
            discSwapInProgress.value = true
            discPickerOpen.value = true
            kotlin.concurrent.thread(name = "armsx-disc-list") {
                val metadata = runCatching {
                    val wire = NativeApp.getSwanEmbeddedDiscs(run).orEmpty()
                    check(wire != "!") { "Mounted disc query failed" }
                    if (wire.isEmpty()) null else checkNotNull(
                        com.armsx2.core.Ps1EmbeddedDiscs.parse(wire, source, run))
                }
                activity.runOnUiThread {
                    if (synchronized(discSessionLock) { discSessionToken !== token } || vmStopInProgress) return@runOnUiThread
                    discSwapInProgress.value = false
                    if (metadata.isFailure) {
                        discPickerOpen.value = false
                        android.widget.Toast.makeText(activity, "Unable to read the mounted disc list. Try again.",
                            android.widget.Toast.LENGTH_LONG).show()
                        return@runOnUiThread
                    }
                    val mounted = metadata.getOrNull()
                    embeddedDiscs.value = mounted?.discs.orEmpty()
                    embeddedCurrentIndex.value = mounted?.currentIndex ?: -1
                    showDiscChoicesOrBrowser()
                }
            }
        }

        private fun showDiscChoicesOrBrowser() {
            // A multi-disc game knows its own discs — sending the player to a file browser to
            // find disc 2 of the game they are already playing is the wrong question to ask.
            if (playlistDiscs().size > 1) {
                discPickerSelection.value = playlistDiscs().indexOfFirst(::isCurrentDisc)
                    .coerceAtLeast(0)
                discPickerOpen.value = true

                return
            }

            browseSwapDisc()
        }

        fun browseSwapDisc() {
            if (discSwapInProgress.value || vmStopInProgress || !NativeApp.hasActiveVM()) return
            val activity = instance ?: return
            discPickerOpen.value = false
            val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "*/*"
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            runCatching { activity.swapDiscAction.launch(intent) }
        }

        /** ANGLE (GLES-on-Vulkan) for the OpenGL renderer. Ported from sashkinbro/EmuCoreX:
         *  when the AndroidUseAngleOpenGL setting is on AND the renderer is OpenGL, point the
         *  ARMSX2_ANGLE_EGL_LIBRARY / _GLES_LIBRARY env vars at the bundled ANGLE .so in the
         *  native-lib dir; GLContextEGL::LoadEGL (native) then loads ANGLE's EGL instead of the
         *  system GLES driver — useful where the native GLES stack is broken (e.g. some MediaTek
         *  Mali). Cleared otherwise. Env vars are read by native getenv in this same process, so
         *  this Kotlin call is the whole hook. MUST run before the GS thread opens the GL context,
         *  so it's invoked at emucore init and before each game launch. Renderer restart applies a
         *  live toggle (like the GPU-profile override). Uses the GLOBAL settings; per-game renderer
         *  overrides are out of scope for v1. */
        fun applyAngleEnv(context: Context) {
            val settings = runCatching { com.armsx2.config.ConfigStore.loadGlobal() }.getOrNull()
            val eligible = settings?.useAngleOpenGL == true && settings.renderer == "opengl"
            val libDir = context.applicationInfo.nativeLibraryDir
            val egl = File(libDir, "libEGL_angle.so")
            val gles = File(libDir, "libGLESv2_angle.so")
            // gsBackThread rides on every line: GV7's back thread is the OTHER ANGLE suspect
            // (ANGLE binds an EGL context to a single thread far more strictly than the native
            // GLES drivers do), so the log has to say whether it was engaged.
            val ctx = "renderer=${settings?.renderer} useAngle=${settings?.useAngleOpenGL} gsBackThread=${settings?.gsBackThreadMode}"
            try {
                if (eligible && egl.exists() && gles.exists()) {
                    android.system.Os.setenv("ARMSX2_ANGLE_EGL_LIBRARY", egl.absolutePath, true)
                    android.system.Os.setenv("ARMSX2_ANGLE_GLES_LIBRARY", gles.absolutePath, true)
                    android.util.Log.i("ARMSX2", "ANGLE OpenGL enabled: ${egl.absolutePath}")
                    angleEmit("enabled $ctx egl=${egl.absolutePath}")
                } else {
                    runCatching { android.system.Os.unsetenv("ARMSX2_ANGLE_EGL_LIBRARY") }
                    runCatching { android.system.Os.unsetenv("ARMSX2_ANGLE_GLES_LIBRARY") }
                    // Distinguish "user never picked ANGLE" from "user picked ANGLE but the
                    // bundled .so isn't in the APK". The latter silently fell back to the system
                    // GLES driver, which reads to the user as "ANGLE is broken" — that silence
                    // is exactly why the 2.6.3 ANGLE report couldn't be diagnosed from a log.
                    if (eligible) {
                        android.util.Log.e("ARMSX2", "ANGLE selected but libs missing in $libDir")
                        angleEmit("MISSING_LIBS $ctx dir=$libDir egl=${egl.exists()} gles=${gles.exists()} -> fell back to system GLES")
                    } else {
                        angleEmit("off $ctx")
                    }
                }
            } catch (e: Exception) {
                android.util.Log.e("ARMSX2", "applyAngleEnv failed: ${e.message}")
                angleEmit("error $ctx ${e.javaClass.simpleName}: ${e.message}")
            }
        }

        /** Mirrors the @@JOYCON@@ diagnostic: logcat AND emulog, so a tester's emulog file
         *  alone answers "did ANGLE actually load?" without needing a live adb logcat. */
        private fun angleEmit(msg: String) {
            android.util.Log.i("ARMSX2", "@@ANGLE@@ $msg")
            runCatching { NativeApp.emulog("@@ANGLE@@ $msg") }
        }

        // Armed per-launch in launchGame when "Auto-load last state on boot" is on;
        // consumed once by onVmRunning. Set in launchGame (NOT start) so a manual
        // Reset Game — which re-enters start() directly — never re-loads the state.
        @Volatile
        var pendingAutoLoadOnBoot = false

        @Volatile
        private var pendingSlotLoadOnBoot: Int? = null

        @Volatile
        private var vmRunningCallbackGeneration = 0

        private fun reportAutoStateFailure(loading: Boolean) {
            val activity = instance ?: return
            activity.runOnUiThread {
                android.widget.Toast.makeText(
                    activity,
                    com.armsx2.i18n.I18n.get(if (loading) "savestate.error.load" else "savestate.error.save"),
                    android.widget.Toast.LENGTH_LONG,
                ).show()
            }
        }

        // The last game we booted, retained across exit-to-library so the Save Manager can
        // re-launch + load a save AFTER the game was exited. Kept SEPARATE from currentGame
        // (which stop() nulls for settings-scope) so it can't resurrect per-game scope in the
        // library. GitHub #374 — "exit, press Load → nothing boots" because currentGame was null.
        val contextGame = mutableStateOf<GameInfo?>(null)

        fun launchCurrentGameFromSaveSlot(slot: Int): Boolean {
            val game = currentGame.value ?: contextGame.value ?: return false
            return launchGameFromSaveSlot(game, slot)
        }

        /** Resolve on an IO thread; unlike contextGame this survives process death. */
        fun resolveSavedGame(source: String): GameInfo? = externalGameInfo(source)

        fun launchGameFromSaveSlot(game: GameInfo, slot: Int): Boolean {
            val launchPath = if (game.uri.scheme == "file") {
                game.uri.path ?: game.uri.toString()
            } else {
                game.uri.toString()
            }
            if (launchPath.isBlank()) return false
            pendingSlotLoadOnBoot = slot
            pendingAutoLoadOnBoot = false
            launchGame(launchPath, game)
            return true
        }

        /**
         * Give an externally-launched game the same identity a library-launched one has.
         *
         * A front-end (Daijisho / Lisi / Cocoon) hands us a bare content:// with no
         * GameInfo, so [handleExternalLaunchIntent] leaves [currentGame] null. That split
         * the game's identity in two: the settings hub keys its Global/Game switch off
         * currentGame, so the switch VANISHED — while the save path resolves the serial
         * from the running core and happily wrote per-game. Hence the report of settings
         * "showing as Global but saving as Per Game" only when launched from a front-end.
         *
         * The core knows the serial once the disc is read, which is the same key the save
         * path uses — so build the missing GameInfo from it and the two agree again.
         */
        /** Minutes between interval autosaves. 0 = off, which is the default: writing a
         *  savestate costs a visible hitch, so it is never turned on for you. */
        const val KEY_AUTOSAVE_INTERVAL_MIN = "autoSaveIntervalMin"

        /** How often the job below wakes to check. Well under the shortest interval (1
         *  minute), so a freshly-lowered setting takes effect promptly without the job
         *  spinning. */
        private const val AUTOSAVE_POLL_MS = 15_000L

        private var autosaveIntervalJob: kotlinx.coroutines.Job? = null

        /**
         * Interval autosave: while a game is actually RUNNING, write the autosave slot
         * every N minutes so a crash or a flat battery costs at most that much progress.
         *
         * Writes the SAME dedicated `.autosave.pss` that auto-save-on-exit uses, so the
         * numbered slots 0-9 stay entirely the user's and auto-load-on-boot picks this up
         * with no extra plumbing.
         *
         * Started once and self-gating rather than hooked to VM start/stop: the state it
         * cares about (running, not covered by a menu, interval > 0) is all readable here,
         * and a single long-lived job can't be leaked by a boot path that forgets to stop
         * it. It deliberately does NOT fire while paused or while the pause menu / a
         * manager screen is up — the game isn't advancing, so a save then costs a hitch
         * and buys nothing.
         */
        private fun startAutosaveIntervalJob() {
            autosaveIntervalJob?.cancel()
            autosaveIntervalJob = instance?.lifecycleScope?.launch {
                var lastSaveAt = 0L
                var intervalGeneration = -1L
                while (true) {
                    kotlinx.coroutines.delay(AUTOSAVE_POLL_MS)
                    val runGeneration = vmRunGeneration
                    if (intervalGeneration != runGeneration) {
                        intervalGeneration = runGeneration
                        lastSaveAt = 0L
                    }
                    val minutes = runCatching { prefs.getInt(KEY_AUTOSAVE_INTERVAL_MIN, 0) }.getOrDefault(0)
                    if (minutes <= 0 || vmStopInProgress || eState.value != EmuState.RUNNING || WindowImpl.frontendCovers) {
                        // Reset the clock while it can't fire, so re-entering a game doesn't
                        // immediately dump a save from time that accrued in a menu.
                        lastSaveAt = 0L
                        continue
                    }
                    val now = android.os.SystemClock.elapsedRealtime()
                    if (lastSaveAt == 0L) {
                        lastSaveAt = now
                        continue
                    }
                    if (now - lastSaveAt < minutes * 60_000L) continue
                    val runToken = vmNativeRunToken
                    val saved = withContext(Dispatchers.IO) {
                        synchronized(vmLifecycleLock) {
                            if (vmRunGeneration != runGeneration || runToken == 0L || vmNativeRunToken != runToken ||
                                vmStopInProgress || eState.value != EmuState.RUNNING || WindowImpl.frontendCovers
                            ) null else runCatching { NativeApp.saveAutosaveState() }.getOrDefault(false)
                        }
                    }
                    if (saved == null || vmRunGeneration != runGeneration) {
                        lastSaveAt = 0L
                        continue
                    }
                    println("@@ANDROID_AUTOSAVE@@ interval saved=$saved")
                    if (!saved) reportAutoStateFailure(loading = false)
                    // Stamped AFTER the write: a savestate takes real time, and starting
                    // the next interval from before it would make saves creep earlier.
                    lastSaveAt = android.os.SystemClock.elapsedRealtime()
                }
            }
        }

        private fun adoptExternalGameIdentity() {
            if (!launchedExternally || currentGame.value != null) return
            val path = m_szGamefile.takeIf { it.isNotEmpty() } ?: return
            val handler = android.os.Handler(android.os.Looper.getMainLooper())
            val runGeneration = vmRunGeneration
            handler.post(object : Runnable {
                var attempts = 0
                override fun run() {
                    // A library launch that lands mid-poll wins: it has the real entry.
                    if (vmRunGeneration != runGeneration || vmStopInProgress || eState.value == EmuState.STOPPED) return
                    if (currentGame.value != null) return
                    // "00000000" is the placeholder the core reports before the disc is
                    // read — the same value TouchControls.coreSerial() rejects.
                    val serial = runCatching { NativeApp.getGameSerial() }.getOrNull()
                        ?.trim()?.uppercase()?.takeIf { it.isNotEmpty() && it != "00000000" }
                    if (serial == null) {
                        // ~10s of looking. A serial-less boot (ELF/homebrew) just never
                        // adopts one, and settingsKey's filename fallback still applies.
                        if (++attempts < 40) handler.postDelayed(this, 250)
                        return
                    }
                    val uri = runCatching { Uri.parse(path) }.getOrNull() ?: return
                    val name = uri.lastPathSegment?.substringAfterLast('/')?.substringAfterLast(':')
                        ?: path.substringAfterLast('/')
                    val (title, _) = FilenameParser.parse(name)
                    currentGame.value = GameInfo(
                        uri = uri,
                        title = title,
                        serial = serial,
                        extension = name.substringAfterLast('.', "").uppercase(),
                    )
                }
            })
        }

        /** Fired when the VM reaches RUNNING (from NativeApp.vmSetPaused). If the
         *  user enabled auto-load-on-boot, restore the autosave state once — but only
         *  after the renderer is actually presenting frames (polls getPresentedFrameCount),
         *  because restoring before the present loop is flowing leaves a black screen.
         *  Polls every 250ms, giving up after ~15s if the game never starts presenting. */
        /**
         * Call [onVmRunning] once this launch is actually presenting frames.
         *
         * ★ onVmRunning had ZERO call sites. It is PCSX2's Host::OnVMResumed leftover — the same
         * dead-callback shape as [reflectVmPaused]'s vmSetPaused — so nothing ever disarmed the
         * custom-driver crash guard and the "driver crashed last session" toast fired on EVERY
         * boot, forever, regardless of the driver being fine.
         *
         * Gated on the renderer's presented-frame counter rather than on eState, because "the VM
         * started" is not the claim being made: the guard exists to catch a GPU driver that
         * cannot render, and a driver that boots and then fails to present must NOT be marked
         * healthy. Gives up quietly after ~15s — a game that never presents leaves the guard
         * armed, which is exactly the intended behaviour.
         */
        private fun scheduleVmRunningCallback() {
            val generation = ++vmRunningCallbackGeneration
            val handler = android.os.Handler(android.os.Looper.getMainLooper())
            val runGeneration = vmRunGeneration
            val poll = object : Runnable {
                var attempts = 0
                override fun run() {
                    if (vmRunGeneration != runGeneration || generation != vmRunningCallbackGeneration || vmStopInProgress ||
                        eState.value == EmuState.STOPPED) return
                    val presenting = runCatching {
                        kr.co.iefriends.pcsx2.NativeApp.getPresentedFrameCount() > 0
                    }.getOrDefault(false)
                    if (presenting) {
                        onVmRunning()
                        return
                    }
                    if (++attempts < 60) handler.postDelayed(this, 250L)
                }
            }
            handler.postDelayed(poll, 250L)
        }

        @JvmStatic
        fun onVmRunning() {
            if (dispatchVmUi { onVmRunning() }) return
            val runGeneration = vmRunGeneration
            val runToken = vmNativeRunToken
            /* The VM is up, which means the renderer initialised and the custom driver (if any)
               survived. Disarm the crash guard — anything later is a normal bug, not a driver
               that cannot be booted with. */
            com.armsx2.CustomDriver.markDriverHealthy()

            adoptExternalGameIdentity()
            val requestedSlot = pendingSlotLoadOnBoot
            val loadAutosave = pendingAutoLoadOnBoot && requestedSlot == null
            if (requestedSlot == null && !loadAutosave) return
            pendingSlotLoadOnBoot = null
            pendingAutoLoadOnBoot = false
            val generation = vmRunningCallbackGeneration
            instance?.lifecycleScope?.launch {
                var lastFrame = -1
                var advancingPolls = 0
                repeat(60) {
                    delay(250)
                    if (vmRunGeneration != runGeneration || generation != vmRunningCallbackGeneration || vmStopInProgress ||
                        eState.value == EmuState.STOPPED) return@launch
                    // Require this boot to present several frames before restoring.
                    val frame = runCatching { NativeApp.getPresentedFrameCount() }.getOrDefault(0)
                    advancingPolls = if (lastFrame in 0 until frame) advancingPolls + 1 else 0
                    lastFrame = frame
                    if (advancingPolls < 3) return@repeat
                    // These native calls block until the emulation thread handles them.
                    // Never block Android's main/presentation thread while it does so.
                    val loadResult = withContext(Dispatchers.IO) {
                        synchronized(vmLifecycleLock) {
                            if (vmRunGeneration != runGeneration || generation != vmRunningCallbackGeneration ||
                                runToken == 0L || vmNativeRunToken != runToken || vmStopInProgress ||
                                eState.value == EmuState.STOPPED
                            ) return@synchronized null
                            if (requestedSlot == null && !NativeApp.hasAutosaveState())
                                return@synchronized null
                            runCatching {
                                // Auto/cold loads used to bypass the card warning, restoring
                                // an old card image over a successful import. Preserve the
                                // current card; a manual load can ask whether to roll it back.
                                NativeApp.loadStateFromSlotChecked(
                                    requestedSlot ?: NativeApp.AUTOSAVE_SLOT, false,
                                )
                            }.getOrDefault(-1)
                        }
                    }
                    if (loadResult != null && vmRunGeneration == runGeneration && generation == vmRunningCallbackGeneration) {
                        println("@@ANDROID_AUTOLOAD@@ slot=${requestedSlot ?: "auto"} result=$loadResult")
                        if (com.armsx2.ui.saves.AutoStateLoadPolicy.cardChanged(loadResult)) {
                            com.armsx2.ui.GameOsd.toast(com.armsx2.i18n.I18n.get("savestate.autoLoad.cardChanged"))
                        } else if (loadResult != NativeApp.STATE_OK) reportAutoStateFailure(loading = true)
                    }
                    return@launch
                }
            }
        }

        /**
         * Treat an install a launcher has already prepared as set up, without making anyone walk
         * the wizard to say so. Ported from ARMSX2 (#847) and ARMSX3 (#114, #205), requested by
         * carter-lilley.
         *
         * A launcher that installs ARMSX1, puts a BIOS in its BIOS folder and starts a game by
         * path has done everything setup asks for, and setup still stood in front of it. Worse,
         * an external launch waits for setupComplete, so the game it was asked to start never
         * booted.
         *
         * Checked against the files rather than any flag a caller could set: a PS1 BIOS the
         * wizard itself would accept ([com.armsx2.core.Ps1BiosProbe]), in the folder the core
         * boots from, plus a game, either a ROMs folder already configured or the one this launch
         * hands over. If placement failed, setup runs and the user can fix it, which is the
         * failure a skip flag would have hidden. Persisted once decided, matching [finishSetup].
         */
        private fun adoptPreparedSetup(context: Context, launchHasGame: Boolean) {
            if (setupComplete.value) return
            if (romsDirs.value.isEmpty() && !launchHasGame) return

            fun ps1Bios(file: File): Boolean = file.isFile && !file.name.startsWith(".") &&
                file.length() == com.armsx2.core.Ps1BiosProbe.IMAGE_SIZE.toLong() && runCatching {
                    file.inputStream().use { com.armsx2.core.Ps1BiosProbe.probe(it) } != null
                }.getOrDefault(false)
            val chosen = bios.value?.takeIf { it.isNotEmpty() }?.let(::File)
            val found = chosen?.takeIf(::ps1Bios)
                ?: internalBiosDir(context).listFiles()?.sortedBy { it.name.lowercase() }?.firstOrNull(::ps1Bios)
                ?: return

            android.util.Log.i("ARMSX", "setup: a BIOS and a game are already in place, skipping the wizard")
            bios.value = found.absolutePath
            biosDir.value = null
            prefs.edit(commit = true) {
                putString("bios", found.absolutePath)
                remove("biosDir")
                putBoolean("setupComplete", true)
            }
            // What the wizard's own BIOS pick records as well, so the core looks where the BIOS is.
            runCatching {
                com.armsx2.config.Ps1SettingsStore.update(context, null) {
                    it.copy(
                        preferredModel = com.armsx2.core.Ps1Config.modelForBios(found) ?: it.preferredModel,
                        biosSearchPath = found.parent ?: it.biosSearchPath,
                    )
                }
            }
            setupComplete.value = true
        }

        fun finishSetup() {
            prefs.edit { putBoolean("setupComplete", true) }
            setupComplete.value = true
            setupEditorVisible.value = false
        }

        fun reopenSetup() {
            setupEditorVisible.value = true
        }

        /**
         * Open a file picker and boot whatever is chosen, without adding it to the library: the
         * drawer's Launch Game, as in ARMSX2/ARMSX3. [bootDiscAction], the result handler, was
         * already here and fully working -- it just had nothing left to open it, so the feature
         * existed with no way in.
         */
        fun promptLaunchGame() {
            val activity = instance ?: return
            val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "*/*"
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            runCatching { activity.bootDiscAction.launch(intent) }
        }

        /** The data root that NativeApp.initialize() was actually handed
         *  (captured in kickoffEmucoreInit). EmuFolders::DataRoot is pinned
         *  ONCE per process, so the setup wizard compares against this to know
         *  whether a storage-location change actually needs a process restart
         *  to take effect (it can't be hot-swapped while the process lives). */
        private var lastInitDataRoot: String? = null
        fun currentInitDataRoot(): String? = lastInitDataRoot

        /**
         * Factory-reset every app SETTING and cold-restart.
         *
         * Wipes all preferences (settings, controls, hotkeys, touch layouts, per-game overrides,
         * library cache, recents, onboarding state) plus the on-disk settings layers that would
         * otherwise re-seed them — see [ConfigStore.purgeAllSettingsFiles], which is what stops
         * the reset being silently undone on the next launch.
         *
         * Deliberately does NOT delete content: games, BIOS, saves, memory cards, save states,
         * covers, texture packs and shaders all survive. Setup runs again afterwards because the
         * chosen data root is a preference; pointing it at the same folder restores everything.
         */
        fun resetAppToDefaults(context: Context) {
            // Files first — clearing prefs drops the data-root pref that locates them.
            runCatching { com.armsx2.config.ConfigStore.purgeAllSettingsFiles() }
            runCatching { prefs.edit { clear() } }
            restartApp(context)
        }

        /** Cold-restart the app so native re-runs initialize() with the newly
         *  chosen data root. Used after the user moves app data between Internal
         *  and SD in the setup wizard. */
        fun restartApp(context: Context) {
            val intent = context.packageManager.getLaunchIntentForPackage(context.packageName)
            if (intent != null) {
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
                context.startActivity(intent)
            }
            Runtime.getRuntime().exit(0)
        }

        /** Do not kill a VM while its memory-card/state writes are still unwinding. */
        fun restartAppIfIdle(context: Context): Boolean = synchronized(vmLifecycleLock) {
            if (eState.value != EmuState.STOPPED || vmRunLoopActive || vmStopInProgress ||
                runCatching { NativeApp.hasActiveVM() }.getOrDefault(true)) return false
            restartApp(context)
            true
        }

        fun renderOpenGL() {
            NativeApp.renderOpenGL()
        }

        fun renderVulkan() {
            NativeApp.renderVulkan()
        }

        fun renderSoftware() {
            NativeApp.renderSoftware()
        }

        /** Resolved root that bundled APK assets (resources/, bios/) are
         *  copied to. This prefers a custom systemDir only when it resolves to
         *  a writable POSIX path; otherwise it falls back to app-private
         *  storage. Game folders are separate and accessed through SAF. */
        /** True if at least one configured ROMs folder is actually reachable right
         *  now. content:// folders need a live persisted SAF read permission;
         *  file:// (all-files build) needs the path readable. Android Auto Backup
         *  restores the folder URIs but NOT their permissions, so after a reinstall
         *  or device-restore the saved folders can be present yet unreadable — this
         *  is how launch detects that and re-runs setup instead of stranding the
         *  user in an empty, perpetually-scanning library. */
        fun romsAccessible(context: Context, romsDirs: List<String>): Boolean {
            if (romsDirs.isEmpty()) return false
            // content://: still hold the EXACT persisted SAF read grant (string-prefix
            // matching is unsafe — "…ROMs" prefixes "…ROMs2"). Do not treat
            // MANAGE_EXTERNAL_STORAGE as a substitute: the scanner intentionally keeps SAF
            // roots as content URIs, so a restored URI without its grant is not reachable even
            // when a guessed `/storage/...` path happens to be readable.
            val persisted = runCatching { context.contentResolver.persistedUriPermissions }
                .getOrDefault(emptyList())
                .filter { it.isReadPermission }
                .map { it.uri.toString() }
                .toHashSet()
            val allFiles = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
                android.os.Environment.isExternalStorageManager()
            // R+ scoped storage: a /storage path is only TRULY readable with all-files.
            // File.canRead() FALSE-POSITIVES there — it returns true for a path whose
            // contents scoped storage then refuses to list — which silently defeated this
            // whole check after an Auto Backup restore (folder URI restored, permission not,
            // yet canRead said "fine" → no recovery → empty library). So on R+ trust the
            // all-files grant and never canRead; canRead is only meaningful on pre-R legacy.
            fun posixReadable(path: String?): Boolean {
                if (path == null) return false
                if (allFiles) return true
                return Build.VERSION.SDK_INT < Build.VERSION_CODES.R &&
                    runCatching { File(path).canRead() }.getOrDefault(false)
            }
            return romsDirs.any { raw ->
                when {
                    raw.startsWith("content:") -> raw in persisted
                    raw.startsWith("file:") -> posixReadable(raw.toUri().path)
                    else -> posixReadable(raw)
                }
            }
        }

        fun assetCopyRoot(context: Context): String {
            val custom = systemDirPosix()
            return custom?.takeIf { validateSystemDirWritable(it) }
                ?: context.getExternalFilesDir(null)?.absolutePath
                ?: context.dataDir.absolutePath
        }

        /** Latches once the bundled `bios`/`resources` assets are on disk AND
         *  [deferredStartupWork] has finished. */
        private val assetsReady = java.util.concurrent.CountDownLatch(1)
        @Volatile private var assetPrepareStarted = false

        /**
         * The rest of the launch-time I/O that used to sit on the UI thread in `onCreate`.
         *
         * Every item here has the same shape: it must be done before a GAME boots, and nothing on
         * the launcher path needs it. So it rides the asset-prepare worker and is covered by the
         * same [awaitAssetsReady] gate the launch paths already honour.
         */
        private fun deferredStartupWork(app: Context) {
            // GL_RENDERER probe.
            //
            // ★ OFF THE MAIN THREAD. GpuInfo.rendererName() is not a lookup — it builds a real EGL
            // display, a GLES2 context and a pbuffer surface just to read GL_RENDERER, which forces
            // the whole GPU driver to load. It is cached per PROCESS, so that cost was paid on the
            // UI thread on every single cold start, before the library could draw its first frame.
            //
            // Worth noting what it was paying for: setPreferVulkan is an EMPTY STUB in the PS1 shim
            // (NativeApp.java, `public static void setPreferVulkan(boolean) { }`) — the PS1 core has
            // no GSUtil::GetPreferredRenderer to steer. The probe is kept because the OTHER caller
            // is real: DriverManagerSection reads GpuInfo.rendererName() inside a remember{} during
            // composition, so warming the cache here is what stops THAT screen stalling too.
            runCatching {
                val systemRenderer = com.armsx2.GpuInfo.rendererName()
                // The native software and SDL-present paths deliberately create no GLES context,
                // but compatibility gates and bug-report diagnostics still need the physical GPU.
                // GpuInfo already performed a real system-driver probe on this worker; pass that
                // result through before any VM launch instead of guessing from the phone model.
                if (!systemRenderer.isNullOrBlank()) {
                    kr.co.iefriends.pcsx2.NativeApp.setGpuHostHint(systemRenderer)
                }
                kr.co.iefriends.pcsx2.NativeApp.setPreferVulkan(
                    systemRenderer?.contains("Adreno", ignoreCase = true) == true
                )
            }

            // On an app UPDATE (versionCode changed), drop the regenerable GPU caches. Installing a
            // new build over an old one keeps the compiled GS shader/pipeline cache under
            // <dataRoot>/cache, and a cache baked by a different core build can render corrupt — the
            // "scrambled PS2 logo" and post-update graphical glitches users currently fix by
            // reinstalling clean (#376/#385). The cache is pure derived data (rebuilt on demand),
            // never user content, so wiping it is always safe. Skipped on first install (no prior
            // version recorded) — there is nothing stale to clear.
            runCatching {
                val prevVc = prefs.getInt("lastRunVersionCode", 0)
                val curVc = BuildConfig.VERSION_CODE
                if (prevVc != 0 && prevVc != curVc) {
                    File(assetCopyRoot(app), "cache").deleteRecursively()
                    android.util.Log.i("ARMSX2", "Update $prevVc -> $curVc: cleared GS shader/pipeline cache")
                }
                if (prevVc != curVc) prefs.edit { putInt("lastRunVersionCode", curVc) }
            }

            // Keep the configured BIOS in app-private internal storage (NOT under a
            // custom/SD data root). The native core can't reliably open a BIOS off a
            // removable/SAF volume on Android 11+, so a data-root-on-SD setup failed VM
            // init and bounced back to the library. This also MIGRATES any BIOS an older
            // build moved onto the SD data root back to internal. No-op when no BIOS is
            // set or it's already internal; on copy failure we leave the pref untouched
            // so biosFolderPosix still points emucore at the old (working) location.
            runCatching {
                bios.value?.takeIf { it.isNotEmpty() }?.let { current ->
                    val src = File(current)
                    val target = File(internalBiosDir(app).apply { mkdirs() }, src.name)
                    if (!sameFilePath(target, src)) {
                        val present = (target.exists() && target.length() > 0L) ||
                            copyFileViaTemp(src, target)
                        if (present) {
                            bios.value = target.absolutePath
                            prefs.edit { putString("bios", target.absolutePath) }
                        }
                    } else if (target.exists() && target.length() > 0L) {
                        bios.value = target.absolutePath
                        prefs.edit { putString("bios", target.absolutePath) }
                    }
                }
            }
        }

        /** Copy the bundled assets on a worker. Idempotent: only the first call spawns. */
        fun startAssetPrepare(context: Context) {
            synchronized(this) {
                if (assetPrepareStarted) return
                assetPrepareStarted = true
            }
            val app = context.applicationContext
            kotlin.concurrent.thread(isDaemon = false, name = "armsx-asset-prepare") {
                // Short items first: the BIOS path and the preferred-renderer flag are what a game
                // boot actually reads, and the asset walk below is the long pole.
                runCatching { deferredStartupWork(app) }
                    .onFailure { android.util.Log.e("ARMSX2", "deferred startup work failed: ${it.message}") }
                com.armsx2.StartupTrace.mark("deferred-startup-work")
                try {
                    copyAssetAll(app, "bios")
                    copyAssetAll(app, "resources")
                } catch (t: Throwable) {
                    android.util.Log.e("ARMSX2", "asset prepare failed: ${t.message}")
                } finally {
                    // Counted down even on failure: a launch that proceeds and reports a missing
                    // BIOS is far better than one that hangs on a latch that can never open.
                    com.armsx2.StartupTrace.mark("assets-ready")
                    assetsReady.countDown()
                }
            }
        }

        /**
         * Block until the bundled assets are on disk. Call before handing a path to the core.
         *
         * Not on the main thread — every caller is already off it (the VM launch path). Returns
         * false on timeout so the caller can still proceed and surface a real error rather than
         * freeze; 20 s is far beyond a normal copy but short enough not to look like a hang.
         */
        fun awaitAssetsReady(): Boolean =
            runCatching { assetsReady.await(20, java.util.concurrent.TimeUnit.SECONDS) }
                .getOrDefault(false)

        fun copyAssetAll(p_context: Context, srcPath: String) {
            copyAssetAll(p_context, srcPath, assetCopyRoot(p_context))
        }

        private fun copyAssetAll(p_context: Context, srcPath: String, rootDir: String) {
            val assetMgr = p_context.assets
            try {
                val destPath = rootDir + File.separator + srcPath
                assetMgr.list(srcPath)?.let {
                    if (it.isEmpty()) {
                        MainActivity.copyFile(p_context, srcPath, destPath)
                    } else {
                        val dir = File(destPath)
                        if (!dir.exists()) dir.mkdirs()
                        for (element in it) {
                            copyAssetAll(p_context, srcPath + File.separator + element, rootDir)
                        }
                    }
                }
            } catch (e: IOException) {
                android.util.Log.e("ARMSX2", "copyAssetAll failed: $srcPath -> $rootDir: ${e.message}")
            }
        }

        private fun sameFilePath(a: File, b: File): Boolean {
            val ca = runCatching { a.canonicalFile }.getOrDefault(a.absoluteFile)
            val cb = runCatching { b.canonicalFile }.getOrDefault(b.absoluteFile)
            return ca == cb
        }

        private fun copyFileViaTemp(src: File, target: File): Boolean {
            if (sameFilePath(src, target))
                return target.exists() && target.length() > 0L
            if (!src.exists() || src.length() <= 0L)
                return false

            val parent = target.parentFile ?: return false
            if (!parent.exists() && !parent.mkdirs())
                return false

            val tmp = File(parent, ".${target.name}.migrate.tmp")
            if (tmp.exists())
                tmp.delete()

            return runCatching {
                src.copyTo(tmp, overwrite = true)
                if (tmp.length() <= 0L)
                    return@runCatching false
                if (target.exists() && !target.delete())
                    return@runCatching false
                val installed = tmp.renameTo(target) || runCatching {
                    tmp.copyTo(target, overwrite = true)
                    true
                }.getOrDefault(false)
                installed && target.exists() && target.length() > 0L
            }.getOrDefault(false).also {
                tmp.delete()
            }
        }

        fun getSupportedGLESVersion(context: Context): Double {
            val am = context.getSystemService(ACTIVITY_SERVICE) as ActivityManager
            val info = am.deviceConfigurationInfo
            return info.glEsVersion.toDouble()
        }

        fun isAndroidEmulator(): Boolean {
            return Build.MODEL.startsWith("sdk_")
        }
    }

    val swapDiscAction = registerForActivityResult(
        StartActivityForResult()
    ) { result: ActivityResult ->
        if (result.resultCode == RESULT_OK) {
            try {
                val intent = result.data
                val uri = intent?.dataString ?: ""
                if (uri.isNotEmpty()) {
                    // Swap the mounted disc instead of rebooting. The old path
                    // (restart()) booted the picked disc as a fresh VM, which
                    // dropped CodeBreaker/multi-disc hand-offs and never showed
                    // a "disc changed" notification. NativeApp.changeDisc keeps
                    // the running VM, cycles the tray so the game detects the
                    // new disc, and emits the on-screen "Disc changed to …" OSD.
                    // Runs off-thread since it parks the CPU thread and blocks.
                    println("@@ANDROID_SWAP_DISC@@ uri=${uri.take(240)}")
                    intent?.data?.let { selected ->
                        runCatching { contentResolver.takePersistableUriPermission(selected, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
                    }
                    swapDiscPath(uri)
                }
            } catch (_: Exception) { }
        }
    }

    val bootDiscAction = registerForActivityResult(
        StartActivityForResult()
    ) { result: ActivityResult ->
        if (result.resultCode == RESULT_OK) {
            try {
                val uri = result.data?.dataString ?: ""
                if (uri.isNotEmpty()) {
                    println("@@ANDROID_BOOT_DISC@@ uri=${uri.take(240)}")
                    launchGame(uri, null)
                }
            } catch (_: Exception) { }
        }
    }

    init {
        instance = this
    }

    /** Latched on first kickoffEmucoreInit so a second call (e.g. after
     *  the user re-enters setup via the cog) is a no-op. Heavy init —
     *  asset copy, EmuFolders setup, JIT test prelude — must run once
     *  per process. */
    private var emucoreInitDone = false

    /** Latch for the debug-build auto-boot-to-BIOS path. Fires once per
     *  process from kickoffEmucoreInit's tail so JIT tests finish first,
     *  then runs startBios() with no game disc. Used for perfape baseline
     *  captures without manually tapping the BIOS card. */
    private var autoBootBiosFired = false

    /** Build-config flag for the auto-boot-to-BIOS path above. Flip to
     *  true (here, or move to BuildConfig via app/build.gradle.kts if a
     *  variant-level toggle is wanted) to drop straight into the BIOS
     *  shell on app launch — useful for perfape captures. */
    private val AUTO_BOOT_BIOS = false

    /**
     * Run the heavy one-shot emucore init (asset copy + EmuFolders +
     * SDL/HID setup + EE/VIF JIT-test prelude). MUST be called only
     * AFTER the user has finished the setup wizard so `MainActivityRuntime.systemDir`
     * resolves to the chosen path before `NativeApp.initializeOnce`
     * locks `EmuFolders::AppRoot` in for the rest of the process.
     *
     * Idempotent — guarded by emucoreInitDone. Safe to call from both
     * onCreate (returning user, setupComplete already true) and the
     * setContent LaunchedEffect (first-time user, setupComplete just
     * flipped).
     */
    private fun kickoffEmucoreInit() {
        if (emucoreInitDone) return
        emucoreInitDone = true
        // Record the root native is about to pin (same resolution as
        // NativeApp.initializeOnce's dataPath) so a later storage change can be
        // detected and trigger a restart instead of silently not taking effect.
        lastInitDataRoot = assetCopyRoot(applicationContext)

        // #9: one-time recovery for a fresh install that reuses an old data folder — restore
        // settings from the in-folder mirror, or seed from the folder's old PCSX2-Android.ini,
        // BEFORE the core loads/rewrites it. No-op (guarded) for anyone already on the new UI.
        runCatching { com.armsx2.config.ConfigStore.reconcileReusedFolder() }
        // A genuinely empty install gets capability-aware frame-queue defaults only
        // after reused-folder recovery had its chance. Capable handhelds start in
        // low-latency mode (queue 0); low-end devices retain the smoother queue 2.
        runCatching { com.armsx2.config.ConfigStore.seedFreshInstallDefaults(applicationContext) }
        // One-time: existing capable devices also get the Low Latency default (matches fresh installs).
        runCatching { com.armsx2.config.ConfigStore.migrateLowLatencyOff(applicationContext) }
        // One-time: the per-subsystem OSD rows shipped all-off, so the overlay showed only FPS.
        // Existing installs have those `false` values persisted, which beat the new defaults.
        runCatching { com.armsx2.config.ConfigStore.migrateInformativeOsd(applicationContext) }
        // Default resources — shaders, GameIndex, fonts, fullscreenui,
        // patches.zip, controller DB. assetCopyRoot resolves to the
        // user's chosen systemDir (now valid post-setup) so emucore
        // finds them at <systemDir>/resources/...
        /* OFF THE MAIN THREAD. This is a full recursive walk-and-copy of the whole `bios` and
           `resources` asset trees — shaders, GameIndex, fonts, fullscreenui, patches.zip, the
           controller DB — and it ran synchronously in onCreate on EVERY launch. That is the
           "ARMSX1 isn't responding" flash users see at cold start: the UI thread is inside
           AssetManager for long enough that the system posts an ANR dialog, then withdraws it
           when the copy finishes. Nothing on the launcher path needs these files — only the
           core does, at game launch — so the copy runs on a worker and `awaitAssetsReady()`
           gates the one place that actually depends on it. */
        // ...along with the GPU probe, the update cache wipe and the BIOS migration — see
        // deferredStartupWork. All three used to run here, on the UI thread, on every launch.
        startAssetPrepare(applicationContext)

        // Point the ANGLE EGL env vars at the bundled libs (or clear them) before the
        // GS thread ever opens a GL context. Re-applied per launch below too. Stays on this
        // thread deliberately: it is two File.exists() and a setenv, and the emulator activity
        // lives in THIS process, so the env has to be in place before anything can open a context.
        applyAngleEnv(applicationContext)

        // (BIOS data-root mirror runs in the background invoke{} block below — it's
        // cosmetic and must not block first paint / risk an ANR on slow SD cards.)

        invoke {
            NativeApp.initializeOnce(applicationContext)
            nativeReady.value = true

            // The one-time "purge globally-armed patches" repair is gone with the PS2 patch
            // machinery it repaired. It called NativeApp.purgeGlobalPatchEnableLists(), which
            // was an empty stub in this shim, on a PCSX2 settings layer that does not exist
            // here. PS1 cheats cannot reproduce the bug it existed for: enablement is written
            // only at a game's own tier (com.armsx2.cheats.Ps1Cheats.setEnabled) and the names
            // are only ever matched against that one game's .cht file.
            //
            // Lightgun: read the pref and re-assert the USB device type. The ini is
            // authoritative, but this covers a first run that has no USB section yet.
            runCatching {
                com.armsx2.input.UsbDevices.load()
                com.armsx2.input.Lightgun.load()
                com.armsx2.input.UsbDevices.applyAtBoot()
            }

            // Pin Filenames/BIOS to the file the setup wizard copied —
            // deferred to here because Host::SetBaseStringSettingValue
            // null-derefs when called before initializeOnce installs the
            // base settings layer. The onboarding flow only
            // persists to MainActivityRuntime.bios + Java prefs; the actual setSetting
            // happens here, AFTER the layer is installed AND
            // SetDefaultSettings has run (so default-empty doesn't
            // overwrite our pin).
            //
            // Without this pin emucore's LoadBIOS falls back to
            // FindBiosImage()'s alphabetical scan, ignoring the wizard's
            // selection — see armsx2_bios_filename_pin memo.
            bios.value?.let { biosPath ->
                val name = File(biosPath).name
                if (name.isNotEmpty()) {
                    NativeApp.setSetting("Filenames", "BIOS", "string", name)
                    NativeApp.commitSettings()
                }
            }

            // Mirror the canonical (app-private) BIOS into the user's data root at
            // <dataRoot>/bios so it's visible/backup-able next to cache/covers/etc.
            // COPY-ONLY (the emulator reads the app-private copy pinned above), so
            // it can never break boot. Runs here on the background init thread so it
            // never blocks first paint / risks an ANR on slow SD cards. The migration
            // block above (inline) has already populated internalBios. Skips dotfiles
            // and ".migrate.tmp" scratch leftovers so junk never lands in the mirror.
            runCatching {
                val rootPosix = systemDirPosix()
                if (!rootPosix.isNullOrEmpty()) {
                    val internalBios = internalBiosDir(applicationContext)
                    val mirrorDir = File(rootPosix, "bios")
                    if (mirrorDir.absolutePath != internalBios.absolutePath) {
                        mirrorDir.mkdirs()
                        internalBios.listFiles { f ->
                            f.isFile && !f.name.startsWith(".") && !f.name.endsWith(".migrate.tmp")
                        }?.forEach { f ->
                            val dst = File(mirrorDir, f.name)
                            if (!dst.exists() || dst.length() != f.length()) copyFileViaTemp(f, dst)
                        }
                    }
                }
            }

            // ARMSX (PS1): the emulator core runs in the separate SDL activity, so there is no
            // in-process emucore to bind SDL's JNI to. Calling nativeSetupJNI() here throws
            // UnsatisfiedLinkError (libSDL2's JNI is only registered inside EmulatorActivity),
            // which crashed the app on launch. Guarded: attempt it, ignore if unavailable.
            runCatching {
                SDLControllerManager.nativeSetupJNI()
                SDLControllerManager.initialize()
                HIDDeviceManager.acquire(applicationContext)
            }

            println("PCSX2_INIT")

            // Debug-build auto-boot to BIOS. Lets us drop straight into the
            // BIOS shell on app launch for perfape baseline captures —
            // skips tapping through the library. One-shot via latch so
            // re-entering Setup and back doesn't relaunch. Currently
            // gated off via AUTO_BOOT_BIOS — flip to true to re-enable.
            @Suppress("KotlinConstantConditions")
            if (AUTO_BOOT_BIOS && BuildConfig.DEBUG && !autoBootBiosFired &&
                eState.value == EmuState.STOPPED) {
                autoBootBiosFired = true
                startBios()
            }
        }
    }

    // ---- Turbo / rapid-fire ------------------------------------------------
    // While a turbo-flagged physical button is held, alternately press/release its
    // PS2 target at ~15 Hz on the main thread. Keyed by (port, physical keycode) so
    // multiple turbo buttons (and both players) autofire independently.
    private val turboHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private val turboRunnables = HashMap<Long, Runnable>()
    private val turboPressed = HashMap<Long, Boolean>()
    private fun turboMapKey(physicalCode: Int, port: Int) =
        (port.toLong() shl 32) or (physicalCode.toLong() and 0xffffffffL)

    private fun handleTurbo(physicalCode: Int, type: KeyEventType, target: Int, port: Int) {
        val key = turboMapKey(physicalCode, port)
        if (type == KeyEventType.KeyDown) {
            if (turboRunnables.containsKey(key)) return // already firing (auto-repeat DOWNs)
            turboPressed[key] = false
            val r = object : Runnable {
                override fun run() {
                    val pressed = !(turboPressed[key] ?: false)
                    turboPressed[key] = pressed
                    sendKeyAction(if (pressed) KeyEventType.KeyDown else KeyEventType.KeyUp, target, port)
                    turboHandler.postDelayed(this, 33L) // ~15 presses/sec (33ms on, 33ms off)
                }
            }
            turboRunnables[key] = r
            turboHandler.post(r)
        } else {
            turboRunnables.remove(key)?.let { turboHandler.removeCallbacks(it) }
            turboPressed.remove(key)
            sendKeyAction(KeyEventType.KeyUp, target, port) // guarantee released on let-go
        }
    }

    fun sendKeyAction(p_action: KeyEventType, p_keycode_in: Int, port: Int = 0) {
        // Any physical gamepad key event implies the user is on a
        // controller — latch the on-screen touch controls hidden until a
        // screen press flips them back on. Idempotent.
        com.armsx2.ui.touch.TouchControls.onControllerInputDetected()
        // D-pad as left analog stick: a physical d-pad press (arriving as a key,
        // not a HAT) drives the left stick instead of the digital d-pad. The
        // remapped code is >=110 so the analog-force branch below gives a
        // (near-)full deflection. HAT-style d-pads are folded into the stick in
        // dispatchStick instead. 19=Up 20=Down 21=Left 22=Right ->
        // 110=L_Up 112=L_Down 113=L_Left 111=L_Right.
        val p_keycode = if (ControllerMappings.dpadAsLeftStick()) {
            when (p_keycode_in) {
                19 -> 110; 20 -> 112; 21 -> 113; 22 -> 111; else -> p_keycode_in
            }
        } else p_keycode_in
        if (p_action == KeyEventType.KeyDown) {
            var pad_force = 0
            if (p_keycode >= 110) {
                var _abs = 90f // Joystic test value
                _abs = min(_abs, 100f)
                pad_force = (_abs * 32766.0f / 100).toInt()
            } else {
                // Pressure modifier: soft (~50%) press for pressure-capable
                // buttons while the modifier is held; 0 (full press) otherwise.
                pad_force = com.armsx2.ui.touch.TouchControls.pressureRangeFor(p_keycode)
            }
            // KEYS bound to an analog stick code (d-pad-as-left-stick, or a button
            // bound to a "(send)" stick row): register the held deflection with the
            // merge layer so a stick MOTION event can't release it mid-hold.
            if (p_keycode in 110..123 && port in analogKeyHeld.indices)
                analogKeyHeld[port][p_keycode] = pad_force / 32767f
            NativeApp.setPadButtonForPort(port, p_keycode, pad_force, true)
        } else if (p_action == KeyEventType.KeyUp || p_action == KeyEventType.Unknown) {
            if (p_keycode in 110..123 && port in analogKeyHeld.indices)
                analogKeyHeld[port].remove(p_keycode)
            NativeApp.setPadButtonForPort(port, p_keycode, 0, false)
        }
    }

    /**
     * Drop every pad bit the host is holding — native AND the app-side shadows.
     *
     * Calling NativeApp.resetPadState() alone is not enough: most writers on this side
     * are CHANGE-TRACKED (dpadOwnHeld, analogPrevSent, stickDirDigitalHeld, ...) and a
     * bare native reset would leave them believing a direction is still pressed, so the
     * next event would skip the re-press. Clearing both halves keeps them in step.
     *
     * Call on focus loss, on pause, and at VM start/stop — otherwise a button held while
     * the app is backgrounded (or the menu opens) stays down in the emulated pad.
     */
    fun resetPadState() {
        // The VM start/stop call sites run on the emulation thread, and every collection
        // below is written from the main looper by the dispatch path — clearing them from
        // another thread would race it (ConcurrentModificationException). Hop to the main
        // thread; the native drop a few ms later is immaterial.
        if (android.os.Looper.myLooper() != android.os.Looper.getMainLooper()) {
            turboHandler.post { resetPadState() }
            return
        }
        com.armsx2.ui.emulation.EmulationMenuInputController.cancelConfirm(reset = true)
        runCatching { NativeApp.resetPadState() }
        controllerHolds.reset(::releaseControllerHold)
        // Turbo autofire: kill the timers first, or a queued runnable re-presses after the reset.
        turboRunnables.values.forEach { turboHandler.removeCallbacks(it) }
        turboRunnables.clear()
        turboPressed.clear()
        backHoldRunnable?.let { backHoldHandler.removeCallbacks(it) }
        backHoldRunnable = null
        com.armsx2.ui.touch.TouchControls.pressureModifierHeld.value = false
        analogAccum.clear()
        analogPrevSent.forEach { it.clear() }
        analogKeyHeld.forEach { it.clear() }
        dpadOwnHeld.forEach { it.clear() }
        stickDirDigitalHeld.forEach { it.clear() }
        stickHotkeyHeld.forEach { it.clear() }
        lastPhysStickX.fill(0f)
        lastPhysStickY.fill(0f)
        gyroVecX = 0f
        gyroVecY = 0f
        gyroCombineActive = false
        ControllerMotion.resetValues()
        stopNavRepeat()
        libraryAxisX = 0
        libraryAxisY = 0
        overlayAxisX = 0
        overlayAxisY = 0
        memcardAxisX = 0
        memcardAxisY = 0
        com.armsx2.ui.settings.SettingsControllerNav.setScrollVelocity(0f)
        com.armsx2.ui.home.HomeInputController.scroll(0f)
        captureHatX = 0
        captureHatY = 0
        captureHeldSynth.clear()
        ControllerMappings.resetHotkeyCaptureButtons()
        heldKeys.clear()
        runtimeHotkeyConsumed.clear()
        pendingSingleHotkeys.clear()
        axisHotkeyHeld.clear()
        deviceHeldKeys.clear()
        com.armsx2.input.AppHotkeys.resetInput()
    }

    /** Apply the user's Emulation Screen Orientation choice, resolved per-game (∘ global).
     *  0=Use Device Setting, 1=Landscape, 2=Portrait, 3=Auto-Rotate. SENSOR_* variants let
     *  the device still flip 180° within the locked axis. Called on launch, on change, at
     *  game boot (applyRendererPrefs) and on exit-to-library — emulationOwnsOrientation decides
     *  the tier: emulation gets the renderer rotation, the library/menus get the launcher one. */
    fun applyEmulationOrientation() {
        // Emulation (game OR BIOS) uses the renderer rotation, resolved per-game when there is a
        // game and global otherwise; the launcher/library uses its own app-level rotation
        // (AetherSX2-style split). Both share the 0/1/2/3 mapping below.
        val emulationMode = if (emulationOwnsOrientation)
            com.armsx2.config.ConfigStore.resolveForGame(currentGame.value?.settingsKey).orientation
        else 0
        val requested = ScreenOrientationPolicy.requested(
            emulating = emulationOwnsOrientation,
            launcherMode = com.armsx2.ui.theme.LauncherOrientationPreferences.mode.value,
            emulationMode = emulationMode,
        )
        // ★ Only ASSIGN when it actually changes. Writing requestedOrientation makes Android
        // re-evaluate orientation even when the value is identical, and with the default
        // SCREEN_ORIENTATION_UNSPECIFIED there is no lock to hold it — so a handheld device can
        // resolve portrait for one frame and snap back to landscape, producing TWO configuration
        // changes. Each one destroys and recreates the Vulkan swapchain and re-uploads every ImGui
        // resource, which freezes the PICTURE for seconds while the EE keeps running untouched.
        // Confirmed on a Retroid Pocket 6: two "finishDrawing of orientation change" from
        // WindowManager landing exactly on two "Creating a swap chain" (1080x1920 then 1920x1080).
        // This function is called from several paths (boot, settings edits, and a LaunchedEffect
        // keyed on the resolved settings tier), so redundant calls are normal and must be free.
        if (requestedOrientation != requested)
            requestedOrientation = requested
    }

    private fun applyEdgeToEdge() {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.auto(
                android.graphics.Color.TRANSPARENT,
                android.graphics.Color.TRANSPARENT,
            ),
            navigationBarStyle = SystemBarStyle.auto(
                LIGHT_NAVIGATION_BAR_SCRIM,
                DARK_NAVIGATION_BAR_SCRIM,
            ),
        )
    }

    private fun wantsSystemBars(): Boolean = !setupComplete.value ||
        setupEditorVisible.value ||
        eState.value == EmuState.RENDER_UNSUPPORTED ||
        eState.value == EmuState.EMULATOR_UNSUPPORTED

    /** setContent, telling the pages whether this window's system bars are hidden. */
    private fun setPageContent(content: @androidx.compose.runtime.Composable () -> Unit) = setContent {
        // Entering or leaving split screen arrives as a configuration change.
        val configuration = androidx.compose.ui.platform.LocalConfiguration.current
        val multiWindow = androidx.compose.runtime.remember(configuration) { isInMultiWindowMode }
        androidx.compose.runtime.CompositionLocalProvider(
            com.armsx2.ui.common.LocalSystemBarsHidden provides
                com.armsx2.ui.common.systemBarsStayHidden(wantsSystemBars(), multiWindow),
            content = content,
        )
    }

    private fun applySystemBarTheme(darkTheme: Boolean, showSystemBars: Boolean) {
        // Re-apply edge-to-edge along with icon appearance. Some Android versions
        // reset one half of this state when the app switches theme at runtime.
        applyEdgeToEdge()
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            val useDarkIcons = !darkTheme
            isAppearanceLightStatusBars = useDarkIcons
            isAppearanceLightNavigationBars = useDarkIcons
            if (showSystemBars) show(WindowInsetsCompat.Type.systemBars())
            else hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        com.armsx2.StartupTrace.mark("Main.onCreate enter")
        applyEdgeToEdge()
        super.onCreate(savedInstanceState)
        com.armsx2.navigation.UiNavigator.drawerOpen.value = false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            window.isStatusBarContrastEnforced = false
            window.isNavigationBarContrastEnforced = false
        }
        // Local co-op: PS2 port 2 is enabled at GAME BOOT (applyRendererPrefs) when a
        // 2nd controller is already connected — NOT hot-plugged mid-game, which crashed
        // by rebuilding the live pad list. So PadRouter only ROUTES P2 input; it must
        // not trigger a runtime Pad::LoadConfig. (onPlayer2Joined left unset = no-op.)
        // Swallow back presses unconditionally. Compose BackHandlers (the
        // in-game overlay's submenu drill-down, the library's eventual
        // back-to-game escape, etc.) register at higher priority and
        // consume the event when they're appropriate; this low-priority
        // no-op catches anything they don't, so the system never falls
        // through to finish() on the activity. Same callback also stops
        // controller "B"/"Circle" buttons that the OS maps to KEYCODE_BACK
        // (Xbox/DualShock default) from killing the app.
        onBackPressedDispatcher.addCallback(this) {
            // #384: the system Back button / gesture opens the in-game menu (Nether/Eden-style) when
            // a game is running and neither the overlay nor the library is already up. Controller
            // B/Circle never reach here — dispatchKeyEvent maps + consumes them as the PS2 Circle
            // button first — so this fires only for the actual system back. Toggle in Hotkeys
            // (input.backOpensMenu, default on). When off / on the library / with the overlay already
            // up, it stays a pure stay-alive no-op so the system never falls through to finish().
            val inGame = eState.value == EmuState.RUNNING || eState.value == EmuState.PAUSED
            if (inGame &&
                !WindowImpl.overlayVisible.value &&
                !WindowImpl.showLibrary.value &&
                // With the pause button hidden, Back is the only touch way into the menu.
                (prefs.getBoolean("input.backOpensMenu", true) || com.armsx2.ui.touch.TouchControls.pauseHidden.value)
            ) {
                com.armsx2.ui.InGameOverlay.open()
            }
        }
        prefs = applicationContext.getSharedPreferences("ARMSX2", MODE_PRIVATE)
        com.armsx2.StartupTrace.mark("prefs")
        ControllerMappings.installRuntimeCacheInvalidation()
        com.armsx2.i18n.I18n.init(applicationContext)
        com.armsx2.StartupTrace.mark("i18n")
        // Read first: applied before it was loaded, a start always asked for Device, then turned again.
        com.armsx2.ui.theme.LauncherOrientationPreferences.load()
        applyEmulationOrientation()
        com.armsx2.CoverArtStyle.load()
        com.armsx2.GridLabels.load()
        com.armsx2.EnglishTitles.load()
        com.armsx2.CustomNames.load()
        com.armsx2.HiddenGames.load()
        com.armsx2.LibraryTitles.load()
        com.armsx2.LibraryRecentShelf.load()
        // Discord needs an Activity to launch its sign-in browser and has no other way to obtain
        // one. Handing it over costs nothing when the user has not opted in — start() returns
        // immediately unless the feature is enabled AND a token is stored.
        com.armsx2.DiscordPresence.attachActivity(this)
        com.armsx2.DiscordPresence.start()
        com.armsx2.StartupTrace.mark("discord-attach")
        com.armsx2.LibraryView.load()
        com.armsx2.ui.UiScale.load()
        DualScreen.load()
        com.armsx2.ui.AnimationPreferences.load()
        com.armsx2.ui.OsdNotices.load()
        com.armsx2.ui.theme.ThemePreferences.load()
        com.armsx2.ui.theme.InterfacePreferences.load()
        com.armsx2.ui.theme.BootLogoPreferences.load()
        com.armsx2.ui.ScreenPinning.load()
        com.armsx2.ui.theme.ToolbarPositionPreferences.load()
        com.armsx2.ui.theme.LibraryChromePreferences.load()
        com.armsx2.ui.theme.LibraryBackgroundColorPreferences.load()
        com.armsx2.LibraryMusic.load()
        com.armsx2.PauseMusic.load()
        com.armsx2.MenuSfx.load(applicationContext)
        com.armsx2.ControllerSkinStore.load(applicationContext)
        com.armsx2.StartupTrace.mark("preferences+media")
        startAutosaveIntervalJob()
        // Restore the saved rumble master toggle into the native gate (NativeApp.onPadRumble).
        // ★ FIRST touch of NativeApp on this thread: its <clinit> System.loadLibrary's libSDL2 +
        // libarmsx (+libc++_shared). Pasx2Application's warm-up worker has normally already done it.
        com.armsx2.DriverDebugPreferences.initialize(applicationContext)
        NativeApp.sRumbleEnabled = ControllerMappings.rumbleEnabled()
        com.armsx2.StartupTrace.mark("native-lib")
        // Push the saved haptic strength + achievement-sound volume into their native gates before
        // any rumble or unlock sound can fire (both default to 1.0 = as authored until set here).
        ControllerMappings.syncHapticIntensity()
        com.armsx2.ui.achievements.AchievementsViewModel.syncSoundVolume()
        // Seed the pad-router's multitap gate before any in-game input is dispatched, so slot
        // routing (1 slot vs the tap's 4) is correct from the first controller event. Reads
        // [input] multitap out of settings.toml, which is also what the core boots with.
        com.armsx2.input.PadRouter.setMultiplayerMode(ControllerMappings.multiplayerMode())
        // #394: watch for controller unplug / re-enumeration so a departed pad frees its slot (see
        // inputDeviceListener). Registered until onDestroy so a sleep/wake remove is caught even
        // while the activity is paused.
        getSystemService(android.hardware.input.InputManager::class.java)
            ?.registerInputDeviceListener(inputDeviceListener, null)
        setupComplete.value = prefs.getBoolean("setupComplete", false)
        systemDir.value = prefs.getString("systemDir", null)
        bios.value = prefs.getString("bios", null)
        biosDir.value = prefs.getString("biosDir", null)
        // Load roms folders. New format: JSON array under "romsDirs" pref.
        // Legacy format: single string under "roms" pref (pre-multi-dir).
        // Migration path: read legacy if present, hoist into the list, keep
        // both keys in sync until the user re-confirms in setup. Once the
        // user adds/removes via the new picker the legacy key is dropped.
        romsDirs.value = run {
            val newJson = prefs.getString("romsDirs", null)
            if (newJson != null) {
                runCatching {
                    val arr = org.json.JSONArray(newJson)
                    List(arr.length()) { arr.getString(it) }
                }.getOrDefault(emptyList())
            } else {
                val legacy = prefs.getString("roms", null)
                if (legacy != null) listOf(legacy) else emptyList()
            }
        }
        adoptPreparedSetup(applicationContext, launchHasGame = extractLaunchUri(intent) != null)
        // Setup recovery. Auto Backup can restore our prefs (incl. setupComplete + the
        // ROMs URIs) on reinstall, but SAF/all-files PERMISSIONS are never backed up — so
        // a restored setup can point at a folder we can no longer read, which would strand
        // the user in an empty library with the wizard skipped. If no configured ROMs
        // folder is actually reachable, drop setupComplete for this session so the wizard
        // re-runs (and re-requests the permission); finishSetup re-arms it.
        // Only when there IS a ROMs folder to lose. A launcher-prepared install has none (see
        // adoptPreparedSetup), and romsAccessible counts an empty list as lost, which would put
        // the wizard straight back after the skip.
        if (setupComplete.value && romsDirs.value.isNotEmpty() && !romsAccessible(this, romsDirs.value)) {
            setupComplete.value = false
            setupRecoveryNeeded.value = true
        }
        com.armsx2.StartupTrace.mark("roms-access-check")
        // Renderer + upscale now live in the Settings tier (global ∘ per-game);
        // ConfigStore.loadGlobal() also one-time-seeds them from the legacy
        // "renderer"/"upscaleFloat" prefs. Read the global baseline for the
        // pre-launch UI; applyRendererPrefs re-resolves per-game at boot.
        com.armsx2.config.ConfigStore.loadGlobal().let { g0 ->
            renderer.value = g0.renderer
            upscale.value = g0.upscaleFloat
            // customDriverId/orientation now live in the Settings tier too (ConfigStore
            // one-time-seeds them from the legacy "customDriverId"/"ui.orientation" prefs).
            // Seed the pre-launch driver mirror from the global baseline; applyRendererPrefs
            // re-resolves per-game at boot.
            customDriverId.value = g0.customDriverId.takeIf { it.isNotBlank() }
        }
        // Restore the saved mode before the frontend is first drawn in this process.
        // Missing preferences still resolve to Off; never write that default over a choice.
        InGameOverlay.applyStoredOsdMode()
        com.armsx2.StartupTrace.mark("config-global")
        surface.value = EmulationSurface(this)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.statusBarColor = android.graphics.Color.TRANSPARENT
        window.navigationBarColor = android.graphics.Color.TRANSPARENT
        // Light is the only light theme; System follows the OS and every colour theme is dark.
        // Written as an else rather than one branch per mode so adding a hue can't silently
        // give it the wrong system-bar contrast.
        val startupTheme = com.armsx2.ui.theme.ThemePreferences.mode.value
        val initialLightSystemBars = when {
            com.armsx2.ui.theme.InterfacePreferences.psOne -> true
            // System AND Material You both defer light/dark to the OS, so the bars follow it too.
            startupTheme.followsSystemDarkMode ->
                resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK !=
                    Configuration.UI_MODE_NIGHT_YES
            startupTheme == com.armsx2.ui.theme.ThemeMode.Light -> true
            else -> false
        }
        WindowInsetsControllerCompat(window, window.decorView).let { controller ->
            controller.show(WindowInsetsCompat.Type.systemBars())
            controller.isAppearanceLightStatusBars = initialLightSystemBars
            controller.isAppearanceLightNavigationBars = initialLightSystemBars
            controller.systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
        ViewCompat.requestApplyInsets(window.decorView)

        // Sustained Performance Mode (API 24+): holds a steady, thermally-
        // sustainable clock instead of boost-then-throttle. GOOD for long sessions
        // on thermally-limited devices, but it CAPS the peak clock — which hurts
        // peak-hungry games (e.g. GoW2's VU1) that need max MHz in the moment. So
        // it's OPT-IN, default OFF (pref "ui.sustainedPerf"); most users want peak.
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.N &&
            prefs.getBoolean("ui.sustainedPerf", false)) {
            runCatching { window.setSustainedPerformanceMode(true) }
        }

        // ADPF CPU clock hint (experimental, default OFF): re-assert the saved state to native
        // before any game runs. Referencing NativeApp also loads the native lib (static init).
        runCatching { kr.co.iefriends.pcsx2.NativeApp.setAdpfEnabled(prefs.getBoolean("ui.adpf", false)) }

        // Defer asset copy + emucore init until setup is complete. On the
        // first-ever run, `systemDir` isn't picked yet at onCreate time —
        // so initializeOnce would resolve to the app-private fallback and
        // wedge `EmuFolders::AppRoot` there for the rest of the process,
        // even after the user finishes the wizard. Memcards then read
        // from the wrong dir on first boot ("scary empty cards"); next
        // app launch picks up the correct path from prefs and saves
        // re-appear. Gating on setupComplete avoids the misroute.
        //
        // Idempotent guard: kickoffEmucoreInit checks emucoreInitDone so
        // setupComplete flipping multiple times (re-entry via cog button
        // doesn't toggle it back to false, but be defensive) only fires
        // the heavy init once.
        if (setupComplete.value) {
            kickoffEmucoreInit()
        }
        // else: setContent's LaunchedEffect(setupComplete.value) below
        // calls kickoffEmucoreInit when the wizard finishes.
        com.armsx2.StartupTrace.mark("emucore-kickoff")

        val glVersion = getSupportedGLESVersion(this)

        if (glVersion < 3.1) {
            eState.value = EmuState.RENDER_UNSUPPORTED
            println("RENDER_UNSUPPORTED")
        }

        if (isAndroidEmulator()) {
            eState.value = EmuState.EMULATOR_UNSUPPORTED
            println("DEVICE_UNSUPPORTED")
        }
        handleExternalLaunchIntent(intent)
        installAnimationSpeed()
        com.armsx2.StartupTrace.mark("pre-setContent")
        // One-shot first-draw mark, so the trace says whether the launch stall was onCreate or the
        // first Compose composition — they need completely different fixes and the ANR-style flash
        // looks the same either way.
        window.decorView.viewTreeObserver.addOnPreDrawListener(
            object : android.view.ViewTreeObserver.OnPreDrawListener {
                override fun onPreDraw(): Boolean {
                    window.decorView.viewTreeObserver.removeOnPreDrawListener(this)
                    com.armsx2.StartupTrace.mark("first-draw")
                    return true
                }
            },
        )
        setPageContent {
            com.armsx2.ui.theme.Armsx2Theme {
            val themedWindowBackground = androidx.compose.material3.MaterialTheme.colorScheme.background
            androidx.compose.runtime.SideEffect {
                window.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(themedWindowBackground.toArgb()))
            }
            // Keep the library/menu immersive (nav bar hidden, swipe-transient) just like
            // in-game, so it doesn't sit on top of the toolbar. Bars stay visible only where
            // reliable system UI is genuinely needed: the setup wizard, the touch-layout
            // editor, and the unsupported-hardware error screens. (Previously `showLibrary`
            // and plain STOPPED forced the bar on for the whole library.)
            val showSystemBars = wantsSystemBars()
            val themeMode = com.armsx2.ui.theme.ThemePreferences.mode.value
            val darkTheme = when {
                com.armsx2.ui.theme.InterfacePreferences.psOne -> false
                themeMode.followsSystemDarkMode -> androidx.compose.foundation.isSystemInDarkTheme()
                themeMode == com.armsx2.ui.theme.ThemeMode.Light -> false
                else -> true // every colour theme is a dark theme
            }
            androidx.compose.runtime.SideEffect {
                applySystemBarTheme(darkTheme = darkTheme, showSystemBars = showSystemBars)
            }
            // Auto-update-on-launch (github sideload flavor only, opt-in via the App-tab toggle,
            // default off). Renders nothing unless a newer GitHub release is found on boot, then
            // pops the update prompt. Play flavor's AutoUpdateGate is a no-op stub.
            if (com.armsx2.BuildConfig.IN_APP_UPDATER) {
                com.armsx2.update.AutoUpdateGate()
            }
            // First-time setup deferral: when the wizard finishes and
            // setupComplete flips to true, kick off the heavy emucore
            // init now that `MainActivityRuntime.systemDir` reflects the user's pick.
            // The kickoff helper is idempotent (emucoreInitDone latch),
            // so this firing AFTER an onCreate-time call (returning user
            // with setupComplete already true) is a no-op.
            androidx.compose.runtime.LaunchedEffect(setupComplete.value) {
                if (setupComplete.value) {
                    kickoffEmucoreInit()
                }
            }

            // One-time notice when setup was re-shown because a restored config
            // pointed at a folder we can no longer read (see the recovery check in
            // onCreate). Explains why the wizard reappeared.
            androidx.compose.runtime.LaunchedEffect(setupRecoveryNeeded.value) {
                if (setupRecoveryNeeded.value) {
                    android.widget.Toast.makeText(
                        applicationContext,
                        "Couldn't open your saved game folder. This can happen after reinstalling or restoring a backup. Please re-select it.",
                        android.widget.Toast.LENGTH_LONG,
                    ).show()
                    setupRecoveryNeeded.value = false
                }
            }

            androidx.compose.runtime.LaunchedEffect(
                setupComplete.value,
                nativeReady.value,
                pendingExternalLaunch.value,
                pendingLaunch.value,
            ) {
                launchPendingExternalGameIfReady()
            }

            // Setup wizard runs once. After it persists prefs and flips
            // setupComplete the main emulator UI takes over. Re-entering
            // setup requires clearing app data (or wiping the prefs key).
            if (!setupComplete.value || setupEditorVisible.value) {
                com.armsx2.ui.onboarding.OnboardingScreen()
            } else if (setupComplete.value) {
                // Per-game play-time tracking: count while RUNNING, accumulate on
                // pause / stop / background. Keyed on the serial too so the session
                // re-arms once currentGame resolves shortly after launch.
                androidx.compose.runtime.LaunchedEffect(eState.value, currentGame.value?.serial) {
                    if (eState.value == EmuState.RUNNING)
                        PlayTime.startSession(currentGame.value?.serial)
                    else
                        PlayTime.endSession()
                }
                // Capture achievement progress while the game is loaded. Only the achievements panel
                // used to do this, so the library showed nothing for anyone who never opened it. The
                // core cannot be asked about a game it has not loaded, so the numbers have to be
                // taken now: once shortly after the set resolves, then on a slow poll so a killed
                // process still leaves a recent figure behind, and once more on the way out of
                // RUNNING (pausing or quitting) to bank whatever was earned since.
                androidx.compose.runtime.LaunchedEffect(eState.value, currentGame.value?.serial) {
                    val serial = currentGame.value?.serial
                    if (eState.value != EmuState.RUNNING) {
                        // Still paused here, not yet shut down, so the set is still queryable.
                        withContext(Dispatchers.Default) { com.armsx2.AchievementsProgress.snapshot(serial) }
                        return@LaunchedEffect
                    }
                    // The set is not loaded at the instant the VM starts running; RA resolves it
                    // over the network a moment later. snapshot() no-ops until it is there.
                    delay(ACHIEVEMENT_SNAPSHOT_FIRST_MS)
                    while (true) {
                        withContext(Dispatchers.Default) { com.armsx2.AchievementsProgress.snapshot(serial) }
                        delay(ACHIEVEMENT_SNAPSHOT_POLL_MS)
                    }
                }
                // Drop the emulated-keyboard IME when the VM stops. Reactive off eState for the
                // same reason as the orientation effect below: three separate paths set STOPPED,
                // and a sink view left holding focus would keep the keyboard over the library.
                androidx.compose.runtime.LaunchedEffect(eState.value) {
                    if (eState.value == EmuState.STOPPED) {
                        SoftKeyboard.release(this@MainActivityRuntime)
                    }
                }
                // Library music follows the same signal from the other side: it plays only
                // with no VM up, and a booting game silences it. Driven off eState rather
                // than from the launch/stop call sites for the same reason as the effects
                // around it — several paths reach each state and one of them always gets
                // forgotten.
                androidx.compose.runtime.LaunchedEffect(eState.value, com.armsx2.LibraryMusic.enabled.value) {
                    if (eState.value == EmuState.STOPPED) {
                        // RETRY, don't fire once. LibraryMusic defers to whatever is already
                        // playing, and on a cold boot that is OUR OWN splash: boot_intro.mp4
                        // carries an audio track and MainActivity is launched from the video's
                        // completion callback, so the stream is still tearing down when this
                        // first runs. A single attempt loses that race and never retries —
                        // eState stays STOPPED — which made music work only after a game had
                        // been launched and exited. Retrying rides out the handover while
                        // still leaving a genuinely-playing app (Spotify, a podcast) alone
                        // once the attempts run out.
                        // Poll for up to ~12s. On game EXIT the emulator's OWN Oboe/SPU2 stream can
                        // take several seconds to fully release; start() politely defers while
                        // AudioManager still reports audio active (so it never stomps Spotify/a
                        // podcast), so 6×700ms (~4.2s) wasn't long enough for that teardown and the
                        // music stayed silent until the user toggled it off/on. A longer, finer poll
                        // rides out the handover; a genuinely-playing third-party app just runs the
                        // poll out and is left alone.
                        repeat(24) {
                            com.armsx2.LibraryMusic.start(this@MainActivityRuntime)
                            if (com.armsx2.LibraryMusic.isPlaying()) return@LaunchedEffect
                            kotlinx.coroutines.delay(500)
                        }
                    } else {
                        com.armsx2.LibraryMusic.stop(this@MainActivityRuntime)
                    }
                }
                // In-game pause music: the mirror image of the above — it plays only while a
                // frontend surface covers a running game, and goes quiet the moment the game
                // resumes. Both the pause menu AND the in-game manager screens count, because
                // openInGameScreen() closes the menu as it opens Settings/Achievements/etc., and
                // sitting in those is exactly the long silence this exists to fill.
                //
                // Driven off the same states the overlay itself is drawn from rather than from
                // InGameOverlay.open()/close(), for the reason the comment above gives: many paths
                // reach each state (back button, menu button, hotkey, dismissInGameScreen, a boot
                // that force-closes the overlay) and hooking them individually always misses one.
                val pauseMenuUp = WindowImpl.overlayVisible.value || WindowImpl.inGameScreen.value != null
                androidx.compose.runtime.LaunchedEffect(pauseMenuUp, com.armsx2.PauseMusic.enabled.value) {
                    if (pauseMenuUp) {
                        // start() plays immediately now (no active-audio deference — the game's own
                        // stream stays open-but-silent behind the overlay). A couple of light
                        // retries only cover a transient MediaPlayer prepare hiccup.
                        repeat(3) {
                            com.armsx2.PauseMusic.start(this@MainActivityRuntime)
                            if (com.armsx2.PauseMusic.isPlaying()) return@LaunchedEffect
                            kotlinx.coroutines.delay(250)
                        }
                    } else {
                        com.armsx2.PauseMusic.stop()
                    }
                }
                // Screen orientation follows whichever tier is live: a running game's per-game
                // rotation, the library's global one. Driven reactively off currentGame rather
                // than from each site that mutates it — THREE paths clear it (stop-to-library,
                // startBios, external-launch intent) and only stop-to-library re-applied, so a
                // per-game landscape lock leaked into the library and left the global setting
                // looking dead until the app was killed. Keyed on the same settingsKey
                // applyEmulationOrientation resolves with, so it re-fires exactly when the
                // resolved tier changes. The explicit calls elsewhere are kept: they fire on
                // the non-Compose paths (boot, settings edit) without waiting for recomposition.
                androidx.compose.runtime.LaunchedEffect(currentGame.value?.settingsKey) {
                    // Also restore the OSD on game switches and when a direct boot's
                    // identity becomes known. The renderer itself reads persisted modes.
                    InGameOverlay.applyStoredOsdMode()
                    instance?.applyEmulationOrientation()
                }
                // Keep Android's high-refresh vote scoped to an active VM. PAUSED
                // remains active because the in-game overlay is also where users
                // toggle Low Latency Mode; clearing/re-requesting on every overlay
                // open would cause needless display-mode churn.
                androidx.compose.runtime.LaunchedEffect(
                    eState.value, currentGame.value?.settingsKey, surface.value
                ) {
                    val gameActive =
                        eState.value == EmuState.RUNNING || eState.value == EmuState.PAUSED
                    surface.value?.setGameActive(gameActive)
                }
                // Second-screen placement follows the run state, the touch-layout editor (so it
                // can be edited where it is drawn) and the CTR companion, which takes precedence.
                val dualInGame = eState.value == EmuState.RUNNING || eState.value == EmuState.PAUSED
                val dualEdit = com.armsx2.ui.touch.TouchControls.editMode.value
                val dualCompanion = com.armsx2.companion.CtrCompanion.showing.value
                androidx.compose.runtime.LaunchedEffect(
                    dualInGame, dualEdit, dualCompanion, DualScreen.mode.value, DualScreen.libraryArt.value,
                    DualScreen.settingsOnSecondary.value,
                    com.armsx2.ui.settings.SettingsHelp.openOnMain.intValue > 0,
                ) {
                    dualScreen.update(dualInGame, dualEdit, dualCompanion)
                }
                // When the app is reopened, Android first shows the screenshot it took as the app
                // left, until the app draws. With Big Picture as the start screen, leaving from the
                // library (B, then Back) saved the library, which flashed up before Big Picture.
                // While the next start will open somewhere other than what is on screen, take no
                // screenshot: Android shows the plain start-up background instead.
                val recentsRoute = com.armsx2.navigation.UiNavigator.route.value
                val recentsBigPicture = com.armsx2.ui.bigpicture.BigPicturePreferences.opensOnStart()
                androidx.compose.runtime.LaunchedEffect(recentsRoute, recentsBigPicture, dualInGame) {
                    runCatching {
                        setRecentsScreenshotEnabled(
                            dualInGame || !recentsBigPicture ||
                                recentsRoute == com.armsx2.navigation.AppRoute.BigPicture,
                        )
                    }
                }
                WindowImpl.Window {
                    if (surface.value != null) {
                        // Keep focus on the SurfaceView while gameplay is active.
                        // Activity-level key dispatch no longer depends on Compose
                        // focus, but the surface still needs focus for IME/pointer
                        // interoperability and to keep frontend focus transitions
                        // deterministic.
                        //
                        // Keying only on surface.value (which is created once at
                        // onCreate and never reassigned) meant focus was grabbed
                        // a single time at startup and never again — so launching
                        // a game from the library left the surface un-focused on
                        // the STOPPED->RUNNING transition. Android's focus
                        // traversal then ate the first few physical face-button
                        // presses (A->confirm, B->back move focus in) before the
                        // surface finally took focus, which is why users had to
                        // mash Cross/Triangle a few times to "wake" the pad and
                        // Square (no traversal fallback) appeared totally dead.
                        // Re-key on eState + showLibrary so focus follows the
                        // launch transition; skip while an overlay is open (the
                        // effect below owns focus in that case).
                        androidx.compose.runtime.LaunchedEffect(
                            surface.value, eState.value, WindowImpl.showLibrary.value
                        ) {
                            if (eState.value == EmuState.RUNNING &&
                                !WindowImpl.showLibrary.value &&
                                !WindowImpl.overlayVisible.value
                            ) {
                                surface.value?.isFocusable = true
                                surface.value?.isFocusableInTouchMode = true
                                runCatching { focusRequester.requestFocus() }
                            }
                        }
                        // Controller menu nav: the embedded game SurfaceView holds
                        // Android-level focus, and while an embedded View has focus
                        // the D-pad bypasses Compose's focus system entirely (so the
                        // pause overlay can never receive it). When the overlay opens,
                        // drop the SurfaceView's View-level focusability + clear its
                        // focus so Android focus moves into the Compose tree and the
                        // overlay's requestFocus can take it. Restore it (and re-grab
                        // game input) when the overlay closes.
                        // The surface must release Android focus whenever the pad
                        // drives the frontend — either a Compose surface covers a
                        // running game (frontendCovers) OR no game is running at all
                        // (the root library + every manager/settings sub-screen). If
                        // the focusable surface kept focus at rest it would swallow
                        // the synthetic D-pad meant for those Compose screens.
                        val frontendOwnsFocus = WindowImpl.frontendCovers ||
                            eState.value != EmuState.RUNNING
                        androidx.compose.runtime.LaunchedEffect(frontendOwnsFocus) {
                            val sv = surface.value
                            if (frontendOwnsFocus) {
                                sv?.isFocusableInTouchMode = false
                                sv?.isFocusable = false
                                sv?.clearFocus()
                            } else {
                                sv?.isFocusable = true
                                sv?.isFocusableInTouchMode = true
                                if (eState.value == EmuState.RUNNING)
                                    runCatching { focusRequester.requestFocus() }
                                // Invariant: the pause overlay is the only thing
                                // that keeps the game paused from the UI. When it
                                // closes, make sure the VM is running again —
                                // several close paths (applying a controller/
                                // settings profile, swap disc) left it PAUSED with
                                // NO overlay shown, so the game looked "frozen"
                                // until the user re-opened the menu and hit Resume.
                                // Library manages its own run state; touch-layout
                                // edit mode is intentionally kept paused for a
                                // stable editing screen (it resumes on exit, see
                                // TouchControls.exitEditMode). No-op if running.
                                if (eState.value == EmuState.PAUSED &&
                                    !WindowImpl.showLibrary.value &&
                                    !com.armsx2.ui.touch.TouchControls.editMode.value
                                ) {
                                    resume()
                                }
                            }
                        }
                        // ★ The REAL stuck-resume backstop. The block above cannot serve as one:
                        // it sits in the `else` of LaunchedEffect(frontendOwnsFocus), and reaching
                        // that `else` requires frontendOwnsFocus == false, i.e. eState was already
                        // RUNNING — so its `if (eState == PAUSED)` can only fire in the sliver
                        // between composition and coroutine start, never in the state it was
                        // written for. Keyed on the actual stuck condition instead, and it RETRIES:
                        // the native resume() only acts when the VM is exactly Paused and there is
                        // no retry anywhere, so a resume issued a moment too early is simply lost.
                        val stuckPaused = !WindowImpl.frontendCovers &&
                            eState.value == EmuState.PAUSED &&
                            !WindowImpl.showLibrary.value &&
                            !com.armsx2.ui.touch.TouchControls.editMode.value
                        androidx.compose.runtime.LaunchedEffect(stuckPaused) {
                            if (!stuckPaused) return@LaunchedEffect
                            // The normal close path posts its resume after a 220 ms dismiss
                            // animation, so let that win first; only then start nudging.
                            repeat(4) {
                                kotlinx.coroutines.delay(700)
                                if (eState.value != EmuState.PAUSED || WindowImpl.frontendCovers ||
                                    WindowImpl.showLibrary.value ||
                                    com.armsx2.ui.touch.TouchControls.editMode.value
                                ) return@LaunchedEffect
                                println("@@ANDROID_RESUME_RETRY@@ attempt=$it eState=${eState.value}")
                                resume()
                            }
                        }
                        val displayedSurface = surface.value!!
                        if (DualScreen.gameOnSecondary.value) {
                            // The SurfaceView lives in the second-screen Presentation. Hand it
                            // over only once AndroidView has left the composition, and take it
                            // back before a replacement session surface is hosted.
                            androidx.compose.runtime.DisposableEffect(displayedSurface) {
                                dualScreen.hostSurface(displayedSurface)
                                onDispose { dualScreen.releaseSurface(displayedSurface) }
                            }
                            Box(Modifier
                                .focusable(!frontendOwnsFocus)
                                .focusRequester(focusRequester)
                                .fillMaxSize()
                                .pointerInput(Unit) {
                                    detectTapGestures(onPress = {
                                        com.armsx2.ui.touch.TouchControls.onSurfaceTouched()
                                    })
                                })
                        } else
                        androidx.compose.runtime.key(displayedSurface.ownerToken) {
                        AndroidView(factory = {
                            // Back from the second screen: AndroidView cannot adopt a view that
                            // still has a parent.
                            (displayedSurface.parent as? android.view.ViewGroup)?.removeView(displayedSurface)
                            displayedSurface
                        }, modifier = Modifier
                            // Drop the surface from the focus system while ANY
                            // Compose frontend surface (pause overlay, in-game
                            // manager/Save-Load screen, memcard dialog, library) is
                            // open, or while no game is running, so it can't hold or
                            // steal focus away from that surface's controller nav.
                            .focusable(!frontendOwnsFocus)
                            .focusRequester(focusRequester)
                            .fillMaxSize()
                            .pointerInput(Unit) {
                                // In-game pausing moved OFF the surface-wide
                                // long-press: it fired on accidental presses in
                                // empty screen space. The pause overlay now opens
                                // via long-press on the invisible PAUSE hotspot
                                // widget between the DPad and face buttons (see
                                // TouchControlsOverlay.PauseWidget). Long-press
                                // here only toggles the toolbar when no game is
                                // up (games-list screen).
                                //
                                // onPress fires on every initial pointer down on
                                // the surface (events that don't land on a touch
                                // button — the buttons consume their own touches).
                                // Any such tap means the user is using the screen,
                                // so unlatch any controller-mode hide so the touch
                                // controls reappear. onPress doesn't consume the
                                // gesture; long-press detection continues to run.
                                detectTapGestures(
                                    onPress = {
                                        com.armsx2.ui.touch.TouchControls.onSurfaceTouched()
                                    },
                                    onLongPress = {
                                        if (eState.value != EmuState.RUNNING &&
                                            eState.value != EmuState.PAUSED) {
                                            WindowImpl.toolbarVisible.value = !WindowImpl.toolbarVisible.value
                                        }
                                    },
                                )
                            })
                        com.armsx2.ui.touch.GunCrosshair()
                        }
                    }

                    if (eState.value == EmuState.STOPPED || eState.value == EmuState.RENDER_UNSUPPORTED || eState.value == EmuState.EMULATOR_UNSUPPORTED) {
                        Box(Modifier
                            .fillMaxSize()
                            .background(Colors.surface.value)) {
                            if (eState.value == EmuState.EMULATOR_UNSUPPORTED) {
                                Box(Modifier.align(Alignment.Center)) {
                                    Column {
                                        Image(LineAwesomeIcons.Android, "",
                                            colorFilter = ColorFilter.tint(Colors.pasx2_blue),
                                            modifier = Modifier
                                                .size(150.dp)
                                                .align(Alignment.CenterHorizontally)
                                        )
                                        Text(
                                            "Android Emulator is not supported", fontSize = 22.sp, color = Colors.pasx2_blue,
                                            modifier = Modifier.align(Alignment.CenterHorizontally)
                                        )
                                        Text(
                                            "Please use a physical device", fontSize = 22.sp, color = Colors.pasx2_blue,
                                            modifier = Modifier.align(Alignment.CenterHorizontally)
                                        )
                                    }
                                }
                            } else {
                                // Games list — replaces the old runtime-test panel.
                                // The tests still run automatically on first composition
                                // (above); their results are now available via the bug
                                // toolbar button instead of taking up the main screen.
                                androidx.compose.runtime.key("library-root") {
                                    com.armsx2.navigation.AppNavigation()
                                }
                            }
                        }
                    }
                }
            }

            // "<friend> is now online", over whatever is on screen.
            //
            // At the Compose root rather than inside the library's nav host, because in a game
            // the library is not composed at all — the same banner has to serve both. This
            // replaces the emulator OSD message that used to handle the in-game case: the OSD is
            // text only, so it could never show an avatar, and it looked nothing like the
            // library's version of the same event.
            androidx.compose.foundation.layout.Box(
                Modifier.fillMaxSize(),
                contentAlignment = Alignment.TopCenter,
            ) {
                com.armsx2.ui.friends.FriendOnlineBanner()
            }
            }
        }
    }

    // Physical buttons currently held down. Drives two-button hotkey combos
    // (e.g. Select + R1) — kept current at the top of dispatchKeyEvent so a
    // combo's modifier can be checked the instant its main key is pressed.
    private val heldKeys = HashSet<Int>()
    private val deviceHeldKeys = HashMap<Int, MutableSet<Int>>()
    private val runtimeHotkeyConsumed = HashSet<Pair<Int, Int>>()
    private val pendingSingleHotkeys = HashMap<Pair<Int, Int>, ControllerMappings.SysHotkey>()
    private val axisHotkeyHeld = HashMap<Int, MutableSet<Int>>()

    private fun hotkeyOwnsButton(deviceId: Int, code: Int) = (deviceId to code) in runtimeHotkeyConsumed

    // Hold-BACK-to-exit (Dolphin-style) timer. Instance-scoped because
    // dispatchKeyEvent is an Activity method; the posted runnable is cancelled on
    // BACK release so it only fires on a genuine hold.
    private val backHoldHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private var backHoldRunnable: Runnable? = null

    // Nintendo Joy-Cons report EVERY button (d-pad, face, SL/SR) as KEYCODE_UNKNOWN —
    // Android ships no key layout for vendor 0x057E, so the keyCode is always 0 and the
    // buttons differ ONLY by their raw scanCode (emulog-150 confirmed: 20+ distinct presses,
    // all code=0). Synthesise a stable, distinct keycode from the scanCode so each Joy-Con
    // button flows through the normal keyCode capture/dispatch path — bind it once in the
    // remap menu and it sticks. Gated to 0x057E so no other controller is affected; the
    // 0x10000 base sits far above any real Android keycode so it can never collide.
    private fun effectiveKeyCode(event: KeyEvent): Int {
        if (event.keyCode == KeyEvent.KEYCODE_UNKNOWN && event.scanCode != 0 &&
            InputDevice.getDevice(event.deviceId)?.vendorId == 0x057E) {
            return 0x10000 + event.scanCode
        }
        return event.keyCode
    }

    private val controllerKeyDevices = HashSet<Int>()
    private val controllerHolds = ControllerHoldTracker()

    private fun releaseControllerHold(action: ControllerHoldTracker.Action) {
        when (action) {
            ControllerHoldTracker.Action.FAST_FORWARD -> applyFastForward(false)
            ControllerHoldTracker.Action.REWIND -> com.armsx2.core.Ps1Emulation.setRewindActive(false)
            ControllerHoldTracker.Action.GYRO -> gyroActive.value = false
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        // Joy-Con buttons all arrive as KEYCODE_UNKNOWN (no Android key layout for 0x057E,
        // so keyCode is always 0 — emulog-150). Rewrite to a stable scanCode-derived keycode
        // ONCE here and re-dispatch, so EVERY downstream path — bind-capture, nav, AND the
        // in-game Compose binding lookup reached via super.dispatchKeyEvent — sees the same
        // real, matchable key. One seam beats patching each path; gated to 0x057E inside
        // effectiveKeyCode() so no other controller is touched. Re-entry is single (the
        // synthetic keycode is no longer UNKNOWN, so it doesn't rewrite again).
        val effKc = effectiveKeyCode(event)
        if (effKc != event.keyCode) {
            return dispatchKeyEvent(
                KeyEvent(
                    event.downTime, event.eventTime, event.action, effKc, event.repeatCount,
                    event.metaState, event.deviceId, event.scanCode, event.flags, event.source,
                ),
            )
        }
        val kc = event.keyCode
        val deviceKeys = deviceHeldKeys.getOrPut(event.deviceId) { HashSet() }
        val newKeyPress = event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0 && kc !in deviceKeys
        val keyIdentity = event.deviceId to kc
        val deferredSingle = if (event.action == KeyEvent.ACTION_UP) pendingSingleHotkeys.remove(keyIdentity) else null
        val consumedRelease = event.action == KeyEvent.ACTION_UP && runtimeHotkeyConsumed.remove(keyIdentity)
        if (kc != KeyEvent.KEYCODE_UNKNOWN) {
            when (event.action) {
                KeyEvent.ACTION_DOWN -> { heldKeys.add(kc); deviceKeys.add(kc) }
                KeyEvent.ACTION_UP -> { heldKeys.remove(kc); deviceKeys.remove(kc) }
            }
        }
        // Track the active gamepad so PS2 rumble routes to its vibrator.
        if (event.deviceId >= 0 && (ControllerMotion.isControllerDevice(event.deviceId) || isPadSourceKey(event))) {
            controllerKeyDevices.add(event.deviceId)
            NativeApp.sRumbleDeviceId = event.deviceId
        }
        // Controller-input diagnostic (ARMSX2_JOYCON): dump the device once + this key.
        logControllerDeviceOnce(event.deviceId)
        logControllerKey(event)
        if (event.action == KeyEvent.ACTION_UP &&
            controllerHolds.release(event.deviceId, kc, ::releaseControllerHold)) return true
        if (consumedRelease && deferredSingle == null) return true
        if (event.action == KeyEvent.ACTION_DOWN && !newKeyPress && keyIdentity in runtimeHotkeyConsumed) return true
        // #254 Emulated USB keyboard. When a game runs with the USB HID keyboard
        // attached (Settings.usbKeyboard, e.g. EQOA / Konami-keyboard titles),
        // forward physical/Bluetooth keyboard key events to it. Gated so it only
        // fires for real keyboard-source keys while the game is front-and-centre —
        // NOT while (re)binding, and NOT while any menu/overlay is up (those need
        // normal D-pad/confirm nav). Only a mappable keyboard key is consumed;
        // everything else (and all gamepad buttons) falls through to the pad /
        // hotkey / nav handling below unchanged.
        if (forwardKeyToUsbKeyboard(event, kc)) {
            return true
        }
        val appHotkeysAllowed = appHotkeysMenuAllowed()
        if (newKeyPress && kc in setOf(com.armsx2.input.AppHotkeys.SELECT, com.armsx2.input.AppHotkeys.START) && appHotkeysAllowed) {
            stopNavRepeat()
            com.armsx2.ui.settings.SettingsControllerNav.setScrollVelocity(0f)
            com.armsx2.ui.home.HomeInputController.scroll(0f)
        }
        if (com.armsx2.input.AppHotkeys.handle(event, newKeyPress, appHotkeysAllowed,
                ::openAppHotkeyPage, ::handleAppStartTap)) return true
        // System-hotkey capture (from the Hotkeys tab). Handled here, not in
        // Compose, so it can capture KEYCODE_BACK and back-paddle keys (the back
        // dispatcher swallows those before they'd reach onPreviewKeyEvent).
        // Press one button to bind it; press a second while holding the first to
        // bind a combo (first = modifier, second = main key).
        val capturing = ControllerMappings.captureHotkey.value
        if (capturing != null) {
            ControllerMappings.captureHotkeyButton(event)?.let { binding ->
                if (binding.modifierCode == KeyEvent.KEYCODE_UNKNOWN)
                    ControllerMappings.bindHotkey(capturing, binding.keyCode)
                else ControllerMappings.bindHotkeyCombo(capturing, binding.modifierCode, binding.keyCode)
                ControllerMappings.endHotkeyCapture()
            }
            return true // Capture owns both presses AND all their releases.
        }
        // Pad-button capture (Controls screen): bind here — like the hotkey capture above —
        // instead of via Compose's onPreviewKeyEvent, because the bind prompt is no longer a
        // focus-stealing dialog (a Dialog window would swallow controller keys before Compose or
        // this handler saw them — the 2.6.0 "can't remap buttons" bug). Bind the first real key
        // press; swallow down+up so nav (B = exit, A = confirm) can't fire mid-capture.
        val padCapture = ControllerMappings.capturePadAction.value
        if (padCapture != null) {
            if (kc != KeyEvent.KEYCODE_UNKNOWN && event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                padCapture(kc)
            }
            return true
        }
        // Pad-button capture (Pad tab): let every key fall through to Compose's
        // onPreviewKeyEvent so ANY button binds — without this the overlay nav
        // below eats B (exit), A (confirm), Y, D-pad and L1/R1 before they reach
        // the binder. Normal nav resumes the moment capture ends.
        if (ControllerMappings.padCapturing.value) {
            // The event is already scanCode-rewritten at the top (Joy-Con code=0 → synthetic),
            // so Compose's binder and the in-game lookup both see the same real key.
            return super.dispatchKeyEvent(event)
        }
        // Inline confirmations own input ahead of the library and drawer.
        val confirmNav = com.armsx2.ui.settings.SettingsControllerNav
        val confirmLayer = confirmNav.activeLayer.value
        if (confirmLayer?.startsWith("confirm-overlay:") == true && controllerDrivesFrontend()) {
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                when (kc) {
                    KeyEvent.KEYCODE_DPAD_LEFT -> confirmNav.moveSpatial(-1, 0)
                    KeyEvent.KEYCODE_DPAD_RIGHT -> confirmNav.moveSpatial(1, 0)
                    KeyEvent.KEYCODE_DPAD_UP -> confirmNav.move(-1)
                    KeyEvent.KEYCODE_DPAD_DOWN -> confirmNav.move(1)
                    KeyEvent.KEYCODE_BUTTON_A, KeyEvent.KEYCODE_DPAD_CENTER,
                    KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> confirmNav.confirm()
                    KeyEvent.KEYCODE_BUTTON_B, KeyEvent.KEYCODE_BACK -> {
                        if (confirmNav.selectById("$confirmLayer.cancel")) confirmNav.confirm()
                    }
                }
            }
            return true
        }
        if (com.armsx2.ui.settings.SettingsControllerNav.activeLayer.value?.startsWith("controller-type:") == true) {
            val pickerNav = com.armsx2.ui.settings.SettingsControllerNav
            when (kc) {
                KeyEvent.KEYCODE_DPAD_UP -> { if (newKeyPress) pickerNav.move(-1); return true }
                KeyEvent.KEYCODE_DPAD_DOWN -> { if (newKeyPress) pickerNav.move(1); return true }
                KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT,
                KeyEvent.KEYCODE_BUTTON_L1, KeyEvent.KEYCODE_BUTTON_R1 -> return true
                KeyEvent.KEYCODE_BUTTON_A, KeyEvent.KEYCODE_DPAD_CENTER,
                KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                    if (newKeyPress) pickerNav.confirm()
                    return true
                }
                KeyEvent.KEYCODE_BUTTON_B, KeyEvent.KEYCODE_BACK -> {
                    if (newKeyPress) com.armsx2.ui.settings.ControllerTypePickerNav.back()
                    return true
                }
            }
        }
        if (com.armsx2.ui.settings.SettingsControllerNav.activeLayer.value == null &&
            !com.armsx2.navigation.UiNavigator.drawerOpen.value &&
            !com.armsx2.ui.home.LibraryKeyboard.visible.value &&
            !com.armsx2.ui.settingshub.SettingsSearch.visible.value &&
            com.armsx2.ui.settingshub.SettingsCategoryNav.reorderKey?.invoke(
                kc, event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) == true
        ) return true
        // Reserve Start for the main UI menu before Android/Compose can treat
        // it as a generic confirm button and launch the selected game.
        if (kc == KeyEvent.KEYCODE_BUTTON_START && controllerDrivesFrontend() &&
            !com.armsx2.ui.home.CollectionsInputController.active()) {
            // Eligible Start taps are handled on release above. A hold never opens/dismisses UI.
            return true
        }
        // L1/R1 flick between settings tabs (as the old Refresh UI did). Handled here, not in
        // Compose, because a shoulder button never reaches a Composable — the overlay nav
        // further down consumes gamepad keys first (same reason the capture handlers above
        // live here). The hook is non-null ONLY while the settings screen is composed, so
        // in-game L1/R1 still goes to the pad untouched. Placed after the capture blocks so
        // binding a shoulder button still works.
        if (kc == KeyEvent.KEYCODE_BUTTON_L1 || kc == KeyEvent.KEYCODE_BUTTON_R1) {
            val controllerTabs = com.armsx2.ui.settings.ControllerSections.cycle
            if (controllerTabs != null) {
                // Sidebar Controls owns its section tabs, including when opened over
                // a game. Capture handlers above retain first refusal for L/R binds.
                val blocked = com.armsx2.ui.settings.SettingsControllerNav.activeLayer.value != null ||
                    com.armsx2.navigation.UiNavigator.drawerOpen.value ||
                    com.armsx2.ui.home.LibraryKeyboard.visible.value ||
                    com.armsx2.ui.settingshub.SettingsSearch.visible.value ||
                    com.armsx2.ui.common.ShaderParamsEditor.visible
                if (!blocked && newKeyPress)
                    controllerTabs(if (kc == KeyEvent.KEYCODE_BUTTON_L1) -1 else 1)
                // Consume release/repeat too: no leak to gameplay or background Settings.
                return true
            }
            val cycleTab = com.armsx2.ui.settingshub.SettingsCategoryNav.cycle
            if (cycleTab != null) {
                if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0)
                    cycleTab(if (kc == KeyEvent.KEYCODE_BUTTON_L1) -1 else 1)
                // Swallow the UP too, so a stray shoulder release can't leak to the pad.
                return true
            }
        }
        // Hold the hardware/software BACK button to exit the app (Dolphin-style).
        // Scoped to IN-GAME with no overlay/menu up — where a short BACK press does
        // nothing today (it's swallowed) — so it can't disturb library/menu back
        // navigation. Behind a default-on pref. Handles BACK from ANY source
        // (handheld back buttons are often gamepad-sourced). Diagnostic log so a
        // device where it "does nothing" reveals whether BACK even arrives + the gate.
        if (kc == KeyEvent.KEYCODE_BACK) {
            // If the user bound BACK to a hotkey (e.g. Menu), that binding WINS — do
            // not hijack it for hold-to-exit. (Regression fix: hold-back consumed
            // BACK before the hotkey dispatch below, killing a BACK-bound Menu key.)
            val backBoundToHotkey =
                ControllerMappings.isHotkeyKeyOrModifier(KeyEvent.KEYCODE_BACK)
            val inGame = eState.value == EmuState.RUNNING &&
                !WindowImpl.overlayVisible.value && !WindowImpl.showLibrary.value
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0)
                println("@@ANDROID_HOLDBACK@@ back_down source=0x${Integer.toHexString(event.source)} inGame=$inGame backBound=$backBoundToHotkey pref=${prefs.getBoolean("ui.holdBackToExit", true)}")
            if (!backBoundToHotkey && inGame && prefs.getBoolean("ui.holdBackToExit", true)) {
                when (event.action) {
                    KeyEvent.ACTION_DOWN -> if (event.repeatCount == 0) {
                        backHoldRunnable?.let { backHoldHandler.removeCallbacks(it) }
                        val r = Runnable {
                            // Re-check state at fire time — the game may have been
                            // paused or an overlay opened during the hold.
                            if (eState.value == EmuState.RUNNING &&
                                !WindowImpl.overlayVisible.value &&
                                !WindowImpl.showLibrary.value
                            ) {
                                println("@@ANDROID_HOLDBACK@@ firing exitApp")
                                exitApp()
                            }
                            backHoldRunnable = null
                        }
                        backHoldRunnable = r
                        backHoldHandler.postDelayed(r, 700)
                    }
                    KeyEvent.ACTION_UP -> {
                        val shortPress = backHoldRunnable != null
                        backHoldRunnable?.let { backHoldHandler.removeCallbacks(it) }
                        backHoldRunnable = null
                        if (shortPress) {
                            com.armsx2.ui.emulation.EmulationMenuInputController.open()
                        }
                    }
                }
                return true
            }
        }
        // Pressure modifier (hold): while the bound button is down, pressure-capable
        // PS2 buttons report a soft press (see sendKeyAction / TouchControls). Consume
        // it so it's neither forwarded to the PS2 nor fired as a one-shot hotkey.
        // Single-button binding only (combos keep their normal hotkey behaviour).
        run {
            val pm = ControllerMappings.SysHotkey.PRESSURE_MOD
            if (ControllerMappings.matchesSingleHotkey(pm, kc)) {
                when (event.action) {
                    KeyEvent.ACTION_DOWN -> com.armsx2.ui.touch.TouchControls.pressureModifierHeld.value = true
                    KeyEvent.ACTION_UP -> com.armsx2.ui.touch.TouchControls.pressureModifierHeld.value = false
                }
                return true
            }
        }
        // Controller search keyboard (library). While it's up it owns the pad —
        // directional input arrives via the motion path (fireNavMove, so the RP6 HAT
        // and the stick both work); here we take the face buttons: A presses the
        // highlighted key, X backspaces, B/Back closes. D-pad keys are handled too for
        // pads that report the D-pad as KEYCODE_DPAD_*. Placed before every other
        // frontend handler so nothing leaks to the grid behind it.
        if (com.armsx2.ui.home.LibraryKeyboard.visible.value) {
            if (event.action == KeyEvent.ACTION_DOWN) {
                when (kc) {
                    KeyEvent.KEYCODE_DPAD_UP -> com.armsx2.ui.home.LibraryKeyboard.move(0, -1)
                    KeyEvent.KEYCODE_DPAD_DOWN -> com.armsx2.ui.home.LibraryKeyboard.move(0, 1)
                    KeyEvent.KEYCODE_DPAD_LEFT -> com.armsx2.ui.home.LibraryKeyboard.move(-1, 0)
                    KeyEvent.KEYCODE_DPAD_RIGHT -> com.armsx2.ui.home.LibraryKeyboard.move(1, 0)
                    KeyEvent.KEYCODE_BUTTON_A, KeyEvent.KEYCODE_DPAD_CENTER,
                    KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER ->
                        if (event.repeatCount == 0) com.armsx2.ui.home.LibraryKeyboard.press()
                    KeyEvent.KEYCODE_BUTTON_X ->
                        if (event.repeatCount == 0) com.armsx2.ui.home.LibraryKeyboard.backspace()
                    KeyEvent.KEYCODE_BUTTON_B, KeyEvent.KEYCODE_BACK ->
                        if (event.repeatCount == 0) com.armsx2.ui.home.LibraryKeyboard.close()
                }
            }
            return true
        }
        // Settings search, result-browse mode (reached once the on-screen keyboard is dismissed
        // with Done — the keyboard block above owns input while it's up). D-pad moves the result
        // selection, A jumps to the setting, Y re-opens the keyboard, B closes. Owns the pad so
        // nothing leaks to the settings screen behind.
        if (com.armsx2.ui.home.CollectionsInputController.active()) {
            return com.armsx2.ui.home.CollectionsInputController.key(event)
        }
        if (com.armsx2.ui.settingshub.SettingsSearch.visible.value) {
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                when (kc) {
                    KeyEvent.KEYCODE_DPAD_UP -> com.armsx2.ui.settingshub.SettingsSearch.move(-1)
                    KeyEvent.KEYCODE_DPAD_DOWN -> com.armsx2.ui.settingshub.SettingsSearch.move(1)
                    KeyEvent.KEYCODE_BUTTON_A, KeyEvent.KEYCODE_DPAD_CENTER,
                    KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER ->
                        com.armsx2.ui.settingshub.SettingsSearch.activate()
                    KeyEvent.KEYCODE_BUTTON_Y ->
                        com.armsx2.ui.settingshub.SettingsSearch.reopenKeyboard()
                    KeyEvent.KEYCODE_BUTTON_B, KeyEvent.KEYCODE_BACK ->
                        com.armsx2.ui.settingshub.SettingsSearch.close()
                }
            }
            return true
        }
        // Shader-parameter editor. Owns the pad while it's up, ahead of the pause menu it
        // was opened from — otherwise the menu behind keeps the input and the editor is
        // read-only (which is exactly what shipped in vc1150). Placed AFTER the keyboard
        // block above on purpose: naming a preset hands input to LibraryKeyboard, and it
        // must keep it until it closes.
        if (com.armsx2.ui.common.ShaderParamsEditor.visible) {
            val editor = com.armsx2.ui.common.ShaderParamsEditor
            val down = event.action == KeyEvent.ACTION_DOWN
            when (kc) {
                // Repeats allowed on the adjust/move axes: holding a direction should walk
                // a 900-row list and sweep a 2000-step range, not step once per press.
                KeyEvent.KEYCODE_DPAD_UP -> { if (down) editor.move(0, -1); return true }
                KeyEvent.KEYCODE_DPAD_DOWN -> { if (down) editor.move(0, 1); return true }
                KeyEvent.KEYCODE_DPAD_LEFT -> { if (down) editor.move(-1, 0); return true }
                KeyEvent.KEYCODE_DPAD_RIGHT -> { if (down) editor.move(1, 0); return true }
                KeyEvent.KEYCODE_BUTTON_A, KeyEvent.KEYCODE_DPAD_CENTER,
                KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                    if (down && event.repeatCount == 0) editor.confirm()
                    return true
                }
                KeyEvent.KEYCODE_BUTTON_B, KeyEvent.KEYCODE_BACK -> {
                    if (down && event.repeatCount == 0) editor.back()
                    return true
                }
                // Swallow the rest: nothing behind this screen may act on a stray button.
                else -> return true
            }
        }
        // Memory-card dialog (opened from the library). Touch mode blocks Compose
        // D-pad focus, so it's driven by the manual nav model (same as the
        // settings tabs). Any direction steps the control list; A activates; B closes.
        if (com.armsx2.ui.MemoryCardManager.visible.value) {
            val nav = com.armsx2.ui.settings.SettingsControllerNav
            if (event.action == KeyEvent.ACTION_DOWN)
                android.util.Log.d("ARMSX2_MCNAV", "key kc=$kc (${KeyEvent.keyCodeToString(kc)}) repeat=${event.repeatCount}")
            when (kc) {
                KeyEvent.KEYCODE_BUTTON_B, KeyEvent.KEYCODE_BACK -> {
                    if (event.action == KeyEvent.ACTION_DOWN)
                        com.armsx2.ui.MemoryCardManager.visible.value = false
                    return true
                }
                KeyEvent.KEYCODE_BUTTON_A, KeyEvent.KEYCODE_DPAD_CENTER,
                KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                    if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0)
                        nav.confirm()
                    return true
                }
                KeyEvent.KEYCODE_DPAD_UP -> {
                    if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0)
                        nav.moveSpatial(0, -1)
                    return true
                }
                KeyEvent.KEYCODE_DPAD_DOWN -> {
                    if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0)
                        nav.moveSpatial(0, 1)
                    return true
                }
                KeyEvent.KEYCODE_DPAD_LEFT -> {
                    if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0)
                        nav.moveSpatial(-1, 0)
                    return true
                }
                KeyEvent.KEYCODE_DPAD_RIGHT -> {
                    if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0)
                        nav.moveSpatial(1, 0)
                    return true
                }
                else -> return super.dispatchKeyEvent(event)
            }
        }
        if (WindowImpl.overlayVisible.value) {
            // Pause menu two-zone nav (EmulationMenuInputController): the left tab
            // rail is walked with Up/Down (Left steps into the content pane); the
            // content pane's controls are SettingsControllerNav registry items that
            // move()/confirm() drive. L1/R1 cycle tabs from anywhere; Y jumps to the
            // Options tab; B backs out (content → tabs → resume). Edge-triggered.
            val emu = com.armsx2.ui.emulation.EmulationMenuInputController
            val down = event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0
            val handled = when (kc) {
                KeyEvent.KEYCODE_DPAD_LEFT -> { if (down) emu.move(-1, 0); true }
                KeyEvent.KEYCODE_DPAD_RIGHT -> { if (down) emu.move(1, 0); true }
                KeyEvent.KEYCODE_DPAD_UP -> { if (down) emu.move(0, -1); true }
                KeyEvent.KEYCODE_DPAD_DOWN -> { if (down) emu.move(0, 1); true }
                KeyEvent.KEYCODE_BUTTON_L1 -> { if (down) emu.tab(-1); true }
                KeyEvent.KEYCODE_BUTTON_R1 -> { if (down) emu.tab(1); true }
                KeyEvent.KEYCODE_BUTTON_X -> { if (down) emu.nextOption(); true }
                KeyEvent.KEYCODE_BUTTON_Y -> { if (down) emu.open(com.armsx2.ui.emulation.EmulationMenuTab.Options); true }
                KeyEvent.KEYCODE_BUTTON_A,
                KeyEvent.KEYCODE_DPAD_CENTER,
                KeyEvent.KEYCODE_ENTER,
                KeyEvent.KEYCODE_NUMPAD_ENTER -> { emu.confirmKey(event); true }
                KeyEvent.KEYCODE_BUTTON_B,
                KeyEvent.KEYCODE_BACK -> { if (down) emu.back(); true }
                else -> false
            }
            if (handled) return true
        }
        if (controllerDrivesFrontend()) {
            val library = com.armsx2.ui.emulation.GameLibraryInputController
            if (library.active()) {
                val firstDown = event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0
                when (kc) {
                    KeyEvent.KEYCODE_DPAD_UP -> if (firstDown) library.move(-1)
                    KeyEvent.KEYCODE_DPAD_DOWN -> if (firstDown) library.move(1)
                    KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT -> Unit
                    KeyEvent.KEYCODE_BUTTON_A, KeyEvent.KEYCODE_DPAD_CENTER,
                    KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> if (firstDown) library.confirm()
                    KeyEvent.KEYCODE_BUTTON_Y -> if (firstDown) library.search()
                    KeyEvent.KEYCODE_BUTTON_B, KeyEvent.KEYCODE_BACK -> if (firstDown) WindowImpl.dismissGameLibrary()
                    else -> return super.dispatchKeyEvent(event)
                }
                return true
            }
            // Big Picture owns the pad while it shows, under the same conditions as the library
            // below. The Thor's D-pad and stick arrive as motion (see fireNavMove); these are the
            // buttons, and the D-pad of pads that send keys.
            if (!WindowImpl.overlayVisible.value &&
                WindowImpl.inGameScreen.value == null &&
                !com.armsx2.navigation.UiNavigator.drawerOpen.value &&
                !DualScreen.settingsOnSecondary.value &&
                com.armsx2.ui.bigpicture.BigPictureInput.active()
            ) {
                val bp = com.armsx2.ui.bigpicture.BigPictureInput
                val down = event.action == KeyEvent.ACTION_DOWN
                val firstDown = down && event.repeatCount == 0
                when (kc) {
                    KeyEvent.KEYCODE_DPAD_LEFT -> if (down) bp.move(-1, 0)
                    KeyEvent.KEYCODE_DPAD_RIGHT -> if (down) bp.move(1, 0)
                    KeyEvent.KEYCODE_DPAD_UP -> if (down) bp.move(0, -1)
                    KeyEvent.KEYCODE_DPAD_DOWN -> if (down) bp.move(0, 1)
                    // The shoulders step through Big Picture's looks.
                    KeyEvent.KEYCODE_BUTTON_L1 -> if (firstDown) bp.cycleLook(-1)
                    KeyEvent.KEYCODE_BUTTON_R1 -> if (firstDown) bp.cycleLook(1)
                    // The triggers jump by letter: R2 forward, L2 back. Pads whose triggers are
                    // axes do the same in handleBigPictureTriggers.
                    KeyEvent.KEYCODE_BUTTON_L2 -> if (firstDown) bp.jumpLetter(-1)
                    KeyEvent.KEYCODE_BUTTON_R2 -> if (firstDown) bp.jumpLetter(1)
                    KeyEvent.KEYCODE_BUTTON_A, KeyEvent.KEYCODE_DPAD_CENTER,
                    KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> if (firstDown) bp.confirm()
                    // Y opens the highlighted game's settings; X swaps the view. Start opens the main
                    // settings (handleAppStartTap).
                    // X steps through the views: carousel, wheel (right), wheel (left), bottom row.
                    KeyEvent.KEYCODE_BUTTON_X -> if (firstDown) bp.toggleView()
                    KeyEvent.KEYCODE_BUTTON_Y -> if (firstDown) bp.options()
                    // B does not leave Big Picture (the Exit Big Picture tile in its settings does).
                    KeyEvent.KEYCODE_BUTTON_B, KeyEvent.KEYCODE_BACK -> Unit
                    // Menu does what Start does here: the main settings.
                    KeyEvent.KEYCODE_MENU -> if (firstDown) bp.settings()
                    else -> return super.dispatchKeyEvent(event)
                }
                return true
            }
            // Library COVER grid/list/shelf gets the dedicated data-driven spatial
            // model (HomeInputController). It must yield when something is layered
            // ON TOP of the library — the nav drawer, an in-game manager screen, or
            // the pause overlay — so those own the pad instead of the grid behind.
            // Settings open on the second screen owns the pad; the library behind it stays put
            // and the keys fall through to the SettingsControllerNav registry below.
            if (!WindowImpl.overlayVisible.value &&
                WindowImpl.inGameScreen.value == null &&
                !com.armsx2.navigation.UiNavigator.drawerOpen.value &&
                !DualScreen.settingsOnSecondary.value &&
                com.armsx2.ui.home.HomeInputController.active()
            ) {
                // The Menu hotkey opens settings for the highlighted cover.
                if (ControllerMappings.hotkeyFor(kc) == ControllerMappings.SysHotkey.MENU) {
                    if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0)
                        com.armsx2.ui.home.HomeInputController.openSelectedSettings()
                    return true
                }
                // Y (Triangle) opens the highlighted game's long-press menu, the controller
                // equivalent of long-press (play, settings, cheats, add to home screen...). It used
                // to be swallowed here and do nothing: the library search it once opened (#267) is
                // reached from the Search row instead. Matches ARMSX2/ARMSX3.
                if (kc == KeyEvent.KEYCODE_BUTTON_Y) {
                    if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                        // Dual Screen tab option: Settings on the other screen, library stays on this one.
                        if (DualScreen.ySettingsAvailable()) {
                            com.armsx2.MenuSfx.play(com.armsx2.MenuSfx.Event.SUBMENU)
                            DualScreen.settingsOnSecondary.value = true
                        } else {
                            com.armsx2.ui.home.HomeInputController.openSelectedMenu()
                        }
                    }
                    return true
                }
                // These drive the touch-only toolbar toggles so the whole library is
                // controller-reachable: X cycles the view mode (Grid → List → Shelf —
                // "all 3 modes").
                if (kc == KeyEvent.KEYCODE_BUTTON_X) {
                    if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0)
                        com.armsx2.ui.home.HomeInputController.cycleLayout()
                    return true
                }
                // Select is only used when Y is given to the second screen's Settings: it opens the
                // menu Y would have opened.
                if (kc == KeyEvent.KEYCODE_BUTTON_SELECT) {
                    if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0 &&
                        DualScreen.ySettingsAvailable()
                    ) com.armsx2.ui.home.HomeInputController.openSelectedMenu()
                    return true
                }
                // The shoulders walk the A-Z bar: R1 to the next letter, L1 back.
                if (kc == KeyEvent.KEYCODE_BUTTON_L1 || kc == KeyEvent.KEYCODE_BUTTON_R1) {
                    if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0)
                        com.armsx2.ui.home.HomeInputController
                            .jumpLetter(forward = kc == KeyEvent.KEYCODE_BUTTON_R1)
                    return true
                }
                val handled = when (kc) {
                    KeyEvent.KEYCODE_DPAD_LEFT -> event.action != KeyEvent.ACTION_DOWN || run {
                        if (event.repeatCount == 0) {
                            val now = SystemClock.uptimeMillis()
                            if (!shouldSuppressUiNav(kc, fromAxis = false, now)) {
                                recordUiNav(kc, fromAxis = false)
                                com.armsx2.ui.home.HomeInputController.move(-1, 0)
                            }
                        }
                        true
                    }
                    KeyEvent.KEYCODE_DPAD_RIGHT -> event.action != KeyEvent.ACTION_DOWN || run {
                        if (event.repeatCount == 0) {
                            val now = SystemClock.uptimeMillis()
                            if (!shouldSuppressUiNav(kc, fromAxis = false, now)) {
                                recordUiNav(kc, fromAxis = false)
                                com.armsx2.ui.home.HomeInputController.move(1, 0)
                            }
                        }
                        true
                    }
                    KeyEvent.KEYCODE_DPAD_UP -> event.action != KeyEvent.ACTION_DOWN || run {
                        if (event.repeatCount == 0) {
                            val now = SystemClock.uptimeMillis()
                            if (!shouldSuppressUiNav(kc, fromAxis = false, now)) {
                                recordUiNav(kc, fromAxis = false)
                                com.armsx2.ui.home.HomeInputController.move(0, -1)
                            }
                        }
                        true
                    }
                    KeyEvent.KEYCODE_DPAD_DOWN -> event.action != KeyEvent.ACTION_DOWN || run {
                        if (event.repeatCount == 0) {
                            val now = SystemClock.uptimeMillis()
                            if (!shouldSuppressUiNav(kc, fromAxis = false, now)) {
                                recordUiNav(kc, fromAxis = false)
                                com.armsx2.ui.home.HomeInputController.move(0, 1)
                            }
                        }
                        true
                    }
                    KeyEvent.KEYCODE_BUTTON_A,
                    KeyEvent.KEYCODE_DPAD_CENTER,
                    KeyEvent.KEYCODE_ENTER,
                    KeyEvent.KEYCODE_NUMPAD_ENTER -> com.armsx2.ui.home.HomeInputController.confirmKey(event)
                    KeyEvent.KEYCODE_BUTTON_B,
                    KeyEvent.KEYCODE_BACK -> event.action != KeyEvent.ACTION_DOWN ||
                        com.armsx2.ui.home.HomeInputController.back()
                    else -> false
                }
                if (handled) return true
            }
            // Everything else layered over/instead of the game — the nav drawer,
            // an in-game manager/Save-Load/settings screen, a library sub-screen,
            // and every root manager/settings screen — is driven through the manual
            // SettingsControllerNav REGISTRY, the exact model the memory-card dialog
            // and the settings rows already use. Compose's own focus system is NOT
            // usable here: the game view is an embedded SurfaceView, so the Compose
            // tree never reliably holds Android focus and synthetic D-pad keys go
            // nowhere. Instead every navigable control on these screens registers
            // itself via Modifier.controllerFocusable(id, onConfirm, onLeft, onRight)
            // (position tracked by onGloballyPositioned), and here we step the
            // registry directly: Up/Down move between rows, Left/Right adjust the
            // focused control's value (falling back to horizontal move when it has
            // no adjust action, e.g. the memcard's Slot 1 / Slot 2), A confirms, B
            // dismisses the topmost surface.
            val nav = com.armsx2.ui.settings.SettingsControllerNav
            // Dual Screen tab option: Y on the sidebar's Settings opens it on the other screen,
            // the same as Y from the library grid.
            if (kc == KeyEvent.KEYCODE_BUTTON_Y &&
                com.armsx2.navigation.UiNavigator.drawerOpen.value &&
                nav.currentSelectedId() == "drawer.Settings" &&
                DualScreen.ySettingsAvailable()
            ) {
                if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                    com.armsx2.MenuSfx.play(com.armsx2.MenuSfx.Event.SUBMENU)
                    com.armsx2.navigation.UiNavigator.drawerOpen.value = false
                    DualScreen.settingsOnSecondary.value = true
                }
                return true
            }
            // Settings' vertical tab list (wide screens) has its own moves; it passes on the rest.
            val rail = com.armsx2.ui.settingshub.SettingsCategoryNav.railMove
            when (kc) {
                // Held Up/Down repeat through the settings tab list and its tab's rows (the list
                // handles both); elsewhere they still step once per press.
                KeyEvent.KEYCODE_DPAD_UP -> {
                    com.armsx2.ui.settingshub.SettingsCategoryNav.navHeld = event.action == KeyEvent.ACTION_DOWN
                    if (event.action == KeyEvent.ACTION_DOWN && rail?.invoke(0, -1) != true &&
                        event.repeatCount == 0) nav.moveSpatial(0, -1)
                    return true
                }
                KeyEvent.KEYCODE_DPAD_DOWN -> {
                    com.armsx2.ui.settingshub.SettingsCategoryNav.navHeld = event.action == KeyEvent.ACTION_DOWN
                    if (event.action == KeyEvent.ACTION_DOWN && rail?.invoke(0, 1) != true &&
                        event.repeatCount == 0) nav.moveSpatial(0, 1)
                    return true
                }
                KeyEvent.KEYCODE_DPAD_LEFT -> {
                    if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0 && rail?.invoke(-1, 0) != true) {
                        if (!nav.adjust(-1)) nav.moveSpatial(-1, 0)
                    }
                    return true
                }
                KeyEvent.KEYCODE_DPAD_RIGHT -> {
                    if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0 && rail?.invoke(1, 0) != true) {
                        if (!nav.adjust(1)) nav.moveSpatial(1, 0)
                    }
                    return true
                }
                KeyEvent.KEYCODE_BUTTON_A,
                KeyEvent.KEYCODE_DPAD_CENTER,
                KeyEvent.KEYCODE_ENTER,
                KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                    // A is how a value changes now that the arrows only navigate, so a held A
                    // repeats on a slider to walk its value; everywhere else it fires once.
                    if (event.action == KeyEvent.ACTION_DOWN &&
                        (event.repeatCount == 0 || nav.currentSelectedId()?.startsWith("slider:") == true)) nav.confirm()
                    return true
                }
                KeyEvent.KEYCODE_BUTTON_B,
                KeyEvent.KEYCODE_BACK -> {
                    if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) handleFrontendBack()
                    return true
                }
            }
        }
        // Runtime: bound system hotkeys. Caught here so back-button bindings work
        // (and aren't eaten by the back handler).
        if (eState.value == EmuState.RUNNING && !controllerDrivesFrontend()) {
            val down = newKeyPress || deferredSingle != null
            val hotkey = deferredSingle ?: ControllerMappings.matchHotkey(kc,
                if (event.action == KeyEvent.ACTION_DOWN) deviceKeys else deviceKeys + kc)
            if (newKeyPress && hotkey != null) {
                val codes = ControllerMappings.hotkeyButtonCodes(hotkey)
                if (codes.size == 1 && ControllerMappings.participatesInHotkeyCombo(kc) &&
                    hotkey !in setOf(ControllerMappings.SysHotkey.FAST_FORWARD,
                        ControllerMappings.SysHotkey.REWIND, ControllerMappings.SysHotkey.GYRO_HOLD)) {
                    // One-shot singles sharing a chord button fire on release only
                    // if the second button never completes that chord.
                    pendingSingleHotkeys[keyIdentity] = hotkey
                    runtimeHotkeyConsumed.add(keyIdentity)
                    return true
                }
                codes.forEach { code ->
                    pendingSingleHotkeys.remove(event.deviceId to code)
                    runtimeHotkeyConsumed.add(event.deviceId to code)
                    if (codes.size == 2) {
                        controllerHolds.release(event.deviceId, code, ::releaseControllerHold)
                        // The first component may already be held in the game.
                        // Release its gameplay mapping before the shortcut takes over.
                        dispatchGameplayKey(KeyEvent(event.downTime, event.eventTime,
                            KeyEvent.ACTION_UP, code, 0, event.metaState, event.deviceId,
                            0, event.flags, event.source))
                    }
                }
            }
            when (hotkey) {
                // Pressure modifier is a hold, handled (and consumed) earlier in
                // dispatchKeyEvent; it never reaches this one-shot action switch.
                ControllerMappings.SysHotkey.PRESSURE_MOD -> {}
                ControllerMappings.SysHotkey.MENU -> {
                    if (down) InGameOverlay.toggle()
                    return true
                }
                ControllerMappings.SysHotkey.OPEN_CHEATS -> {
                    if (down) openCheatsForRunningGame()
                    return true
                }
                ControllerMappings.SysHotkey.SWAP_DISC -> {
                    if (down) promptSwapDisc()
                    return true
                }
                ControllerMappings.SysHotkey.SCREENSHOT -> {
                    if (down) com.armsx2.Screenshots.capture(applicationContext)
                    return true
                }
                // Through the shared helpers, not an inline thread: they are what report the
                // outcome on the OSD, and the hotkey is the path most likely to be pressed with
                // no menu open to show anything at all.
                ControllerMappings.SysHotkey.SAVE_STATE -> {
                    if (down) saveState()
                    return true
                }
                ControllerMappings.SysHotkey.LOAD_STATE -> {
                    if (down) loadState()
                    return true
                }
                ControllerMappings.SysHotkey.CYCLE_SLOT -> {
                    if (down) cycleSaveSlot()
                    return true
                }
                ControllerMappings.SysHotkey.TEXTURE_DUMP -> {
                    if (down && event.repeatCount == 0) toggleTextureDump()
                    return true
                }
                ControllerMappings.SysHotkey.TOGGLE_OSD -> {
                    if (down && event.repeatCount == 0) hotkeyToast(InGameOverlay.cycleOsd())
                    return true
                }
                ControllerMappings.SysHotkey.GYRO_TOGGLE -> {
                    if (down && event.repeatCount == 0) toggleGyro()
                    return true
                }
                ControllerMappings.SysHotkey.GYRO_RECENTER -> {
                    if (down && event.repeatCount == 0) recenterGyro()
                    return true
                }
                ControllerMappings.SysHotkey.TOGGLE_KEYBOARD -> {
                    if (down && event.repeatCount == 0) toggleSoftKeyboard()
                    return true
                }
                ControllerMappings.SysHotkey.GYRO_HOLD -> {
                    if (down && !vmStopInProgress && event.repeatCount == 0 && controllerHolds.press(
                            event.deviceId, kc, ControllerHoldTracker.Action.GYRO, ControllerMappings.hotkeyButtonCodes(ControllerMappings.SysHotkey.GYRO_HOLD)))
                        gyroActive.value = true
                    return true
                }
                ControllerMappings.SysHotkey.FAST_FORWARD -> {
                    if (down && !vmStopInProgress && event.repeatCount == 0 && controllerHolds.press(
                            event.deviceId, kc, ControllerHoldTracker.Action.FAST_FORWARD, ControllerMappings.hotkeyButtonCodes(ControllerMappings.SysHotkey.FAST_FORWARD))) {
                        fastForwardToggleActive = false
                        applyFastForward(true)
                    }
                    return true
                }
                ControllerMappings.SysHotkey.FAST_FORWARD_TOGGLE -> {
                    // Press once to lock fast-forward (Turbo) on, press again to return
                    // to the user's current limiter mode. Shared with the on-screen
                    // fast-forward touch button (FastForwardWidget).
                    if (down && event.repeatCount == 0) toggleFastForward()
                    return true
                }
                ControllerMappings.SysHotkey.REWIND -> {
                    if (down && !vmStopInProgress && event.repeatCount == 0) {
                        if (!com.armsx2.config.Ps1SettingsStore.active(applicationContext).rewind) {
                            com.armsx2.ui.WelcomeBanner.show(
                                "Rewind is off. Turn it on in Settings › App › Rewind"
                            )
                            return true
                        }
                        if (controllerHolds.press(event.deviceId, kc, ControllerHoldTracker.Action.REWIND, ControllerMappings.hotkeyButtonCodes(ControllerMappings.SysHotkey.REWIND)))
                            com.armsx2.core.Ps1Emulation.setRewindActive(true)
                    }
                    return true
                }
                ControllerMappings.SysHotkey.SLOW_DOWN -> {
                    if (down && event.repeatCount == 0) toggleSlowDown()
                    return true
                }
                ControllerMappings.SysHotkey.RES_UP -> {
                    if (down) stepResolution(1)
                    return true
                }
                ControllerMappings.SysHotkey.RES_DOWN -> {
                    if (down) stepResolution(-1)
                    return true
                }
                ControllerMappings.SysHotkey.ACHIEVEMENTS -> {
                    if (down) com.armsx2.ui.emulation.EmulationMenuInputController.open(com.armsx2.ui.emulation.EmulationMenuTab.Options)
                    return true
                }
                ControllerMappings.SysHotkey.CLOSE_GAME -> {
                    if (down) closeGame()
                    return true
                }
                ControllerMappings.SysHotkey.QUIT_APP -> {
                    // Stop the VM (flushes memcards/savestate), then finish the app once
                    // the VM has fully unwound — never finish inline (stop() is async).
                    if (down && event.repeatCount == 0) exitApp()
                    return true
                }
                ControllerMappings.SysHotkey.SAVE_AND_EXIT -> {
                    // Write an autosave state, THEN close the game — the frontend "exit"
                    // case (Cocoon/ES-DE) that returns to the launcher without losing
                    // progress. closeGame() applies the exit-to-launcher opt-in.
                    if (down) closeGame(saveAutosave = true)
                    return true
                }
                ControllerMappings.SysHotkey.RESET_GAME -> {
                    if (down) restart()
                    return true
                }
                null -> {}
            }
        }
        // Gameplay buttons take the shortest path after every higher-priority
        // frontend/capture/hotkey owner has declined them. This avoids routing
        // ABXY through View -> Compose -> onKeyEvent before the JNI pad write.
        if (dispatchGameplayKey(event)) return true
        return super.dispatchKeyEvent(event)
    }

    /**
     * Is this key event from something that should drive the emulated pad?
     *
     * Gamepad / joystick / d-pad sources only, so a hardware keyboard, the BACK button
     * and system keys keep their normal behaviour (dispatchGameplayKey returning true
     * for them would swallow the event). Virtual devices (deviceId < 0) are allowed
     * through deliberately: that covers `adb shell input keyevent` and this class's own
     * synthetic re-dispatches (the Joy-Con keycode rewrite, the HAT->D-pad synthesis).
     *
     * The DEVICE is consulted as a fallback, not just the event's source word: several
     * handhelds and BT pads route some buttons (typically Start/Select/back-paddles, and
     * whole pads driven by a keyboard key layout) as SOURCE_KEYBOARD-only key events even
     * though the InputDevice behind them is a gamepad. Trusting the event word alone made
     * those buttons dead in-game while the rest of the same pad worked.
     */
    private fun isPadSourceKey(event: KeyEvent): Boolean {
        if (event.deviceId < 0 ||
            event.isFromSource(InputDevice.SOURCE_GAMEPAD) ||
            event.isFromSource(InputDevice.SOURCE_JOYSTICK) ||
            event.isFromSource(InputDevice.SOURCE_DPAD)
        ) return true
        val src = InputDevice.getDevice(event.deviceId)?.sources ?: return false
        return (src and InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD ||
            (src and InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK
    }

    /** Pad-plumbing trace, off unless `adb shell setprop log.tag.ARMSX-PAD DEBUG`.
     *  Lazy so the string is never built when the tag is off. */
    private inline fun padTrace(msg: () -> String) {
        if (android.util.Log.isLoggable(PAD_TRACE_TAG, android.util.Log.DEBUG))
            android.util.Log.d(PAD_TRACE_TAG, msg())
    }

    /** Route one gameplay key edge directly from Activity dispatch to the native pad. */
    private fun dispatchGameplayKey(event: KeyEvent): Boolean {
        if (eState.value != EmuState.RUNNING || controllerDrivesFrontend()) return false
        val type = when (event.action) {
            KeyEvent.ACTION_DOWN -> KeyEventType.KeyDown
            KeyEvent.ACTION_UP -> KeyEventType.KeyUp
            else -> return false
        }
        val physicalCode = event.keyCode
        if (physicalCode == KeyEvent.KEYCODE_UNKNOWN) return false
        // Controller keys only. A hardware keyboard's arrows / Enter must keep reaching
        // the frontend, and BACK must keep its system behaviour — returning true here for
        // a non-pad key would swallow it.
        if (!isPadSourceKey(event)) {
            padTrace { "key rejected src=0x%08x id=%d code=%d".format(event.source, event.deviceId, physicalCode) }
            return false
        }

        // Local co-op routing and macro precedence exactly match the old Compose
        // onKeyEvent path; only the dispatch layer has changed.
        val port = com.armsx2.input.PadRouter.portForDevice(event.deviceId)
        com.armsx2.ui.touch.TouchControls.macroForPhysicalCode(physicalCode)?.let { macro ->
            com.armsx2.ui.touch.TouchControls.fireMacro(
                macro, "pad$port", type == KeyEventType.KeyDown,
            ) { code, pressed ->
                sendKeyAction(
                    if (pressed) KeyEventType.KeyDown else KeyEventType.KeyUp,
                    code, port,
                )
            }
            return true
        }

        val target = ControllerMappings.targetForPhysical(physicalCode, port) ?: run {
            padTrace { "key unmapped id=${event.deviceId} code=$physicalCode port=$port" }
            return false
        }
        padTrace { "key id=${event.deviceId} code=$physicalCode -> pad $target port=$port $type" }
        if (ControllerMappings.isTurboTarget(target, port)) {
            handleTurbo(physicalCode, type, target, port)
        } else {
            sendKeyAction(type, target, port)
        }
        return true
    }

    /** #254: forward a hardware keyboard KeyEvent to the emulated USB keyboard.
     *  Returns true (event consumed) only when the game runs with the USB
     *  keyboard attached, the event comes from a real keyboard, no menu/overlay
     *  or binding capture is active, and the native side accepted the key (i.e.
     *  it mapped to a HID usage). Otherwise returns false so the event keeps
     *  flowing to the normal pad / hotkey / nav handling. */
    private fun forwardKeyToUsbKeyboard(event: KeyEvent, kc: Int): Boolean {
        if (!usbKeyboardActive) return false
        if (eState.value != EmuState.RUNNING) return false
        // Don't steal keys the frontend/menus need for navigation, or while
        // (re)binding a pad button / hotkey.
        if (controllerDrivesFrontend()) return false
        if (com.armsx2.ui.MemoryCardManager.visible.value) return false
        if (ControllerMappings.padCapturing.value ||
            ControllerMappings.captureHotkey.value != null) return false
        // Must be a real keyboard key. SOURCE_KEYBOARD is set for hardware/BT
        // keyboards; gamepad buttons (SOURCE_GAMEPAD) share some keyCodes (the
        // D-pad arrows) so require the keyboard source and reject anything that
        // also claims to be a gamepad/joystick, keeping pad input on its own path.
        if (!event.isFromSource(InputDevice.SOURCE_KEYBOARD)) return false
        if (event.isFromSource(InputDevice.SOURCE_GAMEPAD) ||
            event.isFromSource(InputDevice.SOURCE_JOYSTICK)) return false
        if (kc == KeyEvent.KEYCODE_UNKNOWN) return false
        // Never divert the system Back/Home keys into the emulated keyboard —
        // the user still needs Back to open the overlay / leave the game.
        if (kc == KeyEvent.KEYCODE_BACK || kc == KeyEvent.KEYCODE_HOME) return false
        val pressed = when (event.action) {
            KeyEvent.ACTION_DOWN -> true
            KeyEvent.ACTION_UP -> false
            else -> return false // MULTIPLE etc. — ignore
        }
        return runCatching {
            NativeApp.usbKeyboardKey(0, kc, pressed)
        }.getOrDefault(false)
    }

    /** Cycle the active quick save/load slot 0→9→0 with a brief on-screen note. */
    /** The limiter mode that fast-forward should fall back to when it ends:
     *  Nominal (0) when the frame limiter is on, Unlimited (3) when the user has
     *  turned it off. Mirrors the frame-limit toggle so the two stay in sync. */
    private fun baseLimiterMode(): Int =
        if (InGameOverlay.frameLimitOn.value) 0 else 3

    /** Toggle locked fast-forward (Turbo) on/off — shared by the FAST_FORWARD_TOGGLE
     *  hotkey and the on-screen fast-forward touch button (FastForwardWidget). Restores
     *  the user's base limiter mode when turning off so it stays in sync with the
     *  frame-limit toggle. */
    /** Flip the runtime gyro enable (issue #337). Shared by the GYRO_TOGGLE hotkey and the
     *  edge-triggered (stick/combo) path. Only silences the sensor for this session — the
     *  user's Gyro Mode setting is untouched, so re-enabling restores their configured mode. */
    private fun toggleGyro() {
        controllerHolds.cancel(ControllerHoldTracker.Action.GYRO)
        val on = !gyroActive.value
        gyroActive.value = on
        hotkeyToast(if (on) "Gyro ON" else "Gyro OFF")
    }

    /** Flip `[video] texture_dump` and re-push it. Shared by the TEXTURE_DUMP hotkey and the
     *  edge-triggered (stick/combo) path — the same two call sites gyro uses.
     *
     *  Goes through the settings store rather than a dedicated native toggle, so the state
     *  the hotkey leaves behind is the state the Video tab shows and the state the next
     *  launch restores. NativeApp.toggleTextureDumping() was the PS2 shape of this and was an
     *  empty stub returning false; it is gone. psx/texrep.h. */
    private fun toggleTextureDump() {
        val ctx = applicationContext
        val next = runCatching {
            com.armsx2.config.Ps1SettingsStore.update(ctx, com.armsx2.config.Ps1SettingsStore.activeGameKey) {
                it.copy(textureDump = !it.textureDump)
            }
        }.getOrNull() ?: return

        com.armsx2.core.Ps1Textures.push(ctx, next)
        hotkeyToast(
            if (next.textureDump) {
                "Texture dumping ON -> " + com.armsx2.core.Ps1Textures.dumpDir(ctx, next)
            } else {
                "Texture dumping OFF"
            },
        )
    }

    /** Re-zero the motion neutral. Routed through [gyroRecenterHook] because the sensor
     *  instance is owned by the touch overlay composable, not the runtime. No-op (with a
     *  toast either way) when no gyro session is live, so the binding never feels dead. */
    private fun recenterGyro() {
        val hook = gyroRecenterHook
        if (hook == null) {
            hotkeyToast("Motion not active")
            return
        }
        hook()
        hotkeyToast("Motion recentered")
    }

    fun toggleFastForward() {
        controllerHolds.cancel(ControllerHoldTracker.Action.FAST_FORWARD)
        fastForwardToggleActive = !fastForwardToggleActive
        val on = fastForwardToggleActive
        // Fast-forward supersedes an active slow-down latch (mutually exclusive).
        if (on) slowDownToggleActive = false
        applyFastForward(on)
    }

    /**
     * Push fast-forward to the ARMSX1 core, and only there.
     *
     * NativeApp routes this to ArmSxBackend. Guest-clock deadlines follow the requested
     * multiplier while excess host scanouts are omitted; guest GPU commands still execute.
     * The multiplier is a cap, not a promise on devices that cannot keep up. Audio uses
     * time compression at a fixed Android sample rate unless mute during fast-forward is on.
     *
     * The speed itself is pushed first, so a multiplier changed while the game was running (or
     * while no game was) applies to this engage rather than the next one.
     */
    fun applyFastForward(on: Boolean) {
        com.armsx2.core.Ps1Pacing.push(applicationContext)
        runCatching { NativeApp.setFastForward(on) }
        com.armsx2.ui.GameOsd.setFastForward(
            on,
            com.armsx2.core.Ps1Pacing.fastForwardLabel(applicationContext),
        )
    }

    /** Toggle slow motion (native LimiterModeType::Slomo, ~50% speed). BLOCKED in
     *  RetroAchievements hardcore — slow-mo is a banned advantage there (matching
     *  desktop PCSX2's hardcore restrictions); shows a notice instead of engaging. */
    fun toggleSlowDown() {
        if (InGameOverlay.hardcoreOn.value) {
            slowDownToggleActive = false
            hotkeyToast("Slow Down is disabled in RetroAchievements Hardcore mode")
            return
        }
        slowDownToggleActive = !slowDownToggleActive
        val on = slowDownToggleActive
        // Slow-down supersedes an active fast-forward latch (mutually exclusive).
        if (on) fastForwardToggleActive = false
        runCatching { NativeApp.speedhackLimitermode(if (on) 2 else baseLimiterMode()) }
        hotkeyToast(if (on) "Slow Down ON (50%)" else "Slow Down OFF")
    }

    // Hotkey pop-up feedback (Fast-Forward, etc.). In-game this is drawn by the Compose OSD over
    // the game surface; an Android Toast is the fallback for everywhere else (library, setup).
    // Toasts QUEUE, so toggling a hotkey rapidly stacks a long backlog that blocks the screen —
    // cancel the previous one before showing the next so only the latest shows. Honors
    // "ui.hotkeyToasts" (default on) so they can be silenced entirely.
    private var lastHotkeyToast: android.widget.Toast? = null
    private fun hotkeyToast(text: String) {
        if (!prefs.getBoolean("ui.hotkeyToasts", true)) return
        val inGame = eState.value == EmuState.RUNNING || eState.value == EmuState.PAUSED
        if (inGame && !com.armsx2.ui.WindowImpl.showLibrary.value) {
            com.armsx2.ui.GameOsd.toast(text)
            return
        }
        lastHotkeyToast?.cancel()
        lastHotkeyToast = android.widget.Toast.makeText(this, text, android.widget.Toast.LENGTH_SHORT)
            .also { it.show() }
    }

    /** Quick save / load to the active slot — shared by the SAVE_STATE/LOAD_STATE
     *  hotkeys and the on-screen Save/Load State touch buttons. Runs off the UI thread.
     *
     *  Both report the outcome on the OSD. The JNI call is a parked request that the emulation
     *  thread runs at a frame boundary and can legitimately fail (empty slot, timed-out request),
     *  and with no imgui/FSUI left in the core there was NOTHING anywhere that told the player
     *  which of the two happened — a successful save and a refused one looked identical. */
    fun saveState() {
        val slot = currentSaveSlot.value
        kotlin.concurrent.thread {
            val ok = runCatching { NativeApp.saveStateToSlot(slot) }.getOrDefault(false)
            com.armsx2.ui.GameOsd.toast(if (ok) "State saved to slot $slot" else "Save to slot $slot failed")
        }
    }

    fun loadState(onLoaded: (() -> Unit)? = null) {
        val slot = currentSaveSlot.value
        // auxScope, not eScope: SaveStateGuard may raise a dialog and suspend until the user
        // answers, and eDispatcher's single thread is occupied by the blocking runVMThread()
        // for the whole session (see auxScope's doc comment) — a job parked there would never
        // run. kotlin.concurrent.thread is gone for the same reason the guard is suspend: the
        // prompt has to be awaited, not polled.
        auxScope.launch {
            val outcome = com.armsx2.ui.saves.SaveStateGuard.load(slot)
            when (outcome) {
                com.armsx2.ui.saves.SaveStateGuard.Outcome.Loaded ->
                    com.armsx2.ui.GameOsd.toast("State loaded from slot $slot")
                // The user was warned and declined. Nothing was touched, and saying "cancelled"
                // rather than "failed" matters — they just made a deliberate choice.
                com.armsx2.ui.saves.SaveStateGuard.Outcome.Cancelled ->
                    com.armsx2.ui.GameOsd.toast("Load cancelled")
                com.armsx2.ui.saves.SaveStateGuard.Outcome.Failed ->
                    com.armsx2.ui.GameOsd.toast("Slot $slot is empty")
            }
            // Resume/dismiss only AFTER the load lands. The caller used to resume
            // immediately, which raced the async load (the menu resumed the VM before
            // the state was restored) — that's why "Load" appeared to do nothing.
            //
            // Still fires when the user cancels: the caller's callback is what dismisses the
            // pause menu and resumes the VM, and leaving the session wedged behind a menu
            // would be a worse outcome than the load they declined.
            onLoaded?.let { cb -> android.os.Handler(android.os.Looper.getMainLooper()).post(cb) }
        }
    }

    private fun cycleSaveSlot() {
        val next = (currentSaveSlot.value + 1) % 10
        currentSaveSlot.value = next
        hotkeyToast("Save slot $next")
    }

    /** Step the internal resolution multiplier up/down (1x..5x), apply live, and
     *  persist to the running game's tier — per-game when it has a serial — so it
     *  survives a reboot without bleeding into other titles. */
    private fun stepResolution(dir: Int) {
        val next = (upscale.value.toInt() + dir).coerceIn(1, 8)
        val nf = next.toFloat()
        upscale.value = nf
        runCatching { NativeApp.renderUpscalemultiplier(nf) }
        runCatching {
            val serial = currentGame.value?.serial?.takeIf { it.isNotBlank() }
            val resolved = com.armsx2.config.ConfigStore.resolveForGame(serial)
            com.armsx2.config.ConfigStore.save(
                if (serial != null) com.armsx2.config.SettingsScope.Game
                else com.armsx2.config.SettingsScope.Global,
                serial,
                resolved.copy(upscaleFloat = nf),
            )
        }
        hotkeyToast("Resolution ${next}x")
    }

    // Corrects the Samsung QHD on-screen-touch offset before the event is dispatched (a strict no-op
    // on every other device — see maybeCorrectTouchScale). ALWAYS returns super, so it can never
    // block or consume a tap.
    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        maybeCorrectTouchScale(ev)
        // Keeps the second and later fingers in place when raw and window coordinates differ.
        val event = com.armsx2.input.withMatchingPointerSpaces(ev, window.decorView)
        try {
            return super.dispatchTouchEvent(event)
        } finally {
            if (event !== ev) event.recycle()
        }
    }

    // Empirically-learned touch-coordinate extent (largest x/y ever delivered), plus the last window
    // size so a stale extent is dropped on resize. Drives maybeCorrectTouchScale — see there.
    private var touchPeakX = 0f
    private var touchPeakY = 0f
    private var lastDecorW = 0
    private var lastDecorH = 0

    /** Un-scaled physical display size in the current rotation. Only a SEED for the touch-space
     *  estimate below, never trusted alone: Samsung's QHD game-downscale reports this DOWNSCALED too
     *  (observed 1080 at QHD+), so the observed touch extent is the ground truth. */
    @Suppress("DEPRECATION")
    private fun realPanelMetrics(): android.util.DisplayMetrics? = runCatching {
        val dm = android.util.DisplayMetrics()
        val disp = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R)
            display else windowManager.defaultDisplay
        disp?.getRealMetrics(dm)
        dm.takeIf { it.widthPixels > 0 && it.heightPixels > 0 }
    }.getOrNull()

    /**
     * Correct the Samsung QHD touch-offset bug (#Nomad, S24 Ultra @ QHD+) — self-contained, trusting
     * NO resolution API. On that device at QHD every one of them (decorView, maximumWindowMetrics,
     * getRealMetrics) reports the DOWNSCALED ~1080 while the digitizer still delivers touch in the
     * physical ~1440 space, so the on-screen controls (laid out in the ~1080 window) sit up-and-left
     * of where the finger must press, the error growing with distance (a pure ≈1.33 scale). It works
     * at FHD+ (everything is a consistent 1080) and breaks only at QHD.
     *
     * Ground truth is the touches themselves: in this broken state a press near a far control lands
     * OUTSIDE the window. That never happens on a normal device or in split-screen/multi-window (the
     * OS descales touch to fit the window there), so this is self-gating — a strict no-op except the
     * exact bug. We learn the true touch extent from where fingers actually reach (seeded by
     * getRealMetrics when it happens to read larger) and rescale pointers back into the window:
     * precise from the first far press when the seed is right, else converging within a touch or two.
     */
    private fun maybeCorrectTouchScale(ev: MotionEvent) {
        runCatching {
            val decorW = window.decorView.width
            val decorH = window.decorView.height
            if (decorW <= 0 || decorH <= 0) return
            val slop = 8f
            // Drop the learned extent when the window size changes (rotation, or Samsung's game-mode
            // resolution switch), so a stale peak from a previous mode can't mis-scale the new one.
            if (decorW != lastDecorW || decorH != lastDecorH) {
                touchPeakX = 0f; touchPeakY = 0f
                lastDecorW = decorW; lastDecorH = decorH
            }
            // Grow the observed extent from THIS event's pointers (raw, before any correction),
            // capped at 2x the window so one spurious out-of-range sample can't over-shrink touch.
            val capX = decorW * 2f
            val capY = decorH * 2f
            for (i in 0 until ev.pointerCount) {
                if (ev.getX(i) > touchPeakX) touchPeakX = minOf(ev.getX(i), capX)
                if (ev.getY(i) > touchPeakY) touchPeakY = minOf(ev.getY(i), capY)
            }
            // Engage ONLY once a touch has escaped the window (proof the touch space exceeds the
            // layout space). True extent = the larger of the observed peak and a physical-panel
            // reading that ALSO exceeds the window; scale the window back onto it (clamped so a stray
            // reading can't invert the axis or shrink past 2x).
            val real = realPanelMetrics()
            val spaceW = maxOf(touchPeakX, (real?.widthPixels ?: 0).let { if (it > decorW) it.toFloat() else 0f })
            val spaceH = maxOf(touchPeakY, (real?.heightPixels ?: 0).let { if (it > decorH) it.toFloat() else 0f })
            val sx = if (touchPeakX > decorW + slop) (decorW / spaceW).coerceIn(0.5f, 1f) else 1f
            val sy = if (touchPeakY > decorH + slop) (decorH / spaceH).coerceIn(0.5f, 1f) else 1f
            if (sx != 1f || sy != 1f) {
                ev.transform(android.graphics.Matrix().apply { setScale(sx, sy) })
            }
        }
    }

    override fun dispatchGenericMotionEvent(ev: MotionEvent): Boolean {
        val isController = ControllerMotion.isController(ev)
        if (isController) ControllerMotion.update(ev)
        // Controller-input diagnostic (ARMSX2_JOYCON): logged before ANY gate so it
        // captures the raw axes even mid-(re)bind and for SOURCE_DPAD-only events the
        // gameplay path would drop. Pure logging — no behaviour change.
        logControllerDeviceOnce(ev.deviceId)
        logControllerMotion(ev)
        if (!isController) return super.dispatchGenericMotionEvent(ev)
        // While (re)binding a pad button or a hotkey, the physical D-pad on many
        // handhelds (AYN Odin 3, RP6, etc.) arrives HERE as a HAT *axis*, never as
        // a key in dispatchKeyEvent — so the capture (which only listens for key
        // events) never saw it, and the HAT instead navigated the settings UI. When
        // a capture is armed, translate the HAT direction into a synthetic D-pad
        // KeyEvent and route it through dispatchKeyEvent (which reaches both the pad
        // capture in Compose and the hotkey capture in dispatchKeyEvent), and
        // consume the motion so nothing navigates.
        if (ControllerMappings.padCapturing.value || ControllerMappings.captureHotkey.value != null ||
            (appHotkeysMenuAllowed() && (com.armsx2.input.AppHotkeys.capture.value != null ||
                com.armsx2.input.AppHotkeys.holdsModifier(ev.deviceId)))) {
            return handleCaptureMotion(ev)
        }
        captureHatX = 0
        captureHatY = 0
        if (captureHeldSynth.isNotEmpty()) {
            // Capture ended while a synthetic direction was still "held": no UP was
            // ever dispatched for it, so also purge it from heldKeys or a stale
            // direction would satisfy combo-modifier checks forever after.
            heldKeys.removeAll(captureHeldSynth)
            deviceHeldKeys[ev.deviceId]?.removeAll(captureHeldSynth)
            captureHeldSynth.clear()
        }
        val frontendBeforeAxisHotkey = controllerDrivesFrontend()
        dispatchBoundAxisHotkeys(ev)
        if (!frontendBeforeAxisHotkey && controllerDrivesFrontend()) return true
        if (com.armsx2.ui.MemoryCardManager.visible.value) {
            handleMemcardControllerMotion(ev)
            return true
        }
        if (controllerDrivesFrontend() && handleControllerUiMotion(ev)) {
            return true
        }
        if (eState.value == EmuState.RUNNING) {
            // Only true gamepad/joystick motion drives the PS2 pads. A DualSense's
            // touchpad/mouse node also emits generic motion (pointer AXIS_X/Y); reading
            // it as stick input injects garbage AND (via PadRouter) lets a non-pad node
            // grab a player slot — which pushed the real 2nd pad onto Player 1.
            // SOURCE_TOUCHSCREEN motion events go through dispatchTouchEvent,
            // not here — generic motion is gamepad / mouse / stylus. So any
            // event reaching this method means a controller (or similar
            // pointing device) is being used; latch touch controls off.
            com.armsx2.ui.touch.TouchControls.onControllerInputDetected()
            // Local co-op: which PS2 port this physical device drives (P1=0 / P2=1).
            // Stick mode + CUSTOM binds are read per-player; emits route to `port`.
            val port = com.armsx2.input.PadRouter.portForDevice(ev.deviceId)
            // Analog sticks → analog (default) OR remapped to the D-pad / face
            // buttons (per ControllerMappings.{left,right}StickMode) — useful for
            // fighting games on analog-centric pads (e.g. left stick = D-pad).
            dispatchStick(ev, ControllerMappings.leftStickMode(port),
                MotionEvent.AXIS_X, MotionEvent.AXIS_Y,
                aXPos = 111, aXNeg = 113, aYPos = 112, aYNeg = 110, // L right/left, down/up
                leftStick = true, port = port)
            // Right-stick axes resolved per-device (Joy-Con RX/RY; RZ-as-trigger pads → RX/RY) — was
            // hard-coded Z/RZ, which read an RZ trigger as stick-Y on AYANEO Xbox-mode pads (#394).
            val rsAxes = rightStickAxes(ev.deviceId)
            dispatchStick(ev, ControllerMappings.rightStickMode(port),
                rsAxes.first, rsAxes.second,
                aXPos = 121, aXNeg = 123, aYPos = 122, aYNeg = 120, // R right/left, down/up
                leftStick = false, port = port)
            // Fire any ARMSX2 hotkey bound (Hotkeys tab) to a stick DIRECTION — lets an
            // unused stick trigger Quick Save/Load etc. The stick still drives the pad.
            // D-pad: the physical HAT *and* any stick remapped to D-pad drive the
            // same four PAD buttons. Combine every source and write each direction
            // once — otherwise the centered HAT released the stick-as-D-pad press
            // on the very same motion event (last write wins), so a stick set to
            // D-pad never registered while face-button mapping (different codes)
            // worked fine.
            dispatchDpadCombined(ev, port)
            // Analog triggers (L2/R2). Xbox / DualShock / most modern pads
            // report these as 0..1 motion-axis values, not Key.ButtonL2/R2
            // key events, so the direct key path never sees them.
            // AXIS_LTRIGGER/RTRIGGER is the modern path; some controllers
            // (older Moga, certain BT mappings) report via AXIS_BRAKE/GAS
            // instead — take the max so we handle whichever the device
            // actually emits without double-driving when both are present.
            sendTrigger(ev, MotionEvent.AXIS_LTRIGGER, MotionEvent.AXIS_BRAKE,
                KeyEvent.KEYCODE_BUTTON_L2, port)
            sendTrigger(ev, MotionEvent.AXIS_RTRIGGER, MotionEvent.AXIS_GAS,
                KeyEvent.KEYCODE_BUTTON_R2, port, axisC = rightTriggerExtraAxis(ev.deviceId))
            // Physical STICK DIRECTIONS bound to a PS2 control via the "(send)"
            // rows — e.g. R-Stick Down bound to send Square. The analog "(send)"
            // targets contribute to the merge layer like every other writer.
            dispatchStickDirBindings(ev, port)
            // Single write per analog code per event, merged across ALL writers.
            flushAnalogAxes(port)
            logMappedControllerMotion(ev, port)
            debugStickProbe(ev)
            return true
        }
        return super.dispatchGenericMotionEvent(ev)
    }

    // ---- Physical stick-direction → bound PS2 control ("(send)" rows) ------
    // The Pad tab's stick-target rows may be bound to ANY physical input; when the
    // physical side is a stick direction (reserved keycodes 1000-1007), keys never
    // fire for it in gameplay — this pass reads the axes each motion event and
    // drives the bound PS2 target: proportionally for an analog target (via the
    // merge layer), thresholded for a digital one (change-tracked per code so we
    // only write edges, like dispatchDpadCombined).
    private val stickDirDigitalHeld = Array(8) { HashSet<Int>() } // per unified pad slot (multitap)
    private fun dispatchStickDirBindings(ev: MotionEvent, port: Int) {
        for (left in booleanArrayOf(true, false)) {
            // Same axis correction the main dispatch applies (swap, then inverts).
            val (rightX, rightY) = rightStickAxes(ev.deviceId)
            var vx = ControllerMotion.centered(ev, if (left) MotionEvent.AXIS_X else rightX)
            var vy = ControllerMotion.centered(ev, if (left) MotionEvent.AXIS_Y else rightY)
            if (ControllerMappings.stickSwapXY(left)) { val t = vx; vx = vy; vy = t }
            if (ControllerMappings.stickInvertX(left)) vx = -vx
            if (ControllerMappings.stickInvertY(left)) vy = -vy
            for (dir in ControllerMappings.StickDir.values()) {
                val physCode = ControllerMappings.stickHotkeyKeyCode(left, dir)
                val target = ControllerMappings.targetForPhysical(physCode, port) ?: continue
                val mag = when (dir) {
                    ControllerMappings.StickDir.UP -> -vy
                    ControllerMappings.StickDir.DOWN -> vy
                    ControllerMappings.StickDir.LEFT -> -vx
                    ControllerMappings.StickDir.RIGHT -> vx
                }.coerceAtLeast(0f)
                if (target in 110..123) {
                    accumAnalog(target, shapeStickMag(mag, left))
                } else {
                    val held = stickDirDigitalHeld[port]
                    val on = mag > STICK_DIGITAL_THRESHOLD
                    val was = held.contains(target)
                    if (on != was) {
                        NativeApp.setPadButtonForPort(port, target, if (on) 32767 else 0, on)
                        if (on) held.add(target) else held.remove(target)
                    }
                }
            }
        }
    }

    private fun rightStickAxes(deviceId: Int): Pair<Int, Int> = ControllerMotion.rightStickAxes(deviceId)

    private fun rightTriggerExtraAxis(deviceId: Int): Int = ControllerMotion.rightTriggerExtraAxis(deviceId)

    private var lastStickProbeMs = 0L
    private fun debugStickProbe(ev: MotionEvent) {
        if (!prefs.getBoolean("debug.stickLog", false)) return
        val now = SystemClock.uptimeMillis()
        if (now - lastStickProbeMs < 250) return
        lastStickProbeMs = now
        val z = ev.getAxisValue(MotionEvent.AXIS_Z)
        val rz = ev.getAxisValue(MotionEvent.AXIS_RZ)
        val rx = ev.getAxisValue(MotionEvent.AXIS_RX)
        val ry = ev.getAxisValue(MotionEvent.AXIS_RY)
        val mag = kotlin.math.hypot(z, rz)
        println("@@STICKPROBE@@ dev=${ev.deviceId} Z=%.3f RZ=%.3f RX=%.3f RY=%.3f mag=%.3f shaped=%.3f".format(
            z, rz, rx, ry, mag, shapeStickMag(mag.coerceAtMost(1f), false)))
    }

    private val joyconLoggedDevices = HashSet<Int>()
    private var lastJoyconMotionLogMs = 0L
    private var lastMappedMotionLogMs = 0L
    private fun joyconLogEnabled(): Boolean =
        BuildConfig.DIAGNOSTIC_BUILD || prefs.getBoolean("debug.joyconLog", false)

    /** Emit a diagnostic line to BOTH logcat (adb `-s ARMSX2_JOYCON`) AND the emulog (in-app
     *  Save Log — so a handheld tester with no PC can capture it). NativeApp.emulog no-ops
     *  safely when the native console isn't open yet (e.g. pre-boot). */
    private fun joyconEmit(msg: String) {
        android.util.Log.d("ARMSX2_JOYCON", msg)
        runCatching { NativeApp.emulog("@@JOYCON@@ $msg") }
    }

    private fun logMappedControllerMotion(event: MotionEvent, port: Int) {
        if (!joyconLogEnabled()) return
        val now = SystemClock.uptimeMillis()
        if (now - lastMappedMotionLogMs < 200) return
        lastMappedMotionLogMs = now
        joyconEmit("MAPPED id=${event.deviceId} port=$port leftMode=${ControllerMappings.leftStickMode(port)} " +
            "rightMode=${ControllerMappings.rightStickMode(port)} analog=${analogPrevSent[port]} dpad=${dpadOwnHeld[port]}")
    }

    /** One-time full dump of a controller: ids, name, sources, and every motion axis
     *  (id + name + range/flat/fuzz). Fires the first time a gamepad deviceId is seen. */
    private fun logControllerDeviceOnce(deviceId: Int) {
        if (!joyconLogEnabled() || deviceId < 0) return
        if (!joyconLoggedDevices.add(deviceId)) return
        val dev = InputDevice.getDevice(deviceId) ?: return
        val src = dev.sources
        val isPad = (src and InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD ||
            (src and InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK
        if (!isPad && src and InputDevice.SOURCE_DPAD != InputDevice.SOURCE_DPAD) return
        joyconEmit(
            "DEVICE id=%d vendor=0x%04x product=0x%04x sources=0x%08x name=\"%s\"".format(
                deviceId, dev.vendorId, dev.productId, src, dev.name ?: "?"))
        for (r in dev.motionRanges) {
            joyconEmit(
                "  axis=%d (%s) src=0x%08x min=%.3f max=%.3f flat=%.3f fuzz=%.3f".format(
                    r.axis, MotionEvent.axisToString(r.axis), r.source, r.min, r.max, r.flat, r.fuzz))
        }
    }

    /** Throttled dump of every NON-ZERO axis on a controller motion event, so a reporter
     *  can see which axis (HAT? stick? something else?) the Joy-Con d-pad actually drives.
     *  Accepts DPAD-sourced events too — those are exactly the ones we're hunting. */
    private fun logControllerMotion(ev: MotionEvent) {
        if (!joyconLogEnabled()) return
        if (!ev.isFromSource(InputDevice.SOURCE_JOYSTICK) &&
            !ev.isFromSource(InputDevice.SOURCE_GAMEPAD) &&
            !ev.isFromSource(InputDevice.SOURCE_DPAD) && !ControllerMotion.isController(ev)) return
        val now = SystemClock.uptimeMillis()
        if (now - lastJoyconMotionLogMs < 80) return
        val ranges = ev.device?.motionRanges ?: return
        val sb = StringBuilder()
        for (r in ranges) {
            val v = ev.getAxisValue(r.axis)
            if (kotlin.math.abs(v) > 0.001f) sb.append(" %s=%.3f".format(MotionEvent.axisToString(r.axis), v))
        }
        lastJoyconMotionLogMs = now
        val (rightX, rightY) = rightStickAxes(ev.deviceId)
        joyconEmit(
            "MOTION id=%d vendor=0x%04x src=0x%08x accepted=%s left=(%.3f,%.3f) right=(%.3f,%.3f) axes=(%d,%d)%s".format(
                ev.deviceId, ev.device?.vendorId ?: -1, ev.source, ControllerMotion.isController(ev),
                ControllerMotion.centered(ev, MotionEvent.AXIS_X), ControllerMotion.centered(ev, MotionEvent.AXIS_Y),
                ControllerMotion.centered(ev, rightX), ControllerMotion.centered(ev, rightY), rightX, rightY, sb))
    }

    /** Log a controller key event (code + name + action). Low frequency, so no throttle. */
    private fun logControllerKey(event: KeyEvent) {
        if (!joyconLogEnabled()) return
        if (!isPadSourceKey(event) || event.repeatCount != 0) return
        val a = when (event.action) {
            KeyEvent.ACTION_DOWN -> "DOWN"; KeyEvent.ACTION_UP -> "UP"; else -> "?"
        }
        joyconEmit(
            "KEY id=%d vendor=0x%04x code=%d (%s) scan=%d %s repeat=%d".format(
                event.deviceId, InputDevice.getDevice(event.deviceId)?.vendorId ?: -1,
                event.keyCode, KeyEvent.keyCodeToString(event.keyCode), event.scanCode, a, event.repeatCount))
    }

    // True whenever a Compose frontend surface is drawn over (or instead of) the
    // game and should own the gamepad. Every navigable surface must be listed
    // here or its D-pad/A/B never reach Compose. The four explicit surfaces cover
    // the in-game overlays (pause menu, Save/Load & manager screens, memcard
    // dialog, the library shown over a running game); when NO game is RUNNING the
    // whole app IS the frontend (root library + every manager/settings sub-screen
    // reached from the drawer), so the pad drives it unconditionally.
    private fun controllerDrivesFrontend(): Boolean =
        WindowImpl.overlayVisible.value ||
            WindowImpl.inGameScreen.value != null ||
            WindowImpl.showLibrary.value ||
            com.armsx2.ui.MemoryCardManager.visible.value ||
            eState.value != EmuState.RUNNING

    private fun appHotkeysMenuAllowed(): Boolean =
        setupComplete.value && !setupEditorVisible.value && controllerDrivesFrontend() &&
            !ControllerMappings.padCapturing.value && ControllerMappings.captureHotkey.value == null &&
            ControllerMappings.capturePadAction.value == null &&
            !com.armsx2.ui.home.LibraryKeyboard.visible.value &&
            !com.armsx2.ui.home.CollectionsInputController.active() &&
            !com.armsx2.ui.common.ShaderParamsEditor.visible &&
            !com.armsx2.ui.MemoryCardManager.visible.value &&
            !com.armsx2.ui.settingshub.SettingsSearch.visible.value &&
            !com.armsx2.ui.touch.TouchControls.editMode.value &&
            com.armsx2.ui.common.GlobalConfirm.pending.value == null &&
            com.armsx2.ui.settings.SettingsControllerNav.activeLayer.value.let { it == null || it == "drawer" }

    /**
     * Settings > Customisation > Animations > Animation speed: every window's recomposer (this
     * Activity's and the second screen's) carries [com.armsx2.ui.AnimationPreferences.durationScale],
     * which Compose applies to every animation. Installed once, before any content is set; the
     * factory is process-wide, so a recreated Activity keeps it.
     */
    @OptIn(androidx.compose.ui.InternalComposeUiApi::class)
    private fun installAnimationSpeed() {
        if (animationSpeedInstalled) return
        animationSpeedInstalled = true
        runCatching {
            androidx.compose.ui.platform.WindowRecomposerPolicy.setFactory { view ->
                view.createLifecycleAwareWindowRecomposer(com.armsx2.ui.AnimationPreferences.durationScale)
            }
        }.onFailure { android.util.Log.w("ARMSX1", "animation speed hook unavailable", it) }
    }

    private fun handleAppStartTap() {
        if (WindowImpl.showLibrary.value) WindowImpl.dismissGameLibrary()
        else if (!WindowImpl.overlayVisible.value && WindowImpl.inGameScreen.value == null &&
            !com.armsx2.ui.MemoryCardManager.visible.value) {
            val drawer = com.armsx2.navigation.UiNavigator.drawerOpen
            // Big Picture (and the settings opened from it) has no side menu. There Start opens the
            // main settings, and on a settings page goes back to Big Picture. Exit Big Picture (a
            // tile in its settings) goes to the library, which has the side menu.
            val nav = com.armsx2.navigation.UiNavigator
            if (nav.bigPictureHome && !drawer.value) {
                when (nav.route.value) {
                    com.armsx2.navigation.AppRoute.BigPicture -> com.armsx2.ui.bigpicture.BigPictureInput.settings()
                    is com.armsx2.navigation.AppRoute.Settings -> {
                        val game = (nav.route.value as com.armsx2.navigation.AppRoute.Settings).game
                        if (game != null) {
                            // A game's settings: Start plays that game (the Play button's job
                            // elsewhere). Home first, so Settings is not left behind the game.
                            com.armsx2.MenuSfx.play(com.armsx2.MenuSfx.Event.SELECT)
                            nav.home()
                            // A file:// game is launched by its bare path, as the library does.
                            val path = if (game.uri.scheme == "file") game.uri.path ?: game.uri.toString()
                            else game.uri.toString()
                            launchGame(path, game)
                        } else {
                            com.armsx2.MenuSfx.play(com.armsx2.MenuSfx.Event.BACK)
                            nav.home()
                        }
                    }
                    else -> Unit
                }
                return
            }
            drawer.value = !drawer.value
        }
    }

    private fun openAppHotkeyPage(action: com.armsx2.input.AppHotkeyAction) {
        stopNavRepeat()
        // Stay paused when navigating from a game menu; never close/restart the game.
        if (eState.value != EmuState.STOPPED) WindowImpl.openGameLibrary()
        val destination = when (action) {
            com.armsx2.input.AppHotkeyAction.CONTROLS -> com.armsx2.navigation.AppRoute.ControllerManager
            com.armsx2.input.AppHotkeyAction.BIOS -> com.armsx2.navigation.AppRoute.BiosManager()
            com.armsx2.input.AppHotkeyAction.SAVES -> com.armsx2.navigation.AppRoute.SaveManager
            com.armsx2.input.AppHotkeyAction.LIBRARY -> com.armsx2.navigation.AppRoute.Home
            com.armsx2.input.AppHotkeyAction.SETTINGS -> com.armsx2.navigation.AppRoute.Settings()
            com.armsx2.input.AppHotkeyAction.THEMES ->
                com.armsx2.navigation.AppRoute.Settings(com.armsx2.navigation.SettingsCategory.Themes)
        }
        com.armsx2.navigation.UiNavigator.navigate(destination)
    }

    // B / BACK from any frontend surface EXCEPT the pause overlay, the memcard
    // dialog and the library cover grid (each consumes its own B earlier). Peels
    // the topmost layer: modal dialog > nav drawer > in-game manager screen >
    // library sub-route (Settings/Bios/... reached inside the in-game library) >
    // the library overlay itself > a root sub-route > (root Home) open the drawer.
    private fun handleFrontendBack() {
        com.armsx2.MenuSfx.play(com.armsx2.MenuSfx.Event.BACK)
        if (com.armsx2.ui.settings.ControllerTypePickerNav.back()) return
        if (DualScreen.settingsOnSecondary.value) {
            DualScreen.settingsOnSecondary.value = false
            return
        }
        val nav = com.armsx2.navigation.UiNavigator
        val achievementsMenu = nav.route.value == com.armsx2.navigation.AppRoute.Achievements ||
            WindowImpl.inGameScreen.value == com.armsx2.ui.InGameScreen.Achievements
        if (achievementsMenu && com.armsx2.achievements.RaDetailsNavigation.back()) return
        val onHome = nav.route.value == com.armsx2.navigation.AppRoute.Home
        when {
            nav.drawerOpen.value -> nav.drawerOpen.value = false
            WindowImpl.inGameScreen.value != null -> WindowImpl.dismissInGameScreen()
            WindowImpl.showLibrary.value && !onHome -> nav.back()
            WindowImpl.showLibrary.value -> WindowImpl.dismissGameLibrary()
            !onHome -> nav.back()
            // Root library home with nothing above it: B opens the nav drawer
            // (mirrors the cover-grid B handled in HomeInputController.back()).
            else -> nav.drawerOpen.value = true
        }
    }

    // --- Controller menu nav hold-to-repeat ---------------------------------
    // The per-frame stick handlers below are edge-triggered (one move per push),
    // which makes holding a direction feel dead/clunky. While a direction is
    // held we run a repeat loop so the selection keeps travelling, matching
    // normal D-pad-menu behaviour.
    private var navRepeatJob: kotlinx.coroutines.Job? = null
    private var navRepeatDx = 0
    private var navRepeatDy = 0

    private fun directionKeyCode(dx: Int, dy: Int): Int = when {
        dx < 0 -> KeyEvent.KEYCODE_DPAD_LEFT
        dx > 0 -> KeyEvent.KEYCODE_DPAD_RIGHT
        dy < 0 -> KeyEvent.KEYCODE_DPAD_UP
        dy > 0 -> KeyEvent.KEYCODE_DPAD_DOWN
        else -> 0
    }

    private fun fireNavMove(dx: Int, dy: Int) {
        // Mirror the key-event routing priority so the analog stick drives every
        // surface the D-pad does.
        when {
            com.armsx2.ui.settings.SettingsControllerNav.activeLayer.value
                ?.startsWith("confirm-overlay:") == true -> {
                val nav = com.armsx2.ui.settings.SettingsControllerNav
                if (dx != 0) nav.moveSpatial(dx, 0) else nav.move(dy)
            }
            com.armsx2.ui.home.LibraryKeyboard.visible.value -> {
                // Controller search keyboard owns the stick/HAT/D-pad while it's up
                // (this is the RP6 path — its D-pad arrives here as a HAT axis).
                com.armsx2.ui.home.LibraryKeyboard.move(dx, dy)
            }
            com.armsx2.ui.home.CollectionsInputController.active() -> {
                if (dy != 0) com.armsx2.ui.home.CollectionsInputController.move(dy)
                else if (dx != 0) com.armsx2.ui.home.CollectionsInputController.moveHorizontal(dx)
            }
            com.armsx2.ui.emulation.GameLibraryInputController.active() -> {
                if (dy != 0) com.armsx2.ui.emulation.GameLibraryInputController.move(dy)
            }
            com.armsx2.ui.settingshub.SettingsSearch.visible.value -> {
                // Settings-search result browse (keyboard dismissed): vertical list nav.
                if (dy != 0) com.armsx2.ui.settingshub.SettingsSearch.move(if (dy < 0) -1 else 1)
            }
            com.armsx2.ui.common.ShaderParamsEditor.visible -> {
                // THE path that matters for this editor: on this hardware the D-pad is a
                // HAT axis, so it arrives here and never as KEYCODE_DPAD_*. Missing this
                // is why vc1150's editor did nothing while the pause menu behind it moved.
                // Rides the shared hold-repeat, so a held direction walks the list and
                // sweeps a value.
                com.armsx2.ui.common.ShaderParamsEditor.move(dx, dy)
            }
            com.armsx2.ui.settings.SettingsControllerNav.activeLayer.value == null &&
                !com.armsx2.navigation.UiNavigator.drawerOpen.value &&
                // Up/Down as well as Left/Right: on wide screens the tabs are a vertical list.
                (com.armsx2.ui.settingshub.SettingsCategoryNav.reorderGridMove?.invoke(dx, dy)
                    ?: com.armsx2.ui.settingshub.SettingsCategoryNav.reorderMove?.invoke(if (dx != 0) dx else dy)) == true -> Unit
            com.armsx2.ui.MemoryCardManager.visible.value -> {
                // Memcard dialog: 2D spatial nav (Slot 1 / Slot 2 / Delete across,
                // cards down). Driven by the hold-repeat job so a held direction
                // keeps moving.
                com.armsx2.ui.settings.SettingsControllerNav.moveSpatial(dx, dy)
            }
            WindowImpl.overlayVisible.value -> {
                // Pause menu — two-zone controller handles both the tab column and
                // the registry-driven content pane.
                com.armsx2.ui.emulation.EmulationMenuInputController.move(dx, dy)
            }
            // Big Picture — same gate as its key path.
            WindowImpl.inGameScreen.value == null &&
                !com.armsx2.navigation.UiNavigator.drawerOpen.value &&
                com.armsx2.ui.bigpicture.BigPictureInput.active() -> {
                com.armsx2.ui.bigpicture.BigPictureInput.move(dx, dy)
            }
            // Library cover grid — only when it actually owns input (same gate as
            // the key path: not behind the drawer / an in-game screen).
            WindowImpl.inGameScreen.value == null &&
                !com.armsx2.navigation.UiNavigator.drawerOpen.value &&
                com.armsx2.ui.home.HomeInputController.active() -> {
                com.armsx2.ui.home.HomeInputController.move(dx, dy)
            }
            // Drawer, in-game manager/Save-Load screens, library sub-routes and
            // every root manager/settings screen: the manual registry (same as the
            // D-pad path). Left/Right adjust the focused control, else move.
            controllerDrivesFrontend() -> {
                val nav = com.armsx2.ui.settings.SettingsControllerNav
                // Settings' vertical tab list (wide screens) has its own moves; it passes on the rest.
                if (com.armsx2.ui.settingshub.SettingsCategoryNav.railMove?.invoke(dx, dy) == true) Unit
                else if (dx != 0 && dy == 0) { if (!nav.adjust(dx)) nav.moveSpatial(dx, 0) }
                else nav.moveSpatial(dx, dy)
            }
            else -> {
                // Menu closed while a direction was held — stop repeating.
                stopNavRepeat()
            }
        }
    }

    private fun startNavRepeat(dx: Int, dy: Int, moveNow: Boolean = true) {
        if (dx == 0 && dy == 0) {
            stopNavRepeat()
            return
        }
        if (navRepeatJob?.isActive == true && navRepeatDx == dx && navRepeatDy == dy) return
        stopNavRepeat()
        // After stopNavRepeat, which clears it: set before it, the flag never survived a fresh
        // press, so the settings tab list opened a tab mid-hold on the HAT D-pad and the stick.
        com.armsx2.ui.settingshub.SettingsCategoryNav.navHeld = true
        navRepeatDx = dx
        navRepeatDy = dy
        if (moveNow) fireNavMove(dx, dy)
        navRepeatJob = lifecycleScope.launch {
            val settingsList = dy != 0 && com.armsx2.ui.settingshub.SettingsCategoryNav.railMove != null
            kotlinx.coroutines.delay(if (settingsList) SETTINGS_REPEAT_INITIAL_MS else NAV_REPEAT_INITIAL_MS)
            while (true) {
                fireNavMove(navRepeatDx, navRepeatDy)
                kotlinx.coroutines.delay(if (settingsList) SETTINGS_REPEAT_INTERVAL_MS else NAV_REPEAT_INTERVAL_MS)
            }
        }
    }

    private fun stopNavRepeat() {
        com.armsx2.ui.settingshub.SettingsCategoryNav.navHeld = false
        navRepeatJob?.cancel()
        navRepeatJob = null
        navRepeatDx = 0
        navRepeatDy = 0
    }

    private fun handleControllerUiMotion(ev: MotionEvent): Boolean {
        if (!ControllerMotion.isController(ev)) return false
        NativeApp.sRumbleDeviceId = ev.deviceId  // track active gamepad for rumble

        com.armsx2.ui.touch.TouchControls.onControllerInputDetected()
        return if (WindowImpl.overlayVisible.value) {
            handleOverlayControllerMotion(ev)
        } else {
            handleLibraryControllerMotion(ev)
        }
    }

    /** Analog L2 / R2 last seen past the press point, so a pull jumps once, on the way in. */
    private var bigPictureL2 = false
    private var bigPictureR2 = false

    /** Big Picture: R2 jumps to the next letter, L2 back, on pads whose triggers are axes. */
    private fun handleBigPictureTriggers(ev: MotionEvent) {
        val l2 = ControllerMotion.trigger(ev, MotionEvent.AXIS_LTRIGGER, MotionEvent.AXIS_BRAKE) >
            STICK_DIGITAL_THRESHOLD
        val r2 = ControllerMotion.trigger(ev, MotionEvent.AXIS_RTRIGGER, MotionEvent.AXIS_GAS,
            rightTriggerExtraAxis(ev.deviceId)) > STICK_DIGITAL_THRESHOLD
        val bp = com.armsx2.ui.bigpicture.BigPictureInput
        if (bp.active() && !WindowImpl.overlayVisible.value && WindowImpl.inGameScreen.value == null &&
            !com.armsx2.navigation.UiNavigator.drawerOpen.value && !DualScreen.settingsOnSecondary.value
        ) {
            if (l2 && !bigPictureL2) bp.jumpLetter(-1)
            if (r2 && !bigPictureR2) bp.jumpLetter(1)
        }
        bigPictureL2 = l2
        bigPictureR2 = r2
    }

    private fun handleLibraryControllerMotion(ev: MotionEvent): Boolean {
        val scrollY = uiScrollValue(ControllerMotion.centered(ev, rightStickAxes(ev.deviceId).second))
        handleControllerUiScroll(scrollY)
        handleBigPictureTriggers(ev)

        // Accept BOTH the left stick and the D-pad (HAT axis on this hardware) so
        // handhelds with or without a stick can browse the library.
        val (stickDx, stickDy) = uiDominantStickDirection(
            ControllerMotion.centered(ev, MotionEvent.AXIS_X),
            ControllerMotion.centered(ev, MotionEvent.AXIS_Y),
        )
        val hatDx = uiHatDirection(ControllerMotion.centered(ev, MotionEvent.AXIS_HAT_X))
        val hatDy = uiHatDirection(ControllerMotion.centered(ev, MotionEvent.AXIS_HAT_Y))
        val fromStick = hatDx == 0 && hatDy == 0
        val dx = if (hatDx != 0) hatDx else stickDx
        val dy = if (hatDy != 0) hatDy else stickDy
        if (dx == 0 && dy == 0) {
            if (libraryReboundJob?.isActive == true) {
                // The rebound came and went: nothing moved, and it is not a release to remember.
                libraryReboundJob?.cancel()
            } else if (libraryAxisX != 0 || libraryAxisY != 0) {
                stopNavRepeat()
                libraryReleasedX = libraryAxisX
                libraryReleasedY = libraryAxisY
                libraryReleasedAt = android.os.SystemClock.uptimeMillis()
            }
            libraryAxisX = 0
            libraryAxisY = 0
            return true
        }
        // A stick springing back past centre when let go reads as a brief push the other way,
        // which stepped the selection back one (the "skips backwards" in lists). Ignore a move
        // that exactly reverses the one just released, for a moment after the release.
        // Stick only: the D-pad does not spring past centre, and it reports a direction once and
        // not again while held, so a quick Down-then-Up on it was dropped and the held Up did
        // nothing. A stick push back that is still held when the moment passes starts moving then.
        val sinceRelease = android.os.SystemClock.uptimeMillis() - libraryReleasedAt
        if (fromStick && libraryAxisX == 0 && libraryAxisY == 0 &&
            dx == -libraryReleasedX && dy == -libraryReleasedY && sinceRelease < NAV_REBOUND_MS
        ) {
            libraryAxisX = dx
            libraryAxisY = dy
            libraryReboundJob = lifecycleScope.launch {
                kotlinx.coroutines.delay(NAV_REBOUND_MS - sinceRelease)
                if (libraryAxisX == dx && libraryAxisY == dy) startNavRepeat(dx, dy)
            }
            return true
        }
        // The same direction straight back is the press bouncing: keep it held (so a hold still
        // repeats) without moving again.
        if (libraryAxisX == 0 && libraryAxisY == 0 &&
            dx == libraryReleasedX && dy == libraryReleasedY && sinceRelease < NAV_BOUNCE_MS
        ) {
            libraryAxisX = dx
            libraryAxisY = dy
            startNavRepeat(dx, dy, moveNow = false)
            return true
        }

        if (dx != libraryAxisX || dy != libraryAxisY) {
            libraryReboundJob?.cancel()
            libraryAxisX = dx
            libraryAxisY = dy
            startNavRepeat(dx, dy)
        }
        return true
    }

    private fun handleOverlayControllerMotion(ev: MotionEvent): Boolean {
        // The overlay accepts BOTH the D-pad and the left analog stick, so
        // handhelds with or without a stick work. On this hardware the D-pad is a
        // HAT axis (not KEYCODE_DPAD_*); the stick is AXIS_X/Y. The adjust
        // skip/stuck bug was in the settings registry (now fixed), not the input
        // layer, so the stick is safe to use again. Right stick scrolls lists.
        handleControllerUiScroll(uiScrollValue(ControllerMotion.centered(ev, rightStickAxes(ev.deviceId).second)))

        val (stickDx, stickDy) = uiDominantStickDirection(
            ControllerMotion.centered(ev, MotionEvent.AXIS_X),
            ControllerMotion.centered(ev, MotionEvent.AXIS_Y),
        )
        val dirX = uiHatDirection(ControllerMotion.centered(ev, MotionEvent.AXIS_HAT_X))
            .let { if (it != 0) it else stickDx }
        val dirY = uiHatDirection(ControllerMotion.centered(ev, MotionEvent.AXIS_HAT_Y))
            .let { if (it != 0) it else stickDy }

        // Vertical = move between settings; horizontal = adjust the focused setting
        // (slider / segment). BOTH hold-to-repeat now — slider tweaks were previously
        // one-step-per-press, painful on long sliders (deadzone/sensitivity/etc.).
        // One repeat job at a time, so pick the dominant axis (vertical wins a tie);
        // returning to centre stops it. Toggle onLeft/onRight are idempotent (set
        // once then no-op), so repeating a held direction on a toggle is safe.
        when {
            dirY != 0 -> {
                if (dirY != overlayAxisY || overlayAxisX != 0) startNavRepeat(0, dirY)
                overlayAxisY = dirY
                overlayAxisX = 0
            }
            dirX != 0 -> {
                if (dirX != overlayAxisX || overlayAxisY != 0) startNavRepeat(dirX, 0)
                overlayAxisX = dirX
                overlayAxisY = 0
            }
            else -> {
                if (overlayAxisX != 0 || overlayAxisY != 0) stopNavRepeat()
                overlayAxisX = 0
                overlayAxisY = 0
            }
        }
        return true
    }

    private var memcardAxisX = 0
    private var memcardAxisY = 0

    /** Routes the controller stick / D-pad (HAT) to the memory-card dialog's
     *  manual nav (SettingsControllerNav). Touch mode kills Compose D-pad focus,
     *  so the dialog uses the same state-driven model as the settings tabs. Any
     *  direction steps the flat control list; edge-triggered (one move per push). */
    private fun handleMemcardControllerMotion(ev: MotionEvent) {
        val (stickDx, stickDy) = uiDominantStickDirection(
            ControllerMotion.centered(ev, MotionEvent.AXIS_X),
            ControllerMotion.centered(ev, MotionEvent.AXIS_Y),
        )
        val dirX = uiHatDirection(ControllerMotion.centered(ev, MotionEvent.AXIS_HAT_X))
            .let { if (it != 0) it else stickDx }
        val dirY = uiHatDirection(ControllerMotion.centered(ev, MotionEvent.AXIS_HAT_Y))
            .let { if (it != 0) it else stickDy }
        android.util.Log.d("ARMSX2_MCNAV",
            "motion hatX=${ControllerMotion.centered(ev, MotionEvent.AXIS_HAT_X)} hatY=${ControllerMotion.centered(ev, MotionEvent.AXIS_HAT_Y)} " +
                "stickX=${ControllerMotion.centered(ev, MotionEvent.AXIS_X)} stickY=${ControllerMotion.centered(ev, MotionEvent.AXIS_Y)} -> dirX=$dirX dirY=$dirY")
        // Hold-to-repeat 2D nav (one repeat job; vertical wins a diagonal tie),
        // mirroring the overlay so the card grid navigates freely in every direction.
        when {
            dirY != 0 -> {
                if (dirY != memcardAxisY || memcardAxisX != 0) startNavRepeat(0, dirY)
                memcardAxisY = dirY
                memcardAxisX = 0
            }
            dirX != 0 -> {
                if (dirX != memcardAxisX || memcardAxisY != 0) startNavRepeat(dirX, 0)
                memcardAxisX = dirX
                memcardAxisY = 0
            }
            else -> {
                if (memcardAxisX != 0 || memcardAxisY != 0) stopNavRepeat()
                memcardAxisX = 0
                memcardAxisY = 0
            }
        }
    }

    private fun handleControllerUiScroll(velocityY: Float) {
        if (WindowImpl.overlayVisible.value) {
            com.armsx2.ui.settings.SettingsControllerNav.setScrollVelocity(velocityY)
        } else if (com.armsx2.ui.home.HomeInputController.active()) {
            com.armsx2.ui.home.HomeInputController.scroll(velocityY)
        }
    }

    // Last HAT direction seen during an active capture, so a held D-pad binds once
    // (on the neutral→direction transition) instead of repeating. Reset to 0 on any
    // non-capture motion event so each capture session starts fresh.
    private var captureHatX = 0
    private var captureHatY = 0

    /** During a pad/hotkey (re)bind, turn HAT-axis D-pad presses and firm stick
     *  pushes into synthetic KeyEvents routed through the normal capture path.
     *  Always consumes the motion so the D-pad/stick can't navigate the UI while
     *  capturing.
     *
     *  HELD-STATE MODEL (stick/D-pad + button combos): each engaged direction
     *  dispatches a synthetic DOWN when it engages and a synthetic UP only when it
     *  RELEASES — mirroring a real button. The old code fired DOWN+UP instantly,
     *  which (a) finalized every capture as a single-key bind the moment a stick
     *  moved ("the moment you hold the stick it registers just the stick"), and
     *  (b) made a direction unusable as a combo member (the zero eventTime of the
     *  bare KeyEvent constructor failed the combo anti-ghost gap check). Synthetic
     *  events now carry real uptimeMillis timestamps, so hold-direction-then-press-
     *  button and hold-button-then-push-direction both bind combos, and a push
     *  released with nothing else still binds the plain single direction. */
    /** Only configured shortcuts use this bridge; ordinary analog input keeps its existing path. */
    private fun dispatchBoundAxisHotkeys(ev: MotionEvent) {
        val want = linkedSetOf<Int>()
        fun add(code: Int, active: Boolean) {
            if (active && ControllerMappings.isHotkeyKeyOrModifier(code)) want.add(code)
        }
        val x = ControllerMotion.centered(ev, MotionEvent.AXIS_HAT_X)
        val y = ControllerMotion.centered(ev, MotionEvent.AXIS_HAT_Y)
        add(KeyEvent.KEYCODE_DPAD_LEFT, x < -UI_HAT_DEAD)
        add(KeyEvent.KEYCODE_DPAD_RIGHT, x > UI_HAT_DEAD)
        add(KeyEvent.KEYCODE_DPAD_UP, y < -UI_HAT_DEAD)
        add(KeyEvent.KEYCODE_DPAD_DOWN, y > UI_HAT_DEAD)
        add(KeyEvent.KEYCODE_BUTTON_L2, ControllerMotion.trigger(ev,
            MotionEvent.AXIS_LTRIGGER, MotionEvent.AXIS_BRAKE) > STICK_DIGITAL_THRESHOLD)
        add(KeyEvent.KEYCODE_BUTTON_R2, ControllerMotion.trigger(ev,
            MotionEvent.AXIS_RTRIGGER, MotionEvent.AXIS_GAS,
            rightTriggerExtraAxis(ev.deviceId)) > STICK_DIGITAL_THRESHOLD)
        val (rightX, rightY) = rightStickAxes(ev.deviceId)
        for (left in booleanArrayOf(true, false)) {
            val sx = ControllerMotion.centered(ev, if (left) MotionEvent.AXIS_X else rightX)
            val sy = ControllerMotion.centered(ev, if (left) MotionEvent.AXIS_Y else rightY)
            add(ControllerMappings.stickHotkeyKeyCode(left, ControllerMappings.StickDir.LEFT), sx < -STICK_DIGITAL_THRESHOLD)
            add(ControllerMappings.stickHotkeyKeyCode(left, ControllerMappings.StickDir.RIGHT), sx > STICK_DIGITAL_THRESHOLD)
            add(ControllerMappings.stickHotkeyKeyCode(left, ControllerMappings.StickDir.UP), sy < -STICK_DIGITAL_THRESHOLD)
            add(ControllerMappings.stickHotkeyKeyCode(left, ControllerMappings.StickDir.DOWN), sy > STICK_DIGITAL_THRESHOLD)
        }
        val held = axisHotkeyHeld.getOrPut(ev.deviceId) { HashSet() }
        val now = SystemClock.uptimeMillis()
        for (code in held.filter { it !in want }) {
            held.remove(code)
            dispatchKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_UP, code, 0, 0, ev.deviceId, 0, 0, ev.source))
        }
        if (eState.value != EmuState.RUNNING || controllerDrivesFrontend()) return
        for (code in want) {
            if (held.add(code)) {
                dispatchKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, code, 0, 0, ev.deviceId, 0, 0, ev.source))
                if (controllerDrivesFrontend()) break
            }
        }
    }

    private val captureHeldSynth = HashSet<Int>()
    private fun handleCaptureMotion(ev: MotionEvent): Boolean {
        // Desired engaged-direction set for this event: at most one per HAT axis
        // pair and one per stick (dominant direction), so sweeping through a
        // diagonal can't spuriously bind a two-direction combo.
        val want = HashSet<Int>()
        val dx = uiHatDirection(ControllerMotion.centered(ev, MotionEvent.AXIS_HAT_X))
        val dy = uiHatDirection(ControllerMotion.centered(ev, MotionEvent.AXIS_HAT_Y))
        if (dx != 0) want.add(if (dx > 0) KeyEvent.KEYCODE_DPAD_RIGHT else KeyEvent.KEYCODE_DPAD_LEFT)
        if (dy != 0) want.add(if (dy > 0) KeyEvent.KEYCODE_DPAD_DOWN else KeyEvent.KEYCODE_DPAD_UP)
        captureStickCode(ev, MotionEvent.AXIS_X, MotionEvent.AXIS_Y, true).takeIf { it != 0 }?.let { want.add(it) }
        // Right stick via the per-device pair — on a Joy-Con this is RX/RY, and reading Z/RZ
        // here is why its directions could never be bound.
        val (capRightX, capRightY) = rightStickAxes(ev.deviceId)
        captureStickCode(ev, capRightX, capRightY, false).takeIf { it != 0 }?.let { want.add(it) }
        if (ControllerMotion.trigger(ev, MotionEvent.AXIS_LTRIGGER, MotionEvent.AXIS_BRAKE) > STICK_DIGITAL_THRESHOLD)
            want.add(KeyEvent.KEYCODE_BUTTON_L2)
        if (ControllerMotion.trigger(ev, MotionEvent.AXIS_RTRIGGER, MotionEvent.AXIS_GAS,
                rightTriggerExtraAxis(ev.deviceId)) > STICK_DIGITAL_THRESHOLD)
            want.add(KeyEvent.KEYCODE_BUTTON_R2)
        captureHatX = dx
        captureHatY = dy
        val now = SystemClock.uptimeMillis()
        // Releases first (a direction that flipped is an UP then a DOWN).
        val released = captureHeldSynth.filter { it !in want }
        for (code in released) {
            captureHeldSynth.remove(code)
            // Re-enter dispatchKeyEvent (not super) so it reaches the hotkey
            // capture AND, while padCapturing, falls through to Compose's
            // onPreviewKeyEvent which records the pad bind.
            dispatchKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_UP, code, 0, 0, ev.deviceId, 0, 0, ev.source))
        }
        for (code in want) {
            if (captureHeldSynth.add(code))
                dispatchKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, code, 0, 0, ev.deviceId, 0, 0, ev.source))
        }
        // Binding may have completed mid-loop (endHotkeyCapture); drop any held
        // state so the next capture session starts clean (incl. heldKeys, since no
        // UP will ever arrive for these synthetic codes).
        if (ControllerMappings.captureHotkey.value == null && !ControllerMappings.padCapturing.value &&
            com.armsx2.input.AppHotkeys.capture.value == null && !com.armsx2.input.AppHotkeys.holdsModifier(ev.deviceId)) {
            heldKeys.removeAll(captureHeldSynth)
            deviceHeldKeys[ev.deviceId]?.removeAll(captureHeldSynth)
            captureHeldSynth.clear()
        }
        return true
    }

    /** The reserved hotkey keycode for whichever direction of the [left]/right stick is
     *  pushed past a firm threshold during capture, or 0 if centered. */
    private fun captureStickCode(ev: MotionEvent, axisX: Int, axisY: Int, left: Boolean): Int {
        val x = ControllerMotion.centered(ev, axisX)
        val y = ControllerMotion.centered(ev, axisY)
        val t = 0.7f
        return when {
            y <= -t -> ControllerMappings.stickHotkeyKeyCode(left, ControllerMappings.StickDir.UP)
            y >= t -> ControllerMappings.stickHotkeyKeyCode(left, ControllerMappings.StickDir.DOWN)
            x <= -t -> ControllerMappings.stickHotkeyKeyCode(left, ControllerMappings.StickDir.LEFT)
            x >= t -> ControllerMappings.stickHotkeyKeyCode(left, ControllerMappings.StickDir.RIGHT)
            else -> 0
        }
    }

    private fun uiHatDirection(value: Float): Int = when {
        value > UI_HAT_DEAD -> 1
        value < -UI_HAT_DEAD -> -1
        else -> 0
    }

    private fun uiDominantStickDirection(x: Float, y: Float): Pair<Int, Int> {
        val absX = abs(x)
        val absY = abs(y)
        if (absX < UI_NAV_DEAD && absY < UI_NAV_DEAD)
            return 0 to 0
        return if (absX >= absY)
            (if (x > 0f) 1 else -1) to 0
        else
            0 to (if (y > 0f) 1 else -1)
    }

    private fun uiAxisDirection(value: Float): Int = when {
        value > UI_NAV_DEAD -> 1
        value < -UI_NAV_DEAD -> -1
        else -> 0
    }

    private fun uiScrollValue(value: Float): Float {
        val dead = 0.18f
        return when {
            value > dead -> ((value - dead) / (1f - dead)).coerceIn(0f, 1f)
            value < -dead -> ((value + dead) / (1f - dead)).coerceIn(-1f, 0f)
            else -> 0f
        }
    }

    private fun recordUiNav(keyCode: Int, fromAxis: Boolean) {
        lastUiNavCode = keyCode
        lastUiNavAt = SystemClock.uptimeMillis()
        lastUiNavWasAxis = fromAxis
    }

    private fun shouldSuppressUiNav(keyCode: Int, fromAxis: Boolean, now: Long): Boolean {
        if (lastUiNavCode != keyCode) return false
        val age = now - lastUiNavAt
        return lastUiNavWasAxis != fromAxis && age <= UI_KEY_AXIS_SUPPRESS_MS
    }

    private fun dispatchSyntheticUiKey(keyCode: Int): Boolean {
        val now = SystemClock.uptimeMillis()
        val flags = KeyEvent.FLAG_FROM_SYSTEM or KeyEvent.FLAG_VIRTUAL_HARD_KEY
        val source = InputDevice.SOURCE_KEYBOARD or InputDevice.SOURCE_DPAD
        val down = KeyEvent(
            now, now, KeyEvent.ACTION_DOWN, keyCode, 0, 0,
            KeyCharacterMap.VIRTUAL_KEYBOARD, 0, flags, source
        )
        val up = KeyEvent(
            now, now, KeyEvent.ACTION_UP, keyCode, 0, 0,
            KeyCharacterMap.VIRTUAL_KEYBOARD, 0, flags, source
        )
        val downHandled = super.dispatchKeyEvent(down)
        val upHandled = super.dispatchKeyEvent(up)
        return downHandled || upHandled
    }

    /** Apply the user's stick sensitivity (linear output scale) + acceleration
     *  (exponential response curve) to a post-deadzone magnitude in [0,1]. accel 0
     *  = linear; higher = finer control near center, faster toward full tilt. Only
     *  shapes real analog output (native passthrough + CUSTOM analog targets). */
    private fun shapeStickMag(m: Float, left: Boolean): Float {
        val dz = ControllerMappings.stickDeadzone(left)
        if (m <= dz) return 0f
        // Re-normalize the window [dz, 1-outer] to [0, 1] so output ramps smoothly
        // from 0 past the inner deadzone (no jump), and reaches FULL at (1-outer) —
        // the outer/anti-deadzone lets a short-throw stick that can't physically
        // reach its corners still hit 100%. Then apply the accel curve + sensitivity.
        // ALL feel tunables are PER-STICK now (left/right independent).
        val outer = ControllerMappings.stickOuterDeadzone(left)
        val hi = (1f - outer).coerceAtLeast(dz + 0.01f) // upper edge; guard hi > dz
        val t = ((m - dz) / (hi - dz)).coerceIn(0f, 1f)
        val accel = ControllerMappings.stickAcceleration(left)
        // Acceleration + the response-curve preset compose into one exponent (both reshape
        // magnitude; exp==1 = linear = unchanged).
        val exp = 1f + accel + ControllerMappings.stickCurveGamma(left)
        val curved =
            if (exp != 1f) Math.pow(t.toDouble(), exp.toDouble()).toFloat()
            else t
        val out = (curved * ControllerMappings.stickSensitivity(left)).coerceIn(0f, 1f)
        // Anti-deadzone (output floor): lift ANY non-zero output up to start at the floor,
        // so a game with its own large stick deadzone responds the instant the stick moves
        // and the rest of the travel maps proportionally above it (no dead bottom, no jump).
        // True center (out == 0) stays 0. 0 floor = unchanged behaviour.
        if (out <= 0f) return 0f
        val anti = ControllerMappings.stickAntiDeadzone(left)
        return if (anti > 0f) (anti + out * (1f - anti)).coerceIn(0f, 1f) else out
    }

    // ---- Analog-code merge layer (native codes 110-123) --------------------
    // Several writers can drive the SAME PS2 stick direction in one motion event:
    // the physical stick (ANALOG mode), a CUSTOM direction defaulting to analog,
    // the D-pad HAT fold, a trigger bound to a stick direction, and a stick
    // direction of the OTHER stick bound via the "(send)" rows. Before this layer
    // each writer set the code directly, so whichever wrote LAST (usually the
    // resting real stick, at 0) released everyone else's deflection — the same
    // clobber class as the old dispatchDpadCombined bug. Now every motion-event
    // writer CONTRIBUTES (max per code) and flushAnalogAxes writes each code once.
    // Button-held deflections (sendKeyAction: a KEY bound to an analog code, incl.
    // d-pad-as-left-stick key path) are tracked in [analogKeyHeld] and folded into
    // every flush so stick motion can no longer release a held button-deflection.
    private val analogAccum = HashMap<Int, Float>()
    private val analogPrevSent = Array(8) { HashMap<Int, Float>() } // per unified pad slot (multitap)
    val analogKeyHeld = Array(8) { HashMap<Int, Float>() } // written by sendKeyAction; per unified pad slot

    // ---- Gyro <-> physical-stick ADDITIVE combine (P1 / port 0) -----------
    // The aim/steer gyro drives a PS2 analog stick; so does the physical stick.
    // They used to clobber (raw setPadButton, last-writer-wins), so moving one
    // killed the other. Instead the gyro is folded in as a SIGNED addend on top
    // of the physical stick that shares its axis, then clamped to the unit circle
    // by accumStickRadial — coarse stick aim + fine gyro adjust AT ONCE. Both the
    // MotionEvent path and the sensor callback run on the main looper, so these
    // are read/written without extra locking (volatile documents the sharing).
    @Volatile private var gyroCombineActive = false   // gyro currently deflected
    @Volatile private var gyroCombineLeft = false     // gyro drives left(true)/right(false) stick
    @Volatile private var gyroVecX = 0f               // signed gyro contribution, [-1,1]
    @Volatile private var gyroVecY = 0f
    private val lastPhysStickX = floatArrayOf(0f, 0f) // [0]=left [1]=right, P1 physical analog
    private val lastPhysStickY = floatArrayOf(0f, 0f)

    private fun accumAnalog(code: Int, v: Float) {
        if (v <= 0f) return
        val cur = analogAccum[code] ?: 0f
        if (v > cur) analogAccum[code] = v
    }

    /** Write the merged analog codes for this motion event: union of the fresh
     *  contributions, the key-held deflections, and everything sent last event
     *  (so stale codes release exactly once). */
    private fun flushAnalogAxes(port: Int) {
        val prev = analogPrevSent[port]
        for ((code, held) in analogKeyHeld[port]) accumAnalog(code, held)
        for (stick in 0..1) {
            val base = if (stick == 0) 110 else 120
            if ((base..base + 3).any { (prev[it] ?: 0f) != (analogAccum[it] ?: 0f) }) {
                fun value(code: Int) = ((analogAccum[code] ?: 0f).coerceIn(0f, 1f) * 32767f).toInt()
                NativeApp.setPadStickForPort(port, stick,
                    value(base + 1), value(base + 3), value(base + 2), value(base))
            }
        }
        prev.clear()
        prev.putAll(analogAccum)
        analogAccum.clear()
    }

    /** RADIAL analog-stick shaping: deadzone/curve/sensitivity applied to the
     *  stick's radial magnitude (not per-axis), so diagonals shape identically to
     *  cardinals — a per-axis deadzone was a "square" zone that ate diagonals.
     *  Direction is preserved exactly; only the magnitude is reshaped. */
    private fun accumStickRadial(vx: Float, vy: Float, left: Boolean,
                                 aXPos: Int, aXNeg: Int, aYPos: Int, aYNeg: Int) {
        val (ox, oy) = ControllerMappings.shapeStick(vx, vy, left)
        if (ox > 0f) accumAnalog(aXPos, ox) else if (ox < 0f) accumAnalog(aXNeg, -ox)
        if (oy > 0f) accumAnalog(aYPos, oy) else if (oy < 0f) accumAnalog(aYNeg, -oy)
    }

    /** Gyro (aim mode 1 / steer mode 2) as an ADDITIVE stick contributor. Called
     *  from the sensor callback on the main looper. [gx],[gy] are the signed,
     *  smoothed gyro vector in [-1,1]; (0,0) on settle/stop releases it. The gyro
     *  sums with whichever physical stick shares its axis (aim -> right, or the
     *  user-chosen left for RE4-style games; steer -> left) so coarse stick aim
     *  and fine gyro adjustment work together instead of clobbering each other. */
    fun onGyroAnalog(mode: Int, gx: Float, gy: Float) {
        gyroCombineLeft = mode == 2 ||
            (mode == 1 && ControllerMappings.gyroAimStick() == ControllerMappings.GYRO_STICK_LEFT)
        gyroVecX = gx; gyroVecY = gy
        gyroCombineActive = gx != 0f || gy != 0f
        emitCombinedSticks()
    }

    /** Re-drive BOTH P1 sticks from their last physical vector plus the gyro addend
     *  on the target side, then flush once. Re-contributing the NON-target stick is
     *  what stops flushAnalogAxes' release pass from dropping it when only the gyro
     *  moved (single owner of the analog codes = the shared merge layer). flush only
     *  writes codes whose value changed, so an unchanged stick costs nothing. */
    private fun emitCombinedSticks() {
        val gxL = if (gyroCombineLeft) gyroVecX else 0f
        val gyL = if (gyroCombineLeft) gyroVecY else 0f
        val gxR = if (gyroCombineLeft) 0f else gyroVecX
        val gyR = if (gyroCombineLeft) 0f else gyroVecY
        accumStickRadial(lastPhysStickX[0] + gxL, lastPhysStickY[0] + gyL, true,  111, 113, 112, 110)
        accumStickRadial(lastPhysStickX[1] + gxR, lastPhysStickY[1] + gyR, false, 121, 123, 122, 120)
        flushAnalogAxes(0)
    }

    /** Route one physical stick's two axes to the PS2 pad per [mode]: native analog
     *  stick (default), thresholded digital D-pad / face presses, or per-direction
     *  CUSTOM binds. [leftStick] selects which stick's CUSTOM binds to read. */
    private fun dispatchStick(
        event: MotionEvent, mode: ControllerMappings.StickMode,
        axisX: Int, axisY: Int,
        aXPos: Int, aXNeg: Int, aYPos: Int, aYNeg: Int,
        leftStick: Boolean, port: Int,
    ) {
        // Read the raw axis values once, then apply the per-stick axis correction
        // (swap X/Y first, then invert each) BEFORE any mode dispatch — so it fixes
        // pads that read rotated/mirrored ("down is up, left is right") in Analog,
        // Face and Custom modes alike.
        var vx = ControllerMotion.centered(event, axisX)
        var vy = ControllerMotion.centered(event, axisY)
        if (ControllerMappings.stickSwapXY(leftStick)) { val t = vx; vx = vy; vy = t }
        if (ControllerMappings.stickInvertX(leftStick)) vx = -vx
        if (ControllerMappings.stickInvertY(leftStick)) vy = -vy
        when (mode) {
            ControllerMappings.StickMode.ANALOG -> {
                // Radial shaping into the merge layer (flushAnalogAxes writes once
                // per event, after every contributor has been folded in).
                // P1 (port 0): remember this stick's PHYSICAL vector and, when the
                // gyro is driving THIS stick, sum the gyro's signed addend on top so
                // coarse stick aim + fine gyro adjust simultaneously (onGyroAnalog).
                // Stored value is pre-gyro so the sensor path can add gyro cleanly.
                var sx = vx; var sy = vy
                if (port == 0) {
                    val si = if (leftStick) 0 else 1
                    lastPhysStickX[si] = vx; lastPhysStickY[si] = vy
                    if (gyroCombineActive && gyroCombineLeft == leftStick) { sx += gyroVecX; sy += gyroVecY }
                }
                accumStickRadial(sx, sy, leftStick, aXPos, aXNeg, aYPos, aYNeg)
                if (leftStick && ControllerMappings.dpadAsLeftStick()) {
                    // Fold the physical D-pad (HAT) into the left stick so the
                    // D-pad drives analog movement — full deflection, unshaped
                    // (a d-pad press is digital). The HAT is gated out of
                    // dispatchDpadCombined while this is on.
                    val hx = ControllerMotion.centered(event, MotionEvent.AXIS_HAT_X)
                    val hy = ControllerMotion.centered(event, MotionEvent.AXIS_HAT_Y)
                    if (hx > STICK_DEAD) accumAnalog(aXPos, hx) else if (hx < -STICK_DEAD) accumAnalog(aXNeg, -hx)
                    if (hy > STICK_DEAD) accumAnalog(aYPos, hy) else if (hy < -STICK_DEAD) accumAnalog(aYNeg, -hy)
                }
            }
            ControllerMappings.StickMode.FACE -> {
                sendAxisDigital(vx, posCode = 97, negCode = 99, port = port)  // Circle / Square (right/left)
                sendAxisDigital(vy, posCode = 96, negCode = 100, port = port) // Cross / Triangle (down/up)
            }
            ControllerMappings.StickMode.DPAD -> {
                // "Stick as D-pad" preset (opt-in; the nightly's default for Joy-Cons).
                // The bit-writes happen in dispatchDpadCombined — the single, change-
                // tracked d-pad owner, keyed off stickModeFor(...)==DPAD — so a DPAD
                // stick and the physical HAT can never release each other. The swap/
                // invert correction above still applied; dispatchDpadCombined re-reads
                // the raw axes for the fold. Nothing to emit here by design.
            }
            ControllerMappings.StickMode.CUSTOM -> {
                // Each direction is bound to any PS2 button (per-player). D-pad targets
                // (19-22) are owned by dispatchDpadCombined() (avoids the release race);
                // emitCustom keeps analog targets proportional, others thresholded.
                emitCustom(ControllerMappings.customStickCode(leftStick, ControllerMappings.StickDir.RIGHT, port),
                    if (vx > 0f) vx else 0f, port, leftStick)
                emitCustom(ControllerMappings.customStickCode(leftStick, ControllerMappings.StickDir.LEFT, port),
                    if (vx < 0f) -vx else 0f, port, leftStick)
                emitCustom(ControllerMappings.customStickCode(leftStick, ControllerMappings.StickDir.DOWN, port),
                    if (vy > 0f) vy else 0f, port, leftStick)
                emitCustom(ControllerMappings.customStickCode(leftStick, ControllerMappings.StickDir.UP, port),
                    if (vy < 0f) -vy else 0f, port, leftStick)
            }
        }
    }

    // CUSTOM stick directions bound to an ARMSX2 hotkey are edge-triggered: this tracks
    // which hotkey codes are currently held past the threshold, per port, so each
    // crossing fires exactly once (re-armed on release).
    private val stickHotkeyHeld = Array(8) { HashSet<Int>() } // per unified pad slot (multitap)

    /** Fire an ARMSX2 hotkey from a non-key source (a CUSTOM stick direction crossing
     *  its threshold — edge-triggered, treated as a single press). Hold-type hotkeys
     *  (FAST_FORWARD hold, PRESSURE_MOD) are no-ops here — a stick edge has no hold
     *  semantics; the rest mirror the one-shot actions in dispatchKeyEvent. */
    private fun runStickHotkey(h: ControllerMappings.SysHotkey) {
        when (h) {
            ControllerMappings.SysHotkey.MENU -> InGameOverlay.toggle()
            ControllerMappings.SysHotkey.OPEN_CHEATS -> openCheatsForRunningGame()
            ControllerMappings.SysHotkey.SWAP_DISC -> promptSwapDisc()
            ControllerMappings.SysHotkey.SCREENSHOT -> com.armsx2.Screenshots.capture(applicationContext)
            ControllerMappings.SysHotkey.SAVE_STATE -> saveState()
            ControllerMappings.SysHotkey.LOAD_STATE -> loadState()
            ControllerMappings.SysHotkey.CYCLE_SLOT -> cycleSaveSlot()
            ControllerMappings.SysHotkey.TEXTURE_DUMP -> toggleTextureDump()
            ControllerMappings.SysHotkey.FAST_FORWARD_TOGGLE -> toggleFastForward()
            ControllerMappings.SysHotkey.GYRO_TOGGLE -> toggleGyro()
            // GYRO_HOLD needs key up/down edges, which this edge-triggered path (stick
            // directions / combos) doesn't provide — behave as a toggle here rather than
            // latching gyro on with no release.
            ControllerMappings.SysHotkey.GYRO_HOLD -> toggleGyro()
            ControllerMappings.SysHotkey.GYRO_RECENTER -> recenterGyro()
            ControllerMappings.SysHotkey.RES_UP -> stepResolution(1)
            ControllerMappings.SysHotkey.RES_DOWN -> stepResolution(-1)
            ControllerMappings.SysHotkey.ACHIEVEMENTS -> com.armsx2.ui.emulation.EmulationMenuInputController.open(com.armsx2.ui.emulation.EmulationMenuTab.Options)
            ControllerMappings.SysHotkey.CLOSE_GAME -> closeGame()
            ControllerMappings.SysHotkey.QUIT_APP -> exitApp()
            ControllerMappings.SysHotkey.SAVE_AND_EXIT -> closeGame(saveAutosave = true)
            ControllerMappings.SysHotkey.RESET_GAME -> restart()
            ControllerMappings.SysHotkey.SLOW_DOWN -> toggleSlowDown()
            ControllerMappings.SysHotkey.TOGGLE_OSD -> hotkeyToast(InGameOverlay.cycleOsd())
            ControllerMappings.SysHotkey.TOGGLE_KEYBOARD -> toggleSoftKeyboard()
            // A stick edge has no release, so the hold becomes a single step back — which is
            // still useful (one snapshot per flick) and cannot latch rewind on with nothing
            // to turn it off.
            ControllerMappings.SysHotkey.REWIND -> com.armsx2.core.Ps1Emulation.stepBack()
            // Hold-type hotkeys have no one-shot stick-edge meaning.
            ControllerMappings.SysHotkey.FAST_FORWARD,
            ControllerMappings.SysHotkey.PRESSURE_MOD -> {}
        }
    }

    /** Emit one CUSTOM stick-direction binding given its 0..1 deflection [mag]
     *  toward that direction. D-pad codes (19-22) are skipped — dispatchDpadCombined
     *  owns them; analog codes (110-123) stay proportional; others are thresholded. */
    private fun emitCustom(code: Int, mag: Float, port: Int, srcLeft: Boolean) {
        // Bound to an ARMSX2 hotkey? Edge-trigger it (fire once on threshold crossing,
        // re-arm on release) instead of sending a PS2 button.
        ControllerMappings.hotkeyForStickCode(code)?.let { hk ->
            val held = stickHotkeyHeld[port]
            if (mag > STICK_DIGITAL_THRESHOLD) {
                if (held.add(code)) runStickHotkey(hk)
            } else {
                held.remove(code)
            }
            return
        }
        if (code in 19..22) return
        if (code in 110..123) {
            // Analog target: shape with the SOURCE stick's feel settings (the stick
            // being physically moved), and contribute to the merge layer instead of
            // writing directly, so a CUSTOM direction can't fight the other stick's
            // ANALOG writer (or a trigger/button bound to the same direction).
            val m = shapeStickMag(mag, srcLeft)
            accumAnalog(code, m)
        } else {
            NativeApp.setPadButtonForPort(port, code, 32767, mag > STICK_DIGITAL_THRESHOLD)
        }
    }

    /** Stick-as-button: press [posCode] / [negCode] once the axis passes the digital
     *  threshold. setPadButton is a state set, so re-sending the same state is a no-op. */
    // [v] is the already-corrected axis value (swap/invert applied by dispatchStick).
    private fun sendAxisDigital(v: Float, posCode: Int, negCode: Int, port: Int) {
        NativeApp.setPadButtonForPort(port, posCode, 32767, v > STICK_DIGITAL_THRESHOLD)
        NativeApp.setPadButtonForPort(port, negCode, 32767, v < -STICK_DIGITAL_THRESHOLD)
    }

    // D-pad codes (19-22) THIS function last pressed, so it releases only its own
    // presses. Owns the D-pad from ALL non-KeyEvent sources: the physical HAT, a
    // stick in DPAD mode, and any CUSTOM stick direction bound to a D-pad code.
    // PER-PORT (index = player) so P1 and P2 D-pad presses can't release each other.
    private val dpadOwnHeld = Array(8) { HashSet<Int>() } // per unified pad slot (multitap)

    /** True when any CUSTOM-mode stick has a direction bound to a D-pad code, for
     *  the given player. */
    private fun customTargetsDpad(port: Int): Boolean {
        for (isLeft in booleanArrayOf(true, false)) {
            if (ControllerMappings.stickModeFor(isLeft, port) != ControllerMappings.StickMode.CUSTOM) continue
            for (dir in ControllerMappings.StickDir.values())
                if (ControllerMappings.customStickCode(isLeft, dir, port) in 19..22) return true
        }
        return false
    }

    /** Drive the PS2 D-pad from every non-KeyEvent source that can map to it — the
     *  physical HAT, a stick in DPAD mode, and CUSTOM directions bound to a D-pad
     *  code — through ONE change-tracked owner. Writing all four codes every event
     *  (the old approach) released a held direction whenever the stick re-centered
     *  or another stick emitted an event; tracking our own presses avoids that and
     *  never clobbers a physical D-pad arriving as KeyEvents. */
    private fun dispatchDpadCombined(ev: MotionEvent, port: Int) {
        val held = dpadOwnHeld[port]
        // When the D-pad drives the left stick, the HAT is folded into the stick
        // in dispatchStick — ignore it here so it doesn't ALSO press the d-pad.
        val dpadAsStick = ControllerMappings.dpadAsLeftStick()
        val rawHatX = if (dpadAsStick) 0f else ControllerMotion.centered(ev, MotionEvent.AXIS_HAT_X)
        val rawHatY = if (dpadAsStick) 0f else ControllerMotion.centered(ev, MotionEvent.AXIS_HAT_Y)
        val hatX = if (hotkeyOwnsButton(ev.deviceId, if (rawHatX > 0) KeyEvent.KEYCODE_DPAD_RIGHT else KeyEvent.KEYCODE_DPAD_LEFT)) 0f else rawHatX
        val hatY = if (hotkeyOwnsButton(ev.deviceId, if (rawHatY > 0) KeyEvent.KEYCODE_DPAD_DOWN else KeyEvent.KEYCODE_DPAD_UP)) 0f else rawHatY
        val hatActive = hatX != 0f || hatY != 0f
        // "Stick as D-pad" preset (StickMode.DPAD, opt-in): a stick in DPAD mode drives
        // the PS2 d-pad through THIS single change-tracked owner (folded via foldStick
        // below) so it can never release — or be released by — the physical HAT. Left
        // stick = AXIS_X/Y, right = AXIS_Z/RZ. dispatchStick's DPAD branch is a no-op by
        // design so there is exactly one writer. The combined owner also still handles
        // the physical HAT and CUSTOM directions bound to a d-pad code.
        val leftDpad = ControllerMappings.stickModeFor(true, port) == ControllerMappings.StickMode.DPAD
        val rightDpad = ControllerMappings.stickModeFor(false, port) == ControllerMappings.StickMode.DPAD
        // Nothing we own could be active → release what we hold and bail, so we
        // never touch the D-pad bits a KeyEvent-style physical D-pad drives.
        if (!hatActive && !leftDpad && !rightDpad && !customTargetsDpad(port)) {
            if (held.isNotEmpty()) {
                held.forEach { NativeApp.setPadButtonForPort(port, it, 0, false) }
                held.clear()
            }
            return
        }
        // HAT → D-pad only when that direction is still bound. The physical HAT never
        // flows through the keycode binding path (it arrives as a motion axis), so
        // clearing/reassigning a D-pad direction in the Pad tab was previously ignored
        // here. The custom-stick→D-pad fold below is a SEPARATE binding and stays
        // active even when the physical D-pad is cleared.
        val dpRightBound = ControllerMappings.targetForPhysical(KeyEvent.KEYCODE_DPAD_RIGHT, port) != null
        val dpLeftBound = ControllerMappings.targetForPhysical(KeyEvent.KEYCODE_DPAD_LEFT, port) != null
        val dpDownBound = ControllerMappings.targetForPhysical(KeyEvent.KEYCODE_DPAD_DOWN, port) != null
        val dpUpBound = ControllerMappings.targetForPhysical(KeyEvent.KEYCODE_DPAD_UP, port) != null
        var right = hatX > 0.5f && dpRightBound
        var left = hatX < -0.5f && dpLeftBound
        var down = hatY > 0.5f && dpDownBound
        var up = hatY < -0.5f && dpUpBound

        fun correctedStick(isLeft: Boolean, axisX: Int, axisY: Int): Pair<Float, Float> {
            var x = ControllerMotion.centered(ev, axisX)
            var y = ControllerMotion.centered(ev, axisY)
            if (ControllerMappings.stickSwapXY(isLeft)) { val t = x; x = y; y = t }
            if (ControllerMappings.stickInvertX(isLeft)) x = -x
            if (ControllerMappings.stickInvertY(isLeft)) y = -y
            return x to y
        }
        fun foldStick(isLeft: Boolean, axisX: Int, axisY: Int) {
            val (x, y) = correctedStick(isLeft, axisX, axisY)
            right = right || x > STICK_DIGITAL_THRESHOLD
            left = left || x < -STICK_DIGITAL_THRESHOLD
            down = down || y > STICK_DIGITAL_THRESHOLD
            up = up || y < -STICK_DIGITAL_THRESHOLD
        }
        val (foldRightX, foldRightY) = rightStickAxes(ev.deviceId)
        if (leftDpad) foldStick(true, MotionEvent.AXIS_X, MotionEvent.AXIS_Y)
        if (rightDpad) foldStick(false, foldRightX, foldRightY)

        // Fold CUSTOM directions that target a D-pad code so they share this owner.
        fun foldCustom(isLeft: Boolean, axisX: Int, axisY: Int) {
            if (ControllerMappings.stickModeFor(isLeft, port) != ControllerMappings.StickMode.CUSTOM) return
            val (x, y) = correctedStick(isLeft, axisX, axisY)
            fun mark(dir: ControllerMappings.StickDir, active: Boolean) {
                if (!active) return
                when (ControllerMappings.customStickCode(isLeft, dir, port)) {
                    22 -> right = true
                    21 -> left = true
                    20 -> down = true
                    19 -> up = true
                }
            }
            mark(ControllerMappings.StickDir.RIGHT, x > STICK_DIGITAL_THRESHOLD)
            mark(ControllerMappings.StickDir.LEFT, x < -STICK_DIGITAL_THRESHOLD)
            mark(ControllerMappings.StickDir.DOWN, y > STICK_DIGITAL_THRESHOLD)
            mark(ControllerMappings.StickDir.UP, y < -STICK_DIGITAL_THRESHOLD)
        }
        foldCustom(true, MotionEvent.AXIS_X, MotionEvent.AXIS_Y)
        foldCustom(false, foldRightX, foldRightY)

        // Write only on change so a resting stick's motion stream can't re-release
        // a direction the physical D-pad is also holding.
        fun apply(code: Int, on: Boolean) {
            val was = held.contains(code)
            if (on == was) return
            padTrace { "dpad code=$code on=$on port=$port" }
            NativeApp.setPadButtonForPort(port, code, if (on) 32767 else 0, on)
            if (on) held.add(code) else held.remove(code)
        }
        apply(22, right) // D-pad right
        apply(21, left)  // D-pad left
        apply(20, down)  // D-pad down
        apply(19, up)    // D-pad up
    }


    private fun sendTrigger(event: MotionEvent, axisA: Int, axisB: Int, code: Int, port: Int, axisC: Int = -1) {
        // A pad with NO analog trigger axis at all — a Nintendo Switch Pro Controller, or an
        // 8BitDo Pro in Switch mode, which enumerates as one (vendor 0x057e) — delivers L2/R2
        // ONLY as KEYCODE_BUTTON_L2/R2 key events. Its axis list is just X/Y, Z/RZ and the HAT.
        //
        // Reading the absent trigger axes yields 0.0, so the lines below wrote "trigger
        // released" on EVERY motion event. Hold R2 and move the stick and the stick's own
        // motion event cancelled the held trigger — "R2 and the stick can't be used at the
        // same time", which kills racing games. Buttons were unaffected because nothing on the
        // motion path writes them; only L2/R2 have a motion-side writer. Same shape as the
        // D-pad "last write wins" bug handled in dispatchDpadCombined.
        //
        // When the device has none of these axes, leave the key path in sole charge.
        if (!ControllerMotion.hasAxis(event, axisA) && !ControllerMotion.hasAxis(event, axisB) &&
            !ControllerMotion.hasAxis(event, axisC))
            return

        // Pads report L2/R2 on AXIS_*TRIGGER or on AXIS_BRAKE/GAS — take the higher of
        // the two, clamping negatives (some non-Xbox pads idle an unused trigger axis at
        // -1). Then apply the SMALL trigger deadzone and re-normalize the remaining range
        // to 0..1, so pressure ramps smoothly from zero to full instead of flicking on/off
        // around the old hard 15% stick-deadzone boundary (the jitter non-Xbox pads showed)
        // — and the low 15% of travel is no longer wasted.
        // Honor the L2/R2 binding: triggers arrive as motion axes, never through the
        // keycode binding path, so clearing/remapping them in the Pad tab was ignored.
        // Resolve the physical trigger keycode to its mapped PS2 target — null = cleared,
        // so the trigger is disabled; otherwise drive the resolved (possibly remapped) code.
        val target = ControllerMappings.targetForPhysical(code, port) ?: return
        val raw = ControllerMotion.trigger(event, axisA, axisB, axisC)
        val out = if (hotkeyOwnsButton(event.deviceId, code) || raw <= TRIGGER_DEAD) 0f
            else (raw - TRIGGER_DEAD) / (1f - TRIGGER_DEAD)
        if (target in 110..123) {
            // Trigger bound to a PS2 STICK direction ("(send)" rows): contribute the
            // proportional pressure to the merge layer so it can't be released by
            // the target stick's own (resting) ANALOG writer in the same event.
            accumAnalog(target, out)
        } else {
            NativeApp.setPadButtonForPort(port, target, (out * 32767).toInt(), out > 0f)
        }
    }

    /** Set in onPause when the screen goes off (a real sleep), consumed in onResume so the sleep
     *  chime is paired with a wake chime + a brief "Welcome Back!" — never on a plain background. */
    private var wasAsleep = false

    /** Frees a pad's slot in PadRouter when its controller is unplugged / power-cycled, so a
     *  re-enumerated device (a NEW deviceId after AYANEO sleep/wake) re-claims Player 1 instead of
     *  the stale dead id owning it and shunting gameplay to an un-armed pad (#394). Registered in
     *  onCreate and kept alive across pause so the wake-time remove/add is caught. */
    private val inputDeviceListener = object : android.hardware.input.InputManager.InputDeviceListener {
        override fun onInputDeviceAdded(deviceId: Int) {
            ControllerMotion.invalidate(deviceId)
            joyconLoggedDevices.remove(deviceId)
            logControllerDeviceOnce(deviceId)
        }
        override fun onInputDeviceChanged(deviceId: Int) {
            val wasController = deviceId in controllerKeyDevices || ControllerMotion.isControllerDevice(deviceId)
            ControllerMotion.invalidate(deviceId)
            joyconLoggedDevices.remove(deviceId)
            if (wasController || ControllerMotion.isControllerDevice(deviceId)) resetPadState()
            logControllerDeviceOnce(deviceId)
        }
        override fun onInputDeviceRemoved(deviceId: Int) {
            controllerHolds.releaseDevice(deviceId, ::releaseControllerHold)
            val wasController = controllerKeyDevices.remove(deviceId) || ControllerMotion.isControllerDevice(deviceId) ||
                (0 until NativeApp.MAX_PLAYERS).any { com.armsx2.input.PadRouter.deviceIdForPort(it) == deviceId }
            ControllerMotion.invalidate(deviceId)
            joyconLoggedDevices.remove(deviceId)
            com.armsx2.input.PadRouter.forgetDevice(deviceId)
            if (wasController) resetPadState()
        }
    }

    /** settings.toml's [audio] background_playback — the user opting IN to a game that keeps
     *  running with the screen off. Read from disk (there is no live-apply path for the PS1
     *  settings; the tabs write the file and the core re-reads it), and cached per read failure
     *  as false so the safe behaviour is the fallback. The CORE enforces this too, in
     *  applyHostControlRequests — this copy only decides whether we bother asking. */
    private fun backgroundPlaybackEnabled(): Boolean =
        runCatching {
            // active(), not load(): a game that pins its own background-playback answer must get
            // that answer, not the global one.
            com.armsx2.config.Ps1SettingsStore.active(applicationContext).audioBackgroundPlayback
        }.getOrDefault(false)

    /** Park / restart the emulator's platform audio stream and its audio focus together.
     *  No-op when the user asked for background playback. */
    private fun suspendEmulatorAudio(suspended: Boolean) {
        com.armsx2.EmuAudioFocus.setForeground(!suspended)
        // Presentation is suspended on the SAME transitions but is NOT subject to
        // background_playback: that setting is about hearing the game with the screen off,
        // and there is never a reason to keep drawing to a window nobody can see. Measured
        // at ~6.5 jiffies/s of system time uploading and posting invisible frames.
        runCatching { NativeApp.setPresentationSuspended(suspended) }
        if (backgroundPlaybackEnabled()) return
        runCatching { NativeApp.setAudioSuspended(suspended) }
        if (suspended) {
            runCatching { com.armsx2.EmuAudioFocus.release(this) }
        } else if (eState.value == EmuState.RUNNING || eState.value == EmuState.PAUSED) {
            runCatching { com.armsx2.EmuAudioFocus.acquire(this) }
        }
    }

    override fun onPause() {
        if (ctrCompanionDelegate.isInitialized()) ctrCompanion.pause()
        com.armsx2.ui.home.HomeInputController.finishTileMove()
        // Leaving the foreground: whatever was held gets no UP event (Android stops
        // delivering to us), so drop every pad bit or the game keeps running with a
        // direction/button stuck down when we come back.
        resetPadState()
        // DS-lid-style chime when the SCREEN is going off (device sleeping) — gated on isInteractive
        // so a plain background (home / recents, screen still on) stays silent. Fires before we pause
        // audio below so the blip is heard as the device sleeps.
        if ((getSystemService(android.content.Context.POWER_SERVICE) as? android.os.PowerManager)?.isInteractive == false) {
            wasAsleep = true
            com.armsx2.MenuSfx.play(com.armsx2.MenuSfx.Event.SLEEP)
        }
        com.armsx2.navigation.UiNavigator.drawerOpen.value = false
        // Mark backgrounded BEFORE opening the overlay below. open() sets overlayVisible = true,
        // which re-fires the pause-music LaunchedEffect — and without this flag already false, that
        // effect would call start() and play the track on the OS home screen. setForeground(false)
        // also pauses whatever is currently playing.
        com.armsx2.PauseMusic.setForeground(false)
        // Leaving the app (home / recents / slide-out) while a game is running:
        // open the pause OVERLAY instead of a silent pause. A bare pause left
        // users staring at a frozen game with no obvious way back — they had to
        // know to open the menu and tap Resume. open() pauses the VM AND shows
        // the pause menu, so returning lands straight on the Resume button.
        // No-op if the overlay is already up (it already paused the game).
        if (eState.value == EmuState.RUNNING && !backgroundPlaybackEnabled())
            InGameOverlay.open()
        // ★ The real fix for "the game keeps playing quietly out of a sleeping device".
        //
        // Pausing the VM is NOT enough on its own. The core answers a pause with
        // SDL_PauseAudioDevice(), which only makes SDL's audio thread hand the backend silence —
        // the OpenSL ES player stays PLAYING, AudioFlinger keeps our track Active, the output
        // thread never reaches standby and AudioManager.isMusicActive() stays true for as long as
        // we are backgrounded. Verified on a Retroid Pocket 6: with the screen off, `dumpsys
        // audio` still reported our player as `state:started`. setAudioSuspended stops the stream
        // itself. Focus goes back at the same time so the system's own sounds are unobstructed.
        suspendEmulatorAudio(true)
        // Persist Vulkan pipeline cache before Android can reap the process.
        // ~VKShaderCache only fires on a clean device teardown, but swipe-kill
        // / OOM-kill skip that path — every cold launch would otherwise
        // re-compile every TFX pipeline from scratch. No-op on OpenGL.
        NativeApp.flushShaderCache()
        // PGO instrument build: flush profile counters so a profiling run survives
        // an Android process kill. No-op in normal builds.
        runCatching { NativeApp.dumpPgoProfile() }
        // Library music must not keep playing out of a backgrounded app — it would sound
        // like the emulator ignoring the home button. Paused, not stopped, so returning
        // to the library picks it back up.
        com.armsx2.LibraryMusic.pause()
        com.armsx2.ui.bigpicture.BigPictureMusic.setForeground(false)
        // Pause-menu track was already paused by setForeground(false) at the top of onPause.
        super.onPause()
    }

    /**
     * Hard backstop: nothing emulates while we are not visible.
     *
     * onPause above opens the pause OVERLAY, which is what pauses the VM — but only when eState is
     * exactly RUNNING. Any state that is neither RUNNING nor genuinely paused (a manager screen up,
     * a launch still settling, the overlay already visible from a path that did not pause) slipped
     * through and left the core stepping — and, because ArmsxSession only stops the SDL audio device
     * on setPaused/fast-forward, still playing audio — behind the home screen. pause() is idempotent
     * request-parking, so calling it here can only ever be a no-op.
     */
    override fun onStop() {
        dualScreen.stop()
        if ((eState.value == EmuState.RUNNING || eState.value == EmuState.PAUSED) &&
            !backgroundPlaybackEnabled()
        ) {
            pause()
        }
        // Same backstop reasoning as the pause above, for the stream: onPause suspends it, but a
        // path that reaches onStop without having gone through a normal onPause (or one that ran
        // before a VM existed) would otherwise leave it running behind the lock screen.
        // setAudioSuspended is idempotent request-parking, so this is a no-op when onPause won.
        suspendEmulatorAudio(true)
        // Out of sight: the Discord helper drains once a second instead of twenty times and the
        // snapshot poll waits, rather than both running on behind a locked screen for hours.
        com.armsx2.DiscordPresence.setForeground(false)
        super.onStop()
    }

    /** Focus loss (notification shade, split-screen handoff, a system dialog) does NOT
     *  pause the activity, but key UPs stop arriving — so release the pad here too.
     *  Without this, a button held as the shade is pulled down stays pressed forever. */
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus) {
            com.armsx2.ui.emulation.EmulationMenuInputController.cancelConfirm(reset = true)
            com.armsx2.ui.emulation.QuickMenuOrder.finish(false)
            resetPadState()
        }
    }

    private val ctrCompanionDelegate = lazy { com.armsx2.companion.CtrCompanion(this) }
    private val dualScreen by lazy { DualScreenController(this) }

    override fun onStart() {
        super.onStart()
        dualScreen.start()
    }
    private val ctrCompanion by ctrCompanionDelegate

    override fun onResume() {
        super.onResume()
        ctrCompanion.resume()
        // Back in sight: the Discord helper returns to draining at full rate and the friends
        // snapshot poll resumes. Paired with setForeground(false) in onStop.
        com.armsx2.DiscordPresence.setForeground(true)
        // Restart the platform audio stream FIRST, before anything below can ask the core for a
        // frame. Un-suspending is what actually undoes onPause/onStop — the VM's own resume still
        // belongs to the pause overlay's Resume button, which is where it has always been — and
        // the core applies the un-suspend ahead of any queued resume for exactly this reason.
        suspendEmulatorAudio(false)
        // Woke from a real sleep (paired with the onPause sleep chime): play the wake chime + a brief
        // top-left "Welcome Back!". A plain background return never set wasAsleep, so this only fires
        // after an actual screen-off sleep.
        if (wasAsleep) {
            wasAsleep = false
            com.armsx2.MenuSfx.play(com.armsx2.MenuSfx.Event.WAKE)
            if (prefs.getBoolean("ui.hotkeyToasts", true))
                com.armsx2.ui.WelcomeBanner.show(com.armsx2.i18n.I18n.get("app.welcomeBack"))
        }
        // #394 backstop: a controller that slept and woke returns with a NEW deviceId, so drop any
        // pad slot whose device is no longer connected — the re-enumerated pad then re-claims Player 1
        // rather than the dead id silently owning it. (inputDeviceListener catches the live remove;
        // this covers a remove that landed while we were paused / was never delivered.)
        com.armsx2.input.PadRouter.pruneStale(android.view.InputDevice.getDeviceIds())
        // Returning to the foreground: call start(), not resume(). A PERMANENT audio-focus
        // loss (another media app took over — YouTube, iiSU) releases our player entirely,
        // and resume() only un-pauses an existing player, so the music stayed dead until a
        // full app restart (#398-adjacent report). start() rebuilds a released player — and
        // still just un-pauses a merely-paused one — while its own guards keep it a no-op
        // when the setting is off, a VM is running, or that other app is still playing.
        com.armsx2.LibraryMusic.start(this)
        com.armsx2.ui.bigpicture.BigPictureMusic.setForeground(true)
        // Back in the foreground: clear the background guard first, THEN restart the pause track if a
        // menu is still up. The LaunchedEffect won't do it — the overlay states didn't change while
        // we were away, so it never re-runs — and start() no-ops until foreground is true again.
        com.armsx2.PauseMusic.setForeground(true)
        if (WindowImpl.overlayVisible.value || WindowImpl.inGameScreen.value != null) {
            com.armsx2.PauseMusic.start(this)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleExternalLaunchIntent(intent)
    }

    override fun onDestroy() {
        if (ctrCompanionDelegate.isInitialized()) ctrCompanion.close()
        dualScreen.close()
        getSystemService(android.hardware.input.InputManager::class.java)
            ?.unregisterInputDeviceListener(inputDeviceListener)
        // On a CONFIGURATION-driven recreate (e.g. Samsung DeX moving the activity to
        // an external display, density/uiMode change) Android destroys+recreates us.
        // Do NOT tear down the native VM or hard-kill the process then — that races the
        // recreate and crashes ("this app has a bug"). Only shut down on a real finish.
        if (isChangingConfigurations()) {
            super.onDestroy()
            return
        }
        if (instance === this) stop()
        super.onDestroy()
    }

    private fun handleExternalLaunchIntent(intent: Intent?) {
        val raw = extractLaunchUri(intent) ?: return
        persistReadGrant(intent, raw)
        currentGame.value = null
        // CUE is a first-class disc descriptor in the native core. Preserve it so the parser
        // sees track layout and audio metadata instead of silently replacing it with one BIN.
        pendingExternalLaunch.value = raw.toString()
        launchPendingExternalGameIfReady()
    }

    private fun extractLaunchUri(intent: Intent?): Uri? {
        if (intent == null)
            return null

        intent.data?.let { return it }

        val stream: Uri? = if (Build.VERSION.SDK_INT >= 33) {
            intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(Intent.EXTRA_STREAM) as? Uri
        }
        stream?.let { return it }

        intent.clipData?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.uri?.let { return it }

        for (key in listOf("path", "game", "rom", "uri", "android.intent.extra.STREAM")) {
            val value = intent.getStringExtra(key)?.takeIf { it.isNotBlank() } ?: continue
            return value.toUri()
        }

        return null
    }

    private fun persistReadGrant(intent: Intent?, uri: Uri) {
        if (uri.scheme != "content" || intent == null)
            return

        val flags = intent.flags
        if ((flags and Intent.FLAG_GRANT_READ_URI_PERMISSION) == 0 ||
            (flags and Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION) == 0)
            return

        runCatching {
            contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION,
            )
        }
    }
}
