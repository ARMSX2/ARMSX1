package dev.psxlab.core;

import org.junit.Test;
import static org.junit.Assert.*;

public class GameFixesTest {
    private static final int BLUE=0x7c00;
    private static Gpu blueScreen(boolean fix){
        Gpu gpu=new Gpu(false);gpu.fixStaleTopLines(fix);gpu.control(0x03000000);
        for(int word:new int[]{0x02ff0000,0,240<<16|256,0x02ff0000,256<<16,240<<16|256})gpu.write(word);
        return gpu;
    }
    private static int pixel(Gpu gpu,int x,int y)throws Exception{
        java.lang.reflect.Field f=Gpu.class.getDeclaredField("vram");f.setAccessible(true);return ((int[])f.get(gpu))[y*1024+x];
    }
    @Test public void onlyTheAffectedDiscIsFixed(){
        assertTrue(GameFixes.staleTopLines("SLPS_006.92"));assertTrue(GameFixes.staleTopLines("slps-00692"));
        for(String other:new String[]{null,"","SLPS_006.93","SLUS_006.92"})assertFalse(GameFixes.staleTopLines(other));
    }
    @Test public void blankingClearsOnlyTheTopLinesOfBothBuffers()throws Exception{
        try(Gpu gpu=blueScreen(true)){
            assertEquals(BLUE,pixel(gpu,5,3));gpu.control(0x03000001);
            for(int y=0;y<512;y+=256){assertEquals(0,pixel(gpu,0,y));assertEquals(0,pixel(gpu,255,y+7));assertEquals(BLUE,pixel(gpu,5,y+8));}
        }
    }
    @Test public void aLateMenuFrameIsClearedByTheNextBlankCommand()throws Exception{
        try(Gpu gpu=blueScreen(true)){
            gpu.control(0x03000001);for(int word:new int[]{0x02ff0000,0,8<<16|256})gpu.write(word);
            assertEquals(BLUE,pixel(gpu,5,3));gpu.control(0x03000001);assertEquals(0,pixel(gpu,5,3));
        }
    }
    @Test public void showingTheScreenClearsNothing()throws Exception{
        try(Gpu gpu=blueScreen(true)){gpu.control(0x03000000);assertEquals(BLUE,pixel(gpu,5,3));}
    }
    @Test public void otherGamesKeepTheirMemory()throws Exception{
        try(Gpu gpu=blueScreen(false)){gpu.control(0x03000001);assertEquals(BLUE,pixel(gpu,5,3));}
    }
}
