package dev.psxlab.core;
import org.junit.Test;
import static org.junit.Assert.*;
public class FrameSkipTest {
    private static String run(int mode,long... work){FrameSkip skip=new FrameSkip();StringBuilder out=new StringBuilder();for(long w:work)out.append(skip.show(mode,w,100)?'1':'0');return out.toString();}
    @Test public void offShowsEverythingAndFixedShowsOneInEvery(){assertEquals("1111",run(0,500,500,500,500));assertEquals("101010",run(1,1,1,1,1,1,1));assertEquals("1000010",run(4,1,1,1,1,1,1,1));}
    @Test public void adaptiveDropsOnlyWhenLateAndNeverTwiceRunning(){assertEquals("1110101",run(FrameSkip.ADAPTIVE,90,100,110,200,200,200,50));}
}
