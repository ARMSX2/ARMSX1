package dev.psxlab.core;

import static org.junit.Assert.*;
import java.util.*;
import org.junit.Test;

public class RumbleOutputTest {
    private final List<String> calls=new ArrayList<>();
    private final PadState[] pads={new PadState(),new PadState()};
    private final RumbleOutput output=new RumbleOutput(2);
    private void at(long millis){output.update(pads,millis*1_000_000L,(player,large,small)->calls.add(player+":"+large+","+small));}
    private List<String> take(){List<String> copy=List.copyOf(calls);calls.clear();return copy;}

    @Test public void motorsReachTheRightPlayerAndStop(){
        at(0);assertEquals(List.of(),take());
        pads[1].largeMotor=200;at(16);assertEquals(List.of("1:200,0"),take());
        pads[0].smallMotor=1;at(33);assertEquals(List.of("0:0,255"),take());
        pads[1].largeMotor=0;pads[0].smallMotor=0;at(50);assertEquals(List.of("0:0,0","1:0,0"),take());
        at(66);assertEquals(List.of(),take());
    }
    @Test public void aHeldMotorIsRenewedBeforeTheOneShotEnds(){
        pads[0].largeMotor=90;for(int t=0;t<2500;t+=16)at(t);
        assertEquals(List.of("0:90,0","0:90,0","0:90,0"),take());
    }
    @Test public void aFadingMotorIsNotSentEveryFrame(){
        for(int t=0;t<480;t+=16){pads[0].largeMotor=255-t/4;at(t);}
        int sent=take().size();assertTrue("sent "+sent,sent>=5&&sent<=10);
        pads[0].largeMotor=0;at(481);assertEquals(List.of("0:0,0"),take());
    }
    @Test public void stoppingSilencesOnlyRunningPads(){
        pads[0].largeMotor=10;at(0);take();
        output.stop((player,large,small)->calls.add(player+":"+large+","+small));assertEquals(List.of("0:0,0"),take());
        output.stop((player,large,small)->calls.add("again"));assertEquals(List.of(),take());
    }
}
