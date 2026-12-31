package dev.psxlab;

import static org.junit.Assert.*;
import org.junit.Test;

public class OutputOptionsTest {
    private static int turns(int degrees){return new ArmSxBackend.OutputOptions(true,true,degrees).turns();}
    @Test public void onlyQuarterTurnsRotateThePicture(){
        assertEquals(0,turns(0));assertEquals(1,turns(90));assertEquals(2,turns(180));assertEquals(3,turns(270));
        assertEquals(0,turns(360));assertEquals(3,turns(-90));assertEquals(0,turns(45));
    }
    @Test public void gunMarkFollowsThePictureAroundTheWindow(){
        assertArrayEquals(new float[]{.125f,0},ArmSxBackend.gunPoint(0,0,1600,900,4f/3f,0),.001f);
        assertArrayEquals(new float[]{0,1},ArmSxBackend.gunPoint(0,1,1600,900,0,0),.001f);
        // Turned a quarter clockwise, the picture's top left is at the window's top right.
        float[] corner=ArmSxBackend.gunPoint(0,0,900,1600,16f/9f,1);assertEquals(1,corner[0],.001f);assertEquals(0,corner[1],.001f);
        assertArrayEquals(new float[]{.875f,1},ArmSxBackend.gunPoint(0,0,1600,900,4f/3f,2),.001f);
    }
}
