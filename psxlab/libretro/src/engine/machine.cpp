// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 ARMSX1 contributors
#include "machine.h"
#include <cstdio>
#include <new>

namespace psxlab {
namespace {
bool staleTopLines(const SectorSource* disc){return disc&&disc->bootPath.find("SLPS_006.92")!=std::string::npos;}
constexpr uint32_t StateMagic=0x4c585350;  // "PSXL"
// 1 plain and 2 with a Multitap: before a finished GPU list completed late. 3 and 4 add that delay at the end.
constexpr uint32_t StateVersion=3,TapStateVersion=4;
}

Machine::Machine(const std::vector<uint8_t>& bios,const MachineOptions& o):bus(&pads[0],&pads[1]),options(o){
    bus.loadBios(bios);
    bus.sio0.insertCard(0,&cards[0]);bus.sio0.insertCard(1,&cards[1]);
    resetCpu();
    runner=std::make_unique<psxcpu::CpuRunner<Bus,NullTiming>>(&bus,&cpu,bus.memory.data(),(options.recompile?1:0)|2);
    runner->setOverclock(options.overclock);
}

void Machine::setMultitap(unsigned mask){
    tapMask=mask&3;
    bus.sio0.configureMultitap(tapMask,{&pads[0],&pads[2],&pads[3],&pads[4]},{&pads[1],&pads[5],&pads[6],&pads[7]});
}

void Machine::resetCpu(){
    // Cpu.reset() and NativeGte.reset().
    cpu=CpuState{};cpu.cop0[12]=0x10900000;cpu.cop0[15]=2;cpu.gte[31]=32;
    cpu.pc=0xbfc00000;cpu.next=cpu.pc+4;bus.cacheIsolated=false;
}

void Machine::reset(){
    std::vector<uint8_t> bios(bus.memory.begin()+psxcpu::Bios,bus.memory.begin()+psxcpu::Bios+512*1024);
    if(pendingDisc)disc=std::move(pendingDisc);  // a reset during a disc change keeps the new disc
    SectorSource* mounted=disc.get();
    // A fresh bus and runner: devices and RAM return to power-on state, the cards and disc stay.
    bus.~Bus();new(&bus)Bus(&pads[0],&pads[1]);
    setMultitap(tapMask);
    bus.loadBios(bios);
    bus.sio0.insertCard(0,&cards[0]);bus.sio0.insertCard(1,&cards[1]);
    if(mounted)bus.cdrom.insert(mounted);
    bus.gpu.staleTopLines=staleTopLines(mounted);
    resetCpu();
    runner=std::make_unique<psxcpu::CpuRunner<Bus,NullTiming>>(&bus,&cpu,bus.memory.data(),(options.recompile?1:0)|2);
    runner->setOverclock(options.overclock);
    error.clear();
}

void Machine::insertDisc(std::unique_ptr<SectorSource> source){disc=std::move(source);bus.gpu.staleTopLines=staleTopLines(disc.get());if(disc)bus.cdrom.insert(disc.get());}
void Machine::swapDisc(std::unique_ptr<SectorSource> source){disc=std::move(source);if(disc)bus.cdrom.insertReplacement(disc.get());else bus.cdrom.eject();}
void Machine::ejectDisc(){bus.cdrom.eject();}
void Machine::changeDisc(std::unique_ptr<SectorSource> next){
    int delay=bus.cdrom.ejectForSwap();
    if(delay<=0){swapDisc(std::move(next));return;}
    pendingDisc=std::move(next);insertAt=cpu.instructions+uint64_t(delay);
}

bool Machine::runField(){
    if(!error.empty())return false;
    try{
        if(pendingDisc&&cpu.instructions>=insertAt){disc=std::move(pendingDisc);bus.cdrom.insertReplacement(disc.get());}
        uint64_t start=bus.gpu.vblanks;
        // runToFrame(100000) until the vertical blank, then settle every device (ArmSxBackend.loop).
        for(int guard=0;guard<4096&&bus.gpu.vblanks==start;guard++){bus.beginFrame();runner->run(100000,true);}
        bus.flushClocks();
    }catch(const std::exception& e){
        char where[64];snprintf(where,sizeof where," (PC %08X)",unsigned(cpu.pc));
        error=std::string(e.what())+where;return false;
    }
    return true;
}

std::vector<uint8_t> Machine::saveState(){
    std::vector<uint8_t> out;StateWriter w(out);
    uint32_t magic=StateMagic,version=tapMask?TapStateVersion:StateVersion;w(magic,version);
    if(tapMask)w(tapMask);
    serialize(w);
    if(tapMask)bus.sio0.serializeMultitap(w);
    bus.dma.serializeCompletion(w);
    return out;
}

void Machine::loadState(const uint8_t* data,size_t size){
    StateReader r(data,size);uint32_t magic=0,version=0;r(magic,version);
    if(magic!=StateMagic||version<1||version>TapStateVersion)throw StateError("Not an ArmSX1 save state");
    unsigned savedMask=0;if((version&1)==0)r(savedMask);
    if(savedMask!=tapMask)throw StateError("Save state uses a different Multitap configuration");
    serialize(r);
    if(tapMask)bus.sio0.serializeMultitap(r);
    if(version>=StateVersion)bus.dma.serializeCompletion(r);else bus.dma.clearCompletion();
    // Re-attach the host-side wiring a state does not carry.
    bus.sio0.attachCards(&cards[0],&cards[1]);bus.sio0.restored();
    bus.cdrom.attach(disc.get());
    bus.invalidateCode();
    runner=std::make_unique<psxcpu::CpuRunner<Bus,NullTiming>>(&bus,&cpu,bus.memory.data(),(options.recompile?1:0)|2);
    runner->setOverclock(options.overclock);
    error.clear();
}
}  // namespace psxlab
