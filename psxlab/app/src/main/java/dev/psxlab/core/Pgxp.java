package dev.psxlab.core;

/**
 * PGXP geometry precision. The GTE's rounded-away position and distance of each corner is kept beside the
 * emulated machine (pgxp_vertices.h, libpsxcore), looked up again as draw packets leave for the GPU, and used
 * by the renderers above 1x. Drawing only: it never reaches the emulated machine or a save state.
 */
public final class Pgxp {
    private static volatile boolean active;
    private Pgxp(){}
    public static synchronized void configure(boolean enabled){
        if(NativeCore.AVAILABLE&&NativeRasterizer.AVAILABLE)active=recordNative(enabled)&&enabled;
    }
    public static boolean active(){return active;}
    /** Emulation thread, once per shown field. */
    static void field(){if(active)fieldNative();}
    /** Emulation thread: four corners per primitive for a batch about to be queued, or null. */
    static int[] match(int[] commands,int[] sources,int primitives){return active?matchNative(commands,sources,primitives):null;}
    private static native boolean recordNative(boolean enabled);
    private static native void fieldNative();
    private static native int[] matchNative(int[] commands,int[] sources,int primitives);
}
