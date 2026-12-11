package dev.psxlab.core;
import org.junit.Test;
import static org.junit.Assert.*;
public class AudioAwareFramePacerTest {
    @Test public void startupFillsAtTwiceSpeedInsteadOfUnpaced(){AudioAwareFramePacer p=new AudioAwareFramePacer(0,0);assertEquals(8332333,p.waitNanos(564480,1000,0));assertEquals(0,p.waitNanos(1128960,2000,4096));}
    @Test public void healthyAudioPreservesStableVideoDeadline(){AudioAwareFramePacer p=new AudioAwareFramePacer(0,0);p.waitNanos(0,0,4096);assertEquals(15666666,p.waitNanos(564480,1000000,4096));}
    @Test public void starvationRecoversAtTwiceSpeed(){AudioAwareFramePacer p=new AudioAwareFramePacer(0,0);p.waitNanos(0,0,4096);assertEquals(0,p.waitNanos(564480,1000000,1000));assertEquals(7333333,p.waitNanos(1128960,2000000,3000));assertEquals(0,p.waitNanos(1693440,3000000,4096));}
    @Test public void slowRefillIsNeverMadeUpBySleeping(){AudioAwareFramePacer p=new AudioAwareFramePacer(0,0);p.waitNanos(0,0,4096);p.waitNanos(564480,1000000,1000);assertEquals(0,p.waitNanos(1128960,200000000,1500));assertEquals(8333333,p.waitNanos(1693440,200000000,1500));}
    @Test public void restoredBufferDoesNotCauseLongCompensatingSleep(){AudioAwareFramePacer p=new AudioAwareFramePacer(0,0);p.waitNanos(100,1000000000,4096);assertEquals(15666666,p.waitNanos(564580,1001000000,4096));}
    @Test public void excessiveStartupLeadIsDrainedWithoutCatchupBurst(){
        AudioAwareFramePacer p=new AudioAwareFramePacer(0,0);p.waitNanos(0,0,4096);
        // A frame that finished exactly on its deadline is held back by one drain step only.
        assertEquals(AudioAwareFramePacer.DRAIN_STEP,p.waitNanos(564480,16666666,8192));
        // Once the excess has drained, the next frame retains its normal
        // spacing rather than rushing to recover the added wait.
        assertEquals(16666667,p.waitNanos(1128960,17666666,4096));
    }
    @Test public void excessLeadNeverDoublesAFrame(){
        // The queue a resume leaves behind (12719 frames in a field report): every frame while it
        // drains must stay within a drain step of the normal period, however early its work ended.
        AudioAwareFramePacer p=new AudioAwareFramePacer(0,0);p.waitNanos(0,0,4096);
        long cycles=0,now=0,audio=12719;int frames=0;
        while(audio>6144){
            cycles+=564480;long work=8000000;now+=work;
            long wait=p.waitNanos(cycles,now,audio);
            assertTrue("frame "+frames+" took "+(work+wait),work+wait<=16666667+AudioAwareFramePacer.DRAIN_STEP);
            now+=wait;audio-=AudioAwareFramePacer.DRAIN_STEP*44100/1000000000L;frames++;
        }
        assertTrue(frames>100);
    }
    @Test public void healthyDspBurstsDoNotTriggerExcessLeadCorrection(){
        AudioAwareFramePacer p=new AudioAwareFramePacer(0,0);p.waitNanos(0,0,4096);
        assertEquals(15666666,p.waitNanos(564480,1000000,6144));
        assertEquals(15666666,p.waitNanos(1128960,17666667,2048),1);
    }
}
