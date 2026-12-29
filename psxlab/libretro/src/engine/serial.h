// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 ARMSX1 contributors
// Controller and memory-card serial port (SIO0), the unused SIO1 port, and the devices on SIO0.
// C++ port of PSX Lab's Sio0.java, Sio1.java, SerialPad.java, PadState.java and MemoryCard.java.
#pragma once
#include <algorithm>
#include <array>
#include <cstdint>
#include <cstring>
#include <functional>
#include <vector>

namespace psxlab {
class Bus;

/** Read bus clocks from the documented PS1 DEVx/COM_DELAY registers (MemoryTiming.java). */
inline int memoryReadWait(int device,int common,int bytes){
    int recovery=(device&0x100)!=0?(common&15)-1:0;
    int floating=(device&0x400)!=0?(common>>8)&15:0;
    int minimum=(device&0x800)!=0?(common>>12)&15:0;
    int sequential=recovery+floating;
    int first=sequential+(sequential<6?1:0);
    int access=((device>>4)&15)+2;
    first=std::max(first+access,minimum+6);
    sequential=std::max(sequential+access,minimum+2);
    int transfers=(device&0x1000)!=0?(bytes+1)/2:bytes;
    // The CPU instruction already accounts for the first clock.
    return std::max(0,first+(transfers-1)*sequential-1);
}

/** SIO1 with nothing connected: transmission completes without data, DSR or IRQ. */
class Sio1 {
    int mode=0,control=0,baud=0;
    int registerAt(int offset)const{
        switch(offset&~1){case 0x0:return 0xff;case 0x4:return 1|4;case 0x6:return 0;case 0x8:return mode;case 0xa:return control;case 0xe:return baud;default:return 0;}
    }
    static int merge(int old,int offset,int b){int shift=(offset&1)*8;return (old&~(255<<shift))|(b<<shift);}
public:
    int read(int offset,int width)const{int value=0;for(int i=0;i<width;i++){int pos=offset+i;value|=((registerAt(pos)>>((pos&1)*8))&255)<<(i*8);}return value;}
    void write(int offset,int width,int value){
        for(int i=0;i<width;i++){
            int pos=offset+i,byteValue=(uint32_t(value)>>(i*8))&255;
            if(pos==0)continue;
            if(pos>=8&&pos<=9)mode=merge(mode,pos,byteValue);
            else if(pos>=10&&pos<=11){control=merge(control,pos,byteValue);if(control&0x40){control=0;mode=0;baud=0;}control&=~0x10;}
            else if(pos>=14&&pos<=15)baud=merge(baud,pos,byteValue);
        }
    }
    template<class Archive> void serialize(Archive& a){a(mode,control,baud);}
};

/** One controller's input, written by the frontend between frames. */
struct PadState {
    int pressed=0,rightX=128,rightY=128,leftX=128,leftY=128;
    bool analogMode=false;
    int controllerType=0;  // 0 DualShock, 1 digital pad, 2 analog joystick, 3 disconnected, 4 PlayStation Mouse, 5 neGcon, 6 GunCon
    bool startAnalog=false,forceAnalog=false;
    int smallMotor=0,largeMotor=0,toggles=0;
    int mouseX=0,mouseY=0,mouseButtons=0;  // movement not yet reported (right and down positive); 1 left, 2 right
    void moveMouse(int dx,int dy){mouseX=std::max(-1024,std::min(1024,mouseX+dx));mouseY=std::max(-1024,std::min(1024,mouseY+dy));}
    int leftTrigger=0,rightTrigger=0;      // how far the triggers are pulled, 0-255: the neGcon's analog buttons
    int gunX=1,gunY=10;                    // GunCon aim (Gpu::beam); 1,10 is what it reports when it sees no light
    int gunButtons=0;                      // 1 trigger, 2 A, 4 B
    int buttonWord(bool analog)const{
        int buttons=pressed;
        if(!analog){buttons&=~6;if(leftX<77)buttons|=128;if(leftX>178)buttons|=32;if(leftY<77)buttons|=16;if(leftY>178)buttons|=64;}
        return ~buttons&65535;
    }
    void update(int buttons,int rx,int ry,int lx,int ly){auto c=[](int n){return std::max(0,std::min(255,n));};pressed=buttons&65535;rightX=c(rx);rightY=c(ry);leftX=c(lx);leftY=c(ly);}
};

struct Reply {int value;bool acknowledge;};

/** DualShock-compatible byte protocol (SerialPad.java). */
class SerialPad {
    PadState* state;
    bool selected=false,finished=false,config=false,analog=false,locked=false;
    int command=0,index=0,lastToggle=0;
    std::vector<int> response;bool haveResponse=false;
    std::array<int,6> rumbleMap{255,255,255,255,255,255};
    int smallMotor=0,largeMotor=0,type=0;
public:
    explicit SerialPad(PadState* s):state(s){type=s->controllerType;analog=type==2||(type==0&&(s->startAnalog||s->forceAnalog));s->analogMode=analog;}
    void deselect(){selected=finished=false;haveResponse=false;response.clear();index=0;}
    void restored(){
        // A state made with a mouse in this port, or without one, must not change what is plugged in now (nor for a neGcon or GunCon).
        if(type!=state->controllerType&&(type>=4||state->controllerType>=4))*this=SerialPad(state);
        lastToggle=state->toggles;state->analogMode=analog;state->smallMotor=state->largeMotor=0;
    }
    Reply exchange(int value);
    template<class Archive> void serialize(Archive& a){a(selected,finished,config,analog,locked,command,index,haveResponse,response,rumbleMap,smallMotor,largeMotor,type);}
};

/** Four-pad full-poll Multitap protocol. Input is latched at the address byte. */
class SerialMultitap {
    std::array<PadState*,4> states{};
    std::array<int,35> packet{};
    int position=0;
    bool finished=false;
public:
    void attach(const std::array<PadState*,4>& pads){states=pads;deselect();}
    void deselect(){position=0;finished=false;}
    Reply exchange(int value);
    template<class Archive> void serialize(Archive& a){a(packet,position,finished);if(position<0||position>35){position=0;finished=true;}}
};

/** 128 KiB card with the sector-atomic serial protocol (MemoryCard.java). */
class MemoryCard {
public:
    static constexpr int Size=128*1024;
    std::vector<uint8_t> data;
    bool dirty=false;  // set when a write altered the card; the frontend saves and clears it
    MemoryCard():data(formatted()){}
    static std::vector<uint8_t> formatted();
    void deselect(){step=command=address=checksum=previous=0;finished=false;}
    Reply exchange(int value);
    template<class Archive> void serialize(Archive& a){a(step,command,address,checksum,previous,result,flags,finished);}
private:
    std::array<uint8_t,128> incoming{};
    int step=0,command=0,address=0,checksum=0,previous=0,result=0x47,flags=8;
    bool finished=false;
};

/** Controller/card serial host port, with scheduled byte transfers and ACK pulses (Sio0.java). */
class Sio0 {
    static constexpr int AckDelay=160,AckWidth=96;
    Bus& bus;
    PadState absent;
    PadState* padStates[2];
    SerialPad pad,secondPad;
    std::array<SerialMultitap,2> taps;
    unsigned tapMask=0;
    MemoryCard* cards[2]={nullptr,nullptr};
    int selectedDevice=0;
    int mode=0,control=0,baud=0,holding=-1,transmitting=-1,transferTicks=0,ackDelay=0,ackWidth=0;
    bool holdingEnabled=false,irq=false,dsr=false;
    std::array<int,8> rx{};
    int head=0,count=0,lastReceived=255;
    int status()const{return (holding<0?1:0)|(count>0?2:0)|(transmitting<0&&holding<0?4:0)|(dsr?128:0)|(irq?512:0);}
    int peek(int offset)const{return offset<count?rx[(head+offset)&7]:lastReceived;}
    int pop(){if(count==0)return lastReceived;int value=rx[head];head=(head+1)&7;count--;return value;}
    void receive(int value){lastReceived=value;if(count==8)rx[(head+7)&7]=value;else{rx[(head+count)&7]=value;count++;}}
    void deselect(){pad.deselect();secondPad.deselect();for(auto& tap:taps)tap.deselect();for(MemoryCard* card:cards)if(card)card->deselect();selectedDevice=0;}
    void start();
    void completeByte();
    void checkInterrupt();
public:
    uint64_t bytesTransferred=0,ackPulses=0;
    Sio0(Bus& b,PadState* first,PadState* second);
    void configureMultitap(unsigned mask,const std::array<PadState*,4>& first,const std::array<PadState*,4>& second){
        tapMask=mask&3; taps[0].attach(first);taps[1].attach(second);deselect();
    }
    template<class Archive> void serializeMultitap(Archive& a){for(auto& tap:taps)a(tap);}
    void insertCard(int slot,MemoryCard* card){cards[slot]=card;deselect();}
    /** After a state load: the same cards, without touching the port state. */
    void attachCards(MemoryCard* first,MemoryCard* second){cards[0]=first;cards[1]=second;}
    void restored(){pad.restored();secondPad.restored();}
    /** After a controller type or analog-mode change: the pads start again from their PadState, like Sio0.setPad. */
    void refreshPads(){pad=SerialPad(padStates[0]);secondPad=SerialPad(padStates[1]);deselect();}
    int read(int offset,int width);
    void write(int offset,int width,int value);
    void tick(int cycles);
    int clocksToEvent()const{int n=INT32_MAX;if(transferTicks>0)n=std::min(n,transferTicks);if(ackDelay>0)n=std::min(n,ackDelay);if(ackWidth>0)n=std::min(n,ackWidth);return n;}
    template<class Archive> void serialize(Archive& a){a(pad,secondPad,selectedDevice,mode,control,baud,holding,transmitting,transferTicks,ackDelay,ackWidth,holdingEnabled,irq,dsr,rx,head,count,lastReceived);}
};
}  // namespace psxlab
