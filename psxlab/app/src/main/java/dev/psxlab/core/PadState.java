package dev.psxlab.core;
import java.util.concurrent.atomic.*;
import java.util.*;

/** Immutable input snapshots cross from Android's UI thread to the emulation thread. */
public final class PadState {
    public record State(int pressed,int rightX,int rightY,int leftX,int leftY) {
        public int buttonWord(boolean analog){
            int buttons=pressed;
            if(!analog){buttons&=~6;if(leftX<77)buttons|=128;if(leftX>178)buttons|=32;if(leftY<77)buttons|=16;if(leftY>178)buttons|=64;}
            return ~buttons&65535;
        }
    }
    private final AtomicReference<State> state=new AtomicReference<>(new State(0,128,128,128,128));
    private final AtomicInteger toggles=new AtomicInteger();
    public volatile boolean analogMode;
    public static final int DUALSHOCK=0,DIGITAL=1,JOYSTICK=2,ABSENT=3,NEGCON=4,NEGCON_RUMBLE=5,GUNCON=6,MOUSE=7;
    /** One of the types above. A change is seen by the game at its next poll, like swapping the pad. */
    public volatile int controllerType;
    public volatile boolean startAnalog,forceAnalog;
    public volatile int smallMotor,largeMotor;
    public State get(){return state.get();}
    public void update(int pressed,int rightX,int rightY,int leftX,int leftY){state.set(new State(pressed&65535,clamp(rightX),clamp(rightY),clamp(leftX),clamp(leftY)));}
    private int clamp(int n){return Math.max(0,Math.min(255,n));}
    public void clear(){update(0,128,128,128,128);smallMotor=largeMotor=0;}
    // A stick stands in for the light gun's aim and the mouse's motion: it moves a point, and letting go leaves it there.
    private float aimX=.5f,aimY=.5f,motionX,motionY;
    private volatile int gunX=1,gunY=10;
    /** Off the screen, which is how these games reload. Also what a gun reports when it sees no light. */
    static final int OFF_SCREEN_X=1,OFF_SCREEN_Y=10;
    private static float speed(int axis){float v=(axis-128)/127f;return Math.abs(v)<.12f?0:v*Math.abs(v);}
    /** Once per video field. beam is the shown picture {left,right,top,bottom} in video clocks and scanlines. */
    public synchronized void tickPointer(int[] beam){
        if(controllerType!=GUNCON&&controllerType!=MOUSE)return;
        State s=get();float x=speed(s.leftX()),y=speed(s.leftY());
        if(controllerType==MOUSE){motionX=Math.max(-512,Math.min(512,motionX+x*9));motionY=Math.max(-512,Math.min(512,motionY+y*9));return;}
        aim(aimX+x*.022f,aimY+y*.022f);
        gunX=Math.round((beam[0]+aimX*(beam[1]-beam[0]))*(8_000_000f/53_222_400f));gunY=Math.round(beam[2]+aimY*(beam[3]-beam[2]));
    }
    /** Aim point as a fraction of the shown picture. */
    public synchronized void aim(float x,float y){aimX=Math.max(0,Math.min(1,x));aimY=Math.max(0,Math.min(1,y));}
    public synchronized float[] aim(){return new float[]{aimX,aimY};}
    int gunX(){return gunX;}int gunY(){return gunY;}
    /** Whole steps since the last read, {x,y}; what does not fit in a reply, or is less than a step, is kept. */
    private float heldMotionX,heldMotionY;
    /** Runahead polls the mouse too; the real field must still find the motion there. */
    synchronized void holdMotion(boolean putBack){if(putBack){motionX=heldMotionX;motionY=heldMotionY;}else{heldMotionX=motionX;heldMotionY=motionY;}}
    synchronized int[] takeMotion(){int x=Math.max(-128,Math.min(127,(int)motionX)),y=Math.max(-128,Math.min(127,(int)motionY));motionX-=x;motionY-=y;return new int[]{x,y};}
    public void toggleAnalog(){toggles.incrementAndGet();}
    public int toggleGeneration(){return toggles.get();}
    public String describe(){
        State s=get();String[] names={"Select","L3","R3","Start","Up","Right","Down","Left","L2","R2","L1","R1","Triangle","Circle","Cross","Square"};
        ArrayList<String> pressed=new ArrayList<>();for(int i=0;i<16;i++)if((s.pressed&(1<<i))!=0)pressed.add(names[i]);
        return "Buttons: "+(pressed.isEmpty()?"none":String.join(" + ",pressed))+String.format(Locale.ROOT,"\nLeft stick %d, %d · Right stick %d, %d",s.leftX,s.leftY,s.rightX,s.rightY);
    }
}
