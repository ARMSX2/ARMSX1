package dev.psxlab.core;

/** Controller byte protocols; a DualShock starts digital. Motor levels go to the host through PadState. */
final class SerialPad {
    record Reply(int value,boolean acknowledge){}
    private final PadState state;
    private boolean selected,finished,config,analog,locked;
    private int command,index,lastToggle;
    private int[] response;
    private final int[] rumbleMap={255,255,255,255,255,255};
    private int smallMotor,largeMotor;
    private int type;
    /** Polls the gun has been pointing off the screen for a reload; games want to see that before the trigger. */
    private int reloadPolls;
    SerialPad(PadState state){this.state=state;plug();}
    private void plug(){
        type=state.controllerType;config=locked=false;smallMotor=largeMotor=reloadPolls=0;state.smallMotor=state.largeMotor=0;
        analog=type==PadState.JOYSTICK || type==PadState.NEGCON_RUMBLE || type==PadState.DUALSHOCK && (state.startAnalog||state.forceAnalog);state.analogMode=analog;
    }
    /** Pads that take the DualShock's configuration commands and drive motors. */
    private boolean configurable(){return type==PadState.DUALSHOCK||type==PadState.NEGCON_RUMBLE;}
    private static boolean down(PadState.State s,int bit){return (s.pressed()&(1<<bit))!=0;}
    /** neGcon: twist, then the I, II and L buttons, which are analog on the real pad. */
    private static int[] negcon(PadState.State s){
        int buttons=~(s.pressed()&0x38f8)&65535;
        return new int[]{0x23,0x5a,buttons&255,buttons>>>8,s.leftX(),down(s,14)||down(s,9)?255:0,down(s,15)||down(s,8)?255:0,down(s,10)?255:0};
    }
    private int[] guncon(PadState.State s){
        boolean reload=down(s,13);reloadPolls=reload?Math.min(8,reloadPolls+1):0;
        int pressed=(down(s,12)||down(s,3)?1<<3:0)|(down(s,15)?1<<14:0)|((reload?reloadPolls>2:down(s,14)||down(s,9))?1<<13:0),buttons=~pressed&65535;
        int x=reload?PadState.OFF_SCREEN_X:state.gunX(),y=reload?PadState.OFF_SCREEN_Y:state.gunY();
        return new int[]{0x63,0x5a,buttons&255,buttons>>>8,x&255,x>>>8,y&255,y>>>8};
    }
    private int[] mouse(PadState.State s){
        int[] motion=state.takeMotion();
        return new int[]{0x12,0x5a,255,0xfc&~((down(s,14)?8:0)|(down(s,13)?4:0)),motion[0]&255,motion[1]&255};
    }
    void deselect(){selected=finished=false;response=null;index=0;}
    void restored(){reloadPolls=0;lastToggle=state.toggleGeneration();state.analogMode=analog;state.smallMotor=state.largeMotor=0;}
    Reply exchange(int value){
        value&=255;
        if(!selected&&!finished&&type!=state.controllerType)plug();
        if(type==PadState.ABSENT)return new Reply(255,false);
        if(finished)return new Reply(255,false);
        if(!selected){
            if(value!=1){finished=true;return new Reply(255,false);}
            int toggle=state.toggleGeneration();if(((toggle-lastToggle)&1)!=0 && !locked && !state.forceAnalog && type==0)analog=!analog;lastToggle=toggle;state.analogMode=analog;
            selected=true;return new Reply(255,true);
        }
        if(response==null){
            command=value;PadState.State snapshot=state.get();
            if(!configurable() && command!=0x42){finished=true;return new Reply(255,false);}
            if(command!=0x42 && command!=0x43 && !config){finished=true;return new Reply(255,false);}
            int[] special=command!=0x42?null:switch(type){case PadState.NEGCON->negcon(snapshot);case PadState.GUNCON->guncon(snapshot);case PadState.MOUSE->mouse(snapshot);default->null;};
            if(special!=null){response=special;index=1;return new Reply(response[0],true);}
            int id=config?0xf3:type==2?0x53:analog?0x73:0x41;
            if(command==0x42 || command==0x43 && !config){
                int buttons=snapshot.buttonWord(analog||config);
                if(type==PadState.NEGCON_RUMBLE&&analog){response=negcon(snapshot);response[0]=config?0xf3:0x23;}
                else response=config || analog?new int[]{id,0x5a,buttons&255,buttons>>>8,snapshot.rightX(),snapshot.rightY(),snapshot.leftX(),snapshot.leftY()}:new int[]{id,0x5a,buttons&255,buttons>>>8};
            }else{
                response=new int[]{0xf3,0x5a,0,0,0,0,0,0};
                switch(command){
                    case 0x43,0x44,0x46,0x4c,0x48 -> {}
                    case 0x45 -> {response[2]=1;response[3]=2;response[4]=analog?1:0;response[5]=2;response[6]=1;}
                    case 0x47 -> {response[4]=2;response[6]=1;}
                    case 0x4d -> System.arraycopy(rumbleMap,0,response,2,6);
                    default -> {finished=true;return new Reply(255,false);}
                }
            }
            index=1;return new Reply(response[0],true);
        }
        // index 1 is the dummy byte/5Ah sync; index 2..7 are command parameters.
        if(index>=2){
            int parameter=index-2;
            if(command==0x43 && parameter==0)config=value==1;
            if(command==0x44){if(parameter==0 && value<=1 && !state.forceAnalog){analog=value==1;state.analogMode=analog;}if(parameter==1)locked=(value&3)==3;}
            if(command==0x46 && parameter==0){int[] tail=value==0?new int[]{1,2,0,10}:value==1?new int[]{1,1,1,20}:new int[4];System.arraycopy(tail,0,response,4,4);}
            if(command==0x4c && parameter==0)response[5]=value==0?4:value==1?7:0;
            if(command==0x48 && parameter==0)response[6]=value<=1?1:0;
            if(command==0x4d)rumbleMap[parameter]=value;
            if(command==0x42&&configurable()){if(rumbleMap[parameter]==0)smallMotor=value&1;if(rumbleMap[parameter]==1)largeMotor=value;state.smallMotor=smallMotor;state.largeMotor=largeMotor;}
        }
        int result=response[index++];boolean ack=index<response.length;if(!ack)finished=true;
        return new Reply(result,ack);
    }
}
