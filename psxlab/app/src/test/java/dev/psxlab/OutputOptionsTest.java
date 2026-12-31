package dev.psxlab;

import static org.junit.Assert.*;
import org.junit.Test;

public class OutputOptionsTest {
    private static int turns(int degrees){return new ArmSxBackend.OutputOptions(true,true,degrees).turns();}
    @Test public void onlyQuarterTurnsRotateThePicture(){
        assertEquals(0,turns(0));assertEquals(1,turns(90));assertEquals(2,turns(180));assertEquals(3,turns(270));
        assertEquals(0,turns(360));assertEquals(3,turns(-90));assertEquals(0,turns(45));
    }
}
