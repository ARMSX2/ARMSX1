package dev.psxlab.core;

import java.util.Arrays;
import java.util.concurrent.*;

/** Original GP0 software backend with functional primitive rasterization. Ordered bounded queue provides backpressure. */
public final class Gpu implements AutoCloseable {
    private static final int[] DISPLAY_COLORS=new int[65536];
    static{for(int i=0;i<DISPLAY_COLORS.length;i++)DISPLAY_COLORS[i]=argb(i);}
    private final int[] vram = new int[1024 * 512];
    private final ThreadPoolExecutor worker;
    private final int[] packet = new int[12];
    private final int[] drawBatch=new int[2048];
    private int drawBatchWords,drawBatchCount;
    private volatile long submittedDrawBatches,batchedPrimitives;
    private final SoftwareRasterizer raster=new SoftwareRasterizer(vram);
    private final boolean hardwareDrawing;
    private final int internalScale,presentationMode;
    private final boolean baseVulkanOutput;
    private volatile boolean shaderPresenterFailed;
    private boolean failureReported;
    /** Linux thread id of the worker once it starts; zero before the first submission. */
    public volatile int workerTid;
    private boolean displayStretch,displayInteger;
    private volatile int displayCrop;
    public void configureCrop(int mode){displayCrop=Math.max(0,Math.min(2,mode));}
    /**
     * Where the display range sits in a standard TV picture (2560 clocks across, 240 NTSC or 256 PAL lines), as
     * fractions {x,y,w,h}; null fills the picture. Only a range well short of a full picture is windowed: real
     * hardware shows a small one (Alundra 2's 128x32 loading screen) in a black frame, not stretched over it.
     */
    static float[] displayWindow(int status,int hs,int he,int vs,int ve){
        boolean pal=(status&0x100000)!=0;int left=pal?0x274:0x260,top=pal?0x23:0x10,width=2560,height=pal?256:240;
        // A PAL movie on an NTSC-style range: its lead-in lines are cropped (palMovieLead), and what is left
        // sits at the top of the PAL picture with the rest of the picture black, as on a PAL television.
        if(palMovieLead(status,vs,ve)>0&&hs<he){float h=(Math.min(ve,top+height)-top)/(float)height;return h>=1f?null:new float[]{0,0,1,h};}
        // A range starting in the blanking area is not a picture a TV shows; keep stretching it as before.
        if(hs>=he||vs>=ve||hs<left||vs<top)return null;
        float w=Math.min(1f,(he-hs)/(float)width),h=Math.min(1f,(ve-vs)/(float)height);
        if(w>=0.6f&&h>=0.6f)return null;
        // A range running past the picture's right or bottom edge keeps its size and moves just inside it.
        return new float[]{Math.min(1f-w,(hs-left)/(float)width),Math.min(1f-h,(vs-top)/(float)height),w,h};
    }
    private static final float[] FULL_WINDOW={0,0,1,1};
    private float[] presentedWindow=FULL_WINDOW;private Object windowHardware,windowVulkan;
    /** GPU worker only: tell the presenters about a changed window, or a presenter created since the last one. */
    private void applyWindow(float[] window){
        float[] next=window==null?FULL_WINDOW:window;
        if(Arrays.equals(next,presentedWindow)&&windowHardware==hardware&&windowVulkan==vulkan)return;
        presentedWindow=next;windowHardware=hardware;windowVulkan=vulkan;
        if(hardware!=null)hardware.configureWindow(next);if(vulkan!=null)vulkan.configureWindow(next);
    }
    /**
     * Lines at the start of a PAL movie's display range that a PAL television never shows; zero for anything else.
     *
     * Some PAL releases play their movies in PAL mode but keep the NTSC vertical range (lines 16 to 256). A PAL
     * picture starts at line 35, so the first 19 lines of that range are above the screen. Their movie players
     * allow for it: WipEout and WipEout 2097 (PAL) upload each 192-line movie frame 54 rows down its 240-row
     * buffer, which lands it in the middle of a PAL screen, and let its last rows spill into the top of the other
     * buffer, where they are out of sight. Showing all 240 rows stretched over the picture instead put the movie
     * low, with that spilled strip flickering along the top edge.
     *
     * Limited to 24-bit display, which is movie playback: games drawn at 15 bits on such a range keep filling the
     * picture as before, so nothing is cropped from gameplay.
     */
    static int palMovieLead(int status,int vs,int ve){
        if((status&0x300000)!=0x300000||vs>=0x23||ve<=0x23)return 0;
        return 0x23-vs;
    }
    /** The shown picture on the TV: {left,right} in video clocks and {top,bottom} in scanlines. */
    public int[] beamWindow(){int[] s=displayState(false);return new int[]{s[3],s[4],s[5],s[6]};}
    private int[] displayState(boolean filter){
        int[] state={gpuStatus,displayX,displayY,horizontalStart,horizontalEnd,verticalStart,verticalEnd,filter?1:0};
        int lead=palMovieLead(state[0],state[5],state[6]);
        // Two VRAM rows per line in 480-line interlace.
        if(lead>0){state[2]=(state[2]+lead*((state[0]&0x480000)==0x480000?2:1))&511;state[5]+=lead;}
        return DisplayCrop.apply(state,displayCrop);
    }
    private String baseRenderer;
    private volatile String shaderPresenterError="";
    private volatile HardwareRasterizer hardware;
    private record HighRefresh(int mode,int multiple,float hz,boolean allowed){}
    private volatile HighRefresh highRefresh=new HighRefresh(0,2,0,true);
    private volatile int presentationDecision;
    private volatile float presentationRate=60,shaderAspect=4f/3f;
    private volatile long blackPresented,shaderSubframes;
    private boolean displayVsync;
    public void configurePresentation(int mode,int multiple,float hz,boolean allowed){highRefresh=new HighRefresh(Math.max(0,Math.min(2,mode)),Math.max(2,Math.min(4,multiple)),hz,allowed);}
    public boolean presentationNeedsRestore(){return presentationDecision==PresentationPolicy.BFI;}
    public boolean requiresEveryFieldPresentation(){HighRefresh setting=highRefresh;return setting.allowed&&(setting.mode!=0||frameGenerationEnabled&&frameGenerationFailure.isEmpty());}
    public String presentationStatus(){HighRefresh setting=highRefresh;int decision=PresentationPolicy.evaluate(setting.mode,setting.multiple,setting.hz,presentationRate,setting.allowed,hardware!=null||vulkan!=null,vulkan!=null,setting.mode==2&&ShaderChain.active());return PresentationPolicy.describe(decision,setting.multiple,setting.hz,presentationRate);}
    public long blackFramesPresented(){return blackPresented;}
    public long shaderSubframesPresented(){return shaderSubframes;}
    // ---- Frame generation: FrameGeneration schedules on the emulation thread, the display paths make the pictures.
    private final FrameGeneration frameGeneration=new FrameGeneration();
    private volatile boolean frameGenerationEnabled;
    private volatile String frameGenerationFailure="";
    private volatile long generatedPresented;
    private volatile int frameGenerationCadence=1,frameGenerationMultiple=1;
    private volatile boolean frameGenerationPal;
    private boolean frameGenerationActive;            // emulation thread
    private NativeFrameGeneration cpuFrameGeneration;  // GPU worker, software display only
    private volatile java.util.function.BiConsumer<android.view.Surface,Frame> softwareFrameSink;
    private volatile int frameGenerationLimit;         // pictures per game frame, 0 = every refresh
    public void configureFrameGeneration(boolean enabled,int limit){frameGenerationEnabled=enabled;frameGenerationLimit=limit;}
    /** Where the software display draws in-between pictures (the receiver of requestSurfaceFrame draws the rest). */
    public void setSoftwareFrameSink(java.util.function.BiConsumer<android.view.Surface,Frame> sink){softwareFrameSink=sink;}
    public long generatedFramesPresented(){return generatedPresented;}
    private boolean frameGenerationRuns(){HighRefresh s=highRefresh;return frameGenerationEnabled&&s.allowed&&s.mode==0&&frameGenerationFailure.isEmpty()&&NativeRasterizer.AVAILABLE;}
    public String frameGenerationStatus(){
        HighRefresh s=highRefresh;
        if(!frameGenerationEnabled)return "Frame generation is off";
        if(!NativeRasterizer.AVAILABLE)return "Unavailable: the native display code is missing";
        if(!frameGenerationFailure.isEmpty())return "Unavailable on this device: "+frameGenerationFailure;
        if(s.mode!=0)return "Inactive while high-refresh presentation (BFI or shader subframes) is on";
        if(!s.allowed)return "Paused during fast-forward, rewind or a pause";
        int cadence=frameGenerationCadence,multiple=frameGenerationMultiple,refreshes=cadence*multiple,limit=frameGenerationLimit,between=FrameGeneration.pictures(refreshes,limit)-1;
        float game=frameGenerationPal?50f:60f;
        String rate=String.format(java.util.Locale.ROOT,"game at %.0f fps, display %s",game/cadence,multiple>1?String.format(java.util.Locale.ROOT,"%.0f Hz",game*multiple):"not a multiple of the game rate");
        if(between<=0)return "Active, nothing to fill: "+rate+" (in-between pictures appear when the game drops below full speed or on a 2x/3x/4x refresh display)";
        long skipped=generatedSkipped;
        return String.format(java.util.Locale.ROOT,"Active at %d×: %s, %d in-between picture%s per game frame, %,d shown",between+1,rate,between,between==1?"":"s",generatedPresented)
            +(limit>refreshes?String.format(java.util.Locale.ROOT,", %d× needs a faster display or a lower game frame rate",limit):"")
            +(skipped>0?String.format(java.util.Locale.ROOT,", %,d skipped while the display caught up",skipped):"");
    }
    /** Emulation thread, once per presented field. Null when frame generation is not running. */
    private FrameGeneration.Plan frameGenerationPlan(int[] state,boolean extras){
        if(!extras||!frameGenerationRuns()){if(frameGenerationActive){frameGeneration.reset();frameGenerationActive=false;}return null;}
        frameGenerationActive=true;
        boolean pal=(state[0]&0x100000)!=0;
        int multiple=FrameGeneration.displayMultiple(highRefresh.hz,pal);
        FrameGeneration.Plan plan=frameGeneration.next(state[0],state[1],state[2],multiple,frameGenerationLimit);
        frameGenerationMultiple=multiple;frameGenerationCadence=frameGeneration.cadence();frameGenerationPal=pal;
        return plan;
    }
    private void frameGenerationFailed(String error){
        String reason=error==null||error.isEmpty()?"unknown error":error;
        frameGenerationFailure=reason;
        if(journal!=null)journal.event(EngineLog.WARN,"frame_generation.unavailable",java.util.Map.of("error",reason));
    }
    /** GPU worker: one field under frame generation. `regular` is the display path's ordinary present call. */
    // Fields queued behind the one the GPU worker is presenting. Each in-between picture waits for a display
    // refresh, so a field that arrives while they are still going out means the display has fallen behind the
    // game; the in-betweens are then dropped until the next game frame instead of holding the emulation (and its
    // audio) back. On a 120 Hz panel two refreshes take 16.67 ms against a 16.68 ms NTSC field, so there is
    // almost no slack and one missed refresh would otherwise stall the game.
    private final java.util.concurrent.atomic.AtomicInteger presentsWaiting=new java.util.concurrent.atomic.AtomicInteger();
    private boolean generationBehind;                 // GPU worker: in-betweens dropped until the next capture
    private volatile long generatedSkipped;
    public long generatedFramesSkipped(){return generatedSkipped;}
    private boolean presentationBehind(){return generationBehind||presentsWaiting.get()>0;}
    private boolean presentWithGeneration(android.view.Surface surface,FrameGeneration.Plan plan,FrameGenerationTarget target,java.util.function.BooleanSupplier regular,EngineLog.Frame timing){
        if(plan==null||target==null||plan.ordinary())return regular.getAsBoolean();
        if(plan.capture())generationBehind=false;
        if(plan.capture()){
            target.requestCapture(plan.estimate(),plan.reset());
            boolean shown;
            try{shown=regular.getAsBoolean();}
            catch(RuntimeException error){target.finishCapture();frameGenerationFailed(error.getMessage());return regular.getAsBoolean();}
            if(!target.finishCapture()){String error=target.frameGenerationError();if(error!=null&&!error.isEmpty())frameGenerationFailed(error);return shown;}
        }
        boolean shown=false,newest=plan.real();
        try{
            for(float t:plan.generated()){
                // Behind: show the newest frame now (it would otherwise wait for this field's in-betweens) and
                // keep showing it until the next capture, so the picture never steps back in time.
                if(presentationBehind()){generationBehind=true;generatedSkipped++;newest=true;continue;}
                try(EngineLog.Span span=timing==null?null:timing.stage("gpu.present.generated")){if(target.presentGenerated(surface,t)){shown=true;generatedPresented++;}}
            }
            if(newest)try(EngineLog.Span span=timing==null?null:timing.stage("gpu.present.generated_newest")){shown|=target.presentGenerated(surface,1f);}
        }catch(RuntimeException error){frameGenerationFailed(error.getMessage());return regular.getAsBoolean();}
        return shown;
    }
    /** GPU worker: the software display, with in-between pictures from the CPU. */
    private void presentSoftwareWithGeneration(android.view.Surface surface,FrameGeneration.Plan plan,Frame frame,boolean filter,java.util.function.Consumer<Frame> completed){
        java.util.function.BiConsumer<android.view.Surface,Frame> sink=softwareFrameSink;
        boolean any=false;
        try{
            if(cpuFrameGeneration==null)cpuFrameGeneration=new NativeFrameGeneration();
            if(plan.capture()){cpuFrameGeneration.capture(frame,plan.estimate(),plan.reset());generationBehind=false;}
            if(sink!=null&&surface!=null&&surface.isValid())for(float t:plan.generated()){
                if(presentationBehind()){generationBehind=true;generatedSkipped++;any=false;break;}Frame between=cpuFrameGeneration.interpolate(t,!filter);if(between!=null){sink.accept(surface,between);generatedPresented++;any=true;}}
        }catch(RuntimeException|UnsatisfiedLinkError error){frameGenerationFailed(error.getMessage());}
        completed.accept(plan.real()||!any?frame:null);
    }
    private int presentationDecision(int[] state,boolean allowed){
        HighRefresh setting=highRefresh;presentationRate=(state[0]&0x100000)!=0?50:60;
        int decision=PresentationPolicy.evaluate(setting.mode,setting.multiple,setting.hz,presentationRate,setting.allowed&&allowed,hardware!=null||vulkan!=null,vulkan!=null,setting.mode==2&&ShaderChain.active());
        if(decision!=presentationDecision&&journal!=null)journal.event(EngineLog.INFO,"presentation.mode",java.util.Map.of("decision",decision,"mode",setting.mode,"multiplier",setting.multiple,"display_hz",setting.hz,"game_hz",presentationRate,"status",PresentationPolicy.describe(decision,setting.multiple,setting.hz,presentationRate)));
        presentationDecision=decision;boolean sync=decision==PresentationPolicy.BFI;
        if(hardware!=null&&sync!=displayVsync){hardware.setVsync(sync);displayVsync=sync;}
        return decision;
    }
    private void presentExtra(android.view.Surface surface,int decision,EngineLog.Frame timing){
        if(surface==null||!surface.isValid()||(decision!=PresentationPolicy.BFI&&decision!=PresentationPolicy.SHADER))return;
        int multiple=highRefresh.multiple;
        for(int phase=2;phase<=multiple;phase++){
            try(EngineLog.Span span=timing==null?null:timing.stage(decision==PresentationPolicy.BFI?"gpu.present.bfi":"gpu.present.shader_subframe")){
                boolean accepted;
                if(decision==PresentationPolicy.BFI){accepted=vulkan!=null?vulkan.presentBlack(surface):hardware!=null&&hardware.presentBlack(surface);if(accepted)blackPresented++;}
                else{if(vulkan==null||!ShaderChain.active())break;ShaderChain.phase(multiple,phase,presentationRate,shaderAspect);accepted=vulkan.presentSubframe(surface);if(accepted)shaderSubframes++;}
                if(timing!=null)timing.extraPresentation(phase,accepted);
                if(!accepted)break;
            }
        }
    }
    public volatile boolean performanceEnabled;
    public long performanceTriangles,performanceRectangles,performanceLines;
    public record Performance(long presentNanos,int width,int height,int scale) {}
    private volatile Performance performance=new Performance(0,0,0,1);
    public Performance performance(){return performance;}
    private void measurePresentation(long start,int[] state){
        if(start==0)return;
        int divider=(state[0]&0x10000)!=0?7:switch((state[0]>>>17)&3){case 0->10;case 1->8;case 2->5;default->4;};
        int width=Math.max(1,Math.min(1024,(state[4]-state[3])/divider));
        int height=Math.max(1,Math.min(512,(state[6]-state[5])*((state[0]&0x480000)==0x480000?2:1)));
        performance=new Performance(System.nanoTime()-start,width,height,internalScale);
    }
    private volatile TexturePacks textures;
    private record TextureConfiguration(boolean dump,boolean replace,String directory){}
    private volatile TextureConfiguration textureConfiguration;
    private volatile String textureStatus="Texture dumping and replacements are off";
    private volatile long[] textureMetrics=new long[9];
    public String textureStatus(){TexturePacks active=textures;return active==null?textureStatus:(textureConfiguration.replace&&!hardwareDrawing?"Replacements require hardware drawing. ":"")+active.status();}
    public long[] textureMetrics(){TexturePacks active=textures;return active==null?textureMetrics.clone():active.metrics();}
    public void configureTextures(boolean dump,boolean replace,String directory){submit(()->{
        TextureConfiguration next=new TextureConfiguration(dump,replace,directory);
        if(next.equals(textureConfiguration))return;
        if(textures!=null){textures.close();textures=null;}
        if(hardware!=null&&hardwareDrawing)hardware.textures(false);
        textureConfiguration=next;textureMetrics=new long[9];textureStatus="Texture dumping and replacements are off";
        if(dump||replace)try{
            boolean supported=hardware!=null&&hardwareDrawing;
            if(replace&&!supported&&!dump){textureStatus="Replacements require hardware drawing";return;}
            textures=new TexturePacks(dump,replace&&supported,directory,journal);
            if(supported&&replace&&textures.metrics()[8]>0)hardware.textures(true);
            textureStatus=(replace&&!supported?"Replacements require hardware drawing; dumping is available. ":"")+textures.status();textureMetrics=textures.metrics();
        }catch(java.io.IOException|RuntimeException error){
            textureStatus="Texture setup failed: "+error.getMessage();if(journal!=null)journal.error("texture.configure",error);
            if(textures!=null){textures.close();textures=null;}if(hardware!=null&&hardwareDrawing)hardware.textures(false);
        }
    });}
    private void textureUpload(int[] words,int start,int x,int y,int width,int total,int mask){
        if(textures==null)return;
        TexturePacks.Image image=textures.upload(words,start,width,total,mask);
        if(image!=null&&hardware!=null&&hardwareDrawing)hardware.replacement(image,x,y,width,total/width,mask);
        textureStatus=textures.status();textureMetrics=textures.metrics();
    }
    private volatile EngineLog journal;
    private long nextNativeSnapshot;
    private volatile java.util.Map<String,Object> lastNativeTiming=java.util.Map.of();
    public java.util.Map<String,Object> nativeTimings(){return lastNativeTiming;}
    public void setJournal(EngineLog value){journal=value;}
    // Diagnostic-only, owned by the GPU worker. Never included in guest save states.
    private GpuReplayRecorder replayRecorder;
    private int[] replayDisplay=new int[8];
    private long replayFrame;
    private void recordReplay(int kind,int[] words){
        if(replayRecorder==null)return;
        if(replayRecorder.full(words.length))try(EngineLog.Span span=journal==null?null:journal.begin("gpu.replay.checkpoint",EngineLog.INFO)){
            readHardware();replayRecorder.checkpoint(vram,replayDisplay.clone(),new int[7],replayFrame,System.nanoTime());
        }
        replayRecorder.add(kind,words);
    }
    private void replayBoundary(int[] state){
        if(held||journal==null||!journal.enabled()){replayRecorder=null;return;}
        replayFrame++;replayDisplay=state.clone();long now=System.nanoTime();
        if(replayRecorder==null)try(EngineLog.Span span=journal.begin("gpu.replay.checkpoint",EngineLog.INFO)){readHardware();replayRecorder=new GpuReplayRecorder(vram,replayFrame,now);}
        else{
            recordReplay(GpuReplay.FRAME,state.clone());
            if(replayRecorder.due(now,hardware==null||!hardwareDrawing||!hardwareDirty))try(EngineLog.Span span=journal.begin("gpu.replay.checkpoint",EngineLog.INFO)){
                readHardware();replayRecorder.checkpoint(vram,state.clone(),new int[7],replayFrame,System.nanoTime());
            }
        }
    }
    /** Pause/stop only: fence earlier draws and copy the bounded rolling window. No disc is needed to replay it. */
    public GpuReplay.Capture captureGraphics(){
        if(journal==null||!journal.enabled())return null;
        flushUpload();int[] state=displayState(false),env=environment.clone();
        FutureTask<GpuReplay.Capture> task=new FutureTask<>(()->{
            readHardware();long now=System.nanoTime();if(replayRecorder==null)replayRecorder=new GpuReplayRecorder(vram,replayFrame,now);
            return replayRecorder.capture(vram,state,env,replayFrame,now);
        });
        submit(task::run);try{return task.get();}catch(InterruptedException e){Thread.currentThread().interrupt();throw new IllegalStateException(e);}catch(ExecutionException e){throw new IllegalStateException(e.getCause());}
    }
    private volatile VulkanPresenter vulkan;
    private boolean hardwareDirty;
    private volatile String renderer=NativeRasterizer.AVAILABLE?"Native software":"Java software";
    public String renderer(){HardwareRasterizer active=hardware;return active instanceof VulkanHardwareRasterizer&&!active.nativeVulkan()?internalScale+"× GLES compatibility rendering / Vulkan display":renderer;}
    /** Active presentation objects, independent of the rasterizer or requested settings. */
    public String displayRenderer(){return vulkan!=null?"Vulkan":hardware!=null?"OpenGL":"Software";}
    public String renderStatistics(){HardwareRasterizer active=hardware;VulkanPresenter output=vulkan;return "GPU queue="+queuedCommands()+" draw_queue_batches="+submittedDrawBatches+" batch_primitives="+batchedPrimitives+" "+(active==null?renderer:active.statistics())+(output==null?"":" "+vulkanFrames.statistics()+" "+output.statistics())+" · "+presentationStatus()+" black="+blackPresented+" shader_subframes="+shaderSubframes;}
    private boolean polyline,polyShaded,polyHalf;
    private int polyCommand,polyXy,polyColor,pendingPolyColor,displayX,displayY;
    private int count,expected,gpuStatus=0x14802000,gpuRead;
    private int uploadX,uploadY,uploadW,uploadH,uploaded;
    private final int[] uploadBuffer=new int[512];
    private int uploadWords,uploadStart;
    private int readX,readY,readW,readH,readPixels;
    // Every VRAM write the hardware renderer was given since vram[] was last downloaded. A VRAM-to-CPU
    // transfer outside it reads vram[] directly instead of waiting for all queued GPU drawing.
    private final VramDirtyRegion vramDirty=new VramDirtyRegion();
    /** VRAM-to-CPU transfers that waited for the GPU or skipped the wait, and the time waited (VM thread). */
    public long readbackSyncs,readbackSkips,readbackWaitNanos;
    private String slowReadback;
    /** The last VRAM-to-CPU wait of 20 ms or more since the previous call, described for the report timeline. */
    public String takeSlowReadback(){String value=slowReadback;slowReadback=null;return value;}
    private boolean readSynchronized;
    private long softwareVramRevision;
    private final ScanoutCache vulkanFrames=new ScanoutCache();
    private final int[] environment=new int[7];
    private int horizontalStart=0x200,horizontalEnd=0xc00,verticalStart=0x10,verticalEnd=0x100;
    private long videoRemainder;
    private int line,halfCycle,dotHalfCycles;
    private boolean videoInitialized,hblank,vblank,field;
    public long fields,vblanks;
    private volatile RuntimeException failure;
    public boolean diagnosticsEnabled;
    private java.util.function.Consumer<String> traceSink;
    public void setTraceSink(java.util.function.Consumer<String> sink){traceSink=sink;}
    public volatile long diagnosticQueueWait,diagnosticDraw,diagnosticScanout;
    // Always-on totals for the report timeline (single writer each; the VM thread reads deltas per frame).
    /** Primitives submitted by the guest; written on the VM thread. */
    public long primitives;
    /** VM thread blocked on a full GPU queue; GPU worker time drawing; presentation stages and count. */
    public volatile long queueFullNanos,drawNanos,displayWaitNanos,displayConvertNanos,displayPresentNanos,displayPresentCpuNanos,displays;
    private final java.util.concurrent.atomic.AtomicReference<long[]> worstPresent=new java.util.concurrent.atomic.AtomicReference<>();
    private static volatile boolean threadCpuUnavailable;
    private static long threadCpu(){if(threadCpuUnavailable)return 0;try{return android.os.Debug.threadCpuTimeNanos();}catch(RuntimeException e){threadCpuUnavailable=true;return 0;}}
    /** The slowest presentation since the last call, if it took at least minimum: {total, wait, convert, present, present CPU}. */
    /** Hardware renderer GPU stage totals, or null for the software renderer; see HardwareRasterizer.gpuTimes. */
    /** GPU model, driver and drawing path of the hardware renderer, or "" without one. Waits for the worker to create it. */
    public String hardwareDescription(){sync();HardwareRasterizer active=hardware;return active==null?"":active.describe();}
    public long[] gpuStageTimes(){HardwareRasterizer active=hardware;return active==null?null:active.gpuTimes();}
    public long[] takeSlowPresent(long minimum){long[] value=worstPresent.getAndSet(null);return value!=null&&value[0]>=minimum?value:null;}
    private void recordPresent(long queued,long started,long convert,long ended,long cpu){
        long present=Math.max(0,ended-started-convert);
        displayWaitNanos+=started-queued;displayConvertNanos+=convert;displayPresentNanos+=present;displayPresentCpuNanos+=cpu;displays++;
        long[] value={ended-queued,started-queued,convert,present,cpu},current;
        do{current=worstPresent.get();if(current!=null&&current[0]>=value[0])return;}while(!worstPresent.compareAndSet(current,value));
    }
    public int queuedCommands(){return worker==null?0:worker.getQueue().size();}
    public Gpu(boolean threaded){this(threaded,false,false);}
    public Gpu(boolean threaded,boolean hardwareDrawing){this(threaded,hardwareDrawing,true);}
    public Gpu(boolean threaded,int renderer){this(threaded,renderer==1,renderer==1,renderer==2);}
    public Gpu(boolean threaded,int renderer,int scale){this(threaded,renderer==1||scale>1,renderer==1||scale>1,renderer==2,scale,renderer);}
    public Gpu(boolean threaded,int output,int scale,boolean hardwareRasterizer){this(threaded,hardwareRasterizer||scale>1,hardwareRasterizer||scale>1||output!=2,output==2,scale,output);}
    private Gpu(boolean threaded,boolean hardwareDrawing,boolean texturePresentation){this(threaded,hardwareDrawing,texturePresentation,false);}
    private Gpu(boolean threaded,boolean hardwareDrawing,boolean texturePresentation,boolean vulkanOutput){this(threaded,hardwareDrawing,texturePresentation,vulkanOutput,1,vulkanOutput?2:texturePresentation?1:0);}
    private Gpu(boolean threaded,boolean hardwareDrawing,boolean texturePresentation,boolean vulkanOutput,int scale,int presentationMode) {
        if(scale<1||scale>5)throw new IllegalArgumentException("Invalid internal resolution");
        this.internalScale=scale;this.presentationMode=presentationMode;
        this.baseVulkanOutput=vulkanOutput;
        if(scale>1&&!NativeRasterizer.AVAILABLE)throw new IllegalStateException("HD rendering requires the native GPU module");
        this.hardwareDrawing=hardwareDrawing;
        Arrays.fill(vram, 0);
        worker = threaded ? new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(256), r -> new Thread(()->{
                // Every scale feeds a real-time display; keep rasterization and submission off slow cores.
                try{workerTid=android.os.Process.myTid();android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_DISPLAY);}catch(RuntimeException ignored){}
                r.run();
            }, "PSX-GPU"),
            (r, executor) -> {
                if (executor.isShutdown()) throw new RejectedExecutionException("GPU closed");
                try { long before=System.nanoTime();executor.getQueue().put(r);long spent=System.nanoTime()-before;queueFullNanos+=spent;if(diagnosticsEnabled)diagnosticQueueWait+=spent; }
                catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new RejectedExecutionException(e); }
            }) : null;
        if(vulkanOutput)submitDirect(()->{try{vulkan=new VulkanPresenter(scale);renderer="Vulkan display / native software rasterizer";}catch(RuntimeException e){renderer="OpenGL display (Vulkan unavailable)";android.util.Log.w("PSXGpu","Vulkan display unavailable",e);}});
        if(texturePresentation && NativeRasterizer.AVAILABLE)submitDirect(()->{
            if(vulkan!=null&&hardwareDrawing){
                try{hardware=new VulkanHardwareRasterizer(scale,vulkan);renderer=scale+"× native Vulkan rendering";return;}
                catch(RuntimeException e){android.util.Log.w("PSXGpu","Native Vulkan drawing unavailable; retaining GLES compatibility rendering",e);}
            }
            try{hardware=new HardwareRasterizer(scale);renderer=scale>1?scale+"× HD drawing / "+(vulkan!=null?"Vulkan compatibility":"OpenGL")+" display":hardwareDrawing?"OpenGL ES compute":"Native software + OpenGL display";}
            catch(RuntimeException e){if(scale>1)throw new IllegalStateException(scale+"x HD drawing is unavailable on this GPU ("+e.getMessage()+"). Set the internal resolution to 1x or choose another display output.",e);android.util.Log.w("PSXGpu","GLES unavailable; using the software display",e);}
        });
    }
    private void reconcileShaderPresentation(){
        if(baseVulkanOutput)return;
        // 3D output is made by the Vulkan display too, whichever renderer draws the game.
        if(ShaderChain.requested()||StereoDepth.active()){
            if(vulkan==null&&!shaderPresenterFailed){
                try{
                    VulkanPresenter output=new VulkanPresenter(internalScale);
                    try{if(hardware!=null)hardware.detachPresentation();output.configureDisplay(shaderAspect,displayStretch,displayInteger);}
                    catch(RuntimeException error){output.close();throw error;}
                    vulkan=output;baseRenderer=renderer;renderer=baseRenderer+" / Vulkan shader presentation";ShaderChain.backend(2);
                }catch(RuntimeException error){shaderPresenterFailed=true;shaderPresenterError=error.getMessage();if(journal!=null)journal.error("gpu.shader.presenter",error);android.util.Log.w("PSXGpu","Shader presentation unavailable; retaining selected renderer",error);}
            }
        }else{
            shaderPresenterFailed=false;shaderPresenterError="";
            if(vulkan!=null){vulkan.close();vulkan=null;if(hardware!=null)hardware.detachPresentation();renderer=baseRenderer;ShaderChain.backend(presentationMode);}
        }
    }
    public String shaderStatus(){return shaderPresenterFailed?"Shader presentation unavailable: "+shaderPresenterError:ShaderChain.status();}
    private void shaderPresentationFailed(RuntimeException error){
        if(journal!=null)journal.error("gpu.shader.presenter",error);
        if(vulkan!=null){vulkan.close();vulkan=null;}
        if(hardware!=null)hardware.detachPresentation();
        shaderPresenterError=error.toString();shaderPresenterFailed=true;renderer=baseRenderer+" (shader unavailable)";
    }
    public void prepareShaders(){if(ShaderChain.requested()){submit(()->{reconcileShaderPresentation();if(vulkan!=null)ShaderChain.prepare();});sync();}}
    /** All native display state stays owned by the GPU worker. */
    public void configureDisplay(float aspect,boolean stretch,boolean integerScale){submit(()->{
        shaderAspect=aspect;
        displayStretch=stretch;displayInteger=integerScale;
        if(hardware!=null)hardware.configureDisplay(aspect,stretch,integerScale);
        if(vulkan!=null)vulkan.configureDisplay(aspect,stretch,integerScale);
    });}
    private void submit(Runnable r) {flushDrawBatch();submitDirect(r);}
    private void submitDirect(Runnable r) {
        check();
        EngineLog log=journal;Runnable guarded;
        if(log!=null&&log.enabled()){long frame=log.currentFrame();guarded=()->{log.enterFrame(frame);try{r.run();}catch(RuntimeException e){fail(e);log.error("gpu.command",e);}finally{log.leaveFrame();}};}
        else guarded = () -> { try { r.run(); } catch (RuntimeException e) { fail(e); } };
        if (worker == null) guarded.run(); else worker.execute(guarded);
    }
    /** Keep the first GPU-thread failure: later commands fail because of it and would otherwise hide the cause. */
    private void fail(RuntimeException e){if(failure==null)failure=e;else if(failure!=e)try{android.util.Log.w("PSXGpu","Later GPU failure after "+failure,e);}catch(RuntimeException ignored){}}
    private void check() { if (failure != null){failureReported=true;throw failure;} }
    private void draw(int[] p){draw(p,p.length);}
    private void draw(int[] p,int length){
        int op=p[0]>>>24;primitives++;vramDirty.addDrawingArea(environment[3],environment[4]);
        if(performanceEnabled){if(op<0x40)performanceTriangles+=(op&8)!=0?2:1;else if(op<0x60)performanceLines++;else performanceRectangles++;}
        if(op<0x40 && (op&4)!=0){int page=p[(op&16)!=0?5:4]>>>16;environment[1]=(environment[1]&~0x9ff)|(page&0x9ff);gpuStatus=(gpuStatus&~0x81ff)|(page&511)|((page&0x800)<<4);}
        if(drawBatchWords+length+8>drawBatch.length)flushDrawBatch();
        if(Pgxp.active()){if(drawSources==null)drawSources=new int[drawBatch.length];System.arraycopy(packetSources,0,drawSources,drawBatchWords+1,length);}
        drawBatch[drawBatchWords++]=length;System.arraycopy(p,0,drawBatch,drawBatchWords,length);drawBatchWords+=length;
        System.arraycopy(environment,0,drawBatch,drawBatchWords,7);drawBatchWords+=7;drawBatchCount++;
        if(drawBatchCount>=64)flushDrawBatch();
    }
    /** PGXP: the RAM address each packet and batch word came from, -1 when the CPU wrote it. */
    private final int[] packetSources=new int[16];
    private int[] drawSources;
    private int wordSource=-1;
    void write(int word,int address){wordSource=address;try{write(word);}finally{wordSource=-1;}}
    private void flushDrawBatch(){
        if(drawBatchCount==0)return;
        submittedDrawBatches++;batchedPrimitives+=drawBatchCount;
        int[] commands=Arrays.copyOf(drawBatch,drawBatchWords);int count=drawBatchCount;drawBatchWords=drawBatchCount=0;
        int[] depths=StereoDepth.match(commands,count),corners=internalScale>1&&drawSources!=null?Pgxp.match(commands,drawSources,count):null;
        submitDirect(()->{StereoDepth.batch(commands,depths,count);recordReplay(GpuReplay.BATCH,commands);long before=System.nanoTime();try(EngineLog.Span span=journal==null?null:journal.begin(hardwareDrawing?"gpu.raster.gles":"gpu.raster.software",EngineLog.TRACE)){if(hardware!=null && hardwareDrawing){hardware.drawBatch(commands,corners);hardwareDirty=true;raster.primitives+=count;}else{raster.drawBatch(commands,count);softwareVramRevision++;}}long spent=System.nanoTime()-before;drawNanos+=spent;if(diagnosticsEnabled)diagnosticDraw+=spent;});
    }
    /** Commands the console itself ignores are no-ops here too; each one is logged once so a game
     * that relies on one still shows up in a report. Index: GP0 op, or 256+GP1 op. */
    private final boolean[] ignoredLogged=new boolean[512];
    private void ignoredCommand(String path,int op,int word){
        int index=(path.endsWith("gp1.ignored")?256:0)+(op&255);
        if(ignoredLogged[index])return;ignoredLogged[index]=true;
        EngineLog log=journal;
        if(log!=null)log.event(EngineLog.WARN,path,java.util.Map.of("op",String.format(java.util.Locale.ROOT,"%02X",op),"word",String.format(java.util.Locale.ROOT,"%08X",word)));
    }
    private static int packetSize(int op){
        if(op>=0x20 && op<0x40){int n=(op&8)!=0?4:3;return (op&16)!=0?n*(2+((op>>>2)&1)):1+n*(1+((op>>>2)&1));}
        if(op>=0x40 && op<0x60)return (op&16)!=0?4:3;
        if(op>=0x60 && op<0x80)return 2+((op>>>2)&1)+((op&24)==0?1:0);
        return op==2 || op>=0xa0 && op<=0xdf?3:op>=0x80 && op<=0x9f?4:0;
    }
    public void write(int word) {
        check();
        readSynchronized=false;
        if(polyline){
            if(!polyHalf && (word&0xf000f000)==0x50005000){polyline=false;return;}
            if(polyShaded && !polyHalf){pendingPolyColor=word;polyHalf=true;return;}
            int[] segment=polyShaded?new int[]{(polyCommand&0xff000000)|(polyColor&0xffffff),polyXy,pendingPolyColor,word}:new int[]{polyCommand,polyXy,word};
            draw(segment);polyXy=word;if(polyShaded)polyColor=pendingPolyColor;polyHalf=false;return;
        }
        if(uploaded<uploadW*uploadH){
            if(uploadWords==0)uploadStart=uploaded;
            uploadBuffer[uploadWords++]=word;uploaded+=Math.min(2,uploadW*uploadH-uploaded);
            if(uploadWords==uploadBuffer.length || uploaded==uploadW*uploadH)flushUpload();return;
        }
        if(count==0){
            int op=word>>>24;
            if(op==0x1f){gpuStatus|=0x01000000;return;}
            if(op==0 || op==1 || op==3 || op>=4 && op<=0x1e || op==0xe0 || op>=0xe7 && op<=0xef)return;
            if(op>=0xe1 && op<=0xe6){environment[op-0xe0]=word&0xffffff;if(op==0xe1)gpuStatus=(gpuStatus&~0x87ff)|(word&0x7ff)|((word&0x800)<<4);if(op==0xe6)gpuStatus=(gpuStatus&~0x1800)|((word&3)<<11);return;}
            expected=packetSize(op);
            // Anything left is GP0 F0-FF. The console has no command there and takes the word as a
            // no-op, like the E7-EF mirrors above; games do send them (Mission: Impossible sends FF
            // on boot). Throwing here ended the session over a word the hardware ignores.
            if(expected==0){ignoredCommand("gpu.gp0.ignored",op,word);return;}
        }
        packetSources[count]=wordSource;packet[count++] = word;
        if(count==expected){
            int command=packet[0],xy=packet[1],wh=packet[2],extra=packet[3],op=command>>>24;count=0;
            if(op>=0x20 && op<0x80){
                draw(packet,expected);
                if(op>=0x40 && op<0x60 && (op&8)!=0){polyline=true;polyShaded=(op&16)!=0;polyHalf=false;polyCommand=command;polyXy=packet[polyShaded?3:2];polyColor=polyShaded?packet[2]:command;}
            }else if(op==2){vramDirty.addWrapped(xy&0x3f0,(xy>>>16)&511,((wh&1023)+15)&~15,(wh>>>16)&511);submit(()->fill(command,xy,wh));}
            else if(op>=0x80 && op<=0x9f){
                int w=((extra-1)&1023)+1,h=(((extra>>>16)-1)&511)+1,mask=environment[6];vramDirty.addWrapped(wh&1023,(wh>>>16)&511,w,h);
                submit(()->{StereoDepth.copy(xy,wh,extra);if(replayRecorder!=null)recordReplay(GpuReplay.COPY,new int[]{xy,wh,extra,mask});if(hardware!=null && hardwareDrawing){hardware.copy(xy,wh,extra,mask);hardwareDirty=true;}else{for(int y=0;y<h;y++)for(int x=0;x<w;x++)store(((((wh>>>16)+y)&511)*1024)+((wh+x)&1023),vram[((((xy>>>16)+y)&511)*1024)+((xy+x)&1023)],mask);softwareVramRevision++;}});
            }else if(op>=0xa0 && op<=0xbf){uploadX=xy&1023;uploadY=(xy>>>16)&511;uploadW=((wh-1)&1023)+1;uploadH=(((wh>>>16)-1)&511)+1;uploaded=0;}
            // Queue earlier draws now; the first read publishes their VRAM once.
            // Parsing the transfer header does not itself consume rendered data.
            else{flushDrawBatch();readX=xy&1023;readY=(xy>>>16)&511;readW=((wh-1)&1023)+1;readH=(((wh>>>16)-1)&511)+1;readPixels=0;}
        }
    }
    private void flushUpload(){
        if(uploadWords==0)return;
        int[] words=Arrays.copyOf(uploadBuffer,uploadWords);int start=uploadStart,x=uploadX,y=uploadY,w=uploadW,total=uploadW*uploadH,mask=environment[6];uploadWords=0;vramDirty.addWrapped(x,y,w,uploadH);
        submit(()->{StereoDepth.upload(start,x,y,w,total);if(replayRecorder!=null){int[] recorded=new int[words.length+6];recorded[0]=start;recorded[1]=x;recorded[2]=y;recorded[3]=w;recorded[4]=total;recorded[5]=mask;System.arraycopy(words,0,recorded,6,words.length);recordReplay(GpuReplay.UPLOAD,recorded);}if(hardware!=null && hardwareDrawing){hardware.upload(words,start,x,y,w,total,mask);hardwareDirty=true;}else{for(int i=0;i<words.length*2 && start+i<total;i++)store(((y+(start+i)/w)&511)*1024+((x+(start+i)%w)&1023),(words[i/2]>>>((i&1)*16))&65535,mask);softwareVramRevision++;}textureUpload(words,start,x,y,w,total,mask);});
    }
    public int read(){
        check();if(readPixels>=readW*readH)return gpuRead;
        // A VRAM transfer can contain 262144 words. The fence publishes all
        // earlier drawing/readback once; subsequent words read that same VRAM.
        // A new GP0/GP1 write or state restore invalidates this host-only fence.
        if(!readSynchronized){
            if(hardware!=null&&hardwareDrawing&&!vramDirty.intersectsWrapped(readX,readY,readW,readH))readbackSkips++;
            else{
                long before=System.nanoTime();sync(true);long waited=System.nanoTime()-before;
                readbackSyncs++;readbackWaitNanos+=waited;
                if(waited>=20_000_000L)slowReadback=String.format(java.util.Locale.ROOT,"video memory read waited %.1f ms for the GPU: read %d,%d %dx%d, GPU had drawn %s",waited/1e6,readX,readY,readW,readH,vramDirty.describe());
                vramDirty.clean();
            }
            readSynchronized=true;
        }
        int value=0;for(int i=0;i<2;i++){int at=readPixels++;value|=vram[((readY+at/readW)&511)*1024+((readX+at%readW)&1023)]<<(16*i);}
        return gpuRead=value;
    }
    public int status(){
        int result=gpuStatus|0x14000000|(readPixels<readW*readH?0x08000000:0),direction=(gpuStatus>>>29)&3;
        boolean request=direction==1 || direction==2 || direction==3 && (result&0x08000000)!=0;
        return (result&~0x02000000)|(request?0x02000000:0);
    }
    public void control(int word){
        readSynchronized=false;
        int op=(word>>>24)&63;
        if(traceSink!=null && (op==5 || op==8))traceSink.accept(String.format(java.util.Locale.ROOT,"GP1_%02X %08X vblank=%d",op,word,vblanks));
        switch(op){
            case 0 -> {sync();count=uploadW=uploadH=readW=readH=0;polyline=polyHalf=false;displayX=displayY=0;gpuStatus=0x14802000;horizontalStart=0x200;horizontalEnd=0xc00;verticalStart=0x10;verticalEnd=0x100;Arrays.fill(environment,0);}
            case 1 -> {flushUpload();count=uploadW=uploadH=0;polyline=polyHalf=false;}
            case 2 -> gpuStatus&=~0x01000000;
            case 3 -> {gpuStatus=(gpuStatus&~0x800000)|((word&1)<<23);if((word&1)!=0&&staleTopLines)clearTopLines();}
            case 4 -> gpuStatus=(gpuStatus&~0x60000000)|((word&3)<<29);
            case 5 -> {displayX=word&1023;displayY=(word>>>10)&511;}
            case 6 -> {horizontalStart=word&4095;horizontalEnd=(word>>>12)&4095;}
            case 7 -> {verticalStart=word&1023;verticalEnd=(word>>>10)&1023;}
            case 8 -> gpuStatus=(gpuStatus&~0x7f4000)|((word&63)<<17)|((word&64)<<10);
            case 9 -> {}
            default -> {
                if(op>=16 && op<=31){int query=word&15;gpuRead=switch(query){case 2->environment[2];case 3->environment[3];case 4->environment[4];case 5->environment[5];case 7->2;case 8->0;default->gpuRead;};}
                // No such GP1 command: the console ignores it, so the session carries on.
                else ignoredCommand("gpu.gp1.ignored",op,word);
            }
        }
    }
    /** Nominal video-clock scheduling; instruction stalls and interlaced half-lines remain approximate. */
    int clocksToEvent(Timers timers){
        if(!videoInitialized || (gpuStatus&0x01000000)!=0)return 1;
        boolean pal=(gpuStatus&0x100000)!=0;int period=pal?6810:6825;
        int boundary=period;if(halfCycle<horizontalStart*2)boundary=Math.min(boundary,horizontalStart*2);if(halfCycle<horizontalEnd*2)boundary=Math.min(boundary,horizontalEnd*2);
        long halves=Math.max(1,boundary-halfCycle);int dots=timers.dotClocksToEvent();
        if(dots!=Integer.MAX_VALUE){int div=(gpuStatus&0x10000)!=0?7:switch((gpuStatus>>>17)&3){case 0->10;case 1->8;case 2->5;default->4;};halves=Math.min(halves,(long)dots*div*2-dotHalfCycles);}
        long numerator=((halves+1)/2)*33868800-videoRemainder,frequency=pal?53203425:53693175;
        return (int)Math.max(1,(numerator+frequency-1)/frequency);
    }
    public void tickVideo(Bus bus,int cpuCycles){
        if((gpuStatus&0x01000000)!=0)bus.raiseInterrupt(1);
        boolean pal=(gpuStatus&0x100000)!=0;
        videoRemainder+=(long)cpuCycles*(pal?53203425:53693175);
        int remaining=(int)(videoRemainder/33868800)*2;videoRemainder%=33868800;
        if(!videoInitialized){videoInitialized=true;hblank=halfCycle<horizontalStart*2 || halfCycle>=horizontalEnd*2;vblank=line<verticalStart || line>=verticalEnd;bus.timers.hblank(hblank);bus.timers.vblank(vblank);}
        int period=pal?6810:6825,totalLines=pal?314:263;
        int divider=(gpuStatus&0x10000)!=0?7:switch((gpuStatus>>>17)&3){case 0->10;case 1->8;case 2->5;default->4;};
        while(remaining>0){
            int boundary=period;if(halfCycle<horizontalStart*2)boundary=Math.min(boundary,horizontalStart*2);if(halfCycle<horizontalEnd*2)boundary=Math.min(boundary,horizontalEnd*2);
            int amount=Math.min(remaining,boundary-halfCycle);
            if(amount<=0){halfCycle=0;line=(line+1)%totalLines;continue;}
            halfCycle+=amount;remaining-=amount;dotHalfCycles+=amount;
            int dots=dotHalfCycles/(divider*2);dotHalfCycles%=divider*2;if(dots>0)bus.timers.dotClocks(dots);
            if(halfCycle>=period){halfCycle=0;line++;if(line>=totalLines){line=0;fields++;field=!field;}}
            boolean nextHblank=horizontalStart>=horizontalEnd || halfCycle<horizontalStart*2 || halfCycle>=horizontalEnd*2;
            boolean nextVblank=verticalStart>=verticalEnd || line<verticalStart || line>=verticalEnd;
            if(nextHblank!=hblank){hblank=nextHblank;bus.timers.hblank(hblank);}
            if(nextVblank!=vblank){vblank=nextVblank;bus.timers.vblank(vblank);if(vblank){vblanks++;bus.raiseInterrupt(0);}}
        }
        boolean interlace=(gpuStatus&0x400000)!=0;
        gpuStatus=(gpuStatus&0x7fffdfff)|((interlace?field:(line&1)!=0)?0x80000000:0)|(interlace?(field?0x2000:0):0x2000);
    }
    private void store(int address,int value,int mask){if((mask&2)==0 || (vram[address]&0x8000)==0)vram[address]=value|((mask&1)<<15);}
    public String diagnostic(){sync();return "GPU: "+raster.primitives+" primitives, "+raster.pixels+" pixels; display "+displayX+","+displayY+"; status "+Integer.toHexString(gpuStatus);}
    public record Frame(int width,int height,int[] pixels){}
    /** Selected display buffer, including packed 24-bit video frames. */
    public Frame displayFrame(){
        if(internalScale>1||textureMetrics()[1]!=0){flushUpload();int[] state=displayState(false);FutureTask<Frame> task=new FutureTask<>(()->hardware.capture(state));submit(task::run);try{return task.get();}catch(InterruptedException e){Thread.currentThread().interrupt();throw new IllegalStateException(e);}catch(ExecutionException e){throw new IllegalStateException(e.getCause());}}
        sync(true);int[] s=displayState(false);return captureFrame(s[0],s[1],s[2],s[3],s[4],s[5],s[6]);
    }
    /** Ordered scanout without making the CPU wait for rasterization or the pixel copy. */
    public void requestDisplayFrame(java.util.function.Consumer<Frame> receiver){
        flushUpload();
        int[] s=displayState(false);int status=s[0],x=s[1],y=s[2],hs=s[3],he=s[4],vs=s[5],ve=s[6];
        submit(()->{long before=diagnosticsEnabled?System.nanoTime():0;Frame frame;if(internalScale>1||textureMetrics()[1]!=0)frame=hardware.capture(new int[]{status,x,y,hs,he,vs,ve,0});else{readHardware();frame=captureFrame(status,x,y,hs,he,vs,ve);}if(diagnosticsEnabled)diagnosticScanout+=System.nanoTime()-before;receiver.accept(frame);});
    }
    /** GPU scanout into a persistent texture and an Android window surface; null means no host pixel copy. */
    public void requestSurfaceFrame(android.view.Surface surface,boolean filter,java.util.function.Consumer<Frame> receiver){requestSurfaceFrame(surface,filter,receiver,null);}
    public void restorePresentation(android.view.Surface surface,boolean filter,java.util.function.Consumer<Frame> receiver){requestSurfaceFrame(surface,filter,receiver,null,false);}
    public void requestSurfaceFrame(android.view.Surface surface,boolean filter,java.util.function.Consumer<Frame> receiver,EngineLog.Frame timing){requestSurfaceFrame(surface,filter,receiver,timing,true);}
    /** Finish every guest draw in order, without waiting for an unnecessary host display buffer. */
    public void completeFrameWithoutPresentation(java.util.function.Consumer<Frame> receiver,EngineLog.Frame timing){
        completeFrameWithoutPresentation(receiver,timing,"fast_forward_skip");
    }
    public void completeFrameWithoutPresentation(java.util.function.Consumer<Frame> receiver,EngineLog.Frame timing,String reason){
        flushUpload();int[] state=displayState(false);
        submit(()->{
            replayBoundary(state);
            if(performanceEnabled){Performance previous=performance;performance=new Performance(0,previous.width(),previous.height(),previous.scale());}
            if(timing!=null){timing.gpuBegin(renderer,state);timing.presentationSequence(reason,0);}
            try{receiver.accept(null);}finally{if(timing!=null)timing.complete();}
        });
    }
    private void requestSurfaceFrame(android.view.Surface surface,boolean filter,java.util.function.Consumer<Frame> receiver,EngineLog.Frame timing,boolean extras){
        flushUpload();int[] state=displayState(filter);float[] window=displayWindow(gpuStatus,horizontalStart,horizontalEnd,verticalStart,verticalEnd);long queued=System.nanoTime();
        FrameGeneration.Plan plan=frameGenerationPlan(state,extras);
        StereoDepth.field();Pgxp.field();
        presentsWaiting.incrementAndGet();
        submit(()->{
            presentsWaiting.decrementAndGet();
            replayBoundary(state);
            applyWindow(window);
            StereoDepth.prepare(state);
            long started=System.nanoTime(),cpuStarted=threadCpu(),convert=0;
            long perfStart=performanceEnabled?System.nanoTime():0;
            java.util.function.Consumer<Frame> completed=perfStart==0?receiver:frame->{measurePresentation(perfStart,state);receiver.accept(frame);};
            reconcileShaderPresentation();
            boolean profiling=journal!=null&&journal.enabled();
            if(hardware!=null)hardware.configureProfiling(profiling);if(vulkan!=null)vulkan.configureProfiling(profiling);
            if(profiling){long now=System.nanoTime();if(now>=nextNativeSnapshot){
                lastNativeTiming=java.util.Map.of("hardware",hardware==null?java.util.Map.of("available",false):hardware.nativeTimings(),"presentation",vulkan==null?java.util.Map.of("available",false):vulkan.nativeTimings());
                journal.event(EngineLog.INFO,"gpu.native.snapshot",lastNativeTiming);nextNativeSnapshot=now+500000000L;
            }}
            if(timing!=null)timing.gpuBegin(renderer,state);
            int decision=presentationDecision(state,extras);
            ShaderChain.phase(decision==PresentationPolicy.SHADER?highRefresh.multiple:1,1,presentationRate,shaderAspect);
            if(timing!=null)timing.presentationSequence(decision==PresentationPolicy.BFI?"bfi":decision==PresentationPolicy.SHADER?"shader_subframes":"normal",decision==PresentationPolicy.BFI||decision==PresentationPolicy.SHADER?highRefresh.multiple:1);
            try{
                if(internalScale>1||(hardwareDrawing&&hardware!=null&&vulkan!=null)){
                    if(surface!=null&&surface.isValid())try(EngineLog.Span span=timing==null?null:timing.stage((state[0]&0x200000)!=0?(vulkan!=null?"gpu.present.vulkan.movie24":"gpu.present.gles.movie24"):vulkan!=null?"gpu.present.vulkan.shared":"gpu.present.gles.hd")){
                        boolean accepted;
                        try{accepted=presentWithGeneration(surface,plan,vulkan!=null?vulkan:hardware,()->vulkan!=null?hardware.presentResolved(surface,state,vulkan.nativeHandle()):hardware.present(surface,state),timing);}
                        catch(RuntimeException error){if(baseVulkanOutput||vulkan==null)throw error;shaderPresentationFailed(error);accepted=hardware.present(surface,state);}
                        if(timing!=null)timing.presentation(accepted);
                    }
                    presentExtra(surface,decision,timing);completed.accept(null);return;
                }
                if(vulkan!=null){
                    long converting=System.nanoTime();
                    try(EngineLog.Span span=timing==null?null:timing.stage("gpu.scanout.convert")){
                        if(vulkanFrames.matches(softwareVramRevision,state))vulkanFrames.reused();
                        else{Frame previous=vulkanFrames.frame();vulkanFrames.update(softwareVramRevision,state,captureFrame(state[0],state[1],state[2],state[3],state[4],state[5],state[6],previous==null?null:previous.pixels()));}
                    }
                    convert=System.nanoTime()-converting;
                    Frame frame=vulkanFrames.frame();try{if(surface!=null&&surface.isValid())try(EngineLog.Span span=timing==null?null:timing.stage("gpu.present.vulkan")){boolean accepted=presentWithGeneration(surface,plan,vulkan,()->vulkan.present(surface,frame,filter,vulkanFrames.token()),timing);if(timing!=null)timing.presentation(accepted);}presentExtra(surface,decision,timing);completed.accept(null);}catch(RuntimeException e){if(journal!=null)journal.error("gpu.present.vulkan",e);vulkan.close();vulkan=null;renderer="Software (Vulkan unavailable)";completed.accept(frame);}
                }else if(hardware!=null){if(surface!=null&&surface.isValid()){
                    if(!hardwareDrawing)try(EngineLog.Span span=timing==null?null:timing.stage("gpu.upload.gles")){hardware.setDisplayVram(vram,state,softwareVramRevision);}
                    try(EngineLog.Span span=timing==null?null:timing.stage("gpu.present.gles")){boolean accepted=presentWithGeneration(surface,plan,hardware,()->hardware.present(surface,state),timing);if(timing!=null)timing.presentation(accepted);}
                }presentExtra(surface,decision,timing);completed.accept(null);}else try(EngineLog.Span span=timing==null?null:timing.stage("gpu.scanout.software")){Frame frame=captureFrame(state[0],state[1],state[2],state[3],state[4],state[5],state[6]);if(plan==null||plan.ordinary())completed.accept(frame);else presentSoftwareWithGeneration(surface,plan,frame,filter,completed);}
            }finally{recordPresent(queued,started,convert,System.nanoTime(),threadCpu()-cpuStarted);if(timing!=null)timing.complete();}
        });
    }
    private void readHardware(){if(hardware!=null && hardwareDrawing && hardwareDirty){hardware.readVram(vram);hardwareDirty=false;}}
    private Frame captureFrame(int gpuStatus,int displayX,int displayY,int horizontalStart,int horizontalEnd,int verticalStart,int verticalEnd){
        return captureFrame(gpuStatus,displayX,displayY,horizontalStart,horizontalEnd,verticalStart,verticalEnd,null);
    }
    // Only the Vulkan GPU worker owns/reuses this storage. Captures still get independent arrays.
    private Frame captureFrame(int gpuStatus,int displayX,int displayY,int horizontalStart,int horizontalEnd,int verticalStart,int verticalEnd,int[] reusable){
        int divider=(gpuStatus&0x10000)!=0?7:switch((gpuStatus>>>17)&3){case 0->10;case 1->8;case 2->5;default->4;};
        int width=Math.max(1,Math.min(1024,(horizontalEnd-horizontalStart)/divider));
        int height=Math.max(1,Math.min(512,(verticalEnd-verticalStart)*((gpuStatus&0x480000)==0x480000?2:1)));
        int[] out=reusable!=null&&reusable.length==width*height?reusable:new int[width*height];
        if((gpuStatus&0x800000)!=0){Arrays.fill(out,0xff000000);return new Frame(width,height,out);}
        boolean rgb24=(gpuStatus&0x200000)!=0;
        if(!rgb24){
            for(int y=0;y<height;y++){
                int row=((displayY+y)&511)*1024,destination=y*width;
                for(int x=0;x<width;x++)out[destination+x]=DISPLAY_COLORS[vram[row+((displayX+x)&1023)]&65535];
            }
        }else{
            for(int y=0;y<height;y++)for(int x=0;x<width;x++){
                int row=((displayY+y)&511)*1024,byteX=displayX*2+x*3;
                int r=vram[row+((byteX>>>1)&1023)]>>>((byteX&1)*8)&255;byteX++;
                int g=vram[row+((byteX>>>1)&1023)]>>>((byteX&1)*8)&255;byteX++;
                int b=vram[row+((byteX>>>1)&1023)]>>>((byteX&1)*8)&255;
                out[y*width+x]=0xff000000|(r<<16)|(g<<8)|b;
            }
        }
        return new Frame(width,height,out);
    }
    private static int argb(int p){int r=p&31,g=(p>>>5)&31,b=(p>>>10)&31;return 0xff000000|((r<<3|r>>>2)<<16)|((g<<3|g>>>2)<<8)|(b<<3|b>>>2);}
    private boolean staleTopLines;
    /** See {@link GameFixes#staleTopLines}. */
    public void fixStaleTopLines(boolean on){staleTopLines=on;}
    /**
     * Both 256-wide frame buffers, on every "screen off" command. The game repeats it each frame while blanked, and
     * its old menu still draws once after the first, so clearing only then leaves the bar.
     */
    private void clearTopLines(){for(int y=0;y<512;y+=256){int xy=y<<16;vramDirty.addWrapped(0,y,256,8);submit(()->fill(0x02000000,xy,8<<16|256));}}
    private void fill(int c, int xy, int wh) {
        StereoDepth.fill(xy,wh);
        if(replayRecorder!=null)recordReplay(GpuReplay.FILL,new int[]{c,xy,wh});
        if(hardware!=null && hardwareDrawing){hardware.fill(c,xy,wh);hardwareDirty=true;return;}
        int x = xy & 0x3f0, y = (xy >>> 16) & 511;
        int w = ((wh & 1023) + 15) & ~15, h = (wh >>> 16) & 511;
        if(w==0||h==0)return;
        int r = (c & 255) >>> 3, g = ((c >>> 8) & 255) >>> 3, b = ((c >>> 16) & 255) >>> 3;
        int pixel=r|(g<<5)|(b<<10);
        int first=Math.min(w,1024-x),wrapped=w-first;
        for(int j=0;j<h;j++){
            int row=((y+j)&511)*1024;
            Arrays.fill(vram,row+x,row+x+first,pixel);
            if(wrapped!=0)Arrays.fill(vram,row,row+wrapped,pixel);
        }
        softwareVramRevision++;
    }
    public void sync(){sync(false);}
    void prepareSnapshot(){sync(true);}
    // Runahead: VRAM at hold(), put back by release(). Both are queued like drawing, so neither waits for the GPU.
    private int[] heldVram;
    private boolean held;
    private long heldReads;
    /** Takes the renderer's memory for hold() now; false if it has none to give, and runahead must stay off. */
    public boolean prepareHold(){
        boolean[] ready={true};flushUpload();
        submit(()->{try{if(hardware!=null&&hardwareDrawing)hardware.hold(false);else if(heldVram==null)heldVram=new int[vram.length];}catch(RuntimeException|OutOfMemoryError e){ready[0]=false;if(journal!=null)journal.error("gpu.runahead",e);}});
        sync();return ready[0];
    }
    void hold(){
        flushUpload();heldReads=readbackSyncs;
        submit(()->{held=true;replayRecorder=null;if(hardware!=null&&hardwareDrawing)hardware.hold(false);else{if(heldVram==null)heldVram=new int[vram.length];System.arraycopy(vram,0,heldVram,0,vram.length);}});
    }
    void release(){
        flushUpload();readSynchronized=false;
        // vram[] mirrors the GPU as of its last download; one made while running ahead is of the wrong field.
        if(readbackSyncs!=heldReads)vramDirty.all();
        submit(()->{held=false;if(hardware!=null&&hardwareDrawing){hardware.hold(true);hardwareDirty=true;}else{System.arraycopy(heldVram,0,vram,0,vram.length);softwareVramRevision++;}});
    }
    /** VRAM is left out of runahead's snapshot: the renderer keeps it. */
    Object heldElsewhere(){return vram;}
    void restoreSnapshot(){readSynchronized=false;vramDirty.all();submitDirect(()->{replayRecorder=null;softwareVramRevision++;if(hardware!=null && hardwareDrawing){hardware.setVram(vram);hardwareDirty=false;}});sync();}
    private void sync(boolean readback) {
        try(EngineLog.Span span=journal==null?null:journal.watch(readback?"gpu.sync.readback":"gpu.sync.commands",EngineLog.DEBUG,8_000_000L)){
        flushUpload();flushDrawBatch();
        if(readback)submitDirect(this::readHardware);
        if (worker != null) {
            FutureTask<Void> fence = new FutureTask<>(() -> null); worker.execute(fence);
            try { fence.get(); }
            catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new IllegalStateException(e); }
            catch (ExecutionException e) { throw new IllegalStateException(e); }
        }
        check();
        }
    }
    public int[] snapshot() {
        sync(true);int[] out=new int[vram.length];
        for(int i=0;i<out.length;i++){int p=vram[i],r=p&31,g=(p>>>5)&31,b=(p>>>10)&31;out[i]=0xff000000|((r<<3|r>>>2)<<16)|((g<<3|g>>>2)<<8)|(b<<3|b>>>2);}
        return out;
    }
    // A failure the caller already received is not thrown again on close: rethrowing that same
    // exception from try-with-resources replaced it with "Self-suppression not permitted".
    @Override public void close() {boolean reported=failureReported;try{sync();}catch(RuntimeException e){if(e!=failure||!reported)throw e;}finally{
        Runnable cleanup=()->{if(cpuFrameGeneration!=null)try{cpuFrameGeneration.close();}finally{cpuFrameGeneration=null;}try{if(textures!=null)try{textures.close();}finally{textures=null;}}finally{try{if(hardware!=null)try{hardware.close();}finally{hardware=null;}}finally{if(vulkan!=null)try{vulkan.close();}finally{vulkan=null;}}}};
        if(worker!=null){FutureTask<Void> close=new FutureTask<>(cleanup,null);try{worker.execute(close);close.get();}catch(InterruptedException e){Thread.currentThread().interrupt();}catch(ExecutionException e){throw new IllegalStateException(e);}finally{worker.shutdown();}}
        else cleanup.run();
    }}
}
