package dev.psxlab.core;
import org.junit.Test;
import static org.junit.Assert.*;
public class RewindBufferTest {
    /** A loop that keeps counting in RAM, so every moment differs and a wrong one shows. */
    private static Cpu counter(Bus bus){
        int[] code={0x3c088001,0x8d090000,0x25290001,0xad090000,0x08000401,0};
        for(int i=0;i<code.length;i++)bus.dmaWrite32(0x1000+i*4,code[i]);
        Cpu cpu=new Cpu(bus);cpu.jump(0x80001000);return cpu;
    }
    @Test public void steppingBackReturnsToEachMomentAndThenHoldsTheOldest()throws Exception{
        try(Gpu gpu=new Gpu(false)){
            Bus bus=new Bus(gpu,new PadState(),false);Cpu cpu=counter(bus);RewindBuffer history=new RewindBuffer(64<<20);history.configure(10,2,60);
            byte[][] states=new byte[3][];
            for(int i=0;i<3;i++){cpu.run(5000);history.capture(cpu,bus,gpu);states[i]=SaveState.capture(cpu,bus,gpu,"game");}
            cpu.run(5000);byte[] later=SaveState.capture(cpu,bus,gpu,"game");assertNotEquals(java.util.Arrays.hashCode(states[2]),java.util.Arrays.hashCode(later));
            for(int want:new int[]{1,0,0}){assertTrue(history.stepBack(cpu,bus,gpu));assertArrayEquals("moment "+want,states[want],SaveState.capture(cpu,bus,gpu,"game"));}
            // Playing on from a restored moment gives exactly what the first run gave.
            cpu.run(5000);assertArrayEquals(states[1],SaveState.capture(cpu,bus,gpu,"game"));
        }
    }
    @Test public void unchangedMemoryIsSharedAndTheLimitsHold()throws Exception{
        try(Gpu gpu=new Gpu(false)){
            Bus bus=new Bus(gpu,new PadState(),false);Cpu cpu=counter(bus);RewindBuffer history=new RewindBuffer(64<<20);history.configure(2,2,60);
            history.capture(cpu,bus,gpu);long first=history.bytesHeld();
            for(int i=0;i<9;i++){cpu.run(5000);history.capture(cpu,bus,gpu);}
            assertEquals(4,history.moments());assertTrue(first>4<<20);assertTrue("held "+history.bytesHeld(),history.bytesHeld()<first+4*200_000);
            RewindBuffer small=new RewindBuffer(1);small.capture(cpu,bus,gpu);cpu.run(5000);small.capture(cpu,bus,gpu);assertEquals(1,small.moments());
            history.clear();assertFalse(history.stepBack(cpu,bus,gpu));assertEquals(0,history.bytesHeld());
        }
    }
}
