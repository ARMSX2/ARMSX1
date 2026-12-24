package dev.psxlab.core;

/**
 * Side-by-side 3D output for AR glasses. The GTE notes each projected vertex's depth (libpsxcore); GPU
 * packets look it up again on the emulation thread; the GPU worker draws a depth picture of video memory
 * beside the real one (libpsxgpu, stereo_depth.h) and the Vulkan display makes both eyes' views from it.
 * Display only: it never reaches the emulated machine or a save state.
 */
public final class StereoDepth {
    /** AUTO picks FULL on a double-wide display (3840x1080) and HALF on any other. */
    public static final int OFF=0,AUTO=1,HALF=2,FULL=3;
    private static volatile boolean active;
    private static boolean fresh;            // GPU worker
    private StereoDepth(){}
    /** strength: furthest shift between the eyes as a fraction of the picture's width; popOut: 0..1. */
    public static synchronized void configure(int layout,float strength,float popOut){
        if(!NativeRasterizer.AVAILABLE||!NativeCore.AVAILABLE)return;
        boolean on=layout!=OFF&&recordNative(true);
        configureNative(on?layout:OFF,strength,popOut);
        if(!on)recordNative(false);
        active=on;
    }
    public static boolean active(){return active;}
    public static String status(){
        if(!NativeRasterizer.AVAILABLE||!NativeCore.AVAILABLE)return "Unavailable: the native engine code is missing";
        if(!active)return "3D output is off";
        return flatNative()?"On. This screen has no 3D information, so it is shown flat":"On, showing depth";
    }
    /** Emulation thread, once per shown field. */
    static void field(){if(active)fieldNative();}
    /** Emulation thread: depths for a batch about to be queued, or null. */
    static int[] match(int[] commands,int primitives){return active?matchNative(commands,primitives):null;}
    static void batch(int[] commands,int[] depths,int primitives){if(depths!=null&&on())batchNative(commands,depths,primitives);}
    static void fill(int xy,int wh){if(on())fillNative(xy,wh);}
    static void copy(int from,int to,int wh){if(on())copyNative(from,to,wh);}
    static void upload(int start,int x,int y,int width,int total){if(start==0&&on())uploadNative(x,y,width,(total+width-1)/width);}
    static void prepare(int[] state){if(on())prepareNative(state);}
    /** What was drawn while 3D was off is unknown, so switching it on starts from an empty picture. */
    private static boolean on(){boolean now=active;if(now&&!fresh)resetNative();fresh=now;return now;}
    private static native boolean recordNative(boolean enabled);
    private static native void fieldNative();
    private static native int[] matchNative(int[] commands,int primitives);
    private static native void configureNative(int layout,float strength,float popOut);
    private static native boolean flatNative();
    private static native void resetNative();
    private static native void batchNative(int[] commands,int[] depths,int primitives);
    private static native void fillNative(int xy,int wh);
    private static native void copyNative(int from,int to,int wh);
    private static native void uploadNative(int x,int y,int width,int height);
    private static native void prepareNative(int[] state);
}
