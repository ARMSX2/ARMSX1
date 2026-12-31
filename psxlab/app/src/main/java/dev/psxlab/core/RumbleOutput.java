package dev.psxlab.core;

/**
 * Turns the motor levels games write into host vibration calls. Android vibrations are one-shots, so a level
 * that stays on is sent again before it runs out, and small steps of a fading motor are not worth a call each.
 */
public final class RumbleOutput {
    /** Levels are 0-255 each. */
    public interface Sink { void rumble(int player,int large,int small); }
    /** Host one-shots last three seconds. */
    static final long REPEAT_NANOS=1_000_000_000L;
    static final long STEP_NANOS=50_000_000L;
    private final int[] large,small;
    private final long[] sentAt;
    public RumbleOutput(int players){large=new int[players];small=new int[players];sentAt=new long[players];}
    public void update(PadState[] pads,long now,Sink sink){
        for(int i=0;i<large.length;i++)set(i,pads[i].largeMotor,pads[i].smallMotor!=0?255:0,now,sink);
    }
    public void stop(Sink sink){for(int i=0;i<large.length;i++)set(i,0,0,0,sink);}
    private void set(int player,int nextLarge,int nextSmall,long now,Sink sink){
        boolean running=large[player]!=0||small[player]!=0,wanted=nextLarge!=0||nextSmall!=0;
        if(!running&&!wanted)return;
        if(running&&wanted){
            long age=now-sentAt[player];
            // Starting, stopping and the on/off small motor go out at once; only strength changes wait.
            if(nextLarge==large[player]&&nextSmall==small[player]){if(age<REPEAT_NANOS)return;}
            else if(nextSmall==small[player]&&nextLarge!=0&&large[player]!=0&&age<STEP_NANOS)return;
        }
        large[player]=nextLarge;small[player]=nextSmall;sentAt[player]=now;
        if(sink!=null)sink.rumble(player,nextLarge,nextSmall);
    }
}
