package dev.psxlab.core;

/** Regulate source lead against consumed audio, rather than an independent wall clock. */
public final class AudioClockPacer {
    public static final int TARGET_FRAMES=4096;
    /** The buffer the settings call 90 ms is the 93 ms the engine is tuned for. */
    public static final int DEFAULT_MS=90;
    /** Queued audio for a buffer setting, 40-150 ms; anything else is the default. */
    public static int targetFrames(int milliseconds){
        return milliseconds==DEFAULT_MS||milliseconds<40||milliseconds>150?TARGET_FRAMES:milliseconds*441/10;
    }
    public static long waitNanos(long bufferedFrames){
        long excess=bufferedFrames-TARGET_FRAMES;
        if(excess<=128)return 0;
        return excess>=177?4000000L:excess*1000000000L/44100;
    }
}
