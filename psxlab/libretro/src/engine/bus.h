// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 ARMSX1 contributors
// Memory map, interrupt controller and device clocking; the CPU runner's host. C++ port of Bus.java with its
// native-memory path always on: RAM, BIOS and scratchpad live in the buffer the CPU runner shares.
#pragma once
#include "cdrom.h"
#include "dma.h"
#include "gpu.h"
#include "mdec.h"
#include "serial.h"
#include "spu.h"
#include "timers.h"
#include "cpu_runner.h"
#include <array>
#include <cstdint>
#include <cstring>
#include <vector>

namespace psxlab {

class Bus {
public:
    std::vector<uint8_t> memory=std::vector<uint8_t>(psxcpu::MemoryBytes);
    Gpu gpu;
    Dma dma;
    Mdec mdec;
    Spu spu;
    Timers timers;
    CdRom cdrom;
    Sio0 sio0;
    Sio1 sio1;
    bool cacheIsolated=false;
    int biosPostCode=0;
    Bus(PadState* first,PadState* second);
    void loadBios(const std::vector<uint8_t>& bios);
    uint8_t* ram(){return memory.data();}
    uint8_t* scratchpad(){return memory.data()+psxcpu::Scratch;}

    // ---- CPU runner host (cpu_runner.h) ----
    void beginFrame(){nativeFrame=gpu.vblanks;}
    uint64_t clock(int elapsed,bool isolated){cacheIsolated=isolated;pendingClocks+=elapsed;if(pendingClocks>=clockDeadline)flushClocks();return nativeStatus(0);}
    uint64_t finish(int elapsed,bool isolated){cacheIsolated=isolated;pendingClocks+=elapsed;return nativeStatus(0);}
    uint64_t read(uint32_t address,int width,int elapsed,bool isolated);
    uint64_t write(uint32_t address,int width,uint32_t value,int elapsed,bool isolated);
    int biosReadWaits()const{int device=memoryControl[4],common=memoryControl[8];return memoryReadWait(device,common,1)|(memoryReadWait(device,common,2)<<8)|(memoryReadWait(device,common,4)<<16);}
    int cdReadWaits()const{int device=memoryControl[6],common=memoryControl[8];return memoryReadWait(device,common,1)|(memoryReadWait(device,common,2)<<8)|(memoryReadWait(device,common,4)<<16);}
    bool failed()const{return false;}
    [[noreturn]] void unsupported(const char* message){throw Unsupported(message);}

    // ---- guest accesses (Bus.java) ----
    int read8(uint32_t address);
    int read16(uint32_t address);
    int read32(uint32_t address);
    void write8(uint32_t address,int value);
    void write16(uint32_t address,int value);
    void write32(uint32_t address,int value);
    /** DMA writes physical RAM, independently of the CPU's isolated data cache. */
    void dmaWrite32(int address,int value){storeRam(address&0x1ffffc,value,4);}
    /** Physical RAM patch for cheats: bypasses cache isolation, keeps code invalidation, skips unchanged values. */
    void patchRam(int address,int value,int width);
    bool interruptPending()const{return (irqStatus&irqMask)!=0;}
    void raiseInterrupt(int bit){irqStatus|=1<<bit;}
    void flushClocks();
    /** After a state load or external RAM edits: every decoded block is checked again. */
    void invalidateCode(){auto* g=reinterpret_cast<uint64_t*>(memory.data()+psxcpu::Generations);for(int p=0;p<512;p++)g[p]++;}
    template<class Archive> void serialize(Archive& a){
        a.bytes(memory.data(),0x200000);a.bytes(memory.data()+psxcpu::Scratch,1024);
        a(gpu,dma,mdec,spu,timers,cdrom,sio0,sio1,cacheIsolated,biosPostCode,memoryControl,ramSize,cacheControl,irqStatus,irqMask,pendingClocks,deadlineDirty,clockDeadline,latchEvent);
    }
private:
    std::array<int,9> memoryControl{0x1f000000,0x1f802000,0x0013243f,0x00003022,0x0013243f,0x200931e1,0x00020843,0x00070777,0x00031125};
    int ramSize=0xb88,cacheControl=0,irqStatus=0,irqMask=0;
    int pendingClocks=0;
    bool deadlineDirty=false;
    int clockDeadline=32,latchEvent=0;
    uint64_t nativeFrame=0;
    void updateDeadline();
    void writeLatch();
    uint64_t nativeStatus(int value);
    void storeRam(int offset,int value,int bytes);
    int memory8(int offset)const{return memory[size_t(offset)];}
    int memory16(int offset)const{uint16_t v;memcpy(&v,&memory[size_t(offset)],2);return v;}
    int memory32(int offset)const{int32_t v;memcpy(&v,&memory[size_t(offset)],4);return v;}
    static bool isControl(uint32_t a,uint32_t address){return (a>=0x1f801000&&a<=0x1f801023)||(a>=0x1f801060&&a<=0x1f801063)||(a>=0x1f801070&&a<=0x1f801077)||(address>=0xfffe0130u&&address<=0xfffe0133u);}
    int controlRead(uint32_t a,uint32_t address)const;
    void controlWrite(uint32_t a,uint32_t address,int value,int mask);
    void writeMmioByte(uint32_t a,int value);
    [[noreturn]] static void missing(const char* operation,uint32_t address);
};
}  // namespace psxlab
