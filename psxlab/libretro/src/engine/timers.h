// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 ARMSX1 contributors
// Root counters; external video clocks are supplied explicitly. C++ port of Timers.java.
#pragma once
#include <algorithm>
#include <array>
#include <cstdint>

namespace psxlab {
class Bus;

class Timers {
    Bus& bus;
    std::array<int,3> count{},mode{0x400,0x400,0x400},target{},prescale{};
    std::array<bool,3> fired{},blank{},released{};
    bool running(int i)const{
        if((mode[i]&1)==0)return true;int sync=(mode[i]>>1)&3;
        if(i==2)return sync==1||sync==2;
        switch(sync){case 0:return !blank[i];case 1:return true;case 2:return blank[i];default:return released[i];}
    }
    void pulse(int i,int ticks);
    int ticksToEvent(int i)const{int a=(target[i]-count[i])&65535,b=65535-count[i];return std::min(a==0?65536:a,b==0?65536:b);}
    void setBlank(int i,bool active){
        bool rising=active&&!blank[i];blank[i]=active;
        if(rising&&(mode[i]&1)){int sync=(mode[i]>>1)&3;if(sync==1||sync==2)count[i]=0;if(sync==3)released[i]=true;}
    }
public:
    explicit Timers(Bus& b):bus(b){}
    int read(uint32_t address){int i=int((address-0x1f801100)/16),reg=int(address&15)/4;if(i<0||i>=3)return -1;switch(reg){case 0:return count[i];case 1:{int m=mode[i];mode[i]&=~0x1800;return m;}case 2:return target[i];default:return -1;}}
    void write(uint32_t address,int value){int i=int((address-0x1f801100)/16),reg=int(address&15)/4;if(i<0||i>=3)return;switch(reg){case 0:count[i]=value&65535;break;case 1:mode[i]=(value&0x3ff)|0x400;count[i]=prescale[i]=0;fired[i]=released[i]=false;break;case 2:target[i]=value&65535;break;default:break;}}
    void cpuCycles(int cycles){
        if((mode[0]&0x100)==0)pulse(0,cycles);
        if((mode[1]&0x100)==0)pulse(1,cycles);
        if((mode[2]&0x200)==0)pulse(2,cycles);else{prescale[2]+=cycles;pulse(2,prescale[2]/8);prescale[2]%=8;}
    }
    int clocksToEvent()const{
        int next=65536*8;
        for(int i=0;i<3;i++)if(running(i)&&(i==2||(mode[i]&0x100)==0)){
            int ticks=ticksToEvent(i);next=std::min(next,i==2&&(mode[2]&0x200)?ticks*8-prescale[2]:ticks);
        }
        return std::max(1,next);
    }
    /** Count after `pending` CPU clocks crossing no timer event, for the CPU's register cache (see Timers.nativeLatch). */
    int nativeLatch(int i,int pending)const{
        if(i==0&&(mode[0]&0x100))return -1;
        if((i==1&&(mode[1]&0x100))||!running(i))return count[i];
        if(i==2&&(mode[2]&0x200)){int ticks=prescale[2]+pending;return ((count[2]+ticks/8)&65535)|(8<<16)|((ticks%8)<<20);}
        return ((count[i]+pending)&65535)|(1<<16);
    }
    int dotClocksToEvent()const{return (mode[0]&0x100)&&running(0)?ticksToEvent(0):INT32_MAX;}
    void dotClocks(int clocks){if(mode[0]&0x100)pulse(0,clocks);}
    void hblank(bool active){bool rising=active&&!blank[0];setBlank(0,active);if(rising&&(mode[1]&0x100))pulse(1,1);}
    void vblank(bool active){setBlank(1,active);}
    template<class Archive> void serialize(Archive& a){a(count,mode,target,prescale,fired,blank,released);}
};
}  // namespace psxlab
