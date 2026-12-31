package dev.psxlab;

import static org.junit.Assert.*;
import dev.psxlab.core.*;
import org.junit.Test;

public class AudioOptionsTest {
    @Test public void bufferSettingMapsToQueuedFrames(){
        assertEquals(4096,AudioClockPacer.targetFrames(90));assertEquals(2205,AudioClockPacer.targetFrames(50));assertEquals(6615,AudioClockPacer.targetFrames(150));
        // Values the app never offers keep the tuned default.
        for(int bad:new int[]{-1,0,20,151,99999})assertEquals(4096,AudioClockPacer.targetFrames(bad));
    }
    @Test public void pacingFollowsTheChosenBuffer(){
        AudioAwareFramePacer p=new AudioAwareFramePacer(0,0,6615);
        // Still refilling at what the default calls full, steady once its own target is reached.
        assertTrue(p.waitNanos(564480,1000,4096)<9_000_000);assertEquals(0,p.waitNanos(1128960,2000,6615));
        assertEquals(16_666_667,p.waitNanos(1693440,2000,6615),2000);
        // The default would drain this queue; this one is within its band.
        assertTrue(p.waitNanos(2257920,16_670_000,8000)<=16_700_000);
    }
    @Test public void amplifyingClipsInsteadOfWrapping(){
        assertEquals(1234,AudioOutput.amplify((short)1234,1));assertEquals(20000,AudioOutput.amplify((short)10000,2));
        assertEquals(32767,AudioOutput.amplify((short)30000,2));assertEquals(-32768,AudioOutput.amplify((short)-30000,2));
    }
}
