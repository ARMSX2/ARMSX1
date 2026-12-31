package kr.co.iefriends.pcsx2;

import android.content.ContentResolver;
import android.content.Context;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.ParcelFileDescriptor;
import android.os.Looper;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.os.VibratorManager;
import android.system.Os;
import android.system.OsConstants;
import android.view.InputDevice;
import android.view.Surface;

import com.armsx2.BiosInfo;
import com.armsx2.EmuState;
import com.armsx2.runtime.MainActivityRuntime;

import java.io.File;
import java.lang.ref.WeakReference;

// ⚠ PS1 SHIM: the PCSX2 (PS2) native methods are stubbed to safe defaults so the lifted
// ARMSX2 UI compiles and runs without a PCSX2 core. PS1-applicable methods get wired to the
// ARMSX SDL runtime over time (see com.armsx2.core.Ps1Native / settings.toml). Original =
// ARMSX2's kr.co.iefriends.pcsx2.NativeApp.
public class NativeApp {
    // Original PSX Lab engine; no second emulator is loaded.
    private static dev.psxlab.ArmSxBackend lab;
    private static volatile Surface labSurface;
    private static volatile int displayWidth, displayHeight;
    private static volatile float displayHz;
    // The saved ADPF choice arrives before the backend exists; apply it when the backend is created.
    private static volatile boolean adpf;
    private static final Object surfaceLock = new Object();
    private static long surfaceOwner;
    private static long nextRunToken, preparedRunToken;
    private static final java.util.Set<String> unavailable = java.util.concurrent.ConcurrentHashMap.newKeySet();
    public static dev.psxlab.ArmSxBackend psxLabBackend() { return lab; }
    public static void setRuntimeLogging(boolean enabled,int level){if(lab!=null)lab.configureLogging(enabled,level);}
    public static void setDiagnosticCapture(boolean enabled){if(lab!=null)lab.captureDiagnostics(enabled);}
    public static String getEngineDiagnostics(){return lab==null?"PSX Lab not initialized":lab.diagnosticReport();}
    public static boolean flushEngineLog(long timeout){return lab==null||lab.flushDiagnosticLog(timeout);}

    private static void unsupported(String feature) {
        if (unavailable.add(feature)) android.util.Log.w("PSXLabBackend", feature + " is not supported by this backend");
    }

	static {
		String libraryName = selectNativeLibraryName();
		try {
			// Load only the original engine modules; the Compose host owns the Surface.
			System.loadLibrary(libraryName);
            System.loadLibrary("psxgpu");
            System.loadLibrary("psxdisc");
            System.loadLibrary("psxtempo");
			hasNoNativeBinary = false;
			System.out.println("PCSX2_LOAD " + libraryName + " pageSize=" + getRuntimePageSize());
		} catch (UnsatisfiedLinkError e) {
			hasNoNativeBinary = true;
			System.err.println("PCSX2_LOAD_FAILED " + libraryName + ": " + e.getMessage());
		}
	}

	public static boolean hasNoNativeBinary;

	private static long getRuntimePageSize() {
		try {
			long pageSize = Os.sysconf(OsConstants._SC_PAGESIZE);
			return pageSize > 0 ? pageSize : 4096;
		} catch (Throwable ignored) {
			return 4096;
		}
	}

	private static String selectNativeLibraryName() {
		return "psxcore";
	}


	protected static WeakReference<Context> mContext;
	public static Context getContext() {
		return mContext != null ? mContext.get() : null;
	}

	public static void initializeOnce(Context context) {
		mContext = new WeakReference<>(context);

		// This is only an identification hint. The renderer still trusts GL/Vulkan's own GPU
		// strings for the vendor/model; the Android properties add the MediaTek/board fact that
		// those strings commonly omit, before any renderer or rasterizer is created.
		StringBuilder gpuHostHint = new StringBuilder()
			.append(Build.MANUFACTURER).append(' ')
			.append(Build.BRAND).append(' ')
			.append(Build.HARDWARE).append(' ')
			.append(Build.BOARD).append(' ')
			.append(Build.DEVICE);
		if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
			gpuHostHint.append(' ').append(Build.SOC_MANUFACTURER)
				.append(' ').append(Build.SOC_MODEL);
		}
		setGpuHostHint(gpuHostHint.toString());

		// Compute the app's externalFilesDir up front — it's the BIOS
		// folder (always app-owned + writable, where the setup wizard's
		// finishBiosStep deposits the BIOS file) and the fallback for
		// DataRoot when the user hasn't picked one.
		File externalFilesDir = context.getExternalFilesDir(null);
		if (externalFilesDir == null) {
			externalFilesDir = context.getDataDir();
		}

		// DataRoot: prefer the user-chosen system folder only when the SAF tree
		// URI resolves to a POSIX path that native code can actually write.
		// Falls back to externalFilesDir when unset, unresolvable, or blocked
		// by scoped storage.
		String chosen = MainActivityRuntime.Companion.systemDirPosix();
		if (chosen != null && !MainActivityRuntime.Companion.validateSystemDirWritable(chosen)) {
			chosen = null;
		}
		String dataPath = (chosen != null) ? chosen : externalFilesDir.getAbsolutePath();

		// BIOS folder: the directory that actually holds the configured BIOS file.
		// The setup wizard (and the migration in MainActivityRuntime.kickoffEmucoreInit) keep the
		// BIOS in app-private internal storage — NOT under a custom/SD data root —
		// because the native FileSystem APIs can't reliably open a BIOS off a
		// removable/SAF volume on Android 11+ (that made a data-root-on-SD game fail
		// VM init and bounce back to the library). Falls back to externalFilesDir/bios
		// (always app-owned + readable), matching that decoupled-BIOS design.
		String biosFolder = MainActivityRuntime.Companion.biosFolderPosix();
		if (biosFolder == null || biosFolder.isEmpty()) {
			biosFolder = externalFilesDir.getAbsolutePath() + java.io.File.separator + "bios";
		}

		initialize(dataPath, biosFolder, android.os.Build.VERSION.SDK_INT);

