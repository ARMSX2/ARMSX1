// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 ARMSX1 contributors
#include "bus.h"
#include <algorithm>
#include <cstdio>

namespace psxlab {
using namespace psxcpu;

Bus::Bus(PadState* first,PadState* second):dma(*this),mdec(*this),spu(*this),timers(*this),cdrom(*this),sio0(*this,first,second){}

void Bus::loadBios(const std::vector<uint8_t>& bios){
    if(bios.size()!=512*1024)throw Unsupported("BIOS must be exactly 512 KiB");
    memcpy(memory.data()+Bios,bios.data(),bios.size());
}

void Spu::raised(){if(core->raised)bus.raiseInterrupt(9);}
void Spu::tick(int cycles){
    clock+=cycles;
    while(clock>=768){
        clock-=768;int cd=bus.cdrom.audioFrame();
        core->raised=false;int pcm=core->sample(cd);raised();
        output.push_back(int16_t(pcm));output.push_back(int16_t(pcm>>16));
    }
}

void Timers::pulse(int i,int ticks){
    if(!running(i))return;
    while(ticks>0){
        int toTarget=(target[i]-count[i])&65535;if(toTarget==0)toTarget=65536;
        int toOverflow=65535-count[i];if(toOverflow==0)toOverflow=65536;
        int step=std::min(ticks,std::min(toTarget,toOverflow));
        count[i]=(count[i]+step)&65535;ticks-=step;
        bool match=step==toTarget,overflow=step==toOverflow;
        if(match)mode[i]|=0x800;if(overflow)mode[i]|=0x1000;
        bool irq=(match&&(mode[i]&16))||(overflow&&(mode[i]&32));
        if(irq&&(!fired[i]||(mode[i]&64))){
            if(mode[i]&128)mode[i]^=0x400;else mode[i]&=~0x400;
            if((mode[i]&0x400)==0)bus.raiseInterrupt(4+i);
            if((mode[i]&128)==0)mode[i]|=0x400;fired[i]=true;
        }
        if(match&&(mode[i]&8))count[i]=0;
    }
}

void Bus::updateDeadline(){
    deadlineDirty=false;
    int devices=std::min(std::min(gpu.clocksToEvent(timers),timers.clocksToEvent()),std::min(sio0.clocksToEvent(),dma.clocksToEvent()));
    int next=std::min(devices,std::min(spu.clocksToEvent(),cdrom.clocksToEvent()));
    latchEvent=devices;clockDeadline=int(std::max<int64_t>(32,((int64_t(next)+31)/32)*32));
}

/** Registers games poll in tight loops, cached for the CPU runner until the next GPU, timer, SIO0 or DMA event. */
void Bus::writeLatch(){
    int32_t latch[7];
    latch[0]=std::max(0,latchEvent-pendingClocks);
    latch[1]=sio0.read(4,4);latch[2]=gpu.status();
    for(int i=0;i<3;i++)latch[3+i]=timers.nativeLatch(i,pendingClocks);
    // GPU DMA CHCR: games spin on its busy bit while a display list runs.
    latch[6]=dma.read(0x1f8010a8);
    memcpy(memory.data()+Latch,latch,sizeof latch);
}

uint64_t Bus::nativeStatus(int value){
    if(deadlineDirty)updateDeadline();
    memory[CdStatus]=uint8_t(cdrom.statusRegister());memory[CdStatus+3]=uint8_t(cdrom.interruptRegister());writeLatch();
    return uint64_t(uint32_t(value))|(uint64_t(std::max(1,clockDeadline-pendingClocks))<<32)|(gpu.vblanks!=nativeFrame?1ull<<61:0)|(interruptPending()?1ull<<62:0)|(cacheIsolated?1ull<<63:0);
}

uint64_t Bus::read(uint32_t address,int width,int elapsed,bool isolated){
    cacheIsolated=isolated;pendingClocks+=elapsed;
    // CD status/IRQ polling does not consume data or change device timing; observe it at the normal event boundary.
    uint32_t a=address&0x1fffffff;
    if(width==1&&(a==0x1f801800||a==0x1f801803)){if(pendingClocks>=clockDeadline)flushClocks();return nativeStatus(cdrom.read(int(a&3)));}
    int value=width==1?read8(address):width==2?read16(address):read32(address);return nativeStatus(value);
}

uint64_t Bus::write(uint32_t address,int width,uint32_t value,int elapsed,bool isolated){
    cacheIsolated=isolated;pendingClocks+=elapsed;
    // Bank selection is a latch; it needs no device-clock synchronization.
    if(width==1&&(address&0x1fffffff)==0x1f801800){if(pendingClocks>=clockDeadline)flushClocks();cdrom.write(0,int(value));return nativeStatus(0);}
    if(width==1)write8(address,int(value));else if(width==2)write16(address,int(value));else write32(address,int(value));return nativeStatus(0);
}

void Bus::flushClocks(){
    int clocks=pendingClocks;if(clocks==0)return;pendingClocks=0;
    dma.tick(clocks);
    timers.cpuCycles(clocks);gpu.tickVideo(*this,clocks);cdrom.tickScheduled(clocks);sio0.tick(clocks);spu.tick(clocks);
    updateDeadline();
}

void Bus::storeRam(int offset,int value,int bytes){
    memcpy(&memory[size_t(offset)],&value,size_t(bytes));
    if(memory[CodeMask+(offset>>5)]&(1<<((offset>>2)&7))){auto* g=reinterpret_cast<uint64_t*>(memory.data()+Generations);g[offset>>12]++;}
}

void Bus::patchRam(int address,int value,int width){
    if((width!=1&&width!=2)||address<0||address>0x200000-width)return;
    if(width==2&&(address&1)==0){if(memory16(address)!=(value&65535))storeRam(address,value,2);}
    else for(int i=0;i<width;i++){int next=(value>>(i*8))&255;if(memory8(address+i)!=next)storeRam(address+i,next,1);}
}

void Bus::missing(const char* operation,uint32_t address){
    char text[96];snprintf(text,sizeof text,"%s at %08X requires unimplemented hardware",operation,unsigned(address));throw Unsupported(text);
}

int Bus::controlRead(uint32_t a,uint32_t address)const{
    if(address>=0xfffe0130u&&address<=0xfffe0133u)return cacheControl;
    if(a>=0x1f801000&&a<=0x1f801023)return memoryControl[(a-0x1f801000)/4];
    if((a&~3u)==0x1f801060)return ramSize;
    return (a&~3u)==0x1f801070?irqStatus:irqMask;
}
void Bus::controlWrite(uint32_t a,uint32_t address,int value,int mask){
    if(address==0xfffe0130u)cacheControl=value;
    else if(a>=0x1f801000&&a<=0x1f801020)memoryControl[(a-0x1f801000)/4]=value;
    else if(a==0x1f801060)ramSize=value;
    else if(a==0x1f801070)irqStatus&=(value|~mask);
    else if(a==0x1f801074)irqMask=value&0x7ff;
}

int Bus::read8(uint32_t address){
    uint32_t a=address&0x1fffffff;
    if(a<0x800000)return memory8(int(a&0x1fffff));
    if(a>=0x1fc00000&&a<0x1fc80000)return memory8(Bios+int(a-0x1fc00000));
    if(a>=0x1f800000&&a<0x1f800400)return memory8(Scratch+int(a-0x1f800000));
    if(a>=0x1f000000&&a<0x1f800000)return 255;
    if(a>=0x1f802000&&a<0x1f804000)return 255;
    if(a>=0x1f801000&&a<0x1f802000){flushClocks();deadlineDirty=true;}
    if(a>=0x1f801080&&a<0x1f801100)return int((uint32_t(dma.read(a&~3u))>>((a&3)*8))&255);
    if(a>=0x1f801c00&&a<0x1f802000)return int((uint32_t(spu.read(int(a&~1u)))>>((a&1)*8))&255);
    if(a>=0x1f801100&&a<0x1f801140)return int((uint32_t(timers.read(a&~3u))>>((a&3)*8))&255);
    if(a>=0x1f801800&&a<0x1f801804)return cdrom.read(int(a&3));
    if(a>=0x1f801040&&a<0x1f801050)return sio0.read(int(a-0x1f801040),1);
    if(a>=0x1f801050&&a<0x1f801060)return sio1.read(int(a-0x1f801050),1);
    if(isControl(a,address))return int((uint32_t(controlRead(a,address))>>((a&3)*8))&255);
    missing("Read",address);
}

int Bus::read16(uint32_t address){
    uint32_t a=address&0x1fffffff;
    if(a<0x800000)return memory16(int(a&0x1fffff));
    if(a>=0x1fc00000&&a<0x1fc80000)return memory16(Bios+int(a-0x1fc00000));
    if(a>=0x1f801000&&a<0x1f802000){flushClocks();deadlineDirty=true;}
    if(a>=0x1f801100&&a<0x1f801140)return int((uint32_t(timers.read(a&~3u))>>((a&2)*8))&65535);
    if(a>=0x1f801c00&&a<0x1f802000)return spu.read(int(a));
    if(a>=0x1f801800&&a<0x1f801804){int lo=cdrom.read(int(a&3));int hi=cdrom.read(int(a&3));return lo|hi<<8;}
    if(a>=0x1f801040&&a<0x1f801050)return sio0.read(int(a-0x1f801040),2);
    if(a>=0x1f801050&&a<0x1f801060)return sio1.read(int(a-0x1f801050),2);
    int lo=read8(address);int hi=read8(address+1);return lo|hi<<8;
}

int Bus::read32(uint32_t address){
    uint32_t a=address&0x1fffffff;
    if(a<0x800000)return memory32(int(a&0x1fffff));
    if(a>=0x1fc00000&&a<0x1fc80000)return memory32(Bios+int(a-0x1fc00000));
    if(a>=0x1f801000&&a<0x1f802000){flushClocks();deadlineDirty=true;}
    if(a>=0x1f801100&&a<0x1f801140)return timers.read(a);
    if(a>=0x1f801800&&a<0x1f801804){int v=0;for(int i=0;i<4;i++)v|=cdrom.read(int(a&3))<<(i*8);return v;}
    if(a>=0x1f801040&&a<0x1f801050)return sio0.read(int(a-0x1f801040),4);
    if(a>=0x1f801050&&a<0x1f801060)return sio1.read(int(a-0x1f801050),4);
    if(a==0x1f801810)return gpu.read();
    if(a==0x1f801814)return gpu.status();
    if(a==0x1f801820)return mdec.read();
    if(a==0x1f801824)return mdec.status();
    int v=0;for(int i=0;i<4;i++)v|=read8(address+uint32_t(i))<<(8*i);return v;
}

void Bus::write8(uint32_t address,int value){
    uint32_t a=address&0x1fffffff;
    if(a<0x800000){if(!cacheIsolated)storeRam(int(a&0x1fffff),value,1);}
    else if(a>=0x1f800000&&a<0x1f800400)memory[Scratch+(a-0x1f800000)]=uint8_t(value);
    else if(a>=0x1f801000&&a<0x1f802000){flushClocks();writeMmioByte(a,value);deadlineDirty=true;}
    else if(a>=0x1f802000&&a<0x1f804000){if(a==0x1f802041)biosPostCode=value&255;}
    else if(isControl(a,address)){int shift=int(a&3)*8,mask=255<<shift;controlWrite(a&~3u,address&~3u,(controlRead(a,address)&~mask)|((value&255)<<shift),mask);}
    else if(a>=0x1fc00000&&a<0x1fc80000){}
    else missing("Write",address);
}

void Bus::writeMmioByte(uint32_t a,int value){
    if(a>=0x1f801080&&a<0x1f801100)dma.write(a&~3u,(value&255)<<((a&3)*8),255<<((a&3)*8));
    else if(a>=0x1f801c00&&a<0x1f802000){if((a&1)==0)spu.write(int(a),value);}
    else if(a>=0x1f801100&&a<0x1f801140){int shift=int(a&3)*8;timers.write(a&~3u,(timers.read(a&~3u)&~(255<<shift))|((value&255)<<shift));}
    else if(a>=0x1f801800&&a<0x1f801804)cdrom.write(int(a&3),value);
    else if(a>=0x1f801040&&a<0x1f801050)sio0.write(int(a-0x1f801040),1,value);
    else if(a>=0x1f801050&&a<0x1f801060)sio1.write(int(a-0x1f801050),1,value);
    else if(a>=0x1f801130&&a<0x1f801140){} // Reserved fourth root-counter slot.
    else if(isControl(a,a)){int shift=int(a&3)*8,old=controlRead(a,a),word=(old&~(255<<shift))|((value&255)<<shift);controlWrite(a&~3u,a&~3u,word,255<<shift);}
    else missing("Write",a);
}

void Bus::write16(uint32_t address,int value){
    uint32_t a=address&0x1fffffff;
    if(a<0x800000){if(!cacheIsolated)storeRam(int(a&0x1fffff),value,2);return;}
    if(a>=0x1f801000&&a<0x1f802000){flushClocks();deadlineDirty=true;}
    if(a>=0x1f801080&&a<0x1f801100){dma.write(a&~3u,(value&65535)<<((a&2)*8),65535<<((a&2)*8));return;}
    if(a>=0x1f801c00&&a<0x1f802000){spu.write(int(a),value);return;}
    if(a>=0x1f801100&&a<0x1f801140){timers.write(a&~3u,(a&2)==0?value:0);return;}
    if(a>=0x1f801040&&a<0x1f801050){sio0.write(int(a-0x1f801040),2,value);return;}
    if(a>=0x1f801050&&a<0x1f801060){sio1.write(int(a-0x1f801050),2,value);return;}
    if(isControl(a,address)){int shift=int(a&2)*8,mask=65535<<shift;controlWrite(a&~3u,address&~3u,(controlRead(a,address)&~mask)|((value&65535)<<shift),mask);return;}
    write8(address,value);write8(address+1,value>>8);
}

void Bus::write32(uint32_t address,int value){
    uint32_t a=address&0x1fffffff;
    if(a<0x800000){if(!cacheIsolated)storeRam(int(a&0x1fffff),value,4);return;}
    if(a>=0x1f801000&&a<0x1f802000){flushClocks();deadlineDirty=true;}
    if(a>=0x1f801080&&a<0x1f801100){dma.write(a,value,-1);return;}
    if(a>=0x1f801c00&&a<0x1f802000){spu.write(int(a),value&65535);spu.write(int(a+2),int(uint32_t(value)>>16));return;}
    if(a>=0x1f801100&&a<0x1f801140){timers.write(a,value);return;}
    if(a>=0x1f801040&&a<0x1f801050){sio0.write(int(a-0x1f801040),4,value);return;}
    if(a>=0x1f801050&&a<0x1f801060){sio1.write(int(a-0x1f801050),4,value);return;}
    if(a==0x1f801810){gpu.write(value);return;}
    if(a==0x1f801814){gpu.control(value);return;}
    if(a==0x1f801820){mdec.write(value);return;}
    if(a==0x1f801824){mdec.control(value);return;}
    if(isControl(a,address)){controlWrite(a,address,value,-1);return;}
    for(int i=0;i<4;i++)write8(address+uint32_t(i),int(uint32_t(value)>>(8*i)));
}
}  // namespace psxlab
