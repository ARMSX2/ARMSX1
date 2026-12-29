// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 ARMSX1 contributors
// One PlayStation: the bus and its devices, the native CPU runner, controllers, memory cards and the mounted
// disc. Runs a field at a time, the way ArmSxBackend's loop does.
#pragma once
#include "bus.h"
#include "state.h"
#include <memory>
#include <string>
#include <vector>

namespace psxlab {

/** CPU runner timing hook without profiling (NativeTiming's shape). */
struct NullTiming {
    enum Path {CPU_COMPILE,CPU_CHECK,CPU_CLEAR,CPU_BUILD};
    struct Scope {Scope(NullTiming&,Path,uint64_t=0){}};
};

struct MachineOptions {
    bool recompile=true;   // ARM64 translator where available, otherwise the cached interpreter
    int overclock=100;     // percent of the 33.8688 MHz CPU clock
};

class Machine {
public:
    std::array<PadState,8> pads;
    unsigned multitapMask()const{return tapMask;}
    void setMultitap(unsigned mask);
    int playerCount()const{return 2+3*int(bool(tapMask&1))+3*int(bool(tapMask&2));}
    PadState& playerPad(int player){return pads[(tapMask&1)?(player<4?(player==0?0:player+1):(player==4?1:player)):(player<2?player:player+3)];}
    std::array<MemoryCard,2> cards;
    Bus bus;
    std::unique_ptr<SectorSource> disc;
    std::string error;  // why emulation stopped, empty while running

    Machine(const std::vector<uint8_t>& bios,const MachineOptions& options);
    void insertDisc(std::unique_ptr<SectorSource> source);
    /** Close the tray on a new disc now (the frontend opened it with ejectDisc). */
    void swapDisc(std::unique_ptr<SectorSource> source);
    /** A whole disc change as on the console: open the lid, wait about two seconds, insert the next disc
     *  (ArmSxBackend's swap). The game sees the lid open and close, which multi-disc games wait for. */
    void changeDisc(std::unique_ptr<SectorSource> next);
    bool discChangePending()const{return pendingDisc!=nullptr;}
    void ejectDisc();
    void reset();
    /** Emulate until the next vertical blank (one field). False once an unsupported operation stopped the machine. */
    bool runField();
    /** Kept in the options too, so a reset or a loaded state (each makes a new runner) keeps it. */
    void setOverclock(int percent){options.overclock=percent;runner->setOverclock(percent);}
    /** Apply changed pads[].controllerType/startAnalog/forceAnalog: a pad reads them only when it is created. */
    void controllersChanged(){bus.sio0.refreshPads();}
    bool pal()const{return bus.gpu.pal();}
    double fieldRate()const{return pal()?53203425.0/(3405.0*314):53693175.0/(3412.5*263);}
    uint64_t clocks()const{return cpu.instructions;}
    std::vector<uint8_t> saveState();
    void loadState(const uint8_t* data,size_t size);
    template<class Archive> void serialize(Archive& a){
        a.bytes(&cpu,sizeof cpu);
        a(bus);
        for(auto& card:cards)a(card);
    }
private:
    unsigned tapMask=0;
    CpuState cpu{};
    std::unique_ptr<SectorSource> pendingDisc;
    uint64_t insertAt=0;
    std::unique_ptr<psxcpu::CpuRunner<Bus,NullTiming>> runner;
    MachineOptions options;
    void resetCpu();
};
}  // namespace psxlab
