package dev.psxlab;

import android.content.Context;
import android.graphics.*;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.view.Surface;
import dev.psxlab.core.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;

/** ArmSX1 host contract. All guest mutations execute at a CPU frame boundary. */
public final class ArmSxBackend {
    private final Context context;
    private final EngineLog journal;
    private boolean runtimeLogging,captureLogging;private int runtimeLogLevel=2;
    private boolean guestAudioTracing;
    private volatile float displayRefreshHz;private volatile int surfaceWidth,surfaceHeight;
    private final Consumer<Boolean> pauseCallback;
    private final Consumer<String> notice;
    /** In-game OSD events. Kinds: memory_card.saving|saved|failed (detail "slot" or "slot\u001fmessage"),
     *  cheats (armed names joined by \u001f, empty when none) and settings (a one-line summary). */
    private volatile java.util.function.BiConsumer<String,String> osd=(kind,detail)->{};
    /** True from "ready" until the session ends, so cheat changes are announced only during play. */
    private volatile boolean sessionReady;
    public void osdListener(java.util.function.BiConsumer<String,String> listener){osd=listener==null?(kind,detail)->{}:listener;}
    private volatile RumbleOutput.Sink rumble=(player,large,small)->{};
    /** Called on the emulation thread when a game changes a pad's motors; levels are 0-255. */
    public void rumbleListener(RumbleOutput.Sink listener){rumble=listener==null?(player,large,small)->{}:listener;}
    private void osd(String kind,String detail){try{osd.accept(kind,detail);}catch(RuntimeException error){journal.error("osd.notice",error);}}
    private void cardEvent(int slot,int state,String detail){
        String kind=state==CardStorage.SAVING?"memory_card.saving":state==CardStorage.SAVED?"memory_card.saved":"memory_card.failed";
        osd(kind,state==CardStorage.FAILED?(slot+1)+"\u001f"+detail:String.valueOf(slot+1));
        if(state==CardStorage.FAILED)journal.event(EngineLog.WARN,"memory_card.save_failed",Map.of("slot",slot+1,"error",detail));
    }
    private void announceCheats(){osd("cheats",String.join("\u001f",cheats.armedNames()));}
    /** What the player usually checks first: renderer and scale, CPU mode, fast boot, widescreen. */
    private void announceSettings(){
        StringBuilder text=new StringBuilder(gpu.renderer()).append(" · ").append(cpu.executionMode());
        text.append(" · Fast boot ").append(Boolean.parseBoolean(options.getOrDefault("cpu.fast_boot","false"))?"on":"off");
        text.append(" · Widescreen ").append(widescreenEnabled()?"on":"off");
        if(cpu.overclock()!=100)text.append(" · CPU ").append(cpu.overclock()).append('%');
        osd("settings",text.toString());
    }
    private final Object gate=new Object();
    private final ConcurrentLinkedQueue<Runnable> commands=new ConcurrentLinkedQueue<>();
    private final PadState[] pads=new PadState[8];
    {for(int i=0;i<pads.length;i++)pads[i]=new PadState();}
    private final RumbleOutput motors=new RumbleOutput(pads.length);
    /** Developer rolling trace; null unless the deeptrace.on flag file exists in the log folder. */
    private volatile DeepTrace deepTrace;
    private final StartupTiming startupTiming=new StartupTiming(2048);
    private volatile boolean traceStartup;
    private volatile boolean active,stop,paused,audioSuspended,presentationSuspended,fast;
    private volatile Surface surface;
    private volatile AudioOutput audio;
    private final PerformanceStatistics performance=new PerformanceStatistics();
    private volatile double hostCpuPercent=-1,hostRssMb=-1,hostAvailableMb=-1;
    private long hostSampleTime,hostSampleCpu;
    private long hostThermalSample;
    private volatile int hostThermalStatus=-1;
    public void statisticsEnabled(boolean enabled){performance.enabled(enabled);}
    public int statistics(double[] out){return active&&!blocked()?performance.copy(out,hostCpuPercent,Runtime.getRuntime().availableProcessors(),hostRssMb,hostAvailableMb):0;}
    private void sampleHostUsage(long now){
        long elapsed=android.os.SystemClock.elapsedRealtime(),process=android.os.Process.getElapsedCpuTime();
        if(hostSampleTime>0&&elapsed>hostSampleTime)hostCpuPercent=Math.max(0,Math.min(100,100.0*(process-hostSampleCpu)/(elapsed-hostSampleTime)/Runtime.getRuntime().availableProcessors()));
        hostSampleTime=elapsed;hostSampleCpu=process;
        try(java.io.BufferedReader reader=new java.io.BufferedReader(new FileReader("/proc/self/status"))){String line;while((line=reader.readLine())!=null)if(line.startsWith("VmRSS:")){hostRssMb=Long.parseLong(line.substring(6).trim().split("\\s+")[0])/1024.0;break;}}catch(Exception ignored){hostRssMb=-1;}
        android.app.ActivityManager manager=(android.app.ActivityManager)context.getSystemService(Context.ACTIVITY_SERVICE);
        if(manager!=null){android.app.ActivityManager.MemoryInfo memory=new android.app.ActivityManager.MemoryInfo();manager.getMemoryInfo(memory);hostAvailableMb=memory.availMem/(1024.0*1024);}
        if(hostThermalSample==0||now-hostThermalSample>=5_000_000_000L){
            hostThermalSample=now;hostThermalStatus=-1;
            if(android.os.Build.VERSION.SDK_INT>=29)try{
                android.os.PowerManager power=(android.os.PowerManager)context.getSystemService(Context.POWER_SERVICE);
                if(power!=null)hostThermalStatus=power.getCurrentThermalStatus();
            }catch(RuntimeException ignored){}
            journal.event(EngineLog.INFO,"host.thermal",Map.of("status",hostThermalStatus,"available",hostThermalStatus>=0,"sample_period_ms",5000));
        }
    }
    private volatile float fps;
    private volatile float nominalFps=60;
    private volatile boolean adpf;
    private final SessionTimeline timeline=new SessionTimeline();
    private volatile long frames,nonzero,guestClocks;
    private volatile String lastGameId="";
    private volatile int lastPc;
    private volatile String lastAudio="Not started";
    private volatile String lastCore="Not started";
    private volatile Map<String,Object> lastGraphicsCapture=Map.of("status","not captured; pause at the problem with logging enabled");
    private long capturedGraphicsClocks=-1;
    private volatile String lastFailureCpuContext="";
    private volatile Map<String,Object> lastCpuTiming=Map.of(),lastGpuTiming=Map.of();
    private String biosPin;
    private volatile String renderer="Stopped",lastError="",gamePath="",discPath="";
    private String configuredGame="",bootPath="";
    private volatile String stateId="";
    private final Set<String> sessionAliases=new LinkedHashSet<>();
    private final Map<String,String> discSources=new ConcurrentHashMap<>();
    private final List<PreparedMedia> restoredMedia=new ArrayList<>();
    public record PreparedMedia(String path,AutoCloseable owner) implements AutoCloseable {
        public void close()throws Exception{if(owner!=null)owner.close();}
    }
    public interface MediaResolver { PreparedMedia prepare(String source)throws Exception; }
    private MediaResolver mediaResolver;
    public void mediaResolver(MediaResolver resolver){mediaResolver=resolver;}
    public synchronized void configureSession(String source){if(!active){configuredGame=BackendStateStore.normalize(source);discSources.clear();sessionAliases.clear();sessionAliases.add(configuredGame);}}
    public synchronized void sessionAlias(String source){if(!active&&source!=null&&!source.isBlank())sessionAliases.add(BackendStateStore.normalize(source));}
    public void discSource(String runtime,String source){discSources.put(runtime,source);}
    private final Map<String,byte[]> discSubchannels=new ConcurrentHashMap<>();
    public void discSubchannel(String runtime,byte[] sbi){discSubchannel(runtime,0,sbi);}
    /** A PBP read in place carries one SBI per embedded disc; disc 0 keeps the plain key. */
    public void discSubchannel(String runtime,int discIndex,byte[] sbi){discSubchannels.put(subchannelKey(runtime,discIndex),sbi.clone());}
    private static String subchannelKey(String path,int discIndex){return discIndex==0?path:path+"\n"+discIndex;}
    private File root,biosFolder,config;
    private byte[] bios;
    private Cpu cpu;
    private Bus bus;
    private Gpu gpu;
    private volatile Gpu displayGpu;
    private Media media,pendingMedia;
    private long insertAt;
    private Restore restart;
    private final ArrayDeque<String> events=new ArrayDeque<>();
    private volatile Map<String,String> options=Map.of();
    private volatile int aspectOverride=-1,presentationModeOverride=-1,presentationMultipleOverride=2,cropOverride=-1;
    private volatile float customAspectOverride,fastSpeedOverride=-1,outputAspect=4f/3f;
    private volatile Boolean stretchOverride,integerOverride,wideOverride;
    private volatile boolean outputStretch,outputInteger;
    private static float decimal(String value,float fallback){try{float result=Float.parseFloat(value);return Float.isFinite(result)?result:fallback;}catch(Exception e){return fallback;}}
    public void displayAspect(int mode){aspectOverride=mode;updateDisplay();}
    public void displayAspectCustom(float value){customAspectOverride=value;updateDisplay();}
    public void stretchDisplay(boolean enabled){stretchOverride=enabled;updateDisplay();}
    public void integerDisplay(boolean enabled){integerOverride=enabled;updateDisplay();}
    public void overscanCrop(int mode){cropOverride=mode>=0&&mode<=2?mode:-1;updateDisplay();}
    private void updateDisplay(){
        String configured=options.getOrDefault("video.display_aspect","classic");int mode=aspectOverride>=0?aspectOverride:switch(configured){case "square"->1;case "wide16x9","16:9"->2;case "custom"->3;default->0;};
        float custom=customAspectOverride>0?customAspectOverride:decimal(options.get("video.display_aspect_custom"),4f/3f);
        outputAspect=switch(mode){case 1->1;case 2->16f/9f;case 3->Math.max(0.1f,Math.min(10,custom));default->4f/3f;};
        outputStretch=stretchOverride!=null?stretchOverride:Boolean.parseBoolean(options.getOrDefault("video.stretch_mode","false"));
        outputInteger=integerOverride!=null?integerOverride:Boolean.parseBoolean(options.getOrDefault("video.integer_scaling","false"));
        updateProjection();
        Gpu target=gpu;if(target!=null){target.configureDisplay(outputAspect,outputStretch,outputInteger);target.configureCrop(cropOverride>=0?cropOverride:switch(options.getOrDefault("video.overscan_crop","none")){case "small"->1;case "full"->2;default->0;});}
    }
    private volatile float projectionAspect=4f/3f;
    public void widescreenHack(boolean enabled){wideOverride=enabled;updateProjection();}
    private void updateProjection(){
        boolean sideways=(outputSettings().turns()&1)!=0;
        float aspect=outputStretch&&surfaceWidth>0&&surfaceHeight>0?(sideways?(float)surfaceHeight/surfaceWidth:(float)surfaceWidth/surfaceHeight):outputAspect;
        boolean enabled=widescreenEnabled();boolean changed=Gte.projectionScale(enabled,aspect)!=Gte.projectionScale(enabled,projectionAspect);
        projectionAspect=aspect;
        Cpu target=cpu;if(active&&(changed||target!=null&&target.gte.projectionScale()!=Gte.projectionScale(enabled,aspect))){commands.add(()->{if(cpu!=null)cpu.gte.setWidescreen(enabled,aspect);});wake();}
    }
    private boolean widescreenEnabled(){return wideOverride!=null?wideOverride:Boolean.parseBoolean(options.getOrDefault("video.widescreen_hack","false"));}
    public void framePresentation(int mode,int multiple){presentationModeOverride=mode;presentationMultipleOverride=Math.max(2,Math.min(4,multiple));updatePresentation();}
    public String framePresentationStatus(){Gpu target=gpu;return target==null?"Inactive: no game is running":target.presentationStatus();}
    private volatile Boolean frameGenerationOverride;
    /** Live change from the settings screens; settings.toml [video] frame_generation applies at boot. */
    public void frameGeneration(boolean enabled,int limit){frameGenerationLimitOverride=limit;frameGenerationOverride=enabled;updatePresentation();}
    private volatile int frameGenerationLimitOverride;
    private int frameGenerationLimit(){return frameGenerationOverride!=null?frameGenerationLimitOverride:(int)decimal(options.get("video.frame_generation_multiplier"),0);}
    public String frameGenerationStatus(){Gpu target=gpu;return target==null?"Inactive: no game is running":target.frameGenerationStatus();}
    private boolean frameGenerationEnabled(){Boolean live=frameGenerationOverride;return live!=null?live:Boolean.parseBoolean(options.getOrDefault("video.frame_generation","false"));}
    private volatile boolean stereoOverride;
    /** Side-by-side 3D: 0 off, 1 auto, 2 half width, 3 full width; strength and pop-out in percent of their range. */
    public void stereo(int layout,int strength,int popOut){stereoOverride=true;configureStereo(layout,strength,popOut);}
    private static void configureStereo(int layout,int strength,int popOut){StereoDepth.configure(layout,Math.max(0,Math.min(100,strength))*0.0005f,Math.max(0,Math.min(100,popOut))/100f);}
    public static String stereoStatus(){return StereoDepth.status();}
    /** How the finished picture reaches the screen; boot values come from settings.toml [video]. */
    public record OutputOptions(boolean vsync,boolean smooth,int degrees){
        /** Clockwise quarter turns; anything but a multiple of 90 degrees stays upright. */
        int turns(){return degrees%90==0?Math.floorMod(degrees/90,4):0;}
    }
    private volatile OutputOptions outputOptions;
    public void outputOptions(OutputOptions value){outputOptions=value;updatePresentation();updateProjection();}
    private OutputOptions outputSettings(){
        OutputOptions live=outputOptions;if(live!=null)return live;
        return new OutputOptions(Boolean.parseBoolean(options.getOrDefault("video.vsync","true")),Boolean.parseBoolean(options.getOrDefault("video.smooth_scaling","true")),(int)decimal(options.get("video.display_rotation"),0));
    }
    private volatile int downsampleOverride=Integer.MIN_VALUE,downsampleScaleOverride=1;
    /** Live change from the settings screens: mode as in settings.toml (0 off, -1 adaptive, above 0 box), scale the resolution to average down to. */
    public void downsample(int mode,int scale){downsampleScaleOverride=scale;downsampleOverride=mode;updatePresentation();}
    static int downsampleMode(int setting){return setting==0?0:setting<0?2:1;}
    private volatile Boolean pgxpOverride;
    /** Live change of PGXP geometry precision; only pictures drawn above 1x show it. */
    public void geometryPrecision(boolean enabled){pgxpOverride=enabled;Pgxp.configure(enabled);}
    private volatile int textureFilterOverride=-1;
    /** 0 nearest, 1 bilinear, 2 edge-directed ("xbr"). */
    public void textureFilter(int mode){if(active){textureFilterOverride=mode;HardwareRasterizer.configureTextureFilter(mode);}}
    private void updatePresentation(){
        int filter=textureFilterOverride;HardwareRasterizer.configureTextureFilter(filter>=0?filter:switch(options.getOrDefault("video.texture_filter","nearest")){case "bilinear"->1;case "xbr"->2;default->0;});
        Boolean precise=pgxpOverride;Pgxp.configure(precise!=null?precise:Boolean.parseBoolean(options.getOrDefault("video.pgxp","false")));
        boolean liveDownsample=downsampleOverride!=Integer.MIN_VALUE;
        HardwareRasterizer.configureDownsample(downsampleMode(liveDownsample?downsampleOverride:(int)decimal(options.get("video.downsample"),0)),liveDownsample?downsampleScaleOverride:(int)decimal(options.get("video.downsample_scale"),1));
        if(!stereoOverride)configureStereo(switch(options.getOrDefault("video.stereo_layout","off")){case "auto"->1;case "half"->2;case "full"->3;default->0;},(int)decimal(options.get("video.stereo_strength"),40),(int)decimal(options.get("video.stereo_pop_out"),0));
        int mode=presentationModeOverride>=0?presentationModeOverride:switch(options.getOrDefault("video.frame_presentation","off")){case "bfi"->1;case "shader_subframes"->2;default->0;};
        int multiple=presentationModeOverride>=0?presentationMultipleOverride:(int)decimal(options.get("video.presentation_multiplier"),2);
        // Black frames, shader subframes and in-between pictures are timed by the screen, so they keep vsync on.
        OutputOptions output=outputSettings();HardwareRasterizer.configureOutput(output.turns(),output.vsync()||mode!=0||frameGenerationEnabled());
        Gpu target=gpu;if(target!=null){target.configurePresentation(mode,multiple,displayRefreshHz,!fast&&!blocked());target.configureFrameGeneration(frameGenerationEnabled(),frameGenerationLimit());}
    }
    private final Cheats cheats=new Cheats();
    public int cheatsLoad(String path){try{return cheats.load(path);}catch(IOException|RuntimeException error){journal.error("cheats.load",error);notice.accept("Cannot load cheats: "+error.getMessage());return -1;}}
    public String cheatsList(){return cheats.describe();}
    public int cheatsApply(boolean enabled,String[] names){int count=cheats.arm(enabled,names);journal.event(EngineLog.INFO,"cheats.selection",cheats.diagnostic());if(sessionReady)announceCheats();return count;}
    public int cheatsArmedCount(){return cheats.armedCount();}
    private void configureCheats(){
        boolean enabled=Boolean.parseBoolean(options.getOrDefault("cheats.enabled","false"));
        cheatsLoad(enabled?options.getOrDefault("cheats.file",""):"");
        cheatsApply(enabled,Cheats.selectedNames(options.get("cheats.enabled_codes")));
    }
    private record TextureOptions(boolean dump,boolean replace,String directory,boolean automatic){}
    private volatile TextureOptions textureOptions;
    private volatile String serial="";
    public String gameSerial(){return serial;}
    public void textureOptions(boolean dump,boolean replace,String directory,boolean automatic){
        textureOptions=new TextureOptions(dump,replace,directory==null?"":directory,automatic);
        if(active){commands.add(this::updateTextures);wake();}
    }
    public long[] textureMetrics(){Gpu target=gpu;return target==null?new long[9]:target.textureMetrics();}
    public String textureStatus(){Gpu target=gpu;return target==null?"Texture options will apply when a game starts":target.textureStatus();}
    private void updateTextures(){
        Gpu target=gpu;if(target==null)return;
        TextureOptions request=textureOptions;
        boolean dump=request!=null?request.dump:Boolean.parseBoolean(options.getOrDefault("video.texture_dump","false"));
        boolean replace=request!=null?request.replace:Boolean.parseBoolean(options.getOrDefault("video.texture_replacements","false"));
        String directory=request!=null?request.directory:options.getOrDefault("video.texture_dir","");
        if((request!=null&&request.automatic)||directory.isBlank()){
            File parent=request!=null&&!request.directory.isBlank()?new File(request.directory).getParentFile():new File(root.getParentFile(),"textures");
            directory=new File(parent,serial.isBlank()?"_common":serial).toString();
        }
        target.configureTextures(dump,replace,directory);
    }
    private void mediaTextures(){
        String boot=media!=null&&media.disc!=null?media.disc.bootPath:"";
        java.util.regex.Matcher match=java.util.regex.Pattern.compile("(?i)([A-Z]{4})[_-]([0-9]{3})[.]?([0-9]{2})").matcher(boot);
        serial=match.find()?match.group(1).toUpperCase(Locale.ROOT)+"-"+match.group(2)+match.group(3):"";
        updateTextures();
    }
    private void prepareStateIdentity()throws IOException{
        if(!stateId.isEmpty()||media==null||media.executable==null)return;
        stateId=BackendStateStore.identity(media.disc==null?"":media.disc.bootPath,media.executable);
        lastGameId=MigrationBackup.digest(stateId.getBytes(StandardCharsets.UTF_8));
        int adopted=0;try{adopted=BackendStateStore.adoptLegacy(root,stateId,gamePath,bootPath,Set.copyOf(sessionAliases),source->{
            if(stop)return "";
            String lower=source.toLowerCase(Locale.ROOT);
            PreparedMedia prepared=(lower.endsWith(".m3u")||lower.endsWith(".cue")&&source.startsWith("content://"))&&mediaResolver!=null?mediaResolver.prepare(source):new PreparedMedia(source,null);
            try(prepared;Media old=openMedia(prepared.path())){return BackendStateStore.identity(old.disc==null?"":old.disc.bootPath,old.executable);}
        });}catch(IOException failure){journal.error(EngineLog.WARN,"states.identity.migration",failure);}
        journal.event(EngineLog.INFO,"states.identity",Map.of("game_id",stateId,"adopted_legacy_slots",adopted));
    }
    public void shadersChanged(){if(active&&blocked()){commands.add(()->{if(gpu!=null)gpu.prepareShaders();});wake();}}
    /** The Audio settings, live. Boot values come from settings.toml [audio]. */
    public record AudioOptions(int volume,boolean muted,int fastVolume,boolean muteFast,boolean swapChannels,boolean skipReverb,int bufferMs){}
    private volatile AudioOptions audioOptions;
    public void audioOptions(AudioOptions value){audioOptions=value;updateAudio();wake();}
    private AudioOptions audioSettings(){
        AudioOptions live=audioOptions;if(live!=null)return live;
        return new AudioOptions((int)decimal(options.get("audio.volume"),100),flag("audio.muted"),(int)decimal(options.get("audio.fast_forward_volume"),100),flag("audio.mute_fast_forward"),
                flag("audio.swap_channels"),flag("audio.skip_reverb"),(int)decimal(options.get("audio.latency_ms"),AudioClockPacer.DEFAULT_MS));
    }
    private boolean flag(String key){return Boolean.parseBoolean(options.getOrDefault(key,"false"));}
    public void fastForwardSpeed(float speed){fastSpeedOverride=Float.isFinite(speed)?speed:DEFAULT_FAST_SPEED;updateAudio();}
    /** Live speed limit from the settings screens; settings.toml [runtime] carries it at boot. */
    public void speedLimits(boolean frameLimit,int speedPercent,int fpsLimit){frameLimitOverride=frameLimit;speedPercentOverride=speedPercent;fpsLimitOverride=fpsLimit;updateAudio();wake();}
    private volatile Boolean frameLimitOverride=null;
    private volatile int speedPercentOverride=-1,fpsLimitOverride=-1;
    private volatile Integer frameSkipOverride;
    /** Pictures left out at normal speed: 0 none, 1-5 between each two shown, -1 only when the device falls behind. */
    public void frameSkip(int mode){if(active)frameSkipOverride=Math.max(-1,Math.min(5,mode));}
    private int frameSkip(){Integer live=frameSkipOverride;return live!=null?live:Math.max(-1,Math.min(5,(int)decimal(options.get("runtime.frame_skip"),0)));}
    private volatile int runaheadOverride=-1;
    /** Fields played ahead, silently, for the picture shown: it answers a press that much sooner. 0 is off. */
    public void runahead(int fields){if(active)runaheadOverride=Math.max(0,Math.min(RunAhead.MAXIMUM,fields));}
    private int runahead(){int live=runaheadOverride;return live>=0?live:Math.max(0,Math.min(RunAhead.MAXIMUM,(int)decimal(options.get("emulation.runahead"),0)));}
    /** {on, seconds, moments per second}, or null for the settings the game started with. */
    private volatile int[] rewindOptions;
    private volatile boolean rewindHeld;
    /** The running machine's history while rewind is on; stepped on the VM thread only. */
    private volatile RewindBuffer history;
    /** The VM loop still has to line its clocks up with a machine that jumped back. */
    private boolean rewound;
    public void rewind(boolean on,int seconds,int frequency){if(active)rewindOptions=new int[]{on?1:0,seconds,frequency};}
    public void rewindHeld(boolean held){rewindHeld=held&&active;wake();}
    public void rewindStep(){if(!active)return;commands.add(()->{if(gpu!=null)stepBack();});wake();}
    public long rewindMomentBytes(){RewindBuffer h=history;return h==null?0:h.bytesPerMoment();}
    public long rewindBytesHeld(){RewindBuffer h=history;return h==null?0:h.bytesHeld();}
    private int[] rewindOptions(){int[] live=rewindOptions;return live!=null?live:new int[]{Boolean.parseBoolean(options.get("emulation.rewind"))?1:0,(int)decimal(options.get("emulation.rewind_seconds"),10),(int)decimal(options.get("emulation.rewind_frequency"),2)};}
    /** Once per field: start, stop or feed the history as the setting says. */
    private void recordHistory(){
        int[] wanted=rewindOptions();RewindBuffer h=history;
        if(wanted[0]==0){history=null;return;}
        if(h==null)history=h=new RewindBuffer(REWIND_BUDGET);
        h.configure(wanted[1],wanted[2],nominalFps);
        try{h.field(cpu,bus,gpu);}catch(IOException e){error(e);h.clear();}
    }
    /** A third of the heap leaves the app itself its room; Ps1Settings shows the same ceiling. */
    private static final long REWIND_BUDGET=Math.min(384L<<20,Runtime.getRuntime().maxMemory()/3);
    private void stepBack(){
        RewindBuffer h=history;if(h==null||pendingMedia!=null)return;
        try{if(!h.stepBack(cpu,bus,gpu))return;}catch(IOException e){error(e);h.clear();return;}
        rewound=true;Surface target=surface;
        if(target!=null&&target.isValid())gpu.restorePresentation(target,outputSettings().smooth(),frame->{if(frame!=null)draw(target,frame);});
    }
    /**
     * Guest speed outside fast-forward: 1 is normal, 0 unlimited. Speed limit off runs unlimited;
     * otherwise Emulation speed sets the pace (10-1000%). An FPS cap, when set, is a ceiling on
     * either, as a share of the game's own frame rate. Anything but 1 runs on the fast-forward
     * pacer, which keeps guest time at any rate; 1 keeps the audio-led pacer.
     */
    private float normalSpeed(){
        boolean limit=frameLimitOverride!=null?frameLimitOverride:!"false".equalsIgnoreCase(String.valueOf(options.get("runtime.frame_limit")));
        float percent=speedPercentOverride>=0?speedPercentOverride:decimal(options.get("runtime.speed_percent"),100);
        float cap=fpsLimitOverride>=0?fpsLimitOverride:decimal(options.get("runtime.fps_limit"),0);
        float speed=limit?Math.max(0.1f,Math.min(10f,percent/100f)):0f;
        if(cap>0){float ceiling=cap/Math.max(1f,nominalFps);speed=speed==0?ceiling:Math.min(speed,ceiling);}
        return Math.abs(speed-1f)<0.001f?1f:speed;
    }
    /** Matches the frontend default; settings.toml normally always carries the user's value. */
    private static final float DEFAULT_FAST_SPEED=4;
    private boolean muteFast(){return fast&&audioSettings().muteFast();}
    private float fastSpeed(){float configured=fastSpeedOverride>=0?fastSpeedOverride:decimal(options.get("runtime.fast_forward_speed"),DEFAULT_FAST_SPEED);return configured<=0?0:Math.max(1,Math.min(16,configured));}
    private void updateAudio(){
        // Fast-forward's tempo, else the speed limit's: audio keeps up with a faster game; below
        // normal speed it plays at its own pitch (the output cannot slow down), with gaps.
        AudioOutput output=audio;if(output==null)return;float limited=normalSpeed();output.setFastForwardTempo(fast?(muteFast()?1:fastSpeed()):(limited==0||limited>1?limited:1));
        AudioOptions settings=audioSettings();
        output.setGain(settings.muted()||muteFast()?0:(fast?settings.fastVolume():settings.volume())/100f);
        output.setSwapChannels(settings.swapChannels());output.setTargetFrames(AudioClockPacer.targetFrames(settings.bufferMs()));Spu.muteReverb(settings.skipReverb());
    }
    private record Restore(byte[] state,String disc,int discIndex,String identity,CompletableFuture<Boolean> ready) {}
    private static final class Media implements AutoCloseable {
        final ByteSource source; final CueDisc cue; final IsoDisc disc; final byte[] executable;
        Media(ByteSource source,boolean boot)throws IOException{
            this.source=source;cue=null;
            // A decoded disc's system area may itself begin with executable data.
            // Explicit PBP/CHD container identity takes precedence over that prefix.
            if(!(source instanceof PbpDisc)&&!(source instanceof ChdSource)&&new String(source.read(0,8),StandardCharsets.US_ASCII).equals("PS-X EXE")){
                disc=null;
                if(!boot){executable=null;return;}
                byte[] header=source.read(0,2048);int size=ExeLoader.le(header,28);
                if(size<4||size>2*1024*1024)throw new IOException("Invalid executable size");executable=source.read(0,size+2048);
            }else{disc=source instanceof PbpDisc||source instanceof ChdSource chd&&chd.hasTracks()?new IsoDisc((SectorSource)source):new IsoDisc(source);executable=readExecutable(disc,boot);}
        }
        Media(CueDisc cue,boolean boot)throws IOException{this.source=null;this.cue=cue;disc=new IsoDisc((SectorSource)cue);executable=readExecutable(disc,boot);}
        private static byte[] readExecutable(IsoDisc disc,boolean boot)throws IOException{
            if(boot)return disc.bootExecutable();
            // Later discs can be readable data images without an executable to boot.
            try{disc.readBootPath();}catch(IOException ignored){}
            return null;
        }
        int discIndex(){return source instanceof PbpDisc pbp?pbp.discIndex():0;}
        public void close()throws IOException{if(cue!=null)cue.close();else source.close();}
    }
    public ArmSxBackend(Context context,Consumer<Boolean> pauseCallback,Consumer<String> notice){
        this(context,pauseCallback,notice,defaultLogDirectory(context));
    }
    /** App-specific external storage when available, so a connected developer can read engine logs and deep
     *  traces over adb while the game runs; other apps still cannot. Internal storage otherwise. */
    public static File defaultLogDirectory(Context context){File external=context.getExternalFilesDir(null);return new File(external!=null?external:context.getFilesDir(),"logs/psxlab");}
    public ArmSxBackend(Context context,Consumer<Boolean> pauseCallback,Consumer<String> notice,File logDirectory){
        this.context=context.getApplicationContext();this.pauseCallback=pauseCallback;this.notice=notice;
        journal=new EngineLog(logDirectory,new EngineLog.Clock(){public long wall(){return System.nanoTime();}public long cpu(){return android.os.Debug.threadCpuTimeNanos();}public long tid(){return android.os.Process.myTid();}});
    }
    public synchronized void configureLogging(boolean enabled,int level){runtimeLogging=enabled;runtimeLogLevel=level;applyLogger();}
    public synchronized void captureDiagnostics(boolean enabled){captureLogging=enabled;applyLogger();}
    private void applyLogger(){journal.configure(runtimeLogging||captureLogging,captureLogging?Math.min(runtimeLogLevel,EngineLog.INFO):runtimeLogLevel);}
    /** Attach only on the VM thread: the core must never format guest events with logging off. */
    private void updateGuestAudioTracing(){
        boolean enabled=journal.accepts(EngineLog.INFO);if(bus==null||enabled==guestAudioTracing)return;guestAudioTracing=enabled;
        Bus target=bus;
        target.cdrom.setTraceSink(enabled?event->guestAudioEvent("audio.guest.cd.event",target,event):null);
        target.spu.setTraceSink(enabled?event->guestAudioEvent("audio.guest.spu.event",target,event):null);
        if(enabled)guestAudioSnapshot();
    }
    private void guestAudioEvent(String path,Bus target,String event){
        if(!journal.accepts(EngineLog.INFO))return;Cpu current=cpu;
        journal.event(EngineLog.INFO,path,Map.of("event",event,"cpu_boundary_clocks",current==null?0:current.instructions,
                "cpu_boundary_pc",Integer.toHexString(current==null?0:current.pc),"spu_frames",target.spu.frames,
                "context_note","CPU context is the last Java/native boundary, not the precise MMIO instruction; SPU frames are sampled at the event."));
    }
    private void guestAudioSnapshot(){
        if(bus==null||!journal.accepts(EngineLog.INFO))return;Cpu current=cpu;
        journal.event(EngineLog.INFO,"audio.guest.snapshot",Map.of("guest_clocks",current==null?0:current.instructions,
                "pc",Integer.toHexString(current==null?0:current.pc),"cd",bus.cdrom.loggingSnapshot(),"spu",bus.spu.loggingSnapshot()));
    }
    public void displayMetadata(int width,int height,float hz){if(width>0){surfaceWidth=width;surfaceHeight=height;}if(hz>0)displayRefreshHz=hz;updateProjection();updatePresentation();journal.event(EngineLog.INFO,"presentation.display",Map.of("width",surfaceWidth,"height",surfaceHeight,"refresh_hz",displayRefreshHz));}
    public boolean flushDiagnosticLog(long timeout){
        long deadline=System.nanoTime()+Math.max(1,timeout)*1_000_000L;
        if(active&&blocked()&&!stop){CompletableFuture<Void> captured=new CompletableFuture<>();commands.add(()->{try{saveGraphicsCapture("report");}finally{captured.complete(null);}});wake();try{captured.get(Math.max(1,timeout/2),TimeUnit.MILLISECONDS);}catch(Exception ignored){}}
        return journal.flush(Math.max(1,(deadline-System.nanoTime())/1_000_000L));
    }
    /** VM-thread only, while paused or after the emulation loop has ended. */
    private void saveGraphicsCapture(String reason){
        if(!journal.enabled()||gpu==null||bus==null||cpu==null)return;
        File file=new File(journal.directory(),GpuReplay.FILE_NAME);
        if(capturedGraphicsClocks==cpu.instructions&&file.isFile())return;
        try{
            GpuReplay.Capture capture=gpu.captureGraphics();if(capture==null)return;
            Map<String,Object> metadata=new LinkedHashMap<>();metadata.put("session",journal.summary().get("session"));metadata.put("game_id",lastGameId);metadata.put("renderer",gpu.renderer());metadata.put("gpu",gpu.renderStatistics());metadata.put("reason",reason);metadata.put("guest_clocks",cpu.instructions);metadata.put("pc",Integer.toHexString(cpu.pc));metadata.put("registers",cpu.r.clone());metadata.put("cop0",cpu.cop0.clone());metadata.put("dma",bus.dma.loggingSnapshot());metadata.put("cd_data",bus.cdrom.dataSnapshot());metadata.put("mdec",bus.mdec.diagnostic());
            // Guest RAM lets a stuck-game report be disassembled offline: what the CPU loop
            // waits on, ring buffers, callback state. Game memory only; paused VM thread.
            GpuReplay.write(file,EngineLog.json(metadata),capture,bus.snapshotRam(),bus.snapshotScratchpad(),bus.spu.snapshotRam(),bus.spu.snapshotRegisters());capturedGraphicsClocks=cpu.instructions;
            lastGraphicsCapture=Map.of("status","captured","file",GpuReplay.FILE_NAME,"bytes",file.length(),"game_id",lastGameId,"session",journal.summary().get("session"),"first_frame",capture.firstFrame(),"last_frame",capture.lastFrame(),"operations",capture.operations().size(),"reason",reason);
            journal.event(EngineLog.INFO,"gpu.replay.saved",lastGraphicsCapture);
        }catch(IOException|RuntimeException error){lastGraphicsCapture=Map.of("status","capture failed","error",error.toString());journal.error("gpu.replay.capture",error);}
    }
    public String diagnosticDirectory(){return journal.directory().getAbsolutePath();}
    private void configureLogging(Map<String,String> settings){
        boolean enabled=Boolean.parseBoolean(settings.getOrDefault("runtime.logging_enabled",Boolean.toString(!Boolean.parseBoolean(settings.getOrDefault("runtime.quiet","true")))));
        int level;try{level=Integer.parseInt(settings.getOrDefault("runtime.log_level","2"));}catch(NumberFormatException e){level=2;}configureLogging(enabled,level);
    }
    public synchronized boolean initialize(String dataRoot,String biosRoot,String configuration){
        if(active)return false;
        try{
            File hostRoot=new File(dataRoot);root=new File(hostRoot,"psxlab");biosFolder=new File(biosRoot);config=new File(configuration);
            // Archive both backends before the first migration session; no source saves are moved.
            File marker=new File(root,"migration-backup.txt");
            if(!marker.isFile()){
                File backup=MigrationBackup.create(hostRoot,new File(context.getExternalFilesDir(null),"migration-backups"),"swanstation","memcards","memorycards","cards","sstates","states","psxlab/cards","psxlab/states");
                if(!root.isDirectory()&&!root.mkdirs())throw new IOException("Cannot create backend directory");
                atomic(marker,backup.getAbsolutePath().getBytes(StandardCharsets.UTF_8));
            }
            // Onboarding initializes the host before the user has selected a BIOS.
            // Resolve and validate the selected BIOS at launch, after per-game settings.
            lastError="";configureLogging(readConfig());return true;
        }catch(Exception e){error(e);return false;}
    }
    private byte[] readBios()throws IOException{
        File[] files=biosFolder.isFile()?new File[]{biosFolder}:biosFolder.listFiles(f->f.isFile()&&f.length()==512*1024);
        if(files==null||files.length==0)throw new IOException("A 512 KiB PlayStation BIOS is required");
        Arrays.sort(files,Comparator.comparing(File::getName));
        String selected=readConfig().get("bios.override_file");if(selected!=null&&selected.isBlank())selected=null;if(selected==null)selected=biosPin;
        File chosen=selected==null?files[0]:new File(selected);
        if(!chosen.isFile())chosen=new File(biosFolder,selected==null?files[0].getName():selected);
        byte[] bytes=Files.readAllBytes(chosen.toPath());if(bytes.length!=512*1024)throw new IOException("Invalid PlayStation BIOS size");return bytes;
    }
    /** [cpu] overclock, percent of the PS1 CPU clock; anything unreadable runs at the real 100%. */
    static int overclockPercent(Map<String,String> options){
        try{return Math.max(Cpu.MIN_OVERCLOCK,Math.min(Cpu.MAX_OVERCLOCK,Integer.parseInt(options.getOrDefault("cpu.overclock","100").trim())));}catch(NumberFormatException error){return 100;}
    }
    private Map<String,String> readConfig()throws IOException{
        Map<String,String> values=new HashMap<>();String section="";
        if(!config.isFile())return values;
        for(String row:Files.readAllLines(config.toPath(),StandardCharsets.UTF_8)){
            String line=row.trim();if(line.startsWith("#")||line.isEmpty())continue;
            if(line.startsWith("[")&&line.endsWith("]")){section=line.substring(1,line.length()-1);continue;}
            int split=line.indexOf('=');if(split<0)continue;String value=line.substring(split+1).trim();
            if(value.startsWith("\"")&&value.endsWith("\""))value=value.substring(1,value.length()-1);
            values.put(section+"."+line.substring(0,split).trim(),value);
        }return values;
    }
    private ParcelFileDescriptor descriptor(String path)throws IOException{
        Uri uri=Uri.parse(path);ParcelFileDescriptor fd=uri.getScheme()!=null&&uri.getScheme().equals("content")?context.getContentResolver().openFileDescriptor(uri,"r"):ParcelFileDescriptor.open(new File(uri.getScheme()!=null&&uri.getScheme().equals("file")?uri.getPath():path),ParcelFileDescriptor.MODE_READ_ONLY);
        if(fd==null)throw new IOException("Cannot open game image");return fd;
    }
    private ByteSource source(String path,int discIndex)throws IOException{
        try(ParcelFileDescriptor fd=descriptor(path)){
            // Recognize CHD by its header, including content URIs with no extension.
            try(FileSource probe=new FileSource(new ParcelFileDescriptor.AutoCloseInputStream(ParcelFileDescriptor.dup(fd.getFileDescriptor())),journal)){
                byte[] magic=probe.read(0,8);
                if(PbpDisc.hasMagic(magic))return new PbpDisc(new FileSource(new ParcelFileDescriptor.AutoCloseInputStream(ParcelFileDescriptor.dup(fd.getFileDescriptor())),journal),discIndex);
                if(discIndex!=0)throw new IOException("Disc image has no embedded discs");
                if(new String(magic,StandardCharsets.US_ASCII).equals("MComprHD"))return new ChdSource(fd,journal);
            }
            return new FileSource(new ParcelFileDescriptor.AutoCloseInputStream(ParcelFileDescriptor.dup(fd.getFileDescriptor())),journal);
        }
    }
    private Media openMedia(String path)throws IOException{return openMedia(path,0,true);}
    private Media openMedia(String path,int discIndex,boolean boot)throws IOException{
        Media media=openMediaImage(path,discIndex,boot);
        try{attachSubchannel(media,path);}catch(IOException e){journal.error("cd.sbi",e);notice.accept("Ignoring SBI file: "+e.getMessage());}
        return media;
    }
    // LibCrypt PAL discs need the SBI that the game library stages beside the image (same name, .sbi).
    private void attachSubchannel(Media media,String path)throws IOException{
        if(media.disc==null)return;byte[] registered=discSubchannels.get(subchannelKey(path,media.discIndex()));
        if(registered!=null){Map<Integer,byte[]> entries=SubchannelPatch.parse(registered);media.disc.subchannel(entries);journal.event(EngineLog.INFO,"cd.sbi.loaded",Map.of("file","registered","entries",entries.size()));return;}
        Uri uri=Uri.parse(path);if(uri.getScheme()!=null&&!uri.getScheme().equals("file"))return;
        File image=new File(uri.getScheme()==null?path:uri.getPath()),parent=image.getParentFile();if(parent==null)return;
        String name=image.getName(),stem=name.lastIndexOf('.')>0?name.substring(0,name.lastIndexOf('.')):name;
        File[] matches=null;
        if(media.source instanceof PbpDisc pbp){
            String indexed=stem+"_"+(pbp.discIndex()+1)+".sbi";
            matches=parent.listFiles((dir,candidate)->candidate.equalsIgnoreCase(indexed));
        }
        if((matches==null||matches.length==0)&&media.discIndex()==0)
            matches=parent.listFiles((dir,candidate)->candidate.equalsIgnoreCase(stem+".sbi"));
        if(matches==null||matches.length!=1)return;
        if(matches[0].length()>1024*1024)throw new IOException("SBI file is too large");
        Map<Integer,byte[]> entries=SubchannelPatch.parse(Files.readAllBytes(matches[0].toPath()));
        media.disc.subchannel(entries);journal.event(EngineLog.INFO,"cd.sbi.loaded",Map.of("file",matches[0].getName(),"entries",entries.size()));
    }
    private Media openMediaImage(String path,int discIndex,boolean boot)throws IOException{
        Uri uri=Uri.parse(path);String filePath=uri.getScheme()==null?path:uri.getPath();
        if(CueDisc.isCueName(filePath)){
            if(discIndex!=0)throw new IOException("Disc image has no embedded discs");
            if(uri.getScheme()!=null&&!uri.getScheme().equals("file"))throw new IOException("Launch the CUE through the game library so its BIN files can be prepared together");
            File cueFile=new File(filePath).getCanonicalFile(),parent=cueFile.getParentFile();
            if(cueFile.length()>1024*1024)throw new IOException("CUE text exceeds 1 MiB");
            CueDisc cue=new CueDisc(new String(Files.readAllBytes(cueFile.toPath()),StandardCharsets.UTF_8),name->{
                File track=new File(parent,CueDisc.relativeName(name)).getCanonicalFile();
                if(!track.toPath().startsWith(parent.toPath()))throw new IOException("CUE track is outside its folder");
                return new FileSource(new FileInputStream(track),journal);
            });
            try{Media result=new Media(cue,boot);journal.event(EngineLog.INFO,"cd.cue.mounted",Map.of("tracks",cue.lastTrack(),"sectors",cue.sectorCount()));return result;}
            catch(Exception e){try{cue.close();}catch(IOException closing){e.addSuppressed(closing);}throw e;}
        }
        ByteSource source=source(path,discIndex);
        try{
            Media result=new Media(source,boot);
            if(source instanceof PbpDisc pbp)journal.event(EngineLog.INFO,"cd.pbp.mounted",Map.of("tracks",pbp.lastTrack(),"sectors",pbp.sectorCount(),"discs",pbp.discCount(),"disc_index",pbp.discIndex()));
            if(boot)journal.event(EngineLog.INFO,"media.boot",Map.of("kind",result.disc==null?"psx_exe":"disc_image","boot_path",result.disc==null?"":result.disc.bootPath,"header",ExeLoader.headerSummary(result.executable)));
            return result;
        }catch(Exception e){try{source.close();}catch(IOException closing){e.addSuppressed(closing);}throw e;}
    }
    // ---- RetroAchievements: hash each started machine's disc and feed guest frames to rc_client ----
    private final Map<String,String> achievementHashes=new java.util.concurrent.ConcurrentHashMap<>();
    private volatile boolean achievements;
    private void achievementMachine(Media mounted,boolean restored){
        achievements=Achievements.available();if(!achievements)return;
        String hash="";
        if(mounted!=null&&mounted.disc!=null){
            String key=discPath+"#"+mounted.discIndex();hash=achievementHashes.get(key);
            if(hash==null){long started=System.nanoTime();hash=Achievements.hash(mounted.disc);achievementHashes.put(key,hash);
                journal.event(EngineLog.INFO,"achievements.hash",Map.of("found",!hash.isEmpty(),"millis",(System.nanoTime()-started)/1_000_000));}
        }
        Achievements.machine(hash,restored);
    }
    /** RetroAchievements hash of a disc image without booting it (library progress). Reads the disc: call off the UI thread. */
    public String achievementHash(String path){
        if(!Achievements.available()||path==null||path.isEmpty())return "";
        try(Media mounted=openMediaImage(path,0,false)){return mounted.disc==null?"":Achievements.hash(mounted.disc);}
        catch(Exception e){return "";}
    }
    /** Blocking, as ArmSX1's existing runVMThread contract requires. */
    public boolean run(String path){return run(path, () -> true);}
    /** The host's session cancellation and this active/stop transition share this monitor. */
    public boolean run(String path,java.util.function.BooleanSupplier allowed){
        synchronized(this){if(!allowed.getAsBoolean()||active||root==null)return false;active=true;stop=false;paused=false;sessionReady=false;frames=nonzero=guestClocks=0;gamePath=configuredGame.isEmpty()?path:configuredGame;stateId="";lastGameId=MigrationBackup.digest(gamePath.getBytes(StandardCharsets.UTF_8));configuredGame="";bootPath=discPath=path;lastError="";lastFailureCpuContext="";lastPc=0;lastAudio=lastCore="Not started";lastCpuTiming=lastGpuTiming=Map.of();fps=0;}
        boolean booted=false;Restore restore=null;int priority=boostThread();startupTiming.reset();performance.reset();hostSampleTime=hostSampleCpu=hostThermalSample=0;hostThermalStatus=-1;hostCpuPercent=hostRssMb=hostAvailableMb=-1;timeline.start(System.nanoTime());event("launch");
        try{
            options=readConfig();if(options.containsKey("video.texture_dump")||options.containsKey("video.texture_replacements")||options.containsKey("video.texture_dir"))textureOptions=null;configureLogging(options);deepTrace=DeepTrace.openIfRequested(journal.directory());if(deepTrace!=null)journal.event(EngineLog.INFO,"deeptrace.enabled",Map.of("directory",journal.directory().getAbsolutePath(),"interval_fields",DeepTrace.INTERVAL));journal.startSession(MigrationBackup.digest(path.getBytes(StandardCharsets.UTF_8)));capturedGraphicsClocks=-1;lastGraphicsCapture=Map.of("status","recording when logging is enabled; pause at the problem to capture");try{Files.deleteIfExists(new File(journal.directory(),GpuReplay.FILE_NAME).toPath());}catch(IOException error){journal.error("gpu.replay.reset",error);}bios=readBios();configureCheats();Achievements.sessionBegin();
            do{
                restart=null;performance.reset();
                int scale=Math.max(1,Math.min(5,Integer.parseInt(options.getOrDefault("video.internal_scale","1"))));
                RendererSelection selected=RendererSelection.from(options);int mode=selected.presentation();
                // Keep one graphics API attached to a retained Android Surface. Software
                // still rasterizes on the CPU; its finished pixels use the texture presenter.
                try(Gpu graphics=mode==0&&scale==1&&!selected.hardware()?new Gpu(true,false):new Gpu(true,mode,scale,selected.hardware())){
                    gpu=graphics;capturedGraphicsClocks=-1;displayGpu=graphics;gpu.setJournal(journal);gpu.setSoftwareFrameSink(this::draw);ShaderChain.backend(mode);updateDisplay();updatePresentation();clearSurface();gpu.prepareShaders();configurePads();bus=new Bus(gpu,pads[0]);bus.dma.setJournal(journal);connectPads();bus.loadBios(bios);
                    try(CardStorage cards=new CardStorage(new File(root,"cards"),bus,this::cardEvent,CardStorage.DEFAULT_QUIET_MILLIS)){
                        String mounted=restore==null?discPath:restore.disc();
                        media=mounted.isEmpty()?null:openMedia(mounted,restore==null?0:restore.discIndex(),restore==null||restore.state()==null);
                        prepareStateIdentity();gpu.fixStaleTopLines(GameFixes.staleTopLines(BackendStateStore.serial(stateId)));mediaTextures();if(media!=null&&media.disc!=null)bus.cdrom.insert(media.disc);
                        try{
                            cpu=new Cpu(bus);cpu.reset();guestAudioTracing=false;updateGuestAudioTracing();
                            if(restore!=null&&restore.state()!=null)SaveState.restore(restore.state(),cpu,bus,gpu,restore.identity());
                            else if(media!=null&&(media.disc==null||media.disc.region()==' '&&Boolean.parseBoolean(options.getOrDefault("cpu.fast_boot","false")))){cpu=BiosBoot.initialize(bios,bus,()->stop);bus.cdrom.prepareBootHandoff();ExeLoader.loadInto(media.executable,bus,cpu);}
                            else if(media!=null&&Boolean.parseBoolean(options.getOrDefault("cpu.fast_boot","false")))cpu=BiosBoot.discBoot(bios,bus,()->stop);
                            cpu.gte.setWidescreen(widescreenEnabled(),projectionAspect);
                            String cpuMode=options.getOrDefault("cpu.execution_mode","cached");
                            if(!cpuMode.equals("interpreter"))cpu.enableNative(!cpuMode.equals("cached_interpreter"),true,true);cpu.setOverclock(overclockPercent(options));
                            try(AudioOutput output=new AudioOutput(true,Boolean.parseBoolean(options.getOrDefault("diagnostics.audio_capture","false")),context)){
                                audio=output;output.setJournal(journal);updateAudio();output.setPaused(blocked());bus.spu.setAudioSink((pcm,count)->{int audible=0;for(int i=0;i<count;i++)if(pcm[i]!=0)audible++;nonzero+=audible;output.samples(pcm,count);});
                                renderer="PSX Lab / "+gpu.renderer();booted=true;
                                timeline.incident(System.nanoTime(),"CPU execution mode: "+cpu.executionMode());
                                timeline.incident(System.nanoTime(),"start: "+renderer+", scale "+scale+", "+output.deviceDiagnostic()+", GPU "+(gpu.hardwareDescription().isEmpty()?"none (software renderer)":gpu.hardwareDescription())+", ADPF "+(adpf?"on":"off")+", VM thread priority "+threadPriority()+", "+Runtime.getRuntime().availableProcessors()+" cores"+", disc "+discLayout(media));
                                if(restore!=null){discPath=restore.disc();restore.ready().complete(true);}pauseCallback.accept(paused);event("ready");
                                achievementMachine(media,restore!=null&&restore.state()!=null);
                                // A save-state load restarts this machine; announce settings once per launch, cheats every start.
                                if(!sessionReady)announceSettings();sessionReady=true;if(cheats.armedCount()>0)announceCheats();
                                history=null;rewound=false;
                                try{loop(output);}catch(Exception failure){lastFailureCpuContext=cpu.diagnostic();journal.event(EngineLog.FATAL,"runtime.cpu_context",Map.of("cpu",lastFailureCpuContext,"exception",failure.toString(),"guest_clocks",cpu.instructions));throw failure;}finally{history=null;motors.stop(rumble);try{lastAudio=output.diagnostic();}catch(IllegalStateException ignored){}saveGraphicsCapture("stop");}
                            }finally{audio=null;bus.cdrom.setTraceSink(null);bus.spu.setTraceSink(null);guestAudioTracing=false;bus.spu.setAudioSink(null);cpu.closeNative();}
                        }finally{if(media!=null){media.close();media=null;}if(pendingMedia!=null){pendingMedia.close();pendingMedia=null;}}
                    }finally{clearSurface();}
                }finally{displayGpu=null;gpu=null;bus=null;cpu=null;}
                // Retain only a staged disc needed by the next machine, after the old
                // CD readers have closed. Repeated loads must not accumulate game copies.
                String keep=restart==null?"":restart.disc();
                for(Iterator<PreparedMedia> it=restoredMedia.iterator();it.hasNext();){PreparedMedia prepared=it.next();if(!prepared.path().equals(keep)){discSources.remove(prepared.path());try{prepared.close();}finally{it.remove();}}}
                restore=restart;
            }while(!stop&&restore!=null);
        }catch(Exception e){booted=false;error(e);if(restore!=null)restore.ready().complete(false);if(restart!=null)restart.ready().complete(false);}
        finally{DeepTrace endingTrace=deepTrace;deepTrace=null;if(endingTrace!=null)endingTrace.close();restoreThread(priority);performance.reset();resetButtons();fps=0;renderer="Stopped";sessionReady=false;synchronized(this){active=false;}Runnable job;while((job=commands.poll())!=null)job.run();event("stopped");Achievements.sessionEnd();achievementHashes.clear();writeReport();cheats.arm(false,null);for(PreparedMedia prepared:restoredMedia)try{prepared.close();}catch(Exception e){error(e);}restoredMedia.clear();discSources.clear();clearSessionOverrides();gamePath=discPath=bootPath="";serial="";}
        return booted;
    }
    /** The host reuses its VM thread: raise it to the GPU worker's and DSP's level for the session only. */
    private static int boostThread(){try{int old=android.os.Process.getThreadPriority(android.os.Process.myTid());android.os.Process.setThreadPriority(Math.min(old,android.os.Process.THREAD_PRIORITY_DISPLAY));return old;}catch(RuntimeException e){return Integer.MIN_VALUE;}}
    private static void restoreThread(int old){if(old!=Integer.MIN_VALUE)try{android.os.Process.setThreadPriority(old);}catch(RuntimeException ignored){}}
    public void setAdpf(boolean value){adpf=value;}
    /** Disc format and track layout, so a report shows missing CD-audio tracks (a single data track). */
    private static String discLayout(Media value){
        if(value==null||value.disc==null)return "none (executable)";
        IsoDisc disc=value.disc;StringBuilder out=new StringBuilder();
        try{
            // CUE media owns a CueDisc instead of a ByteSource. Diagnostics must
            // describe either owner without preventing startup or a disc change.
            out.append(value.cue!=null?"CUE/BIN":value.source!=null?value.source.getClass().getSimpleName():"disc image");
            int tracks=disc.lastTrack(),audio=0;out.append(", ").append(tracks).append(" track(s), ").append(disc.sectorCount()).append(" sectors");
            for(int track=1;track<=tracks;track++){int start=disc.trackStart(track);boolean sound=disc.audioTrack(start);if(sound)audio++;if(track<=16)out.append(track==1?": ":", ").append(track).append(sound?" audio @":" data @").append(start);}
            if(tracks>16)out.append(", ...");
            out.append("; ").append(audio).append(" audio track(s)");
        }catch(RuntimeException e){out.append(", track list unavailable: ").append(e.getMessage());}
        return out.toString();
    }
    /** GPU execution time per stage over a row, as GPU milliseconds per second (1000 = the GPU never idle). */
    private static String gpuSummary(long[] before,long[] now,long span){
        if(now==null)return "gpu: software renderer";
        if(now[0]==0)return "gpu: timer queries unavailable on this GPU";
        if(now[0]!=1)return "gpu: timing disabled (logging off)";
        if(before==null||span<=0)return "gpu: starting";
        double perSecond=1e9/span/1e6;String[] names={"draw","resolve","output","transfer","upload"};StringBuilder out=new StringBuilder("gpu ms/s");long total=0;
        for(int i=0;i<5;i++){long d=now[1+i]-before[1+i];total+=d;out.append(String.format(Locale.ROOT," %s %.0f",names[i],d*perSecond));}
        out.append(String.format(Locale.ROOT," = %.0f, draw spans %.0f/s",total*perSecond,(now[6]-before[6])*1e9/span));
        if(now.length>=17&&before.length>=17)out.append(String.format(Locale.ROOT,", draws/s native %.0f HD %.0f",(now[15]-before[15])*1e9/span,(now[16]-before[16])*1e9/span));
        if(now.length>=21&&before.length>=21)out.append(String.format(Locale.ROOT,", HD batch ends/s texture %.0f transfer %.0f full %.0f other %.0f",(now[17]-before[17])*1e9/span,(now[18]-before[18])*1e9/span,(now[19]-before[19])*1e9/span,(now[20]-before[20])*1e9/span));
        long skipped=now[11]-before[11],lost=now[12]-before[12],waits=now[14]-before[14];
        if(skipped>0||lost>0)out.append(String.format(Locale.ROOT," (untimed spans %d, discarded %d)",skipped,lost));
        out.append(String.format(Locale.ROOT,", frame limit waited %d ms over %d frames",(now[13]-before[13])/1_000_000,waits));
        return out.toString();
    }
    /** Top registers from Cpu.registerDeltas, e.g. "1F801044 Controller status r812 w0". */
    private static String registerSummary(long[] d){
        if(d.length==0)return "none";StringBuilder out=new StringBuilder();
        for(int at=0;at+3<d.length&&at<16;at+=4){if(out.length()>0)out.append(", ");out.append(String.format(Locale.ROOT,"%08X %s r%d w%d",(int)d[at],HardwareRegisterReport.name((int)d[at]),d[at+1],d[at+2]));}
        return out.toString();
    }
    private static long threadCpu(){try{return android.os.Debug.threadCpuTimeNanos();}catch(RuntimeException e){return 0;}}
    private static long gcCount(){try{String value=android.os.Debug.getRuntimeStat("art.gc.gc-count");return value==null?0:Long.parseLong(value);}catch(RuntimeException e){return 0;}}
    /** Monotonic counters for FrameCause. Native CPU statistics: {compiled, JIT instructions, interpreted, hits, links, invalidations, device calls, ...}. */
    private long[] causeCounters(long emulationCpu){
        long[] s=cpu.nativeStatistics(),c=new long[FrameCause.COUNT];Gpu g=gpu;
        c[FrameCause.EMULATION_CPU]=emulationCpu;c[FrameCause.COMPILED]=s[0];c[FrameCause.JIT]=s[1];c[FrameCause.INTERPRETED]=s[2];c[FrameCause.INVALIDATED]=s[5];c[FrameCause.DEVICE_CALLS]=s[6];
        c[FrameCause.PRIMITIVES]=g.primitives;c[FrameCause.CD_SECTORS]=bus.cdrom.sectorsRead;c[FrameCause.FMV_BLOCKS]=bus.mdec.decodedBlocks;
        c[FrameCause.GPU_QUEUE_FULL]=g.queueFullNanos;c[FrameCause.GPU_DRAW]=g.drawNanos;c[FrameCause.DISPLAY_WAIT]=g.displayWaitNanos;c[FrameCause.DISPLAY_CONVERT]=g.displayConvertNanos;
        c[FrameCause.DISPLAY_PRESENT]=g.displayPresentNanos;c[FrameCause.DISPLAY_PRESENT_CPU]=g.displayPresentCpuNanos;c[FrameCause.DISPLAYS]=g.displays;c[FrameCause.GC]=gcCount();c[FrameCause.READBACK_WAIT]=g.readbackWaitNanos;c[FrameCause.READBACKS]=g.readbackSyncs;
        return c;
    }
    /** Which core the VM thread last ran on and that core's clock against its maximum: shows throttling and small-core placement. */
    private static String coreReport(){
        try{
            String stat=new String(Files.readAllBytes(Paths.get("/proc/self/task/"+android.os.Process.myTid()+"/stat")),StandardCharsets.US_ASCII);
            int core=Integer.parseInt(stat.substring(stat.lastIndexOf(')')+2).trim().split(" ")[36]); // Field 39, counted from field 3.
            String folder="/sys/devices/system/cpu/cpu"+core+"/cpufreq/";
            try{
                long current=Long.parseLong(new String(Files.readAllBytes(Paths.get(folder+"scaling_cur_freq")),StandardCharsets.US_ASCII).trim()),maximum=Long.parseLong(new String(Files.readAllBytes(Paths.get(folder+"cpuinfo_max_freq")),StandardCharsets.US_ASCII).trim());
                return String.format(Locale.ROOT,", ran on core %d at %.2f of %.2f GHz",core,current/1e6,maximum/1e6);
            }catch(IOException|RuntimeException e){return ", ran on core "+core;}
        }catch(IOException|RuntimeException e){return "";}
    }
    private static int threadPriority(){try{return android.os.Process.getThreadPriority(android.os.Process.myTid());}catch(RuntimeException e){return 0;}}
    private boolean blocked(){Surface target=surface;return paused||audioSuspended||presentationSuspended||target==null||!target.isValid();}
    private void loop(AudioOutput output)throws Exception{try(FrameHints hints=new FrameHints(context)){loop(output,hints);}}
    private void loop(AudioOutput output,FrameHints hints)throws Exception{
        FastForwardPacer fastPacer=new FastForwardPacer();FrameSkip frameSkip=new FrameSkip();RunAhead runner=null;boolean cannotRunAhead=false;
        FrameRateMeter frameRate=new FrameRateMeter();AudioAwareFramePacer pacer=new AudioAwareFramePacer(cpu.instructions,System.nanoTime(),output.targetFrames());int audioTarget=output.targetFrames();long last=gpu.vblanks,measured=System.nanoTime();boolean wasBlocked=false,wasFast=false;float wasNormal=1;EngineLog.Frame diagnosticFrame=null;long perfCpu=0,perfEpoch=0;
        // Frame work excludes pacing sleeps and blocked waits; the GPU worker joins once it has started.
        long workStarted=System.nanoTime();int[] hintThreads=null;
        // Report timeline: each frame's emulation time, plus per-row baselines for the counters below.
        long frameEmulation=0,rowBuffered=Long.MAX_VALUE,rowRefills=output.recoveries,rowDsp=output.dspCpuNanos(),rowSectors=bus.cdrom.sectorsRead,rowMdec=bus.mdec.decodedBlocks,rowCdCommands=bus.cdrom.commands,rowCdData=bus.cdrom.dataSectors,rowCdLost=bus.cdrom.lostSectors,rowCdOver=bus.cdrom.overwrittenReads,rowXa=bus.cdrom.xaSectors,rowCdda=bus.cdrom.cddaSectors,rowReadSyncs=gpu.readbackSyncs,rowReadSkips=gpu.readbackSkips,rowReadWait=gpu.readbackWaitNanos,seenRefills=rowRefills;
        int rowUnderruns=output.underruns(),seenUnderruns=rowUnderruns,seenThermal=hostThermalStatus,rowSkipped=0;
        // Late frames are explained against this session's normal frames; see FrameCause.
        FrameCause cause=new FrameCause();long[] causeBase=causeCounters(0);
        // Where code runs and which registers it touches, per row: a stuck game shows one small loop.
        long measuredRow=System.nanoTime();
        PcSampler pcSamples=new PcSampler();int loopRows=0,movieStallRows=0;cpu.registerDeltas();long[] rowGpu=gpu.gpuStageTimes();long frameEmulationCpu=0,lastFrameAt=0,rowDisplays=gpu.displays;
        while(!stop&&restart==null){
            Runnable job;while((job=commands.poll())!=null)job.run();if(stop||restart!=null)break;
            updateGuestAudioTracing();
            if(blocked()){
                if(!wasBlocked)motors.stop(rumble);
                if(!wasBlocked)saveGraphicsCapture("pause");
                if(!wasBlocked&&surface!=null&&surface.isValid()&&gpu.presentationNeedsRestore()){Surface target=surface;gpu.restorePresentation(target,outputSettings().smooth(),frame->{if(frame!=null)draw(target,frame);});}
                output.setPaused(true);fastPacer.reset();wasBlocked=true;fps=0;diagnosticFrame=null;journal.leaveFrame();synchronized(gate){gate.wait(10);}continue;
            }
            if(rewindHeld&&history!=null&&pendingMedia==null){
                // Twice the speed of play; the paused branch below puts the clocks and the sound right again on release.
                if(!wasBlocked)motors.stop(rumble);
                output.setPaused(true);fastPacer.reset();wasBlocked=true;diagnosticFrame=null;journal.leaveFrame();stepBack();
                synchronized(gate){gate.wait(Math.max(16,500/Math.max(1,Math.min(8,rewindOptions()[2]))));}continue;
            }
            if(rewound){rewound=false;last=gpu.vblanks;causeBase=causeCounters(0);frameEmulation=frameEmulationCpu=0;achievementMachine(media,true);}
            if(wasBlocked){workStarted=System.nanoTime();timeline.resume(workStarted);lastFrameAt=0;performance.reset();perfCpu=perfEpoch=0;output.setPaused(muteFast());pacer=new AudioAwareFramePacer(cpu.instructions,System.nanoTime(),output.targetFrames());measured=System.nanoTime();frameRate.reset();wasBlocked=false;}
            if(fast!=wasFast){timeline.incident(System.nanoTime(),"fast-forward "+(fast?"on, speed "+(fastSpeed()==0?"unlimited":fastSpeed()+"x")+(muteFast()?", muted":""):"off"));bus.spu.flushAudio();bus.spu.setAudioSink(muteFast()?null:(pcm,count)->{int audible=0;for(int i=0;i<count;i++)if(pcm[i]!=0)audible++;nonzero+=audible;output.samples(pcm,count);});updateAudio();output.setPaused(muteFast());pacer=new AudioAwareFramePacer(cpu.instructions,System.nanoTime(),output.targetFrames());wasFast=fast;frameRate.reset();}
            if(pendingMedia!=null&&cpu.instructions>=insertAt){
                Media previous=media;media=pendingMedia;pendingMedia=null;
                bus.cdrom.insertReplacement(media.disc);RewindBuffer old=history;if(old!=null)old.clear();
                if(previous!=null)try{previous.close();}catch(IOException e){journal.error("cd.close_previous",e);}
                mediaTextures();
                timeline.incident(System.nanoTime(),"disc changed: "+discLayout(media));
            }
            long ticket=performance.ticket();
            if(ticket!=perfEpoch){perfCpu=0;perfEpoch=ticket;}
            gpu.performanceEnabled=ticket!=0;bus.dma.performanceEnabled=ticket!=0;
            long perfStarted=ticket!=0?System.nanoTime():0;
            cpu.configureProfiling(journal.enabled());
            if(diagnosticFrame==null)diagnosticFrame=journal.frame(cpu.instructions,cpu.pc);
            long emulationStarted=System.nanoTime(),emulationCpu=threadCpu();try(EngineLog.Span span=journal.begin("cpu.runToFrame",EngineLog.TRACE)){cpu.runToFrame(100000);}DeepTrace activeTrace=deepTrace;if(activeTrace!=null)activeTrace.onVm(bus.gpu.vblanks,cpu,bus,pads[0].get().pressed());frameEmulation+=System.nanoTime()-emulationStarted;frameEmulationCpu+=threadCpu()-emulationCpu;pcSamples.add(cpu.pc);guestClocks=cpu.instructions;lastPc=cpu.pc;if(perfStarted!=0)perfCpu+=System.nanoTime()-perfStarted;
            if(gpu.vblanks==last)continue;last=gpu.vblanks;recordHistory();int[] beam=gpu.beamWindow();for(PadState pad:pads)pad.tickPointer(beam);motors.update(pads,System.nanoTime(),rumble);if(achievements)Achievements.frame(bus.achievementMemory(),bus.ram,bus.scratchpadView(),cheats.armedCount()>0);cheats.apply(bus);if(diagnosticFrame!=null)diagnosticFrame.cpuDone(cpu.instructions,cpu.pc);
            long flushStarted=ticket!=0?System.nanoTime():0;
            long devicesStarted=System.nanoTime(),devicesCpu=threadCpu();try(EngineLog.Span span=journal.begin("cpu.flush_devices",EngineLog.DEBUG)){bus.flushClocks();bus.spu.flushAudio();}frameEmulation+=System.nanoTime()-devicesStarted;frameEmulationCpu+=threadCpu()-devicesCpu;
            if(flushStarted!=0)perfCpu+=System.nanoTime()-flushStarted;
            long paceStarted=diagnosticFrame==null&&ticket==0?0:System.nanoTime(),buffered=output.bufferedFrames();
            float normal=normalSpeed();
            if(normal!=wasNormal){if(normal==1)pacer=new AudioAwareFramePacer(cpu.instructions,System.nanoTime(),output.targetFrames());updateAudio();wasNormal=normal;frameRate.reset();}
            if(output.targetFrames()!=audioTarget){audioTarget=output.targetFrames();pacer=new AudioAwareFramePacer(cpu.instructions,System.nanoTime(),audioTarget);}
            boolean accelerating=fast||normal!=1;if(!accelerating)fastPacer.reset();
            float pacedSpeed=fast?fastSpeed():normal;
            long frameWork=System.nanoTime()-workStarted;rowBuffered=Math.min(rowBuffered,buffered);
            if(adpf){int worker=gpu.workerTid;if(hintThreads==null||hintThreads.length==1&&worker>0)hintThreads=worker>0?new int[]{android.os.Process.myTid(),worker}:new int[]{android.os.Process.myTid()};hints.report(hintThreads,(long)(1e9/Math.max(1,nominalFps)),frameWork);}else hints.close();
            long wait=accelerating?fastPacer.waitNanos(cpu.instructions,System.nanoTime(),pacedSpeed):pacer.waitNanos(cpu.instructions,System.nanoTime(),buffered);if(wait>0)TimeUnit.NANOSECONDS.sleep(wait);
            workStarted=System.nanoTime();
            float paced=accelerating?pacedSpeed:1;
            long[] counters=causeCounters(frameEmulationCpu),frameDelta=FrameCause.delta(counters,causeBase);causeBase=counters;
            String late=timeline.frame(workStarted,paced<=0?0:(long)(1e9/Math.max(1,nominalFps)/paced),frameEmulation,frameWork,Math.max(0,wait));
            if(late!=null)timeline.incident(workStarted,late+", audio buffered "+buffered*1000/44100+" ms"+(accelerating?", fast-forward":"")+", pc "+String.format(Locale.ROOT,"%08X",cpu.pc)+", thermal "+hostThermalStatus+coreReport()+"; "+cause.explain(lastFrameAt==0?0:workStarted-lastFrameAt,frameEmulation,frameWork,Math.max(0,wait),frameDelta));
            else cause.add(frameDelta);
            lastFrameAt=workStarted;frameEmulation=frameEmulationCpu=0;
            long[] slowPresent=gpu.takeSlowPresent(SessionTimeline.STALL_NANOS);if(slowPresent!=null)timeline.incident(System.nanoTime(),FrameCause.slowPresent(slowPresent));
            String slowRead=gpu.takeSlowReadback();if(slowRead!=null)timeline.incident(System.nanoTime(),slowRead);
            if(diagnosticFrame!=null)diagnosticFrame.pacing(wait,System.nanoTime()-paceStarted,buffered);
            long measuredIdle=ticket==0?0:System.nanoTime()-paceStarted,measuredCpu=perfCpu;perfCpu=0;
            int voices=0;if(ticket!=0)for(int voice=0;voice<24;voice++)if((bus.spu.read(0x1f801c0c+voice*16)&0x7fff)!=0)voices++;
            final int activeVoices=voices;
            final long clocks=cpu.instructions,triangles=gpu.performanceTriangles,rectangles=gpu.performanceRectangles,lines=gpu.performanceLines,mdec=bus.mdec.decodedBlocks,sectors=bus.cdrom.sectorsRead;
            final long[] dma=ticket==0?null:bus.dma.performanceWords.clone();
            Gpu graphics=gpu;
            EngineLog.Frame submitted=diagnosticFrame;diagnosticFrame=null;if(submitted!=null)submitted.queued();
            Surface target=surface;
            if(target!=null&&target.isValid()){
                boolean trace=traceStartup;long requested=trace?System.nanoTime():0,clock=cpu.instructions;
                boolean everyField=!accelerating&&gpu.requiresEveryFieldPresentation();
                // Asked every field so its count keeps step; black frames and in-betweens need every field shown.
                boolean wanted=accelerating||frameSkip.show(frameSkip(),frameWork,(long)(1e9/Math.max(1,nominalFps)));
                boolean presentFrame=everyField||wanted&&(accelerating?fastPacer.present(System.nanoTime(),displayRefreshHz):fastPacer.presentNormally());
                if(!presentFrame&&!accelerating)rowSkipped++;
                java.util.function.Consumer<Gpu.Frame> completedFrame=frame->{try{long drawing=ticket==0?0:System.nanoTime();if(frame!=null)draw(target,frame);long completed=System.nanoTime();
                    if(ticket!=0){Gpu.Performance p=graphics.performance();performance.completed(ticket,completed,measuredCpu,measuredIdle,p.presentNanos()+(frame==null?0:completed-drawing),new PerformanceStatistics.Sample(clocks,triangles,rectangles,lines,mdec,sectors,dma,activeVoices,p.width(),p.height(),p.scale()));}
                    frames++;float rate=frameRate.completed(completed);if(!Float.isNaN(rate)&&!stop&&!paused&&!audioSuspended&&!presentationSuspended&&surface==target)fps=rate;if(trace)startupTiming.record(clock,requested,completed);}finally{if(presentFrame&&!everyField)fastPacer.presentationComplete();}};
                // After the pacing wait, so the fields played ahead see the buttons as late as possible.
                int ahead=presentFrame&&!accelerating&&!cannotRunAhead?runahead():0;
                if(ahead>0&&runner==null){if(gpu.prepareHold())runner=new RunAhead();else{cannotRunAhead=true;ahead=0;timeline.incident(System.nanoTime(),"runahead off: the renderer could not keep a copy of video memory");}}
                if(ahead>0){runner.begin(cpu,bus,gpu,pads);for(int i=0;i<ahead&&!stop;i++){long shown=gpu.vblanks;while(gpu.vblanks==shown&&!stop)cpu.runToFrame(100000);cheats.apply(bus);}bus.flushClocks();}
                if(presentFrame)gpu.requestSurfaceFrame(target,outputSettings().smooth(),completedFrame,submitted);
                else gpu.completeFrameWithoutPresentation(completedFrame,submitted,accelerating?"fast_forward_skip":wanted?"display_backpressure":"frame_skip");
                if(ahead>0)runner.end(cpu,bus,gpu,pads);
            }
            journal.leaveFrame();
            long now=System.nanoTime();if(now-measured>=500000000L){boolean sampled=performance.enabled()||journal.enabled();if(sampled)sampleHostUsage(now);
                int underruns=output.underruns();long refills=output.recoveries;
                if(underruns>seenUnderruns||refills>seenRefills)timeline.incident(now,"audio"+(underruns>seenUnderruns?" underrun +"+(underruns-seenUnderruns):"")+(refills>seenRefills?" ran dry +"+(refills-seenRefills):"")+", buffered "+output.bufferedFrames()*1000/44100+" ms, fps "+String.format(Locale.ROOT,"%.1f",fps)+(fast?", fast-forward":""));
                seenUnderruns=underruns;seenRefills=refills;
                if(timeline.due(now)){
                    if(!sampled)sampleHostUsage(now);
                    if(hostThermalStatus!=seenThermal){timeline.incident(now,"thermal status "+seenThermal+" -> "+hostThermalStatus);seenThermal=hostThermalStatus;}
                    long dsp=output.dspCpuNanos(),cdSectors=bus.cdrom.sectorsRead,fmvBlocks=bus.mdec.decodedBlocks;
                    timeline.row(now,String.format(Locale.ROOT,"%s | display shown %d, skipped %d | audio min %d ms, underruns +%d, dry +%d, dsp %d%% | cpu %.0f%% thermal %d rss %.0f MB | vram reads waited +%d (%d ms), skipped +%d | cd commands +%d %s, sectors +%d, xa +%d, cdda +%d, fmv blocks +%d, data +%d, lost +%d, overwritten +%d",fast?"fast-forward":"normal",gpu.displays-rowDisplays,rowSkipped,rowBuffered==Long.MAX_VALUE?-1:rowBuffered*1000/44100,underruns-rowUnderruns,refills-rowRefills,(dsp-rowDsp)/(SessionTimeline.INTERVAL_NANOS/100),hostCpuPercent,hostThermalStatus,hostRssMb,gpu.readbackSyncs-rowReadSyncs,(gpu.readbackWaitNanos-rowReadWait)/1_000_000,gpu.readbackSkips-rowReadSkips,bus.cdrom.commands-rowCdCommands,bus.cdrom.recentCommands(),cdSectors-rowSectors,bus.cdrom.xaSectors-rowXa,bus.cdrom.cddaSectors-rowCdda,fmvBlocks-rowMdec,bus.cdrom.dataSectors-rowCdData,bus.cdrom.lostSectors-rowCdLost,bus.cdrom.overwrittenReads-rowCdOver));
                    String io=registerSummary(cpu.registerDeltas());long hot=pcSamples.hotWindow();
                    long[] gpuNow=gpu.gpuStageTimes();timeline.rowDetail("code "+pcSamples.top(3)+" | io "+io+" | "+gpuSummary(rowGpu,gpuNow,now-measuredRow));rowGpu=gpuNow;measuredRow=now;
                    if((int)hot>=85){if(++loopRows==2)timeline.incident(now,String.format(Locale.ROOT,"possible hang: game code has stayed in one small loop at %08X (%d%% of samples) for about 10 s; normal in a quiet menu, a hang if the screen is stuck; hardware used most: %s",(int)(hot>>>32),(int)hot,io));}else loopRows=0;
                    pcSamples.clear();
                    rowBuffered=Long.MAX_VALUE;rowDisplays=gpu.displays;rowSkipped=0;rowUnderruns=underruns;rowRefills=refills;rowDsp=dsp;rowSectors=cdSectors;long cdData=bus.cdrom.dataSectors-rowCdData,cdLost=bus.cdrom.lostSectors-rowCdLost,cdOver=bus.cdrom.overwrittenReads-rowCdOver;
                    if(cdLost>0||cdOver>0)timeline.incident(now,String.format(Locale.ROOT,"cd sectors lost +%d (last lba %d), read buffers overwritten +%d (last lba %d), mode %02X",cdLost,bus.cdrom.lastLostLba,cdOver,bus.cdrom.lastOverwriteLba,bus.cdrom.modeRegister()));
                    // A movie streams mostly data sectors with XA audio; no MDEC work for two rows means its picture is stuck.
                    if(cdData>=200&&bus.cdrom.xaSectors>rowXa&&fmvBlocks==rowMdec){if(++movieStallRows==2)timeline.incident(now,String.format(Locale.ROOT,"movie stalled: %d data sectors and XA audio streamed in 5 s but no video was decoded; lost +%d, overwritten +%d, mode %02X",cdData,cdLost,cdOver,bus.cdrom.modeRegister()));}else movieStallRows=0;
                    rowMdec=fmvBlocks;rowCdData=bus.cdrom.dataSectors;rowCdLost=bus.cdrom.lostSectors;rowCdOver=bus.cdrom.overwrittenReads;rowCdCommands=bus.cdrom.commands;rowXa=bus.cdrom.xaSectors;rowCdda=bus.cdrom.cddaSectors;rowReadSyncs=gpu.readbackSyncs;rowReadSkips=gpu.readbackSkips;rowReadWait=gpu.readbackWaitNanos;
                }nominalFps=videoRate(gpu.status());lastAudio=output.diagnostic();lastCore=cpu.executionDiagnostic()+"\n"+bus.cdrom.diagnostic()+"\n"+bus.dma.diagnostic()+"\n"+bus.mdec.diagnostic()+"\n"+bus.spu.diagnostic();renderer="PSX Lab / "+gpu.renderer();if(journal.enabled()){guestAudioSnapshot();lastCpuTiming=cpu.nativeTimings();lastGpuTiming=gpu.nativeTimings();journal.event(EngineLog.INFO,"engine.snapshot",Map.of("fps",fps,"thermal_status",hostThermalStatus,"audio",output.loggingSnapshot(),"audio_summary",lastAudio,"core",lastCore,"gpu",gpu.renderStatistics(),"native_cpu",lastCpuTiming,"native_gpu",lastGpuTiming,"memory",Map.of("process_rss_mb",hostRssMb,"system_available_mb",hostAvailableMb,"java_heap_used_bytes",Runtime.getRuntime().totalMemory()-Runtime.getRuntime().freeMemory(),"java_heap_limit_bytes",Runtime.getRuntime().maxMemory(),"native_heap_allocated_bytes",android.os.Debug.getNativeHeapAllocatedSize())));}measured=now;}
        }
    }
    private void clearSurface(){Surface target=surface;if(target==null||!target.isValid()||gpu==null)return;gpu.control(0x03000001);gpu.requestSurfaceFrame(target,false,frame->{if(frame!=null)draw(target,frame);});gpu.sync();}
    // Software output reuses one image and lets the GPU scale it; a new full-frame Bitmap per field
    // fed the garbage collector, and CPU filtering to a 1080p+ panel cost more than emulating the frame.
    private final Object canvasLock=new Object();
    private final Paint canvasPaint=new Paint(Paint.FILTER_BITMAP_FLAG);
    private final RectF canvasRect=new RectF();
    private Bitmap canvasBitmap;
    private boolean softwareCanvas;
    private void draw(Surface target,Gpu.Frame frame){
        if(surface!=target||!target.isValid())return;
        synchronized(canvasLock){
            int w=frame.width(),h=frame.height();
            if(canvasBitmap==null||canvasBitmap.getWidth()!=w||canvasBitmap.getHeight()!=h){if(canvasBitmap!=null)canvasBitmap.recycle();canvasBitmap=Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888);}
            canvasBitmap.setPixels(frame.pixels(),0,w,0,0,w,h);
            try{Canvas canvas=lockCanvas(target);try{canvas.drawColor(Color.BLACK);OutputOptions view=outputSettings();canvasPaint.setFilterBitmap(view.smooth());
                int turns=view.turns(),fullWidth=(turns&1)==0?canvas.getWidth():canvas.getHeight(),fullHeight=(turns&1)==0?canvas.getHeight():canvas.getWidth();
                if(turns!=0){canvas.translate(canvas.getWidth()/2f,canvas.getHeight()/2f);canvas.rotate(turns*90);canvas.translate(-fullWidth/2f,-fullHeight/2f);}
                float width=outputStretch?fullWidth:Math.min(fullWidth,fullHeight*outputAspect),height=outputStretch?fullHeight:width/outputAspect;if(outputInteger&&!outputStretch){int k=(int)Math.min(width/w,height/h);if(k>=1){width=w*k;height=h*k;}}float x=(fullWidth-width)/2,y=(fullHeight-height)/2;canvasRect.set(x,y,x+width,y+height);canvas.drawBitmap(canvasBitmap,null,canvasRect,canvasPaint);}finally{target.unlockCanvasAndPost(canvas);}}catch(IllegalArgumentException|IllegalStateException ignored){}
        }
    }
    /** A device whose hardware canvas fails once keeps the CPU canvas for the rest of the process. */
    private Canvas lockCanvas(Surface target){
        if(!softwareCanvas)try{return target.lockHardwareCanvas();}catch(IllegalArgumentException|IllegalStateException|UnsupportedOperationException e){softwareCanvas=true;}
        return target.lockCanvas(null);
    }
    public void surface(Surface value){surface=value;updatePresentation();if(value==null)resetButtons();event(value==null?"surface-lost":"surface-attached");wake();}
    public void pause(boolean value){paused=value;updatePresentation();if(value)resetButtons();AudioOutput out=audio;if(out!=null)out.setPaused(blocked()||muteFast());pauseCallback.accept(value);event(value?"pause":"resume");wake();}
    public void suspendAudio(boolean value){audioSuspended=value;updatePresentation();event("audio-suspended="+value);wake();}
    public void suspendPresentation(boolean value){presentationSuspended=value;updatePresentation();event("presentation-suspended="+value);wake();}
    public void stop(){stop=true;resetButtons();AudioOutput out=audio;if(out!=null)out.close();wake();}
    public void fastForward(boolean value){fast=value;updateAudio();updatePresentation();wake();}
    private void wake(){synchronized(gate){gate.notifyAll();}}
    private <T> T call(Callable<T> action,T failed){
        if(!active)return failed;CompletableFuture<T> result=new CompletableFuture<>();commands.add(()->{if(result.isCancelled())return;try{result.complete(!stop&&bus!=null?action.call():failed);}catch(Exception e){error(e);result.complete(failed);}});wake();
        try{return result.get(15,TimeUnit.SECONDS);}catch(Exception e){result.cancel(false);error(e);return failed;}
    }
    /** Read-only copy of the 2 MiB main RAM, taken on the emulation thread; empty with no game running. */
    public byte[] memorySnapshot(){return call(()->bus.snapshotRam(),new byte[0]);}
    public boolean save(int slot){return call(()->{if(pendingMedia!=null)throw new IOException("Wait for the disc tray to close before saving");File file=BackendStateStore.file(root,stateId.isEmpty()?gamePath:stateId,slot);String disc=discPath.equals(bootPath)?"":discSources.getOrDefault(discPath,discPath);if(disc.contains("/cache/saf-launch/"))throw new IOException("Cannot save a temporary disc without its original source");BackendStateStore.write(file,gamePath,disc,stateId,media==null?0:media.discIndex(),SaveState.capture(cpu,bus,gpu,gamePath));screenshotNow(file+".png");if(slot==-1){atomic(new File(root,"autosave-game.txt"),gamePath.getBytes(StandardCharsets.UTF_8));atomic(new File(root,"autosave-key.txt"),(stateId+"\n"+gamePath).getBytes(StandardCharsets.UTF_8));}event("save-slot="+slot);return true;},false);}
    public boolean load(int slot,boolean acknowledgeCards){
        if(!acknowledgeCards){notice.accept("Loading restores machine state using the current memory cards. Back up your cards first.");return false;}
        CompletableFuture<Boolean> ready=new CompletableFuture<>();
        if(!active)return false;
        PreparedMedia prepared=null;
        try{
            BackendStateStore.Stored stored=BackendStateStore.read(stateFile(slot));
            if(stored.identity().isEmpty()?!BackendStateStore.sameGame(stored.game(),gamePath,bootPath):!stored.identity().equals(stateId))throw new IOException("Save state belongs to a different game");
            String disc=stored.disc();
            // v1 states recorded the deleted SAF boot copy. Match only its generated URI hash.
            if(disc.isEmpty()||BackendStateStore.sameGame(disc,gamePath,bootPath))disc=bootPath;
            else if(mediaResolver!=null)prepared=mediaResolver.prepare(disc);
            String mounted=prepared==null?disc:prepared.path();PreparedMedia retained=prepared;
            boolean accepted=call(()->{SaveState.validate(stored.payload(),stored.game(),bios);try(Media checked=openMedia(mounted,stored.discIndex(),false)){}if(retained!=null){restoredMedia.add(retained);discSources.put(mounted,stored.disc());}restart=new Restore(stored.payload(),mounted,stored.discIndex(),stored.game(),ready);event("load-slot="+slot);return true;},false);
            if(!accepted){if(prepared!=null)prepared.close();return false;}
        }catch(Exception e){if(prepared!=null)try{prepared.close();}catch(Exception closing){e.addSuppressed(closing);}error(e);return false;}
        try{return ready.get(15,TimeUnit.SECONDS);}catch(Exception e){error(e);return false;}
    }
    public void reset(){call(()->{Media selected=selectedMedia();restart=new Restore(null,discPath,selected==null?0:selected.discIndex(),gamePath,new CompletableFuture<>());return true;},false);}
    /** Apply internal resolution and rasterizer changes to the running game. Both are fixed when a session's Gpu is
     *  created, so an in-game change used to wait for a restart. This snapshots the machine and goes round the same
     *  restart path a state load uses, with the settings read again; the state format skips those Gpu fields, so the
     *  restore keeps the new ones. The graphics API stays the one the session started with. Blocking, like load. */
    public boolean reloadVideo(){
        CompletableFuture<Boolean> ready=new CompletableFuture<>();
        boolean accepted=call(()->{if(pendingMedia!=null)throw new IOException("Wait for the disc tray to close before changing the resolution");
            byte[] state=SaveState.capture(cpu,bus,gpu,gamePath);Map<String,String> next=readConfig();String api=options.get("video.gpu_backend");
            if(api==null)next.remove("video.gpu_backend");else next.put("video.gpu_backend",api);options=next;
            restart=new Restore(state,discPath,media==null?0:media.discIndex(),gamePath,ready);event("reload-video");return true;},false);
        if(!accepted)return false;try{return ready.get(15,TimeUnit.SECONDS);}catch(Exception e){error(e);return false;}
    }
    private String stateIdentity(int slot){if(!gamePath.isEmpty()||slot!=-1||root==null)return gamePath;File index=new File(root,"autosave-game.txt");try{return index.length()<=65536?new String(Files.readAllBytes(index.toPath()),StandardCharsets.UTF_8):"";}catch(IOException e){return "";}}
    public File stateFile(int slot){
        String source=stateIdentity(slot),key=gamePath.isEmpty()?"":stateId;
        if(gamePath.isEmpty()&&slot==-1&&root!=null)try{
            File index=new File(root,"autosave-key.txt");if(index.length()<=66000){String text=new String(Files.readAllBytes(index.toPath()),StandardCharsets.UTF_8);int split=text.indexOf('\n');if(split>=0&&text.substring(split+1).equals(source)&&BackendStateStore.validIdentity(text.substring(0,split)))key=text.substring(0,split);}
        }catch(IOException ignored){}
        return BackendStateStore.find(root,key,source,bootPath,slot);
    }
    public String stateGame(int slot){try{return stateFile(slot).isFile()?stateIdentity(slot):"";}catch(IllegalArgumentException e){return "";}}
    public byte[] preview(int slot){try{return Files.readAllBytes(new File(stateFile(slot)+".png").toPath());}catch(IOException|IllegalArgumentException e){return new byte[0];}}
    public void screenshot(String path){Gpu.Frame frame=call(()->gpu.displayFrame(),null);if(frame!=null)try{writeScreenshot(path,frame);}catch(IOException e){error(e);}}
    private void screenshotNow(String path)throws IOException{writeScreenshot(path,gpu.displayFrame());}
    // Only framebuffer capture needs a guest boundary. PNG encoding and fsync
    // belong to the requesting host thread, so diagnosis does not starve audio.
    private void writeScreenshot(String path,Gpu.Frame frame)throws IOException{Bitmap image=Bitmap.createBitmap(frame.pixels(),frame.width(),frame.height(),Bitmap.Config.ARGB_8888);try(ByteArrayOutputStream bytes=new ByteArrayOutputStream()){if(!image.compress(Bitmap.CompressFormat.PNG,100,bytes))throw new IOException("Screenshot failed");atomic(new File(path),bytes.toByteArray());}finally{image.recycle();}}
    private Media selectedMedia(){return pendingMedia!=null?pendingMedia:media;}
    public String embeddedDiscs(long session,java.util.function.BooleanSupplier currentSession){
        return call(()->{
            if(!currentSession.getAsBoolean())return "!";
            Media selected=selectedMedia();
            if(selected==null||!(selected.source instanceof PbpDisc pbp)||pbp.discCount()<2)return "";
            StringBuilder list=new StringBuilder().append(session).append('\t').append(pbp.discIndex());
            for(int i=1;i<=pbp.discCount();i++)list.append("\nDisc ").append(i);
            return list.toString();
        },"!");
    }
    public boolean changeEmbeddedDisc(int index,java.util.function.BooleanSupplier currentSession){
        return call(()->{
            Media selected=selectedMedia();
            if(!currentSession.getAsBoolean()||selected==null||!(selected.source instanceof PbpDisc pbp)
                    ||pbp.discCount()<2||index<0||index>=pbp.discCount())return false;
            return queueDiscSwap(discPath,index);
        },false);
    }
    public boolean changeDisc(String path){return call(()->queueDiscSwap(path,0),false);}
    private boolean queueDiscSwap(String path,int index)throws IOException{
        Media next=openMedia(path,index,false);
        if(next.disc==null){next.close();throw new IOException("Disc replacement requires a CD image");}
        if(pendingMedia==null){
            bus.flushClocks();
            insertAt=cpu.instructions+bus.cdrom.ejectForSwap();
        }else try{pendingMedia.close();}catch(IOException e){journal.error("cd.close_pending",e);}
        pendingMedia=next;
        discPath=path;
        event("disc-change");
        return true;
    }
    /** Frontend code for the DualShock Analog button (NativeApp.setPadButton). */
    static final int ANALOG_BUTTON=200;
    public void button(int player,int key,int range,boolean down){if(player<0||player>=pads.length)return;if(key==ANALOG_BUTTON){if(down){pads[player].toggleAnalog();event("analog-button player="+player);}return;}if((key>=110&&key<=113)||(key>=120&&key<=123)){int stick=key>=120?1:0,offset=key%10;PadState.State s=pads[player].get();int x=stick==0?s.leftX():s.rightX(),y=stick==0?s.leftY():s.rightY();int v=down?Math.min(127,Math.max(0,range)*127/32767):0;if(offset==0||offset==2)y=128+(offset==0?-v:v);else x=128+(offset==3?-v:v);analog(player,stick,x,y);return;}int bit=buttonBit(key);if(bit<0)return;PadState p=pads[player];synchronized(p){PadState.State s=p.get();int mask=1<<bit;p.update(down?s.pressed()|mask:s.pressed()&~mask,s.rightX(),s.rightY(),s.leftX(),s.leftY());}}
    public static int buttonBit(int key){return switch(key){case 109->0;case 106->1;case 107->2;case 108->3;case 19->4;case 22->5;case 20->6;case 21->7;case 104->8;case 105->9;case 102->10;case 103->11;case 100->12;case 97->13;case 96->14;case 99->15;default->-1;};}
    public void analog(int player,int stick,int x,int y){if(player<0||player>=pads.length||stick<0||stick>1)return;PadState p=pads[player];synchronized(p){PadState.State s=p.get();p.update(s.pressed(),stick==1?x:s.rightX(),stick==1?y:s.rightY(),stick==0?x:s.leftX(),stick==0?y:s.leftY());}}
    /** Apply [input] settings before the pads are created: the DualShock otherwise always started in
     * digital mode, so sticks only worked in games that switch the pad to analog themselves. */
    private void configurePads(){
        boolean analog=Boolean.parseBoolean(options.getOrDefault("input.analog_mode_default","false"));
        for(PadState pad:pads)pad.startAnalog=analog;
        int[] types=controllerTypes;
        for(int i=0;i<2;i++)pads[i].controllerType=types!=null?types[i]:controllerType(options.getOrDefault("input.controller"+(i+1)+"_type","AnalogController"));
    }
    public static int controllerType(String name){return switch(name){case "DigitalController"->PadState.DIGITAL;case "AnalogJoystick"->PadState.JOYSTICK;case "None"->PadState.ABSENT;case "NeGcon"->PadState.NEGCON;case "NeGconRumble"->PadState.NEGCON_RUMBLE;case "NamcoGunCon"->PadState.GUNCON;case "PlayStationMouse"->PadState.MOUSE;default->PadState.DUALSHOCK;};}
    private volatile int[] controllerTypes;
    private volatile int multitaps=-1;
    /** The first two players' controllers (PadState types); a running game sees them at its next poll. A game that is not running yet reads its own settings when it starts. */
    public void controllerTypes(int first,int second){if(!active)return;controllerTypes=new int[]{first,second};pads[0].controllerType=first;pads[1].controllerType=second;}
    /** Bit 0: multitap in port 1, bit 1: in port 2. */
    public void multitaps(int ports){if(!active||multitaps==ports)return;multitaps=ports;commands.add(()->{if(bus!=null)connectPads();});wake();}
    private void connectPads(){
        int ports=multitaps;if(ports<0)ports=(Boolean.parseBoolean(options.getOrDefault("input.multitap","false"))?1:0)|(Boolean.parseBoolean(options.getOrDefault("input.multitap_port2","false"))?2:0);
        bus.sio0.connect(pads,(ports&1)!=0,(ports&2)!=0);
    }
    /** Where each light gun points on the window, as fractions {player,x,y,...}; empty when no gun is plugged in. */
    public float[] gunPoints(){
        int w=surfaceWidth,h=surfaceHeight;if(!active||w<=0||h<=0)return new float[0];
        float[] out=new float[0];int turns=outputSettings().turns();
        for(int i=0;i<2;i++)if(pads[i].controllerType==PadState.GUNCON){
            float[] aim=pads[i].aim(),at=gunPoint(aim[0],aim[1],w,h,outputStretch?0:outputAspect,turns);
            out=Arrays.copyOf(out,out.length+3);out[out.length-3]=i;out[out.length-2]=at[0];out[out.length-1]=at[1];
        }
        return out;
    }
    /** aspect 0 fills the window. Integer scaling leaves a slightly smaller picture than this assumes. */
    static float[] gunPoint(float x,float y,int width,int height,float aspect,int turns){
        float fullWidth=(turns&1)==0?width:height,fullHeight=(turns&1)==0?height:width;
        float w=aspect<=0?fullWidth:Math.min(fullWidth,fullHeight*aspect),h=aspect<=0?fullHeight:w/aspect;
        float px=.5f+(x-.5f)*w/fullWidth,py=.5f+(y-.5f)*h/fullHeight;
        return switch(turns&3){case 1->new float[]{1-py,px};case 2->new float[]{1-px,1-py};case 3->new float[]{py,1-px};default->new float[]{px,py};};
    }
    public void resetButtons(){for(PadState pad:pads)synchronized(pad){pad.clear();}}
    private void clearSessionOverrides(){
        aspectOverride=presentationModeOverride=cropOverride=-1;presentationMultipleOverride=2;downsampleOverride=Integer.MIN_VALUE;pgxpOverride=null;textureFilterOverride=-1;
        customAspectOverride=0;fastSpeedOverride=-1;frameLimitOverride=null;speedPercentOverride=fpsLimitOverride=-1;frameSkipOverride=null;runaheadOverride=-1;rewindOptions=null;rewindHeld=false;stretchOverride=integerOverride=wideOverride=null;audioOptions=null;outputOptions=null;textureOptions=null;controllerTypes=null;multitaps=-1;
    }
    /** Explicit raw-card import. Never shares live card files with SwanStation. */
    public synchronized boolean importCard(int slot,File source){
        if(active||root==null||slot<0||slot>1)return false;
        try{if(source.length()!=MemoryCard.SIZE)throw new IOException("Only raw 128 KiB memory cards can be imported");byte[] bytes=Files.readAllBytes(source.toPath());if(bytes[0]!='M'||bytes[1]!='C')throw new IOException("Memory card header is invalid");MigrationBackup.create(root,new File(context.getExternalFilesDir(null),"migration-backups"),"cards");atomic(new File(root,"cards/card"+(slot+1)+".mcd"),bytes);event("import-card="+slot);return true;}catch(Exception e){error(e);return false;}
    }
    public synchronized String cardPath(int slot){return root==null||slot<0||slot>1?"":new File(root,"cards/card"+(slot+1)+".mcd").getAbsolutePath();}
    public PadState.State pad(int player){return pads[player].get();}
    public synchronized void selectBios(String name){if(!active&&name!=null&&!name.isEmpty()&&new File(name).getName().equals(name))biosPin=name;}
    public float nominalFps(){return nominalFps;}
    public void traceStartup(boolean enabled){traceStartup=enabled;}
    public String startupTiming(){return startupTiming.tsv();}
    public static float videoRate(int gpuStatus){return (gpuStatus&0x100000)!=0?50:60;}
    public boolean active(){return active;}public float fps(){return fps;}public long frames(){return frames;}public long audioNonzero(){return nonzero;}
    public long guestClocks(){return guestClocks;}public String renderer(){return renderer;}public String displayRenderer(){Gpu target=displayGpu;return target==null?"Stopped":target.displayRenderer();}public String lastError(){return lastError;}
    public String audioDiagnostic(){AudioOutput out=audio;try{return out==null?lastAudio:out.diagnostic();}catch(IllegalStateException ignored){return lastAudio;}}
    private synchronized void event(String value){timeline.incident(System.nanoTime(),value);if(events.size()==128)events.removeFirst();events.addLast(android.os.SystemClock.elapsedRealtime()+" "+value);android.util.Log.i("PSXLabBackend",value);journal.event(EngineLog.INFO,"runtime.event",Map.of("message",value));}
    /** No BIOS/RAM/game data or authentication settings are included in a report. */
    public synchronized String diagnosticReport(){
        org.json.JSONObject json=new org.json.JSONObject();try{json.put("schema",1);json.put("backend","PSX Lab ArmSX1 adapter 1");json.put("gameId",lastGameId);json.put("renderer",renderer);json.put("displayRenderer",displayRenderer());org.json.JSONObject settings=new org.json.JSONObject();for(String key:List.of("video.gpu_backend","video.renderer","video.internal_scale","cpu.fast_boot","cpu.execution_mode","cpu.overclock","video.frame_generation","video.frame_presentation","console.region"))if(options.containsKey(key))settings.put(key,options.get(key));json.put("options",settings);json.put("biosSha256",bios==null?"":MigrationBackup.digest(bios));json.put("active",active);json.put("paused",blocked());json.put("frames",frames);json.put("guestClocks",guestClocks);json.put("pc",String.format(Locale.ROOT,"%08X",lastPc));json.put("fps",fps);json.put("nominalFps",nominalFps);json.put("audioNonzero",nonzero);json.put("audio",audioDiagnostic());json.put("core",lastCore);json.put("lastError",lastError);json.put("failureCpuContext",lastFailureCpuContext);json.put("graphicsCapture",new org.json.JSONObject(lastGraphicsCapture));json.put("nativeTimings",new org.json.JSONObject(Map.of("cpu",lastCpuTiming,"gpu",lastGpuTiming)));json.put("memory",new org.json.JSONObject(Map.of("processRssMb",hostRssMb,"systemAvailableMb",hostAvailableMb,"javaHeapUsedBytes",Runtime.getRuntime().totalMemory()-Runtime.getRuntime().freeMemory(),"nativeHeapAllocatedBytes",android.os.Debug.getNativeHeapAllocatedSize(),"thermalStatus",hostThermalStatus)));json.put("timeline",timelineReport());json.put("events",new org.json.JSONArray(events));json.put("logging",new org.json.JSONObject(journal.summary()));json.put("cheats",new org.json.JSONObject(cheats.diagnostic()));json.put("textures",new org.json.JSONObject(Map.of("status",textureStatus(),"metrics",new org.json.JSONArray(textureMetrics()))));json.put("highRefresh",framePresentationStatus());json.put("shader",ShaderChain.requested()?(gpu!=null?gpu.shaderStatus():ShaderChain.status()):"Off");json.put("display",new org.json.JSONObject(Map.of("width",surfaceWidth,"height",surfaceHeight,"refreshHz",displayRefreshHz,"aspect",outputAspect,"stretch",outputStretch,"integerScaling",outputInteger,"timingDomain","host/API; physical present timestamps unavailable")));return json.toString(2);}catch(org.json.JSONException e){throw new IllegalStateException(e);}
    }
    /** Rows every five seconds and every incident since launch; not limited by the engine log tail. */
    private org.json.JSONObject timelineReport()throws org.json.JSONException{
        org.json.JSONObject value=new org.json.JSONObject();
        value.put("legend","late = frames over 1.5x their paced period; emu = share of wall time running the PS1 core; work = emulation plus frame submission; display shown/skipped = frames presented and frames dropped because the display was still busy; vram reads waited/skipped = VRAM-to-CPU transfers that had to wait for GPU drawing, and those served from the CPU copy because the GPU had not drawn there; cd commands = commands sent (last 12 in hex), with sectors read, XA and CD-audio sectors played; code = where guest code was when emulation slices ended (80000080 is the interrupt vector); io = hardware registers read (r) and written (w) most in the row; gpu ms/s = GPU execution time per wall-clock second for each hardware-renderer stage (draw = game primitives, resolve = HD to native copy, output = screen picture and present, transfer = VRAM fills/copies, upload = CPU writes); near 1000 means the GPU is the bottleneck; draw spans = timed GPU segments, not draw calls; draws/s native/HD = actual raster API calls (a batched call may contain many primitives); timing queries run only while logging is on; frame limit = time the GPU thread waited to keep at most two frames queued; audio min = lowest queued audio; dry = queue emptied and refilled; dsp = audio stretch CPU of one core. Incidents for frames over 50 ms end with why: where the time went, what was unusual against normal frames, and the display stages; slow display frame incidents come from the GPU thread.");
        value.put("incidents",new org.json.JSONArray(timeline.incidents()));value.put("dropped_incidents",timeline.droppedIncidents());
        value.put("rows",new org.json.JSONArray(timeline.rows()));value.put("dropped_rows",timeline.droppedRows());
        return value;
    }
    private void writeReport(){try{if(root!=null){byte[] report=diagnosticReport().getBytes(StandardCharsets.UTF_8);atomic(new File(root,"last-session.json"),report);atomic(new File(journal.directory(),"last-session.json"),report);}}catch(IOException e){android.util.Log.e("PSXLabBackend","Cannot write diagnostic report",e);}}
    private void error(Exception e){lastError=e.toString();journal.error(EngineLog.FATAL,"runtime.error",e);event("error: "+e.getClass().getSimpleName());android.util.Log.e("PSXLabBackend",lastError,e);writeReport();notice.accept(lastError);}
    private static void atomic(File target,byte[] bytes)throws IOException{BackendStateStore.atomic(target,bytes);}
}
