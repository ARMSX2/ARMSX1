package dev.psxlab.core;

import static org.junit.Assert.*;
import org.junit.Test;

public class GpuFailureTest {
    private static void inject(Gpu gpu,RuntimeException failure)throws Exception{java.lang.reflect.Field f=Gpu.class.getDeclaredField("failure");f.setAccessible(true);f.set(gpu,failure);}
    /** The launch used try-with-resources: close() threw the same failure and the JVM replaced it with "Self-suppression not permitted". */
    @Test public void closeDoesNotRethrowAFailureTheCallerAlreadyReceived()throws Exception{
        RuntimeException cause=new IllegalStateException("2x HD drawing is unavailable");
        try{
            try(Gpu gpu=new Gpu(false)){inject(gpu,cause);gpu.read();}
            fail("expected the GPU failure");
        }catch(IllegalStateException e){assertSame(cause,e);assertEquals(0,e.getSuppressed().length);}
    }
    @Test public void closeStillReportsAFailureNobodyHasSeen()throws Exception{
        RuntimeException cause=new IllegalStateException("unseen");
        Gpu gpu=new Gpu(false);inject(gpu,cause);
        try{gpu.close();fail("expected the GPU failure");}catch(IllegalStateException e){assertSame(cause,e);}
    }
    /** GP0 F0-FF and unassigned GP1 numbers are no-ops on the console. They used to throw and end the session (Mission: Impossible sends GP0 FF on boot). */
    @Test public void commandsTheConsoleIgnoresDoNotEndTheSession()throws Exception{
        try(Gpu gpu=new Gpu(false)){
            for(int op=0xf0;op<=0xff;op++)gpu.write(op<<24|0xffffff);
            gpu.control(0x0b000000);gpu.control(0x20000000);
            // The stream is still in step: a one-word environment command after them lands.
            gpu.write(0xe1000005);gpu.control(0x10000000);
            assertEquals(5,gpu.status()&0x7ff);
        }
    }
}
