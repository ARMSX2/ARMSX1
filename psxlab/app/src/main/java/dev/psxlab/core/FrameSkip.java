package dev.psxlab.core;

/** The frame-skip setting: which fields reach the screen. Emulation, timing and sound are never touched. */
public final class FrameSkip {
    /** Adaptive never drops two in a row: half the motion is choppy, less looks like a freeze. */
    public static final int ADAPTIVE=-1;
    /** How far behind, in fields, before adaptive mode gives a picture up; pacing jitter stays under it. */
    private static final double LATE=1.15;
    private int count;
    private boolean dropped;
    /** One call per field. work is how long the field took to emulate and submit, period how long it may take. */
    public boolean show(int mode,long work,long period){
        if(mode==0){count=0;dropped=false;return true;}
        if(mode<0){dropped=!dropped&&period>0&&work>period*LATE;return !dropped;}
        boolean show=count==0;count=(count+1)%(Math.min(5,mode)+1);return show;
    }
}
