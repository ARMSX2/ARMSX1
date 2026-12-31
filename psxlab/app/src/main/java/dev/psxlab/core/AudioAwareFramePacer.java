package dev.psxlab.core;

/** Keep video deadlines stable; temporarily rebuild audio lead after starvation.
 * Output tempo never directly sets CPU speed. */
public final class AudioAwareFramePacer {
    /** Refill pace: fast enough to rebuild the lead in about 0.1 s, without the burst of fast
     * motion (and CPU spike) an unpaced refill caused on fast phones after every pause. */
    static final long REFILL_SPEED=2;
    /** Most one frame is held back to drain excess queued audio: about 6% of a frame. The drain used
     * to be a flat sleep of up to 20 ms on top of the frame's own work, which turned every frame it
     * touched into a 28-36 ms one. After a pause, a state load or fast-forward (Android's track
     * restarts with its playback head stalled, so the queue swells to 250 ms or more) that was ten
     * or so frames in a row at half speed; in steady play, where the queue sits only a few
     * milliseconds under the threshold on devices with a large track buffer, it was a single doubled
     * frame every few seconds. A millisecond a frame drains the same excess over a couple of seconds
     * with no visible step. */
    static final long DRAIN_STEP=1000000L;
    private final FramePacer clock,refill;
    /** Audio to keep queued, in 44.1 kHz frames; refills start at half of it and draining at one and a half times. */
    private final int target;
    private long refillStarted;
    private boolean refilling=true;
    public AudioAwareFramePacer(long cycles,long now){this(cycles,now,AudioClockPacer.TARGET_FRAMES);}
    public AudioAwareFramePacer(long cycles,long now,int target){this.target=target;clock=new FramePacer(cycles,now);refill=new FramePacer(cycles,now);refillStarted=now;}
    public long waitNanos(long cycles,long now,long audioFrames){
        if(audioFrames<target/2&&!refilling){refilling=true;refill.reset(cycles,now);refillStarted=now;}
        if(refilling){
            clock.reset(cycles,now);if(audioFrames>=target){refilling=false;return 0;}
            // A late refill re-anchors itself; never wait to make up for that.
            long due=refill.deadline(cycles,now);if(due==now){refillStarted=now;return 0;}
            return Math.max(0,refillStarted+(due-refillStarted)/REFILL_SPEED-now);
        }
        // Android's output warm-up can add a permanent lead after startup.
        // Leave normal 40 ms DSP bursts alone, but let excessive queued audio
        // catch up instead of preserving that initial speech delay forever.
        if(audioFrames>target*3/2){
            // The frame's normal deadline, plus a small step that later frames do not win back.
            long base=Math.max(0,clock.deadline(cycles,now)-now);
            long extra=Math.min(DRAIN_STEP,(audioFrames-target)*1000000000L/44100);
            clock.delay(extra);return base+extra;
        }
        return Math.max(0,clock.deadline(cycles,now)-now);
    }
}