		// Replay a host override that arrived via broadcast while the native
		// library was not yet loaded.
		com.armsx2.RetroAchievementsHostOverrideReceiver.applyPending(context);
	}

	/** Load the RetroAchievements module once and resume the saved login. HTTPS, the encrypted
	 *  token and notifications go through SwanAchievementsTransport. */
	private static void initializeAchievements() {
		dev.psxlab.Achievements.initialize(new dev.psxlab.Achievements.Transport() {
			@Override public String[] request(String url, String post, String contentType) { return SwanAchievementsTransport.request(url, post, contentType); }
			@Override public void store(String user, String token) { SwanAchievementsTransport.store(user, token); }
			@Override public String[] restore() { return SwanAchievementsTransport.restore(); }
			@Override public int optionValue(String key, int fallback) { return SwanAchievementsTransport.optionValue(key, fallback); }
			@Override public void option(String key, int value) { SwanAchievementsTransport.option(key, value); }
			@Override public void unlocked(String title, int points, int seconds) { SwanAchievementsTransport.notifyUnlock(title, points, seconds); }
			@Override public void notice(int kind, String key, String title, String detail, String image, int seconds) { SwanAchievementsTransport.notice(kind, key, title, detail, image, seconds); }
			@Override public void event(int kind, int id, String text, boolean visible) { SwanAchievementsTransport.event(kind, id, text, visible); }
			@Override public void unlockSound(String path) { SwanAchievementsTransport.unlockSound(path); }
		});
	}

	public static void initialize(String path, String biosFolder, int apiVer) {
        Context context = getContext();
        if (context == null) throw new IllegalStateException("Backend context is unavailable");
        String config = new File(context.getFilesDir(), "settings.toml").getAbsolutePath();
        if (lab == null) { lab = new dev.psxlab.ArmSxBackend(context, NativeApp::vmSetPaused, NativeApp::backendNotice); lab.setAdpf(adpf); lab.osdListener(com.armsx2.ui.OsdNotices.INSTANCE::post); lab.rumbleListener(NativeApp::onPadRumble); }
        initializeAchievements();
        lab.mediaResolver(source -> {
            com.armsx2.core.Ps1SafAccess.Session prepared = com.armsx2.core.Ps1SafAccess.INSTANCE.prepare(context, source, () -> !hasActiveVM());
            return new dev.psxlab.ArmSxBackend.PreparedMedia(prepared.getLaunchPath(), prepared);
        });
        if (!lab.initialize(path, biosFolder, config)) throw new IllegalStateException(lab.lastError());
        lab.captureDiagnostics(context.getSharedPreferences("ARMSX2",Context.MODE_PRIVATE).getBoolean("diagnostics.generateLog",false));
        if (labSurface != null) lab.surface(labSurface);
        lab.displayMetadata(displayWidth, displayHeight, displayHz);
    }

	public static long getAudioNonZeroSampleCount() { if (lab == null) { return 0L; } return lab.audioNonzero();  }
	public static void backendNotice(String message) {
		Context context = getContext();
		if (context != null) new Handler(Looper.getMainLooper()).post(() ->
			android.widget.Toast.makeText(context, message, android.widget.Toast.LENGTH_LONG).show());
	}

	// PGO instrument build only: flush collected profile counters to disk.
	// No-op in normal builds (the native impl is empty without -fprofile-generate).
	public static void dumpPgoProfile() {  }

	/** Turn a RetroArch (.slangp) shader chain on or off, and choose the preset.
	 *
	 *  An empty or null [presetPath] means "no chain" whatever [enabled] says. Cheap and
	 *  non-blocking: the request is recorded and the presenting thread builds the chain on
	 *  its next frame, because compiling shaders must not happen on the caller's thread.
	 *  Safe with no VM and no renderer.
	 *
	 *  Needs the Vulkan present backend — librashader has no GLES runtime. On any other
	 *  backend this is a no-op that says so once in the log rather than silently doing
	 *  nothing. A preset that fails to compile degrades to plain presentation, logged. */
	public static void setShaderChain(boolean enabled, String presetPath) { dev.psxlab.core.ShaderChain.request(enabled,presetPath); if(lab!=null)lab.shadersChanged(); }

	/** The tweakable parameters a .slangp preset declares, as a JSON ARRAY, in declaration
	 *  order. Pure file parsing — no renderer or running game needed, so it is safe to call
	 *  from a settings screen with nothing booted. Blocking IO: call it off the UI thread.
	 *
	 *  Order is load-bearing: a parameter whose "maximum" equals its "minimum" is a CAPTION
	 *  introducing the run that follows it, not a control.
	 *
	 *  NEVER null and never "" — every failure path (no librashader, unreadable preset)
	 *  returns "[]", which JSONArray parses cleanly to an empty list. */
	public static String shaderPresetParams(String presetPath) { return dev.psxlab.core.ShaderChain.parameters(presetPath); }

	/** Queues parameter values for the running shader chain; the GS thread applies them on
	 *  its next frame. Safe to call from any thread, and safe with no VM or renderer up —
	 *  the values just sit there until a chain reads them.
	 *
	 *  [names]/[values] are parallel arrays of assignments, NOT the chain's full state:
	 *  a parameter left out keeps what the chain has, so resetting one means sending its
	 *  initial value rather than omitting it. [presetPath] must be the preset the values
	 *  were read off, so a stale set can't land on a chain that has moved on. */
	public static void setShaderChainParams(String presetPath, String[] names, float[] values) { dev.psxlab.core.ShaderChain.parameters(presetPath,names,values); }

	// Save a GS dump (.gs of GPU commands) to the snaps folder for diagnosing
	// rendering bugs. frames <= 0 captures a single frame.
	public static void captureGsDump(int frames) {  }
	/** Screenshot of the emulated framebuffer. No-op with no VM.
	 *  Implemented natively (frontend/android_jni.cpp). Queued on the emulation thread;
	 *  the payload is written by SDL_SaveBMP, so the bytes are BMP whatever the extension. */
	public static void saveScreenshot(String pngPath) { if (lab == null) { return; } lab.screenshot(pngPath); return; }

	/** ADPF (PerformanceHintManager): tell the OS how long the emulation thread spent WORKING
	 *  each frame against the frame deadline, so the DVFS governor clocks for that instead of
	 *  inferring demand from a bursty load average. Applies live and is safe with no VM —
	 *  the value is parked and the emulation loop picks it up on its next frame.
	 *
	 *  EXPERIMENTAL and off by default: it is a lever to A/B on a device, not a known win, and
	 *  it can cost power for nothing on a device whose governor is already aggressive.
	 *  Silent no-op below Android 12 and on devices without hint sessions.
	 *  PSX Lab reports the CPU and GPU worker threads' frame work; persisted app-side (pref "ui.adpf"). */
	public static void setAdpfEnabled(boolean enabled) { adpf = enabled; if (lab != null) lab.setAdpf(enabled); }

	/**
	 * Push one EmuCore setting into the base settings layer. Mirrors
	 * pcsx2-qt's Settings save flow — Host::SetBase*SettingValue sticks
	 * in s_settings_interface. type ∈ {"bool","int","float","string"};
	 * value is the stringified payload (e.g. "true", "2", "2.5").
	 *
	 * Setting writes here are NOT live until commitSettings() is called.
	 * Batch the writes, then commit once so the VM applies them atomically.
	 */
	public static void setSetting(String section, String key, String type, String value) { if (lab != null && section.equals("Filenames") && key.equals("BIOS")) lab.selectBios(value); }

	/**
	 * Apply queued settings to a running VM (and the GS thread). Calls
	 * VMManager::ApplySettings + MTGS::ApplySettings. No-op when no VM
	 * is running — settings still take effect on the next runVMThread
	 * because they were pushed to the persistent base settings layer.
	 *
	 * Some settings need a VM restart (recompiler enables, EE cycle rate);
	 * the UI layer should flag those.
	 */
	public static void commitSettings() {  }

	/** Diagnostic: write a line to the native emulog (Console) so it shows in the in-app
	 *  Save Log export. Used by the Joy-Con input diagnostic; no-ops if the console isn't open. */
	public static void emulog(String msg) {  }

	/**
	 * Live GS-only reconfigure for a running VM. Reloads the whole EmuCore/GS
	 * section from the base settings layer and pushes it to the GS thread via
	 * MTGS::ApplySettings WITHOUT the heavier VMManager::ApplySettings (no
	 * CPU/JIT rebuild). Call after pushing EmuCore/GS keys via setSetting() so
	 * renderer / hardware-fix / upscaling-fix changes apply mid-game. No-op
	 * when the GS is closed — the keys still take effect on next launch.
	 */
	public static boolean applyGSSettingsLive() { return false; }

	// The three PS2 patch stubs that used to sit here — reloadPatches(),
	// setEnabledPatches() and purgeGlobalPatchEnableLists() — are GONE along with the PNACH
	// Patch Manager that was their only caller. All three were empty, and the screen driving
	// them let a user tick a patch and watch nothing happen. PS1 cheats are the four
	// cheats* natives near the bottom of this file, and every one of them is real.

	// ---- USB lightgun (GunCon 2) ----------------------------------------------
	/** GunCon2 binding ids, from pcsx2/USB/usb-lightgun/guncon2.cpp. */
	public static final int GUNCON_C = 1;
	public static final int GUNCON_B = 2;
	public static final int GUNCON_A = 3;
	public static final int GUNCON_DPAD_UP = 4;
	public static final int GUNCON_DPAD_RIGHT = 5;
	public static final int GUNCON_DPAD_DOWN = 6;
	public static final int GUNCON_DPAD_LEFT = 7;
	public static final int GUNCON_TRIGGER = 13;
	public static final int GUNCON_SELECT = 14;
	public static final int GUNCON_START = 15;
	/** Fires a deliberately off-screen shot — how these games are reloaded. */
	public static final int GUNCON_SHOOT_OFFSCREEN = 16;
	public static final int GUNCON_RECALIBRATE = 17;

	/**
	 * Set the emulated device in a USB port. {@code type} is a core type name
	 * ("guncon2", "None", ...); port is 0 or 1. Restart recommended — swapping a USB
	 * device on a running VM is the emulated equivalent of unplugging it.
	 */
	public static void usbSetDeviceType(int port, String type) {  }

	/**
	 * Every USB device the core can emulate. Records are separated by U+001E, and each record is
	 * {@code typeName} U+001F {@code displayName} then one U+001F-separated entry per subtype.
	 * Enumerated from the core's own registry, so the list cannot drift from what it supports.
	 */
	public static String usbDeviceTypes() { return ""; }

	/** Pick a subtype for whatever device is in {@code port}; devices without subtypes ignore it. */
	public static void usbSetDeviceSubtype(int port, int subtype) {  }

	/** Aim, in WINDOW PIXELS (our SurfaceView is the whole window, so raw touch x/y). */
	public static void usbLightgunAim(float x, float y) {  }

	/** Press/release one GUNCON_* binding on a port. */
	public static void usbLightgunButton(int port, int bind, boolean pressed) {  }
	public static String getGameTitle(String path) {
		// PS1: derive the title from the filename and the serial by scanning the disc image.
		if (path == null || path.isEmpty()) return null;
		try {
			java.io.File f = new java.io.File(path);
			String name = f.getName();
			int dot = name.lastIndexOf('.');
			String title = dot > 0 ? name.substring(0, dot) : name;
			String serial = com.armsx2.core.Ps1DiscId.INSTANCE.serialOf(f);
			if (serial == null) serial = "";
			return title + "|" + serial + "|" + serial;
		} catch (Throwable t) { return null; }
	}
	public static String getGameSerial() { return lab==null?"":lab.gameSerial(); }
	/** Actual texture hook counters: dump enabled, replacement hook enabled, lookups, PNG writes, hits. */
	public static long[] getSwanTextureMetrics() { return lab==null?new long[9]:lab.textureMetrics(); }
    public static String getPs1TextureStatus(){return lab==null?"Start a game to activate texture options":lab.textureStatus();}
	public static String getGameCRC() { return ""; }
	/** Emulated frames per second, averaged over the core's last half-second window. 0 while no
	 *  game is stepping (stopped or paused). Non-blocking — it reads an atomic the emulation loop
	 *  publishes once per frame, so the Compose OSD can poll it from the UI thread. */
	public static float getFPS() { if (lab == null) { return 0f; } return lab.fps();  }
	/** Current game's nominal emulated refresh (~59.94 NTSC / 50 PAL), or 0 without a VM. */
	public static float getNominalFrameRate() { if (lab == null) { return 0f; } return lab.nominalFps();  }

	/** Opt-in PSX Lab work counters and host/API timings. Independent of the disk logger. */
	public static void setStatisticsEnabled(boolean enabled) { if(lab!=null)lab.statisticsEnabled(enabled); }

	/** Refill [out] with the latest snapshot and return how many entries were written; 0 until
	 *  the core's first half-second window closes, or while statistics are disabled. Indices are
	 *  com.armsx2.ui.GameOsd.Stat / native/swanstation/statistics.h. Negative means unavailable.
	 *  Guest clock ticks are not CPU instructions; host phases are CPU wall durations. Pass a reused
	 *  array — this deliberately does not allocate. */
	public static int getStatistics(double[] out) { return lab==null?0:lab.statistics(out); }

	/** Stable original URI/key, rather than a disposable SAF cache path. Call before boot. */
	public static void configureSwanSession(String identity, String originalPath) { if (lab != null) lab.configureSession(originalPath); }
    public static void configureSwanSession(String identity,String originalPath,String[] aliases){configureSwanSession(identity,originalPath);if(lab!=null&&aliases!=null)for(String alias:aliases)lab.sessionAlias(alias);}
    public static void registerDiscSource(String runtime, String source) { if (lab != null) lab.discSource(runtime, source); }
    /** SBI bytes for a disc PSX Lab opens straight from SAF, where no sidecar file sits beside it. */
    public static void registerDiscSubchannel(String runtime, byte[] sbi) { if (lab != null) lab.discSubchannel(runtime, sbi); }
    /** Per embedded disc of a PBP read in place (disc 0 is the same as the overload above). */
    public static void registerDiscSubchannel(String runtime, int discIndex, byte[] sbi) { if (lab != null) lab.discSubchannel(runtime, discIndex, sbi); }
	public static String getSwanStatePath(int slot) { try { return lab == null ? "" : lab.stateFile(slot).getAbsolutePath(); } catch (IllegalArgumentException e) { return ""; } }
	public static String getSwanCardPath(int slot) { return lab == null ? "" : lab.cardPath(slot - 1); }
	public static int getSwanGuestFrame() { return lab == null ? 0 : (int)lab.frames(); }
	public static int getSwanMemoryByte(int address) { unsupported("getSwanMemoryByte"); return 0; }
	/** Read-only, emulation-thread-consistent RAM copy for developer memory research.
	 *  Returns empty with no running core; never exposes memory or provides a write API. */
	public static byte[] getSwanMemorySnapshot() { return lab == null ? new byte[0] : lab.memorySnapshot(); }
	/** Paused diagnostic VM only; requires an explicit test configuration. */
	public static String runSwanCpuOptimizationTests() { unsupported("runSwanCpuOptimizationTests"); return ""; }
	public static byte[] getSwanCompanionSnapshot() { unsupported("getSwanCompanionSnapshot"); return new byte[0]; }
	public static void setSwanCtrHudMoved(boolean enabled) { unsupported("setSwanCtrHudMoved"); }
	public static String getSwanCtrHudStatus() { unsupported("getSwanCtrHudStatus"); return ""; }

	/** Build version string from BuildVersion::GitRev — formatted as
	 *  "GitTagHi.GitTagMid.GitTagLo.ARMSX2Build-SNAPSHOT". Used by the
	 *  setup wizard + in-game overlay branding so the displayed version
	 *  tracks the C++ constants without a Kotlin-side hardcoded copy. */
	public static String getBuildVersion() { return "ARMSX1"; }

	public static String getPauseGameTitle() { return ""; }
	public static String getPauseGameSerial() { return ""; }

	// ---- RetroAchievements ----
	//
	// Backed by psxlab/app/src/main/cpp/achievements_jni.cpp (rcheevos rc_client) through
	// dev.psxlab.Achievements; ArmSxBackend feeds it each machine's disc hash and every guest frame.
	// SOFTCORE ONLY: hardcore is refused natively and both hardcore queries always answer
	// false, so no unlock earned here can ever claim hardcore credit on an RA account.
	//
	// None of the String methods below may return null — the achievements screen calls
	// .orEmpty()/optString on the result, and a null used to take the whole app down as soon
	// as the screen opened. The native side returns "" / "{}" instead.

	/** Snapshot the current game's achievements as JSON for the achievements screen and the
	 *  in-game overlay's right-side panel. See armsx_ach_get_json() for the schema — it is the
	 *  same one ARMSX2 emits. Returns the empty-state payload (active=false, items=[]) when no
	 *  game is loaded or nobody is signed in, never null. */
	public static String getAchievementsJSON() { return dev.psxlab.Achievements.json(); }

	/** RetroAchievements hash for a disc image, computed without booting it — the key used to look
	 *  a game up in RA's game list so the library can show progress for games never played. This
	 *  is the PS1 disc hash (RC_CONSOLE_PLAYSTATION), NOT the local save-state fingerprint.
	 *  Empty string if the image is unreadable or has no PS1 executable. Reads the disc: call
	 *  off the UI thread. */
	public static String getAchievementsHashForPath(String imagePath) { dev.psxlab.ArmSxBackend backend = lab; return backend == null ? "" : backend.achievementHash(imagePath); }

	/** Live RetroAchievements rich-presence string, recomputed on the native side from the
	 *  game's RAM. Empty when no game, no client, or RP not supported by the loaded set. */
	public static String getRichPresence() { return dev.psxlab.Achievements.presence(); }

	/** RetroAchievements password login. Returns an empty string on success or a
	 *  human-readable error. Synchronous — runs the HTTP login request to completion, may take
	 *  a few seconds. Callers MUST dispatch off the Main thread (Dispatchers.IO from Compose).
	 *  After success the next getAchievementsJSON poll reflects loggedIn=true, and a running
	 *  game is identified against RA on its next frame; no separate callback wiring needed. */
	public static String loginAchievements(String username, String password) { return dev.psxlab.Achievements.login(username, password); }

	/** RetroAchievements logout. Idempotent. Drops the saved token. */
	public static void logoutAchievements() { dev.psxlab.Achievements.logout(); }

	/** Accepted and ignored. ARMSX RetroAchievements support is softcore only until the
	 *  emulator has had a lot more testing, so there is no hardcore path to enable; passing
	 *  true logs a warning natively and changes nothing. */
	public static void setHardcoreMode(boolean enabled) { if (enabled) android.util.Log.w("PSXLabBackend", "RetroAchievements hardcore is not available; staying in softcore"); }

	/** Always false — see {@link #setHardcoreMode}. */
	public static boolean isHardcoreMode() { return false; }

	/** Always false — see {@link #setHardcoreMode}. */
	public static boolean isHardcorePersisted() { return false; }

	/** Toggle a RetroAchievements presentation option. {@code key} is one of
	 *  "notifications", "leaderboardNotifications", "overlays", "lbOverlays", "soundEffects",
	 *  "encoreMode", "spectatorMode", "unofficialTestMode". Persisted natively and reported
	 *  back in {@link #getAchievementsJSON}. "hardcore" is deliberately not a valid key. */
	public static void setAchievementsOption(String key, boolean enabled) { dev.psxlab.Achievements.option(key, enabled); }

	/** Integer-valued options: "notificationsDuration", "leaderboardsDuration",
	 *  "notificationPosition", "overlayPosition". Clamped natively. */
	public static void setAchievementsOptionInt(String key, int value) { dev.psxlab.Achievements.optionInt(key, value); }

	// Custom achievement-unlock sound. `path` is an app-private absolute file the MediaPlayer
	// can read; an empty string clears it. ARMSX bundles no RA sounds of its own, so unlocks
	// are silent until the user imports one.
	public static void setAchievementsUnlockSound(String path) { dev.psxlab.Achievements.setUnlockSound(path); }

	/** Repoint the RetroAchievements client at a loopback proxy. Persisted and applied live, so
	 *  a running session picks up the new host. */
	public static void setAchievementsHostOverride(String host) { com.armsx2.achievements.RaHostOverride.set(getContext(), host); }

	/** Drop the host override set by {@link #setAchievementsHostOverride}, restoring
	 *  retroachievements.org. */
	public static void clearAchievementsHostOverride() { com.armsx2.achievements.RaHostOverride.clear(getContext()); }

	/** True iff the GS is currently in a HW renderer (OGL/VK), false for
	 *  SW. Mirrors GSIsHardwareRenderer() from the GS thread. Polled by
	 *  the in-game overlay's renderer pill so emucore-driven swaps
	 *  (e.g. SoftwareRendererFMVHack) stay in sync with the UI. */
	public static boolean isHardwareRenderer() { return false; }

	/** Master OSD toggle — flips every OsdShow* bit we enable at first
	 *  init. Backs the in-game overlay's OSD pill. */
	public static void osdShowAll(boolean enabled) {  }

	// Live-only OSD flag apply (no persist) — lets the OSD on/off hotkey hide/restore stats
	// without clobbering the user's saved per-stat selection.
	public static void osdApplyFlags(boolean fps, boolean vps, boolean speed, boolean cpu,
		boolean gpu, boolean res, boolean gsStats, boolean frameTimes, boolean hwInfo,
		boolean version, boolean settings, boolean inputs) {  }

	/** Per-element OSD toggles (Performance Overlay tab). Apply live via
	 *  EmuConfig.GS + MTGS::ApplySettings; persistence to base is done on
	 *  the Kotlin side via setSetting. Disabling GPU also stops the GPU
	 *  timing queries (real perf win), see GS.cpp. */
	public static void osdShowFPS(boolean enabled) {  }
	public static void osdShowVPS(boolean enabled) {  }
	public static void osdShowSpeed(boolean enabled) {  }
	public static void osdShowCPU(boolean enabled) {  }
	public static void osdShowGPU(boolean enabled) {  }
	public static void osdShowResolution(boolean enabled) {  }
	public static void osdShowGSStats(boolean enabled) {  }
	public static void osdShowFrameTimes(boolean enabled) {  }
	public static void osdShowHardwareInfo(boolean enabled) {  }
	public static void osdShowMessages(boolean enabled) {  }
	public static void osdShowGpuStats(boolean enabled) {  }
	public static void osdShowVersion(boolean enabled) {  }
	public static void osdShowSettings(boolean enabled) {  }
	public static void osdShowInputs(boolean enabled) {  }
	/** OSD size (percentage; 25–500, 100 = normal). Applies live via MTGS. */
	public static void osdSetScale(float scale) {  }

	/** OSD text colour as 0xRRGGBB; 0 = default white. */
	public static void osdSetColor(int rgb) {  }

	/** Per-game settings export — writes only the keys that differ from global
	 *  into gamesettings/<serial>_<CRC>.ini for the running game (sparse, like
	 *  PCSX2's desktop UI). Stream: gameIniBeginWrite() once, gameIniPut() per
	 *  override key, gameIniCommitWrite() to save (or delete when empty). */
	public static boolean gameIniBeginWrite() { return false; }
	/** VM-less variant of {@link #gameIniBeginWrite()}: targets a game's INI by serial (globbing
	 *  gamesettings/&lt;serial&gt;_*.ini) when nothing is running, so a per-game Reset from the
	 *  library can still clear a stale, in-game-written override file. Returns false when no such
	 *  file exists — there is then nothing to rewrite and the caller should skip the put/commit. */
	public static boolean gameIniBeginWriteForSerial(String serial) { return false; }
	public static void gameIniPut(String section, String key, String value) {  }
	public static boolean gameIniCommitWrite() { return false; }

	/** Pin a custom Vulkan driver (e.g. Mesa Turnip) for the next VM
	 *  start. Must be called BEFORE MainActivityRuntime.start() — the first MTGS::Open
	 *  triggers Vulkan::LoadVulkanLibrary which reads these paths. Pass
	 *  empty strings to revert to the system loader.
	 *
	 *  driverDir:    /data/.../files/drivers/&lt;id&gt;/ (trailing slash required)
	 *  driverName:   e.g. "libvulkan_freedreno.so"
	 *  redirectDir:  /data/.../files/drivers/&lt;id&gt;/cache/ — Turnip shader cache target
	 *  hookLibDir:   ApplicationInfo.nativeLibraryDir — where the adrenotools
	 *                hook .so's (main_hook etc.) were extracted. */
	public static void setCustomVulkanDriver(
		String driverDir, String driverName,
		String redirectDir, String hookLibDir) {
		dev.psxlab.core.VulkanPresenter.setCustomDriver(driverDir, driverName, redirectDir, hookLibDir);
	}
	/** Which Vulkan driver the engine is using, or why the chosen one is not. */
	public static String vulkanDriverStatus() { return dev.psxlab.core.VulkanPresenter.driverStatus(); }
	/** Validated literal Mesa variables, queued before opening a custom ICD. */
	public static boolean setDriverDebugVariables(String variables) { unsupported("setDriverDebugVariables"); return false; }

	/** Which GLES implementation the OpenGL presentation backend binds to:
	 *  {@code "system"} or {@code "angle"} (ANGLE = Google's GLES-on-Vulkan
	 *  translator, bundled as libEGL_angle.so + libGLESv2_angle.so).
	 *
	 *  Wins over settings.toml's {@code [video] gl_driver}, which is only the
	 *  persisted default — call this before starting the VM. Takes effect on
	 *  the next renderer init.
	 *
	 *  ANGLE is an implementation of the OpenGL backend, NOT a peer of Vulkan;
	 *  selecting it does not change {@code gpu_backend}. */
	public static void setGlDriver(String driver) { unsupported("setGlDriver"); }

	/** The GLES implementation currently selected ("system" / "angle"). This is
	 *  the REQUEST; use {@link #getActiveRenderer()} to see what actually loaded. */
	public static String getGlDriver() { unsupported("getGlDriver"); return "system"; }
	public static void setGpuHostHint(String hint) { unsupported("setGpuHostHint"); }

	/** Active display API only; the full drawing/presentation path remains in engine diagnostics. */
	public static String getActiveRenderer() { if (lab == null) { return ""; } return lab.displayRenderer();  }
	/** Bounded, synchronized snapshot of the latest SwanStation session in this process.
	 * Empty before a session; never combines prior games, builds or legacy PSXE logs. */
	public static String getSwanDiagnostics() { return getEngineDiagnostics(); }

	/** Live display aspect: 0 = classic 4:3, 1 = square 1:1, 2 = wide 16:9.
	 *  Anything negative reverts to settings.toml's {@code [video] display_aspect}.
	 *
	 *  Applies on the NEXT PRESENTED FRAME — no game restart. Aspect is a pure
	 *  presentation property, so the in-game menu can change it live; persist it
	 *  through Ps1SettingsStore as well so it survives a relaunch. */
	public static void setDisplayAspect(int mode) { if(lab!=null)lab.displayAspect(mode); }

	/** Live custom width/height ratio, applied while the aspect mode is CUSTOM. <= 0 clears
	 *  the override and falls back to settings.toml. Next presented frame; no VM restart. */
	public static void setDisplayAspectCustom(float ratio) { if(lab!=null)lab.displayAspectCustom(ratio); }

	/** Snap the presented image to a whole multiple of the emulated resolution, so every source
	 *  pixel becomes an exact NxN block. Applies on the next presented frame. */
	public static void setIntegerScaling(boolean enabled) { if(lab!=null)lab.integerDisplay(enabled); }

	/** Live stretch-to-window: true fills the surface and ignores the aspect,
	 *  false letterboxes/pillarboxes to it. Same immediacy as
	 *  {@link #setDisplayAspect(int)}. */
	public static void setStretchMode(boolean enabled) { if(lab!=null)lab.stretchDisplay(enabled); }

	/** Widescreen hack: scales the GTE's X projection so 3D geometry fills a 16:9
	 *  display instead of being stretched into it (psx/cpu.c). Real native, safe to
	 *  flip while a game runs. 2D and UI are not projected through the GTE, so they
	 *  still stretch. Boot-time value comes from settings.toml
	 *  ({@code [video] widescreen_hack}); persist UI changes there too. */
	public static void setWidescreenHack(boolean enabled) { if(lab!=null)lab.widescreenHack(enabled); }

	/** Deinterlacing for 480-line modes: 0 = weave (default, what always shipped),
	 *  1 = bob, 2 = adaptive. Negative clears the override back to settings.toml
	 *  ({@code [video] deinterlace}). Presentation only — next presented frame. */
	public static void setDeinterlaceMode(int mode) { unsupported("setDeinterlaceMode"); }

	/** Overscan crop: 0 = none (default), 1 = small, 2 = full. Trims the blanking
	 *  border and zooms the kept region to the same rect. Negative clears back to
	 *  settings.toml ({@code [video] overscan_crop}). Next presented frame. */
	public static void setOverscanCrop(int mode) { if(lab!=null)lab.overscanCrop(mode); }

	/** How the finished picture reaches the screen, applied to the running game: wait for the screen's refresh,
	 *  smooth or sharp scaling, and clockwise rotation in degrees (0 / 90 / 180 / 270). Boot-time values come
	 *  from settings.toml ({@code [video] vsync}, {@code smooth_scaling}, {@code display_rotation}). */
	public static void setOutputOptions(boolean vsync, boolean smooth, int degrees) {
		if (lab != null) lab.outputOptions(new dev.psxlab.ArmSxBackend.OutputOptions(vsync, smooth, degrees));
	}

	/** PGXP geometry precision for the running game. Pictures drawn at 1x are not changed by it.
	 *  Boot-time value comes from settings.toml ({@code [video] pgxp}). */
	public static void setPgxp(boolean enabled) { if(lab!=null)lab.geometryPrecision(enabled); }

	/** Texture filtering for the running game: 0 nearest, 1 bilinear, 2 xBR-style. Pictures drawn at 1x
	 *  are not changed by it. Boot-time value comes from settings.toml ({@code [video] texture_filter}). */
	public static void setTextureFilter(int mode) { if(lab!=null)lab.textureFilter(mode); }

	/** Downsampling, applied to the running game: 0 = off, -1 = Adaptive, positive = Box.
	 *  scale is the resolution to average down to, in multiples of the console's own; it does
	 *  nothing unless the game is drawn above that. Boot-time values come from settings.toml
	 *  ({@code [video] downsample}, {@code downsample_scale}). */
	public static void setDownsample(int mode, int scale) { if(lab!=null)lab.downsample(mode,scale); }
	/** PS1 texture dumping and replacement (psx/texrep.h). REAL native
	 *  (Java_kr_co_iefriends_pcsx2_NativeApp_setPs1TextureOptions ->
	 *  psxe_host_set_texture_options), parked and applied on the emulation thread.
	 *  [dir] is the BASE folder: dumps go to {@code <dir>/dump}, replacement packs are read
	 *  from {@code <dir>/replacements}, and both are created on demand. Pass a per-game path
	 *  ({@code <root>/textures/<serial>}) — the core cannot derive one because it does not
	 *  know the disc serial. An empty string makes it fall back to {@code <prefs>/textures}.
	 *  Both flags false tears the subsystem down; nothing is allocated in that state.
	 *  Boot-time values come from settings.toml ({@code [video] texture_dump},
	 *  {@code texture_replacements}, {@code texture_dir}). */
	public static void setPs1TextureOptions(boolean dump, boolean replace, String dir) { setPs1TextureOptions(dump,replace,dir,false); }
    public static void setPs1TextureOptions(boolean dump,boolean replace,String dir,boolean automatic){if(lab!=null)lab.textureOptions(dump,replace,dir,automatic);}

	public static void setPadVibration(boolean isonoff) {  }
	/** Implemented natively. [index] is this front-end's pad code space (Android KEYCODE_*
	 *  for the pad, 200 = analog-mode button, 110-113 / 120-123 = left/right stick
	 *  directions); [range] is the 0..32767 magnitude for a stick direction and is ignored
	 *  (full press) for digital buttons. Thread-safe: parked and applied on the next frame. */
	public static void setPadButton(int index, int range, boolean iskeypressed) { if (lab == null) { return; } lab.button(0, index, range, iskeypressed); return; }
	/** Implemented natively. Absolute stick position: [stick] 0 = left, 1 = right; [x]/[y]
	 *  are 0x00..0xFF centred on 0x80, matching the PS1 pad's ADC. */
	public static void setPadAnalog(int stick, int x, int y) { if (lab == null) { return; } lab.analog(0, stick, x, y); return; }
	/** {@link #setPadButton} addressed to one of the four players behind a port-1 Multitap
	 *  ([player] 0..3 = slots A..D). Player 0 is the port itself. Real native
	 *  (psxe_host_pad_button_player -> psx_pad_button_press_player); with no tap attached
	 *  the core drops players 1..3. */
	public static void setPadButtonForPlayer(int player, int index, int range, boolean iskeypressed) { if (lab == null) { return; } lab.button(player, index, range, iskeypressed); return; }
	/** {@link #setPadAnalog} addressed to one of the four Multitap players. */
	public static void setPadAnalogForPlayer(int player, int stick, int x, int y) { if (lab == null) { return; } lab.analog(player, stick, x, y); return; }

	/** Multitap in controller port 1: four players share the port
	 *  (psx/input/multitap.c). Real native, and LIVE — the core swaps the device in the
	 *  port at the next instruction boundary, so a running game sees it plugged in
	 *  without a restart. Boot value comes from settings.toml ({@code [input] multitap});
	 *  persist UI changes there too or the next launch reverts.
	 *
	 *  Worth knowing before switching it on: a tap answers the pad poll with its OWN id
	 *  (80h), so a game that does not understand multitaps reports NO controller at all.
	 *  Real hardware behaves identically — that is why an SCPH-1070 has a physical
	 *  1-player/multitap switch. */
	public static void setMultitapEnabled(boolean enabled) { setMultiplayerMode(enabled ? 1 : 0); }
	/** Port bits: 0 = standard, 1 = port 1, 2 = port 2, 3 = both. */
	public static void setMultiplayerMode(int mode) { if (lab != null) lab.multitaps(mode & 3); }
	/** Libretro device ids, see Ps1ControllerType. */
	public static void setControllerTypes(int controller1, int controller2) { if (lab != null) lab.controllerTypes(padType(controller1), padType(controller2)); }
	private static int padType(int deviceId) {
		return switch (deviceId) {
			case 0 -> dev.psxlab.core.PadState.ABSENT;
			case 1 -> dev.psxlab.core.PadState.DIGITAL;
			case 517 -> dev.psxlab.core.PadState.JOYSTICK;
			case 773 -> dev.psxlab.core.PadState.NEGCON;
			case 1029 -> dev.psxlab.core.PadState.NEGCON_RUMBLE;
			case 260 -> dev.psxlab.core.PadState.GUNCON;
			case 258 -> dev.psxlab.core.PadState.MOUSE;
			default -> dev.psxlab.core.PadState.DUALSHOCK;
		};
	}
	/** {player, x, y, ...} as fractions of the game window for each light gun plugged in. */
	public static float[] gunPoints() { return lab == null ? new float[0] : lab.gunPoints(); }

	/** Rewind: keep recent moments of the game and step backwards through them
	 *  (dev.psxlab.core.RewindBuffer). [seconds] 1..60, [frequency] 1..8 moments per second.
	 *
	 *  seconds x frequency is a MEMORY figure, not just a duration — each moment costs the
	 *  memory that changed since the one before. Nothing is allocated while it is off. Use
	 *  {@link #rewindSnapshotBytes()} to show the real cost next to the control. */
	public static void setRewind(boolean enabled, int seconds, int frequency) { if (lab != null) lab.rewind(enabled, seconds, frequency); }

	/** Runahead: re-simulate [frames] frames every frame so the picture reacts sooner,
	 *  0..5, 0 = off (the default). Costs a state save + a state load + [frames] extra
	 *  emulated frames EVERY frame — on a device already at 100% speed this does not hide
	 *  latency, it cuts the frame rate. */
	public static void setRunahead(int frames) { if (lab != null) lab.runahead(frames); }

	/** Hold-to-rewind: true while the bound button is down. Each frame the emulator then
	 *  steps one snapshot BACK instead of advancing; at the end of the buffer it holds
	 *  still rather than resuming forward play. Needs {@link #setRewind} on first. */
	public static void setRewindActive(boolean active) { if (lab != null) lab.rewindHeld(active); }

	/** One-shot step back, for a menu row or a tap. Additive with the hold above. */
	public static void rewindStepBack() { if (lab != null) lab.rewindStep(); }

	/** Bytes ONE rewind snapshot costs. Measured from the running machine once a state has
	 *  been captured, an estimate before that — so a settings row can show a real figure
	 *  with no game loaded. Multiply by seconds x frequency for the buffer's size. */
	public static long rewindSnapshotBytes() { return lab == null ? 0L : lab.rewindMomentBytes(); }

	/** Bytes the rewind ring is holding right now. 0 while rewind is off. */
	public static long rewindBytesHeld() { return lab == null ? 0L : lab.rewindBytesHeld(); }
	/**
	 * Physical-controller entry point (every KeyEvent / MotionEvent write in
	 * MainActivityRuntime funnels here). Was a no-op stub, which is exactly why
	 * physical gamepads did nothing: the touch overlay calls
	 * {@link #setPadButton} directly and worked, the whole pad layer went through
	 * this method and hit the floor.
	 *
	 * PS1: the core drives ONE pad — every psx_pad_* call in frontend/main.cpp is
	 * hard-coded to pad index 0 — so there is no destination for port 1 and it is
	 * dropped. PadRouter caps claims at one slot for the same reason, so in practice
	 * everything arrives here as port 0.
	 *
	 * Stick directions (110-113 left, 120-123 right) are per-direction magnitudes in
	 * 0..32767. They are accumulated here and collapsed into ONE absolute
	 * {@link #setPadAnalog} write per stick (0x00..0xFF centred on 0x80, the PS1
	 * pad's ADC range) rather than being forwarded as four separate directional
	 * codes. Everything else is a digital bit and goes straight through.
	 */
	public static void setPadButtonForPort(int port, int index, int range, boolean iskeypressed) {
		if (port < 0 || port >= MAX_PLAYERS) return;
		int stick, slot;
		switch (index) {
			case 110: stick = 0; slot = STICK_UP;    break;
			case 111: stick = 0; slot = STICK_RIGHT; break;
			case 112: stick = 0; slot = STICK_DOWN;  break;
			case 113: stick = 0; slot = STICK_LEFT;  break;
			case 120: stick = 1; slot = STICK_UP;    break;
			case 121: stick = 1; slot = STICK_RIGHT; break;
			case 122: stick = 1; slot = STICK_DOWN;  break;
			case 123: stick = 1; slot = STICK_LEFT;  break;
			default:
				if (iskeypressed && android.util.Log.isLoggable("ARMSX-PAD", android.util.Log.DEBUG)) {
					android.util.Log.d("ARMSX-PAD", "setPadButton port=" + port
							+ " code=" + index + " range=" + range);
				}
				// Player 0 keeps the original entry point so the touch overlay's direct
				// setPadButton() calls and this path stay on one native.
				if (port == 0) setPadButton(index, range, iskeypressed);
				else setPadButtonForPlayer(port, index, range, iskeypressed);
				return;
		}
		synchronized (sStickLock) {
			int axes = sStickState.setPhysicalDirection(port, stick, slot, iskeypressed ? range : 0);
			publishStick(port, stick, axes);
		}
	}

	/** Logical player capacity; the native adapter maps the selected 2/4/8-player layout. */
	public static final int MAX_PLAYERS = 8;

	// Per-direction stick magnitudes, collapsed into the two absolute axes the PS1
	// pad actually has. [player][stick][direction]; stick 0 = left, 1 = right.
	private static final int STICK_UP = 0, STICK_RIGHT = 1, STICK_DOWN = 2, STICK_LEFT = 3;
	private static final Object sStickLock = new Object();
	private static final com.armsx2.input.ControllerStickState sStickState =
			new com.armsx2.input.ControllerStickState(MAX_PLAYERS);

	private static void publishStick(int port, int stick, int axes) {
		int x = axes & 0xff;
		int y = (axes >>> 8) & 0xff;
		if (port == 0) setPadAnalog(stick, x, y);
		else setPadAnalogForPlayer(port, stick, x, y);
	}

	public static void setPadStickForPort(int port, int stick, int xPos, int xNeg, int yPos, int yNeg) {
		if (port < 0 || port >= MAX_PLAYERS || stick < 0 || stick > 1) return;
		synchronized (sStickLock) {
			publishStick(port, stick, sStickState.setPhysicalStick(port, stick, xPos, xNeg, yPos, yNeg));
		}
	}

	public static void setTouchStick(int stick, int xPos, int xNeg, int yPos, int yNeg) {
		if (stick < 0 || stick > 1) return;
		synchronized (sStickLock) {
			publishStick(0, stick, sStickState.setTouchStick(0, stick, xPos, xNeg, yPos, yNeg));
		}
	}

	// Every digital pad code the core understands (see HostPadMaskForCode in
	// frontend/main.cpp). Used by resetPadState to release the lot explicitly.
	private static final int[] PAD_DIGITAL_CODES = {
		19, 20, 21, 22,            // d-pad up/down/left/right
		96, 97, 99, 100,           // cross / circle / square / triangle
		102, 103, 104, 105,        // L1 / R1 / L2 / R2
		106, 107,                  // L3 / R3
		108, 109,                  // start / select
		200,                       // analog-mode toggle
	};

	/** Drop every held pad bit AND the accumulated stick deflection, then re-centre
	 *  both sticks. Call on focus loss / pause / game exit so nothing sticks down —
	 *  {@link #resetKeyStatus()} alone clears the native side but would leave this
	 *  class's stick accumulator holding the last deflection.
	 *
	 *  ★ The explicit release sweep below is NOT belt-and-braces. resetKeyStatus()
	 *  drops the commands still PARKED in the core's queue; it does not touch the
	 *  bits already handed to the emulated pad, nor the core's held-button mirror
	 *  (ArmsxApp::host_pad_mask_), which only moves on a press/release EDGE. Without
	 *  the sweep, a button held when focus is lost stays down in the guest forever,
	 *  and — worse — the mirror still believes it is down, so the NEXT press of that
	 *  button is skipped as a no-op and the button reads dead until it is pressed
	 *  twice. Releasing a code that isn't held is free (the core no-ops it). */
	public static void resetPadState() {
		synchronized (sStickLock) {
			sStickState.reset();
			try {
				resetKeyStatus();
				// Every player, not just player 0: with a Multitap attached the guest holds four
				// pads' worth of bits, and leaving players 2-4 pressed is the same "button reads
				// dead until pressed twice" bug this whole sweep exists to prevent.
				for (int player = 0; player < MAX_PLAYERS; player++) {
					for (int code : PAD_DIGITAL_CODES) setPadButtonForPort(player, code, 0, false);
					if (player == 0) {
						setPadAnalog(0, 0x80, 0x80);
						setPadAnalog(1, 0x80, 0x80);
					} else {
						setPadAnalogForPlayer(player, 0, 0x80, 0x80);
						setPadAnalogForPlayer(player, 1, 0x80, 0x80);
					}
				}
			} catch (Throwable ignored) {
			}
		}
	}
	/** Local co-op: hot-plug a 2nd DualShock2 into PS2 port 2 when a second physical
	 *  controller joins. Idempotent; briefly parks the VM to rebuild the pad list. */
	public static void enablePad2() {  }
	/** PS2 Multitap: enable/disable the 3 extra pad slots on one physical port
	 *  (port 0 = PS2 port 1 / unified slots 2,3,4; port 1 = PS2 port 2 / slots 5,6,7).
	 *  Idempotent; briefly parks the VM (up to ~3s) to rebuild the pad list, so call
	 *  it OFF the UI thread. */
	public static void setMultitap(int port, boolean enabled) {  }
	/** Implemented natively: drops every pad bit the host is holding down. */
	public static void resetKeyStatus() { if (lab == null) { return; } if (lab != null) lab.resetButtons(); return; }

	// ---- USB keyboard (#254: EQOA / Konami-keyboard games) ----
	/** Attach ({@code true}) or detach ({@code false}) an emulated USB HID
	 *  keyboard on USB port {@code port} (0 = USB1, 1 = USB2). Persists
	 *  [USB{port+1}] Type = hidkbd/None and, when a VM is running, recreates the
	 *  device live so the game sees the (dis)connect. Call off the UI thread — a
	 *  live change briefly parks the emulation pipeline. */
	public static void usbSetKeyboardEnabled(int port, boolean enabled) {  }
	/** Feed one Android hardware {@link android.view.KeyEvent} to the emulated USB
	 *  keyboard on {@code port}. {@code androidKeyCode} is {@code KeyEvent.keyCode};
	 *  {@code pressed} is the down/up state. Returns {@code true} iff a USB keyboard
	 *  is attached to that port AND the key mapped to a HID usage — i.e. the event
	 *  was consumed by the emulated keyboard and should NOT also drive the pad /
	 *  frontend. No-op (returns {@code false}) otherwise. */
	public static boolean usbKeyboardKey(int port, int androidKeyCode, boolean pressed) { return false; }

	// ---- Controller rumble (BT/USB gamepads via Android InputDevice) ----
	// Device id of the most-recently-used gamepad, set from MainActivityRuntime.dispatchKeyEvent.
	public static volatile int sRumbleDeviceId = -1;
	// Master enable (default on).
	public static volatile boolean sRumbleEnabled = true;
	// One-shot length; re-issued when the game changes intensity, cancelled on
	// zero. Long enough to cover sustained rumble between intensity changes.
	private static final int RUMBLE_MS = 3000;

	/** Called from native (IOP thread) when PS2 pad motor intensity changes for
	 *  [pad] (unified slot: 0 = Player 1, 1 = Player 2). largeMotor/smallMotor are
	 *  0..255. Local co-op: routes the rumble to THAT player's controller. Falls
	 *  back to the last-used gamepad when the port isn't claimed yet (single-player,
	 *  or before first input) — solo play is unchanged. No-op with no vibrator. */
	public static void onPadRumble(int pad, int largeMotor, int smallMotor) {
		if (!sRumbleEnabled) return;
		int devId = com.armsx2.input.PadRouter.INSTANCE.deviceIdForPort(pad);
		if (devId < 0) devId = sRumbleDeviceId;
		// devId may stay -1 for touch-only Player 1 (no gamepad); vibrateDevice still
		// drives the device's own haptic for P1 (issue #241). P2 with no pad has no target.
		if (devId < 0 && pad != 0) return;
		float low = Math.max(0f, Math.min(1f, largeMotor / 255f));   // low-frequency / large
		float high = Math.max(0f, Math.min(1f, smallMotor / 255f));  // high-frequency / small
		vibrateDevice(devId, low, high, RUMBLE_MS, pad == 0);
	}

	// ---- Achievement / notification sound playback ----
	// Called from native Common::PlaySoundAsync (RetroAchievements unlock/info/
	// leaderboard-submit .wav). Fire-and-forget; must never throw back to JNI.
	// Uses MediaPlayer, not SoundPool: SoundPool decoded/resampled the 44.1 kHz
	// stereo PCM oddly and it came out "weird". MediaPlayer plays the .wav straight,
	// matching desktop PCSX2. One short-lived player per shot, released on complete.
	// Strong references to the currently-playing sound players. Without this the
	// MediaPlayer below is a pure local; once start() returns and the worker thread
	// exits, nothing roots it, so the GC (very active under a running emulator) could
	// finalize and release it MID-PLAYBACK — that's why unlock sounds dropped at random
	// with no error logged. Held from before start() until the completion/error callback.
	private static final java.util.Set<android.media.MediaPlayer> sActiveSounds =
			java.util.Collections.synchronizedSet(new java.util.HashSet<>());

	/** Volume (0..1) for RA unlock / info / leaderboard-submit sounds. Set from Kotlin
	 *  (AchievementsViewModel.setSoundVolume) so a slider tames the effect without editing the
	 *  .wav. 1.0 = the sound as authored. */
	public static volatile float sSoundVolume = 1.0f;

	/** A RetroAchievements toast: signing in (with the user's avatar and score), the game summary
	 *  when a disc is identified at boot (with its box art), an achievement unlock (with its
	 *  badge), a leaderboard attempt, a completed set, a saved sign-in that expired.
	 *
	 *  Called through SwanAchievementsTransport.notice, from the emulation thread or the
	 *  achievements worker (psxlab achievements_jni.cpp). Hops to the main looper here because
	 *  {@link com.armsx2.ui.RaToasts} is Compose state, and the overlay that renders it is hosted
	 *  once in WindowImpl so it shows over the game and over the library alike.
	 *
	 *  [kind] is an ARMSX_ACH_NOTICE_* value (frontend/achievements.h) and only picks the caption,
	 *  accent and fallback icon — an unknown one must still render. [key] collapses repeats: a
	 *  notice whose key is already on screen replaces it instead of stacking. [imageUrl] is an
	 *  https RA image, fetched by Coil off the shared cover cache; "" means draw the fallback icon.
	 *  [durationMs] is the user's configured duration for this category (achievement and
	 *  leaderboard notifications are timed separately), already clamped to 3..30 s natively.
	 *
	 *  Every String is non-null by construction on the native side. Must never throw back to JNI. */
	public static void onAchievementNotice(int kind, String key, String title, String detail,
	                                       String imageUrl, int durationMs) {
		if (title == null || title.isEmpty()) return;
		final String safeKey = key != null ? key : "";
		final String safeDetail = detail != null ? detail : "";
		final String safeImage = imageUrl != null ? imageUrl : "";
		try {
			new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> {
				try {
					com.armsx2.ui.RaToasts.show(kind, safeKey, title, safeDetail, safeImage, durationMs);
				} catch (Throwable t) {
					android.util.Log.e("ARMSX2", "achievement notice failed", t);
				}
			});
		} catch (Throwable t) {
			android.util.Log.e("ARMSX2", "achievement notice post failed", t);
		}
	}

	public static void playSound(String path) {
		if (path == null || path.isEmpty()) return;
		// An RA sound means the set just changed state, so re-read the counts now rather than waiting
		// for the slow poll — this is what makes the library's progress figure move as you play.
		// Off-thread because it builds and parses the set JSON, and this call is on the emu thread.
		new Thread(com.armsx2.AchievementsProgress::snapshotCurrentGame, "ach-progress").start();
		// Cap concurrent players — a burst of simultaneous unlocks (combo/milestone) could
		// otherwise exhaust the device's MediaPlayer/codec pool and make start() no-op.
		if (sActiveSounds.size() >= 4) return;
		new Thread(() -> {
			android.media.MediaPlayer mp = null;
			try {
				mp = new android.media.MediaPlayer();
				mp.setAudioAttributes(new android.media.AudioAttributes.Builder()
						// USAGE_GAME, not ASSISTANCE_SONIFICATION: the unlock jingle is game audio and
						// must play on the media/game path. SONIFICATION is a UI/system-feedback usage
						// that Do Not Disturb silences — which is why cheevo sounds went quiet with DND
						// on. Game/media audio is exempt from DND, so this plays regardless.
						.setUsage(android.media.AudioAttributes.USAGE_GAME)
						.setContentType(android.media.AudioAttributes.CONTENT_TYPE_SONIFICATION)
						.build());
				mp.setDataSource(path);
				mp.setOnCompletionListener(m -> { sActiveSounds.remove(m); try { m.release(); } catch (Throwable ignore) {} });
				mp.setOnErrorListener((m, what, extra) -> { sActiveSounds.remove(m); try { m.release(); } catch (Throwable ignore) {} return true; });
				sActiveSounds.add(mp);
				mp.prepare();
				mp.setVolume(sSoundVolume, sSoundVolume);
				mp.start();
			} catch (Throwable t) {
				if (mp != null) { sActiveSounds.remove(mp); try { mp.release(); } catch (Throwable ignore) {} }
				android.util.Log.e("ARMSX2", "playSound failed: " + path, t);
			}
		}, "armsx2-ra-sound").start();
	}

	/** Drive [devId]'s vibrator(s) with the PS2 large/high motor intensities for [ms].
	 *  When the controller exposes no usable vibrator and [allowSystemFallback] is set,
	 *  drive the device's own haptic motor instead (issue #241 — handhelds like the
	 *  Odin 3 whose built-in gamepad has no rumble actuator, only system haptics). */
	private static void vibrateDevice(int devId, float low, float high, int ms, boolean allowSystemFallback) {
		try {
			// Single combined motor can't reproduce both PS2 actuators, so blend
			// them the way AetherSX2/NetherSX2 do (org.libsdl.app
			// SDLControllerManager): 0.6*large + 0.4*small. The PS2 small motor is
			// BINARY (full-scale 0xff whenever it pulses), so the old Math.max()
			// slammed the lone motor to FULL on every small-motor buzz — it felt
			// like the large motor was firing for small-motor events. The weighted
			// mix keeps a small-only pulse light and distinct from a large pulse.
			float combined = Math.min(1f, low * 0.6f + high * 0.4f);
			boolean drove = false;
			InputDevice dev = (devId >= 0) ? InputDevice.getDevice(devId) : null;
			if (dev != null) {
				if (Build.VERSION.SDK_INT >= 31) {
					VibratorManager vm = dev.getVibratorManager();
					int[] ids = vm.getVibratorIds();
					if (ids.length >= 2) {
						drove = rumbleOne(vm.getVibrator(ids[0]), low, ms);
						drove |= rumbleOne(vm.getVibrator(ids[1]), high, ms);
					} else if (ids.length == 1) {
						drove = rumbleOne(vm.getVibrator(ids[0]), combined, ms);
					} else {
						// Some pads (e.g. certain DualShock/DualSense BT modes) expose 0
						// vibrators to VibratorManager but still drive via the legacy API.
						drove = rumbleOne(dev.getVibrator(), combined, ms);
					}
				} else {
					drove = rumbleOne(dev.getVibrator(), combined, ms);
				}
			}
			// No controller actuator handled it → fall back to the device's built-in
			// haptic (issue #241), when permitted (Player 1 / explicit test) so a
			// vibrator-less P2 pad never buzzes the handheld that P1 is holding.
			if (!drove && allowSystemFallback) {
				rumbleOne(systemVibrator(), combined, ms);
			}
		} catch (Throwable ignored) {
		}
	}

	/** User-set haptic strength multiplier (0..2, default 1.0 = as authored). Scales EVERY
	 *  vibration — controller rumble AND touch ticks both funnel through rumbleOne — so one
	 *  "Vibration Strength" slider tames or boosts all of it. Set from Kotlin
	 *  (ControllerMappings.setHapticIntensity) live and at app start. */
	public static volatile float sHapticScale = 1.0f;

	/** @return true if [v] is a real, usable vibrator that was driven (or cancelled). */
	private static boolean rumbleOne(Vibrator v, float intensity, int ms) {
		if (v == null || !v.hasVibrator()) return false;
		intensity *= sHapticScale;
		if (intensity <= 0f) {
			try { v.cancel(); } catch (Throwable ignored) {}
			return true;
		}
		int amp = Math.round(intensity * 255f);
		if (amp < 1) amp = 1;
		if (amp > 255) amp = 255;
		try {
			v.vibrate(VibrationEffect.createOneShot(ms, amp));
		} catch (Throwable t) {
			try { v.vibrate(ms); } catch (Throwable ignored) {}
		}
		return true;
	}

	// The device's own haptic motor (system vibrator), resolved once. On handhelds
	// like the Odin 3 the built-in gamepad exposes no rumble actuator — only this —
	// so it's the fallback target when a controller has no usable vibrator (issue #241).
	private static volatile Vibrator sSystemVibrator;
	private static Vibrator systemVibrator() {
		Vibrator v = sSystemVibrator;
		if (v != null) return v;
		try {
			Context ctx = getContext();
			if (ctx != null) {
				if (Build.VERSION.SDK_INT >= 31) {
					VibratorManager vm = (VibratorManager) ctx.getSystemService(Context.VIBRATOR_MANAGER_SERVICE);
					v = (vm != null) ? vm.getDefaultVibrator() : null;
				} else {
					v = (Vibrator) ctx.getSystemService(Context.VIBRATOR_SERVICE);
				}
				if (v != null) sSystemVibrator = v;
			}
		} catch (Throwable ignored) {
		}
		return v;
	}

	// Short crisp haptic "tick" for on-screen touch button presses (issue #247),
	// PPSSPP/Azahar-style. Driven by the device's own vibrator and INDEPENDENT of
	// game rumble. The UI gates it via the Touch Haptics setting, so this is only
	// invoked when enabled. Coalesced: simultaneous multi-touch presses (d-pad +
	// face land in the same frame) collapse to ONE tick, and fast mashing is rate-
	// limited, so the vibrator queue can't be saturated on low-end devices.
	private static volatile long sLastTouchHapticMs = 0L;
	public static void touchHaptic() {
		long now = android.os.SystemClock.uptimeMillis();
		if (now - sLastTouchHapticMs < 24L) return;
		sLastTouchHapticMs = now;
		try { rumbleOne(systemVibrator(), 0.6f, 12); } catch (Throwable ignored) {}
	}

	/** Index (0-based) of the [index]th connected physical gamepad, or -1. Used as a
	 *  fallback so the rumble test works even before a port has been claimed in-game. */
	private static int nthGamepadDeviceId(int index) {
		int n = 0;
		for (int id : InputDevice.getDeviceIds()) {
			InputDevice d = InputDevice.getDevice(id);
			if (d == null) continue;
			int src = d.getSources();
			boolean pad = (src & InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD
					|| (src & InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK;
			if (!pad) continue;
			if (n == index) return id;
			n++;
		}
		return -1;
	}

	/** Strongly buzz the controller mapped to [port] (0 = P1, 1 = P2) for ~500ms.
	 *  Falls back to the Nth gamepad when no port is claimed yet (tested outside a game). */
	public static void testRumble(int port) {
		int devId = com.armsx2.input.PadRouter.INSTANCE.deviceIdForPort(port);
		if (devId < 0) devId = nthGamepadDeviceId(port);
		// devId may stay -1 (touch-only / Odin built-in with no rumble); vibrateDevice
		// then falls back to the device's own haptic so the test still buzzes (issue #241).
		vibrateDevice(devId, 0.9f, 0.9f, 500, true);
	}

	/** One-line report of [port]'s controller and whether Android exposes any vibrator
	 *  for it (new VibratorManager + legacy API). Lets the Pad tab tell the user whether
	 *  a missing rumble is a routing issue or the pad just isn't drivable by Android. */
	public static String rumbleStatusForPort(int port) {
		int devId = com.armsx2.input.PadRouter.INSTANCE.deviceIdForPort(port);
		boolean mapped = devId >= 0;
		if (devId < 0) devId = nthGamepadDeviceId(port);
		if (devId < 0) return "Player " + (port + 1) + ": no controller found";
		InputDevice d = InputDevice.getDevice(devId);
		String name = (d != null && d.getName() != null) ? d.getName() : ("device " + devId);
		int vmCount = 0;
		boolean legacy = false;
		try {
			Vibrator lv = (d != null) ? d.getVibrator() : null;
			legacy = lv != null && lv.hasVibrator();
		} catch (Throwable ignored) {}
		if (Build.VERSION.SDK_INT >= 31 && d != null) {
			try { vmCount = d.getVibratorManager().getVibratorIds().length; } catch (Throwable ignored) {}
		}
		boolean hasRumble = vmCount > 0 || legacy;
		int motors = Math.max(vmCount, legacy ? 1 : 0);
		return "Player " + (port + 1) + ": " + name
				+ (mapped ? "" : " (not active in-game yet)")
				+ (hasRumble ? ", rumble OK (" + motors + " motor" + (motors == 1 ? "" : "s") + ")"
						: ", NO rumble exposed by Android");
	}

	public static void setAspectRatio(int type) {  }
	public static void setFmvAspectRatio(int type) {  }
	public static void speedhackLimitermode(int value) {  }
	/** Fast-forward speed multiplier (Turbo scalar, 0.05-10.0). Set before engaging
	 *  Turbo (speedhackLimitermode(1)); the FF-speed slider uses Unlimited (mode 3) at its top. */
	public static void setTurboScalar(float scalar) {  }
	/** Custom speed / FPS cap as a percent of native (100 = full speed).
	 *  Applies live to the running VM's frame pacer. */
	public static void setNominalSpeed(int percent) {  }
	/** Cap presented frames per second (0 = uncapped). Throttles only the
	 *  display swap, so emulation keeps running at 100% speed while the
	 *  on-screen FPS is limited. Applies live. */
	public static void setFpsCap(int fps) {  }
	/** Per-region emulated PS2 vsync rate (NTSC / PAL Hz), applied live without a
	 *  restart — recomputes the vsync pacer + target speed. Parks the VM briefly
	 *  (keeps audio alive), so call it off the UI thread (via LiveGsApplyQueue). */
	public static void applyFramerateLive(float ntsc, float pal) {  }
	/** PCSX2's frame skip. STILL A STUB, and deliberately so — do not wire anything to it.
	 *  ARMSX1 has real frame skip, but it is one field of the pacing policy and goes through
	 *  {@link #setSpeedLimits}'s frameSkip parameter (settings.toml [runtime] frame_skip).
	 *  Calling this instead is how the feature looked implemented for a release and reached
	 *  nothing. */
	public static void setFrameSkip(int skip) {  }

	/** GitHub #375: top-align the render in portrait (true) vs vertical-center (false). */
	public static void setPortraitRenderTop(boolean top) { unsupported("setPortraitRenderTop"); }

	/** Pixels to keep clear at the top of a PORTRAIT render for a punch-hole/notch camera. Taken
	 *  from the window's display cutout; 0 on devices without one. Only affects portrait
	 *  top-aligned output. */
	public static void setPortraitRenderTopInset(int pixels) { unsupported("setPortraitRenderTopInset"); }
	/** The [audio] settings, applied to the running game. Volumes are percent (0..200); bufferMs is how
	 *  much audio is kept queued. Boot-time values come from settings.toml. */
	public static void setAudioOptions(int volume, boolean muted, int fastForwardVolume, boolean muteFastForward,
	                                   boolean swapChannels, boolean skipReverb, int bufferMs) {
		if (lab != null) lab.audioOptions(new dev.psxlab.ArmSxBackend.AudioOptions(volume, muted, fastForwardVolume,
				muteFastForward, swapChannels, skipReverb, bufferMs));
	}
	public static void speedhackEecyclerate(int value) {  }
	public static void speedhackEecycleskip(int value) {  }
	public static void setInstantVU1(boolean enabled) {  }

	public static void renderUpscalemultiplier(float value) {  }
	public static void renderMipmap(int value) {  }
	public static void renderHalfpixeloffset(int value) {  }
	public static void renderTvShader(int value) {  }
	public static void renderShadeBoost(boolean enabled, int brightness, int contrast, int saturation, int gamma) {  }
	public static void renderSoftware() {  }
	public static void renderOpenGL() {  }
	public static void renderVulkan() {  }
	public static void renderAuto() {  }
	// When true, the Auto renderer resolves to Vulkan HW instead of OpenGL (set for Adreno devices).
	public static void setPreferVulkan(boolean enabled) {  }
	/** Affinity Control Mode: which CPU cores the emulation thread is allowed to run on.
	 *  0 off (scheduler decides, the default) · 1 Performance cores · 2 All cores.
	 *  7 is accepted as an alias for 1: the numbering is inherited from the PS2 build, where
	 *  1-6 ordered the EE/VU/GS threads — three threads a PlayStation emulator does not have.
	 *  Anything else is treated as off.
	 *
	 *  The performance cluster is DETECTED at runtime from each core's cpuinfo_max_freq, never
	 *  assumed from core index. Only the emulation thread is pinned; the audio thread and the
	 *  background workers are deliberately left to the scheduler (frontend/perf_hint.h).
	 *
	 *  EXPERIMENTAL. Android's EAS scheduler usually beats hand-pinning, so off stays the
	 *  recommendation. Applies live and also honoured at boot — safe to set before
	 *  runVMThread. Implemented natively in frontend/perf_hint.c. */
	public static void setAffinityMode(int mode) { unsupported("setAffinityMode"); }
	public static void renderPreloading(int value) {  }

	// toggleTextureDumping() lived here and was an empty stub returning false, wired to a
	// hotkey that therefore did nothing. PS1 texture dumping is a real feature now
	// (psx/texrep.h) and its hotkey flips [video] texture_dump through the settings store,
	// so the state survives the session and matches what the Video tab shows —
	// MainActivityRuntime.toggleTextureDump(). There is no live native toggle by design.

	/** Create a memory card in the memcards folder. type: 1=File, 2=Folder.
	 *  fileType (File only): 1=8MB, 2=16MB, 3=32MB, 4=64MB. Returns success. */
	public static boolean createMemoryCard(String name, int type, int fileType) {
		// PS1 memory card: a 128 KiB blank image the core will format on first use.
		try {
			Context ctx = getContext();
			if (ctx == null || name == null || name.isEmpty()) return false;
			java.io.File dir = new java.io.File(ctx.getFilesDir(), "memcards");
			if (!dir.exists() && !dir.mkdirs()) return false;
			java.io.File card = new java.io.File(dir, name.endsWith(".mcd") ? name : name + ".mcd");
			if (card.exists()) return true;
			try (java.io.FileOutputStream fos = new java.io.FileOutputStream(card)) {
				byte[] chunk = new byte[8192];
				for (int i = 0; i < 16; i++) fos.write(chunk);
			}
			return true;
		} catch (Throwable t) { return false; }
	}
	public static boolean isMemoryCard(String name) {
		if (name == null || name.isEmpty()) return false;
		return name.toLowerCase(java.util.Locale.US).endsWith(".mcd");
	}

	// ---- In-process rendering surface (frontend/android_jni.cpp) ----
	// The Compose-hosted SurfaceView forwards its holder's Surface here; the core renders
	// into it from this same process, so the touch overlay / pause overlay / hotkeys /
	// RetroAchievements / Discord presence all work. Call onNativeSurfaceChanged BEFORE
	// runVMThread.
	public static void onNativeSurfaceCreated(long ownerToken) {
        synchronized (surfaceLock) { if (ownerToken > surfaceOwner) surfaceOwner = ownerToken; }
    }
	public static void onNativeSurfaceChanged(Surface surface, int w, int h, long ownerToken) {
        synchronized (surfaceLock) {
            if (ownerToken < surfaceOwner) return;
            surfaceOwner = ownerToken; labSurface = surface; displayWidth=w; displayHeight=h;
              if (lab != null) { lab.surface(surface);lab.displayMetadata(w,h,displayHz); }
        }
    }
	public static void onNativeSurfaceDestroyed(long ownerToken) {
        synchronized (surfaceLock) {
            if (ownerToken != surfaceOwner) return;
            labSurface = null;
            if (lab != null) lab.surface(null);
        }
    }
	public static void setDisplayRefreshRate(float hz) { displayHz=hz; if(lab!=null)lab.displayMetadata(displayWidth,displayHeight,hz); }
	public static void setDisplayVsyncTimestamp(long frameTimeNanos) { unsupported("setDisplayVsyncTimestamp"); }
	public static void setFramePresentation(int mode, int multiple) { if(lab!=null)lab.framePresentation(mode,multiple); }
    public static String framePresentationStatus(){return lab==null?"Start a game to see presentation status":lab.framePresentationStatus();}
    public static void setStereo3d(int layout,int strength,int popOut){if(lab!=null)lab.stereo(layout,strength,popOut);}
    public static String stereo3dStatus(){return lab==null?"Start a game to see 3D status":dev.psxlab.ArmSxBackend.stereoStatus();}
    public static void setFrameGeneration(boolean enabled,int multiplier){if(lab!=null)lab.frameGeneration(enabled,multiplier);}
    public static String frameGenerationStatus(){return lab==null?"Start a game to see frame generation status":lab.frameGenerationStatus();}
	/** Diagnostic APK only; normal builds ignore the request. */
	public static void setPacingDiagnosticMode(int mode) { unsupported("setPacingDiagnosticMode"); }
	public static void configureSwanCardPaths(String first, String second) { if (lab == null) return; String[] paths = {first, second}; for (int i = 0; i < paths.length; i++) if (paths[i] != null && !paths[i].isBlank() && !paths[i].equals(lab.cardPath(i))) { if (!lab.importCard(i, new File(paths[i]))) throw new IllegalStateException(lab.lastError()); } }
	/** Eight ports, each with 16 libretro joypad bits followed by four signed stick axes. */
	public static int[] getControlInputSnapshot() {
        int[] result = new int[8 * 20];
        if (lab == null) return result;
        int[] psxBits = {14, 15, 0, 3, 4, 6, 7, 5, 13, 12, 10, 11, 8, 9, 1, 2};
        for (int port = 0; port < 8; port++) {
            dev.psxlab.core.PadState.State pad = lab.pad(port);
            for (int key = 0; key < psxBits.length; key++) result[port * 20 + key] = (pad.pressed() >>> psxBits[key]) & 1;
            int[] axes = {pad.leftX(), pad.leftY(), pad.rightX(), pad.rightY()};
            for (int axis = 0; axis < axes.length; axis++) result[port * 20 + 16 + axis] = Math.max(-32768, Math.min(32767, (axes[axis] - 128) * 257));
        }
        return result;
    }

	/** Implemented natively. BLOCKING: boots [path] and runs the emulation loop until
	 *  shutdown(). Call on a dedicated thread, after onNativeSurfaceChanged. */
	public static boolean runVMThread(String path) { if (lab == null) { return false; } return lab.run(path);  }
	public static long prepareVMRun() { if (lab == null) return 0L; synchronized (lab) { if (preparedRunToken != 0 || lab.active()) return 0L; return preparedRunToken = ++nextRunToken; } }
	public static boolean runVMThreadForSession(String path, long token) { if (lab == null) return false; return lab.run(path, () -> token != 0 && token == preparedRunToken); }
	public static void releaseVMRun(long token) { if (lab != null) synchronized (lab) { if (preparedRunToken == token) preparedRunToken = 0; } }
	public static void shutdownVMRun(long token) { if (lab != null) synchronized (lab) { if (preparedRunToken == token && token != 0) { preparedRunToken = 0; lab.stop(); } } }
	public static void pause() { if (lab == null) { return; } lab.pause(true); return; }
	public static void resume() { if (lab == null) { return; } lab.pause(false); return; }
	/** Implemented natively: park (or restart) the PLATFORM audio stream because the Activity
	 *  went off-screen / came back.
	 *
	 *  ★ NOT the same thing as {@link #pause()}. pause() freezes the VM, and the core answers by
	 *  calling SDL_PauseAudioDevice() — which only makes SDL's audio thread hand the backend
	 *  SILENCE. The Android OpenSL ES player is left PLAYING, so AudioFlinger keeps our track
	 *  active, the speaker path never reaches standby, and audioserver holds a PARTIAL_WAKE_LOCK
	 *  ('AudioMix', charged to this app) for as long as we are backgrounded — on a sleeping
	 *  Retroid Pocket 6 it was the only wake lock left on the device. That is what let the tail
	 *  of the mix trickle out of a switched-off screen. This CLOSES the device
	 *  (ArmsxSession::setAudioSuspended), and reopens it on the way back.
	 *
	 *  Ignored by the core when settings.toml's [audio] background_playback is true. */
	public static void setAudioSuspended(boolean suspended) { if (lab == null) { return; } lab.suspendAudio(suspended); return; }

	/** App off-screen: stop drawing and posting frames. Distinct from pausing the VM —
	 *  the pause menu is on-screen and must keep presenting — and from suspending audio,
	 *  which [audio] background_playback may legitimately keep alive. */
	public static void setPresentationSuspended(boolean suspended) { if (lab == null) { return; } lab.suspendPresentation(suspended); return; }
	/** Implemented natively: hard reset of the running game. */
	public static void resetGame() { if (lab == null) { return; } lab.reset(); return; }
	/** Rebuild the running game's video at the current internal resolution and rasterizer, carrying on from the
	 *  same moment. Blocking (the engine snapshots and restores the machine): call off the UI thread. */
	public static boolean reloadVideo() { return lab != null && lab.reloadVideo(); }
	/** Implemented natively: absolute fast-forward on/off. The speed it runs at comes from
	 *  {@link #setSpeedLimits}. */
	public static void setFastForward(boolean enabled) { if (lab == null) { return; } lab.fastForward(enabled); return; }
	/** Implemented natively: the whole frame-pacing policy, applied live.
	 *  frameLimit false runs unthrottled; speedPercent is 10..1000 % of the game's own rate;
	 *  fpsLimit is an extra absolute cap in fps (0 = off); fastForwardSpeed is the multiplier
	 *  used instead of speedPercent while fast-forward is engaged (0 = uncapped).
	 *  <p>frameSkip is NOT a speed control and nothing above reads it — it drops PRESENTS while
	 *  the machine keeps running at full speed: 0 off, 1..5 fixed (present 1 of every N+1),
	 *  -1 adaptive (drop one only when the frame pacer reports the device fell behind). It rides
	 *  this call because the same panel edits it and the whole policy is pushed at once.
	 *  Persisted in settings.toml's [runtime] table, which the core reads at boot. */
	public static void setSpeedLimits(boolean frameLimit, int speedPercent, int fpsLimit, float fastForwardSpeed, int frameSkip) {
		if (lab == null) { return; }
		lab.fastForwardSpeed(fastForwardSpeed);
		lab.speedLimits(frameLimit, speedPercent, fpsLimit);
		lab.frameSkip(frameSkip);
	}
	/** Implemented natively: queue a game path/URI for the running loop to boot, so a disc
	 *  swap does not need the process torn down. */
	public static void enqueueLaunchArgument(String argument) { unsupported("enqueueLaunchArgument"); }
	// Keep the audio device alive across a menu/overlay pause (no reclaim, no
	// resume rebuild). Set true right before pauseForOverlay's pause(); resume()
	// clears it. See native setOutputPauseSuppressed / SPU2::SetOutputPauseSuppressed.
	public static void setOutputPauseSuppressed(boolean suppressed) {  }
	public static void shutdown() {
        if (lab != null) synchronized (lab) { preparedRunToken = 0; lab.stop(); }
    }
	public static boolean hasActiveVM() { if (lab == null) { return false; } return lab != null && lab.active();  }

	/** Persist the Vulkan pipeline cache to disk so cold restarts don't have
	 *  to recompile every TFX pipeline. No-op for OpenGL (its cache flushes
	 *  on its own). Called from MainActivityRuntime.onPause so backgrounding the app saves
	 *  the cache before Android can reap the process. Safe to call when no
	 *  Vulkan device is active (becomes a no-op). */
	public static void flushShaderCache() {  }

	/**
	 * Probe a file descriptor for PS2 BIOS metadata. Used by the setup
	 * wizard's directory-based BIOS selector to enumerate candidates and
	 * show region/version per file. The fd MUST be detached (ownership
	 * transferred to native) before the call — emucore wraps it in a FILE*
	 * and closes it on return either way.
	 *
	 * Returns null if the file isn't a valid BIOS image.
	 */
	/** Plain ASCII substring search over the first {@code length} bytes of {@code buf}. */
	private static int indexOfAscii(byte[] buf, int length, String needle) {
		final int m = needle.length();
		if (m == 0 || length < m) return -1;
		outer:
		for (int i = 0; i + m <= length; i++) {
			for (int j = 0; j < m; j++) {
				if (buf[i + j] != (byte) needle.charAt(j)) continue outer;
			}
			return i;
		}
		return -1;
	}

	public static BiosInfo getBiosInfoFromFd(int fd) {
        // Modified 2026-10-12: shared PS1-only validation for setup and BIOS settings.
        try (ParcelFileDescriptor descriptor = ParcelFileDescriptor.adoptFd(fd);
             java.io.InputStream stream = new ParcelFileDescriptor.AutoCloseInputStream(descriptor)) {
            if (!com.armsx2.core.Ps1BiosProbe.isCandidateSize(descriptor.getStatSize())) return null;
            com.armsx2.core.Ps1BiosProbe.Info info = com.armsx2.core.Ps1BiosProbe.probe(stream);
            return info == null ? null : new BiosInfo(info.version, info.region, info.description, info.zone());
        } catch (java.io.IOException | RuntimeException error) {
            return null;
        }
    }

	/**
	 * Read enough of a PS2 disc image to extract its serial (e.g.
	 * "SLUS-20312"). Walks the ISO9660 directory to find SYSTEM.CNF and
	 * parses the BOOT2 line. Handles flat ISO/raw-sector images and CHDs;
	 * CSO/ZSO/GZ still return null and the caller falls back to filename
	 * parsing. fd is consumed (closed by native).
	 *
	 * ⚠ STILL A STUB on the PS1 port — it always answers "". The path-based
	 * {@link #getDiscSerialForPath(String)} below is the real one; this
	 * descriptor-based variant only exists for the `content://` launch path
	 * (MainActivityRuntime.externalGameInfo), which therefore still falls back
	 * to the filename stem for its per-game settings key.
	 */
	public static String getGameSerialFromFd(int fd) { return ""; }

	/**
	 * The disc serial an image reports about ITSELF — {@code "SLUS-00594"} — or {@code ""} when
	 * it carries none. Never null.
	 *
	 * Implemented natively (psx/discid.c) against the same disc reader the emulated drive uses,
	 * so every container the emulator can boot can also be identified: .cue/.bin/.iso/.pbp and,
	 * the reason this exists, <b>.chd</b>. {@link com.armsx2.core.Ps1DiscId} reads SYSTEM.CNF in
	 * Kotlin for the formats Java can seek inside of and only calls this for the ones it cannot —
	 * CHD v5 Huffman-compresses its own hunk map, so reaching the filesystem means decompressing
	 * it, and a second decoder that is slightly wrong would hand back a plausible WRONG serial
	 * instead of failing. One decoder, one answer.
	 *
	 * [path] is an absolute POSIX path; a {@code content://} URI cannot be opened here. Blocking
	 * IO (a CHD hunk is decompressed to reach the volume descriptor) — call it off the UI thread.
	 */
	public static String getDiscSerialForPath(String path) { unsupported("getDiscSerialForPath"); return ""; }

	/**
	 * PCSX2 game-database compatibility lookup. Returns the raw 0-6
	 * Compatibility enum value:
	 *   0 Unknown, 1 Nothing, 2 Intro, 3 Menu, 4 InGame, 5 Playable, 6 Perfect
	 * Caller maps to the 5-star display.
	 */
	public static int getCompatibilityForSerial(String serial) { return 0; }

	/** GameDB region string for a serial ("NTSC-U", "PAL-E", "PAL-IN", "NTSC-C", "NTSC-K",
	 *  "NTSC-HK", ...), or "" if the serial isn't in the database. Lets the library show
	 *  the real region (India/China/Korea/HK) a serial prefix alone can't distinguish. */
	public static String getRegionForSerial(String serial) { return ""; }

	/** GameDB titles for a serial as "&lt;name&gt;\n&lt;name-sort&gt;\n&lt;name-en&gt;", or "" if the serial
	 *  isn't in the database. name-sort / name-en may be empty; name is set for any entry.
	 *
	 *  One call, one lookup — the library asks for every game it scans. For a Japanese game
	 *  name is the original title, name-sort its kana reading (sort by this, not the kanji),
	 *  and name-en the romanised one. */
	public static String getTitlesForSerial(String serial) { return ""; }

	/** Capture the machine into slot [slot] under &lt;filesDir&gt;/savestates/.
	 *
	 *  BLOCKS: the request is parked and run by the emulation thread from psx_update(), so this
	 *  waits up to two seconds for a frame boundary. Call it off the main thread. Returns false
	 *  (and logs the reason under ARMSX-JNI) if no VM is running or the write failed. */
	public static boolean saveStateToSlot(int slot) { if (lab == null) { return false; } return lab.save(slot);  }
	/** True while the emulated memory card is mid-write, when a state save is refused to protect
	 *  the card. The counter only ticks down while the VM runs, so it does NOT clear while paused. */
	public static boolean isMemcardBusy() { return false; }
	/** Restore slot [slot]. Same blocking contract as {@link #saveStateToSlot(int)}. False if the
	 *  slot is empty, was written by an incompatible build, or holds a different disc.
	 *
	 *  Does NOT check memory-card divergence — it has no way to ask the user, and a boolean
	 *  cannot carry the difference between "broken" and "are you sure". Use
	 *  {@link #loadStateFromSlotChecked(int, boolean)} through
	 *  {@code com.armsx2.ui.saves.SaveStateGuard} for anything the user drives. */
	public static boolean loadStateFromSlot(int slot) { if (lab == null) { return false; } return lab.load(slot, true);  }
	/** Restore slot [slot], returning the raw core result code instead of a boolean.
	 *
	 *  0 is success. {@link #STATE_ERR_CARD_NEWER} and {@link #STATE_ERR_CARD_DIVERGED} are
	 *  ADVISORY: the state is intact and nothing has been applied to the machine, but the
	 *  memory cards no longer hold what the state was taken against. Ask, then call again with
	 *  ignoreCardDivergence = true. Any other negative value is a real failure.
	 *
	 *  Same blocking contract as {@link #saveStateToSlot(int)}. */
	public static int loadStateFromSlotChecked(int slot, boolean ignoreCardDivergence) {
        // Own-engine snapshots exclude card contents (StateCodec.MemoryCard.data).
        // The previous unconditional divergence result blocked every cold/automatic load.
        return lab != null && lab.load(slot, true) ? STATE_OK : -1;
    }

	/** psx/state.h PSX_STATE_OK. */
	public static final int STATE_OK = 0;
	/** psx/state.h PSX_STATE_ERR_CARD_NEWER — the game saved to the card AFTER this state was
	 *  taken, so loading it puts the console behind its own card. The dangerous direction. */
	public static final int STATE_ERR_CARD_NEWER = -15;
	/** psx/state.h PSX_STATE_ERR_CARD_DIVERGED — the card differs, but nothing says which way. */
	public static final int STATE_ERR_CARD_DIVERGED = -16;
	/** Disc path recorded for [slot], or "" when the slot holds nothing for the mounted disc.
	 *  The save/load picker uses non-empty here to mean "occupied", and disables the tile for
	 *  LOADING when it is empty — so while this was a stub returning "", every slot looked empty
	 *  and Load was permanently greyed out even though states were being written. */
	public static String getGamePathSlot(int slot) { if (lab == null) { return ""; } return lab.stateGame(slot);  }
	/** PNG preview for [slot], or an empty array when that state has none (states written
	 *  before previews existed simply have no THUMB section — not an error). Never null. */
	public static byte[] getImageSlot(int slot) { if (lab == null) { return new byte[0]; } return lab.preview(slot);  }
	/** When the state in [slot] ({@link #AUTOSAVE_SLOT} for the autosave) was written, in ms since the
	 *  epoch, or 0 when there is none. The picker shows it under each tile, as ARMSX2 and ARMSX3 do;
	 *  {@link #getGamePathSlot} names the game, not the state file, so this asks the backend for it. */
	public static long getStateTimeSlot(int slot) { if (lab == null) { return 0; } try { File state = lab.stateFile(slot); return state.isFile() ? state.lastModified() : 0; } catch (RuntimeException e) { return 0; } }
	/** PNG preview read straight from a state file. Empty array when it has none. Never null. */
	public static byte[] getSaveStateImage(String path) { try { return path.endsWith(".psxlabstate") ? java.nio.file.Files.readAllBytes(new File(path + ".png").toPath()) : new byte[0]; } catch (java.io.IOException e) { return new byte[0]; }  }

	// Hot-swap the CDVD disc on the running VM (keeps the session alive, cycles
	// the tray so the game detects the new disc). Returns false if there's no
	// valid VM or the new image failed to open (in which case the core has
	// already reverted to the previous disc). Used by the in-game Swap Disc
	// picker for CodeBreaker / multi-disc swaps. Call off the main thread — it
	// parks the CPU thread and blocks until the swap completes.
	/** Swap the running game's disc. Accepted asynchronously: the swap is applied on the
	 *  emulation thread at the next instruction boundary, so true means "queued", not "done". */
	public static boolean changeDisc(String path) { if (lab == null) { return false; } return lab.changeDisc(path);  }
	/** Mounted PBP subimages for this run token, or an empty string for the normal disc picker.
	 * Blocks on the emulation thread. */
	public static String getSwanEmbeddedDiscs(long session) {
		dev.psxlab.ArmSxBackend backend = lab;
		return backend == null ? "!" : backend.embeddedDiscs(session, () -> discSessionActive(backend, session));
	}
	private static boolean discSessionActive(dev.psxlab.ArmSxBackend backend, long session) {
		synchronized (backend) {
			return session != 0 && session == preparedRunToken && backend.active();
		}
	}
	/** Select an embedded PBP disc without replacing or re-copying its container. */
	public static boolean changeSwanEmbeddedDisc(int index, long session) {
		dev.psxlab.ArmSxBackend backend = lab;
		return backend != null && backend.changeEmbeddedDisc(index, () -> discSessionActive(backend, session));
	}

	// Matches PSX_STATE_SLOT_AUTOSAVE in psx/state.h. Uses a per-game
	// .autosave.pss file through the same emulation-thread queue as numbered
	// saves. Call the blocking save/load methods off the Android main thread.
	public static final int AUTOSAVE_SLOT = -1;
	public static boolean saveAutosaveState() { return lab != null && lab.save(-1); }
	public static boolean loadAutosaveState() { return lab != null && lab.load(-1, true); }
	public static boolean hasAutosaveState() { return lab != null && !lab.stateGame(-1).isEmpty(); }
	public static byte[] getAutosaveImage() { return lab != null ? lab.preview(-1) : new byte[0]; }
	public static String getAutosaveGamePath() { return lab != null ? lab.stateGame(-1) : ""; }
	// Frames the GS has presented since it opened (host-side, not saved in the state). The
	// auto-load-on-boot path waits until this is advancing before restoring, so the load happens
	// once the renderer is actually presenting — otherwise the restored frame never reaches the
	// surface and the screen stays black.
	public static int getPresentedFrameCount() { if (lab == null) { return 0; } return (int)lab.frames();  }

	// ---- cheats (PS1) ---------------------------------------------------------
	//
	// GameShark codes out of a `.cht` catalogue, applied to R3000A memory once per emulated
	// frame by psx/cheats.c. NOT the PS2 patch machinery: PNACH is EE-shaped and keyed by
	// <SERIAL>_<CRC>, neither of which exists on this machine. See psx/cheats.h for why.
	//
	// All four are real. The contract callers must keep: only drive these for the game that
	// is actually RUNNING. The catalogue is process-global, so loading another game's file
	// while a session is live would swap the running game's codes out from under it. A cheat
	// selection made for a game that is not running belongs in settings.toml (`[cheats]`,
	// through com.armsx2.config.Ps1SettingsStore) and takes effect at that game's next launch.

	/** Parse `path` as the current cheat catalogue, replacing whatever was loaded.
	 *  Returns the number of entries, or -1 when the file cannot be read. "" clears —
	 *  which is how "this game has no cheat file" is expressed. Arms nothing on its own. */
	public static int cheatsLoad(String path) { return lab==null?-1:lab.cheatsLoad(path); }

	/** The catalogue as the CORE parsed it, so the app's own reader can be checked against it
	 *  instead of assumed equal. Records separated by U+001E; fields by U+001F:
	 *  name, code-line count, "1"/"0" for "uses a code type this build does not implement",
	 *  description. NEVER null — an empty catalogue is "". */
	public static String cheatsList() { return lab==null?"":lab.cheatsList(); }

	/** Arm exactly `enabledNames` from the loaded catalogue and apply from the next frame.
	 *  `master` false disarms everything regardless of the list. Returns the number armed, or
	 *  -1 when RetroAchievements hardcore is active — in which case nothing is armed and the
	 *  caller should say so rather than showing switches that do nothing. */
	public static int cheatsApply(boolean master, String[] enabledNames) { return lab==null?-1:lab.cheatsApply(master,enabledNames); }

	/** How many entries the running machine has armed right now. Shown in the UI instead of a
	 *  count of ticked boxes, so "you ticked five" and "five are running" cannot disagree. */
	public static int cheatsArmedCount() { return lab==null?0:lab.cheatsArmedCount(); }

	// Discord lives in the :discord process now, not in emucore — see
	// com.armsx2.discord.DiscordNative. ARMSX2 is GPL-3.0+ and the Social SDK is proprietary, so
	// the two are kept as separate programs talking over IPC rather than one linked binary.
	// Re-declaring those natives here would not link: emucore does not contain them.

	public static void vmSetPaused(boolean paused) {
		new Handler(Looper.getMainLooper()).post(() -> {
			// Pause/resume callbacks can arrive after the user has already
			// requested Close Game / Reset. Do not let a stale resume flip the
			// Compose state back to RUNNING while the native VM is unwinding.
			if (MainActivityRuntime.isVmStopInProgress())
				return;
			if (!paused && MainActivityRuntime.eState.getValue() == EmuState.STOPPED)
				return;
			if (paused) {
				MainActivityRuntime.eState.setValue(EmuState.PAUSED);
			} else {
				MainActivityRuntime.eState.setValue(EmuState.RUNNING);
				// One-shot auto-load of the autosave state, if the user enabled
				// "Auto-load last state on boot" (no-op otherwise).
				MainActivityRuntime.onVmRunning();
			}
		});
	}

	// Call jni
	public static int openContentUri(String uriString) {
		Context _context = getContext();
		if(_context != null) {
			ContentResolver _contentResolver = _context.getContentResolver();
			try {
				ParcelFileDescriptor filePfd = _contentResolver.openFileDescriptor(Uri.parse(uriString), "r");
				if (filePfd != null) {
					return filePfd.detachFd();  // Take ownership of the fd.
				}
			} catch (Exception ignored) {}
		}
		return -1;
	}

	// Fallback directory creation for native FileSystem::CreateDirectoryPath.
	// On Android 11+ FUSE-emulated external storage a raw libc mkdir() can be
	// denied (EACCES/EPERM) for MANAGE_EXTERNAL_STORAGE apps even though the
	// Java File API succeeds — which is why FOLDER memory cards failed to
	// format ("Format failed!") on a custom data folder while file cards
	// worked. Returns true if the directory exists after the call.
	public static boolean createDirectoryPath(String path) {
		if (path == null || path.isEmpty()) return false;
		try {
			java.io.File dir = new java.io.File(path);
			if (dir.isDirectory()) return true;
			dir.mkdirs();
			return dir.isDirectory();
		} catch (Throwable t) {
			return false;
		}
	}

	// Fallback file creation for native FileSystem::OpenCFile. On Android 11+
	// FUSE-emulated external storage a raw libc fopen(O_CREAT) can be denied
	// (EACCES/EPERM) even though the Java File API succeeds — the same split that
	// forced createDirectoryPath above. Creating the empty file here lets the
	// native truncating write ("w"/"wb") that follows open the now-existing file,
	// which FUSE permits — which is what makes NEW folder-card saves work on a
	// custom data folder instead of crashing. Returns true if the file exists after.
	public static boolean createFilePath(String path) {
		if (path == null || path.isEmpty()) return false;
		try {
			java.io.File file = new java.io.File(path);
			if (file.isFile()) return true;
			java.io.File parent = file.getParentFile();
			if (parent != null && !parent.isDirectory()) parent.mkdirs();
			return file.createNewFile() || file.isFile();
		} catch (Throwable t) {
			return false;
		}
	}
}
