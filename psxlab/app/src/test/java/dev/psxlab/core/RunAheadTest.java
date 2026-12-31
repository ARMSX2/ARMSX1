package dev.psxlab.core;
import org.junit.Test;
import static org.junit.Assert.*;
public class RunAheadTest {
    /** Counts in RAM and paints the count into VRAM, so a field that leaks shows in both. */
    private static Cpu painter(Bus bus){
        int[] code={0x3c088001,0x8d090000,0x25290001,0xad090000,0x3c0b1f80,0x3c0a0200,0x01495025,0xad6a1810,0xad601810,0x3c0c0010,0x358c0010,0xad6c1810,0x08000401,0};
        for(int i=0;i<code.length;i++)bus.dmaWrite32(0x1000+i*4,code[i]);
        Cpu cpu=new Cpu(bus);cpu.jump(0x80001000);return cpu;
    }
    private static void field(Cpu cpu,Gpu gpu){long at=gpu.vblanks;while(gpu.vblanks==at)cpu.runToFrame(100000);}
    @Test public void playingAheadLeavesNoTrace()throws Exception{
        try(Gpu plainGpu=new Gpu(false);Gpu gpu=new Gpu(true)){
            Bus plainBus=new Bus(plainGpu,new PadState(),false),bus=new Bus(gpu,new PadState(),false);Cpu plain=painter(plainBus),cpu=painter(bus);
            PadState mouse=new PadState();RunAhead runner=new RunAhead();assertTrue(gpu.prepareHold());int[] samples={0};bus.spu.setAudioSink((pcm,count)->samples[0]+=count);
            for(int i=0;i<6;i++){
                field(plain,plainGpu);field(cpu,gpu);bus.flushClocks();bus.spu.flushAudio();int heard=samples[0];long clock=cpu.instructions;
                runner.begin(cpu,bus,gpu,mouse);for(int n=0;n<=i%3;n++)field(cpu,gpu);bus.spu.flushAudio();assertTrue(cpu.instructions>clock);runner.end(cpu,bus,gpu,mouse);
                assertEquals(clock,cpu.instructions);assertEquals("silent",heard,samples[0]);
                assertArrayEquals("field "+i,SaveState.capture(plain,plainBus,plainGpu,"game"),SaveState.capture(cpu,bus,gpu,"game"));
            }
            assertTrue(samples[0]>0);
        }
    }
}
