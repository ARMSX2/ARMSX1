package dev.psxlab.core;
import org.junit.Test;
import static org.junit.Assert.*;
public class PeripheralsTest {
    private static int[] poll(SerialPad pad,int length){pad.deselect();assertTrue(pad.exchange(1).acknowledge());int[] out=new int[length];for(int i=0;i<length;i++){SerialPad.Reply r=pad.exchange(i==0?0x42:0);out[i]=r.value();assertEquals("byte "+i,i<length-1,r.acknowledge());}return out;}
    private static PadState state(int type){PadState s=new PadState();s.controllerType=type;return s;}
    private static final int[] NTSC={608,3168,16,256};
    @Test public void negconReportsTwistAndAnalogButtons(){
        PadState s=state(PadState.NEGCON);s.update(1<<14|1<<13|1<<11|1<<3|1<<0,128,128,200,0);
        assertArrayEquals(new int[]{0x23,0x5a,0xf7,0xd7,200,255,0,0},poll(new SerialPad(s),8));
    }
    @Test public void rumbleNegconTakesConfigurationAndMotors(){
        PadState s=state(PadState.NEGCON_RUMBLE);SerialPad pad=new SerialPad(s);assertEquals(0x23,poll(pad,8)[0]);
        pad.deselect();pad.exchange(1);pad.exchange(0x43);pad.exchange(0);pad.exchange(1);pad.deselect();pad.exchange(1);assertEquals(0xf3,pad.exchange(0x45).value());
    }
    @Test public void gunPointsAtThePictureAndReloadsOffIt(){
        PadState s=state(PadState.GUNCON);SerialPad pad=new SerialPad(s);
        s.aim(0,0);s.tickPointer(NTSC);assertArrayEquals(new int[]{0x63,0x5a,255,255,91,0,16,0},poll(pad,8));
        s.aim(1,1);s.update(1<<14,128,128,128,128);s.tickPointer(NTSC);assertArrayEquals(new int[]{0x63,0x5a,255,0xdf,476&255,1,0,1},poll(pad,8));
        s.update(1<<13,128,128,128,128);assertArrayEquals(new int[]{0x63,0x5a,255,255,1,0,10,0},poll(pad,8));poll(pad,8);assertEquals(0xdf,poll(pad,8)[3]);
        s.update(0,128,128,0,128);float before=s.aim()[0];s.tickPointer(NTSC);assertTrue(s.aim()[0]<before);
    }
    @Test public void mouseGivesMotionOnce(){
        PadState s=state(PadState.MOUSE);SerialPad pad=new SerialPad(s);s.update(1<<14,128,128,255,1);s.tickPointer(NTSC);
        assertArrayEquals(new int[]{0x12,0x5a,255,0xf4,9,256-9},poll(pad,6));assertEquals(0,poll(pad,6)[4]);
    }
    @Test public void changingTheTypeIsSeenAtTheNextPoll(){
        PadState s=state(PadState.DUALSHOCK);SerialPad pad=new SerialPad(s);assertEquals(0x41,poll(pad,4)[0]);s.controllerType=PadState.MOUSE;assertEquals(0x12,poll(pad,6)[0]);
        s.controllerType=PadState.ABSENT;pad.deselect();assertFalse(pad.exchange(1).acknowledge());s.controllerType=PadState.DIGITAL;assertEquals(0x41,poll(pad,4)[0]);
    }
    private static PadState[] players(){PadState[] p=new PadState[8];for(int i=0;i<8;i++){p[i]=state(PadState.DIGITAL);p[i].update(1<<(4+i),128,128,128,128);}return p;}
    private static int[] send(int length,int request){int[] bytes=new int[length];bytes[0]=1;bytes[1]=0x42;bytes[2]=request;for(int i=3;i<length;i+=8)if(length==35)bytes[i]=0x42;return bytes;}
    @Test public void multitapGivesFourPadsAfterBeingAsked(){
        try(Gpu g=new Gpu(false)){Bus b=new Bus(g,new PadState(),false);b.sio0.connect(players(),true,false);
            int[] single=ControllerTest.packet(b,send(5,1));assertEquals(0x41,single[1]);assertEquals(0xef,single[3]);
            int[] all=ControllerTest.packet(b,send(35,0));assertEquals(0x80,all[1]);assertEquals(0x5a,all[2]);
            for(int i=0;i<4;i++){int at=3+i*8;assertEquals(0x41,all[at]);assertEquals(0x5a,all[at+1]);assertEquals(~(1<<(4+i))&65535,all[at+2]|all[at+3]<<8);assertEquals(255,all[at+4]);}
            assertEquals(0x41,ControllerTest.packet(b,send(5,0))[1]);
            // Asking inside the long answer: the next is cut short, the one after is whole again.
            ControllerTest.packet(b,send(5,1));ControllerTest.packet(b,send(35,1));
            long acks=b.sio0.ackPulses;assertEquals(0x80,ControllerTest.packet(b,send(4,1))[1]);assertEquals(3,b.sio0.ackPulses-acks);assertEquals(0x41,ControllerTest.packet(b,send(35,0))[27]);
        }
    }
    @Test public void multitapSlotsCanBePolledOneByOne(){
        try(Gpu g=new Gpu(false)){Bus b=new Bus(g,new PadState(),false);b.sio0.connect(players(),true,false);
            for(int slot=1;slot<=4;slot++){int[] r=ControllerTest.packet(b,slot,0x42,0,0,0);assertEquals(~(1<<(3+slot))&65535,r[3]|r[4]<<8);}
            b.sio0.connect(players(),false,false);assertEquals(255,ControllerTest.packet(b,2,0x42,0,0,0)[1]);
        }
    }
    @Test public void statesFromBeforeTheMultitapStillLoad()throws Exception{
        try(Gpu g=new Gpu(false)){Bus b=new Bus(g,new PadState(),false);StateCodec.Node old=StateCodec.capture(b.sio0);
            assertNotNull(old.fields.remove("extraPads"));for(String f:new String[]{"tapNext","tapSlot","tapStep","tapMode"})assertNotNull(old.fields.remove(f));
            StateCodec.apply(old,b.sio0);b.sio0.connect(players(),true,true);StateCodec.apply(StateCodec.capture(b.sio0),b.sio0);b.sio0.restored();
            assertEquals(0x41,ControllerTest.packet(b,4,0x42,0,0,0)[1]);
        }
    }
}
