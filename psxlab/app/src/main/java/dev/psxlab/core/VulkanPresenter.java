package dev.psxlab.core;
import android.view.Surface;
/** Vulkan upload/scaling/presentation; game primitives use our native software rasterizer. */
public final class VulkanPresenter implements AutoCloseable,FrameGenerationTarget {
    private long handle;
    private boolean profiling;
    private final NativeTiming timing=new NativeTiming();
    void configureProfiling(boolean enabled){if(handle!=0&&profiling!=enabled){setProfilingNative(handle,enabled);profiling=enabled;if(enabled)timing.reset();}}
    java.util.Map<String,Object> nativeTimings(){return timing.sample(timingsNative(handle));}
    private static native void setProfilingNative(long handle,boolean enabled);
    private static native long[] timingsNative(long handle);

    public VulkanPresenter(){this(1);}
    public VulkanPresenter(int scale){if(!NativeRasterizer.AVAILABLE)throw new IllegalStateException("Native display unavailable");if(scale<1||scale>5)throw new IllegalArgumentException("Invalid HD scale");handle=create(1024*512*scale*scale);}
    boolean present(Surface surface,Gpu.Frame frame,boolean filter){return present(surface,frame,filter,0);}
    boolean present(Surface surface,Gpu.Frame frame,boolean filter,long token){return presentNative(handle,surface,frame.pixels(),frame.width(),frame.height(),filter,token);}
    synchronized long[] counters(){long[] out=new long[9];if(handle!=0)statisticsNative(handle,out);return out;}
    synchronized String statistics(){long[] s=counters();return "Vulkan presented="+s[0]+" reusedSurface="+s[1]+" uploadBytes="+s[2]+" swapchains="+s[3]+" suboptimal="+s[4]+" outdated="+s[5]+" stagingBytes="+s[6]+" stagingAllocated="+s[7]+" stagingAllocations="+s[8];}
    long nativeHandle(){return handle;}
    boolean presentBlack(Surface surface){return presentExtraNative(handle,surface,true);}
    boolean presentSubframe(Surface surface){return presentExtraNative(handle,surface,false);}
    private static native boolean presentExtraNative(long handle,Surface surface,boolean black);
    @Override public void requestCapture(boolean estimate,boolean reset){requestCaptureNative(handle,estimate,reset);}
    @Override public boolean finishCapture(){return finishCaptureNative(handle);}
    @Override public boolean presentGenerated(Surface surface,float t){return presentGeneratedNative(handle,surface,t);}
    @Override public String frameGenerationError(){return handle==0?"":frameGenerationErrorNative(handle);}
    private static native void requestCaptureNative(long handle,boolean estimate,boolean reset);
    private static native boolean finishCaptureNative(long handle);
    private static native boolean presentGeneratedNative(long handle,Surface surface,float t);
    private static native String frameGenerationErrorNative(long handle);
    void configureDisplay(float aspect,boolean stretch,boolean integerScale){configureDisplayNative(handle,aspect,stretch,integerScale);}
    void configureWindow(float[] window){configureWindowNative(handle,window[0],window[1],window[2],window[3]);}
    private static native void configureWindowNative(long handle,float x,float y,float width,float height);
    private static native void configureDisplayNative(long handle,float aspect,boolean stretch,boolean integerScale);
    @Override public synchronized void close(){if(handle!=0){destroy(handle);handle=0;}}
    public static String verify(){if(!NativeRasterizer.AVAILABLE)throw new IllegalStateException("Native display unavailable");return verifyNative();}
    /**
     * The replacement GPU driver to use from the next time Vulkan is opened: an adrenotools driver
     * pack unpacked in directory, whose library is library. Empty strings go back to the system
     * driver. redirect is a writable folder for the driver's own files; hooks is the app's native
     * library folder. A driver that cannot be opened leaves the system one in use (driverStatus).
     */
    public static void setCustomDriver(String directory,String library,String redirect,String hooks){if(NativeRasterizer.AVAILABLE)setCustomDriverNative(directory==null?"":directory,library==null?"":library,redirect==null?"":redirect,hooks==null?"":hooks);}
    /** Which Vulkan driver is in use, or why the chosen one is not. */
    public static String driverStatus(){return NativeRasterizer.AVAILABLE?driverStatusNative():"";}
    private static native void setCustomDriverNative(String directory,String library,String redirect,String hooks);
    private static native String driverStatusNative();
    private static native long create(int maxPixels);
    private static native void destroy(long handle);
    private static native boolean presentNative(long handle,Surface surface,int[] pixels,int width,int height,boolean filter,long token);
    private static native void statisticsNative(long handle,long[] out);
    private static native String verifyNative();
}
