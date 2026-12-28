// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 ARMSX1 contributors
// SPU device: PSX Lab's native SPU core (spu_core.h, shared with the Android app) on the C++ bus.
#pragma once
#include "spu_core.h"
#include <cstdint>
#include <memory>
#include <vector>

namespace psxlab {
class Bus;

class Spu {
    Bus& bus;
    std::unique_ptr<psxspu::SpuCore> core=std::make_unique<psxspu::SpuCore>();
    int clock=0;
    void raised();
public:
    static constexpr int SampleRate=44100;
    /** Interleaved stereo PCM produced since the frontend last drained it. */
    std::vector<int16_t> output;
    explicit Spu(Bus& b):bus(b){output.reserve(4096);}
    int read(int address){core->raised=false;int value=core->read(address);raised();return value;}
    void write(int address,int value){core->raised=false;core->write(address,value);raised();}
    int readTransfer(){core->raised=false;int value=core->readTransfer();raised();return value;}
    void writeTransfer(int value){core->raised=false;core->writeTransfer(value);raised();}
    void tick(int cycles);
    int clocksToEvent()const{return 768-clock;}
    const uint8_t* ram()const{return core->ram;}
    template<class Archive> void serialize(Archive& a){a.bytes(core.get(),sizeof(psxspu::SpuCore));a(clock);}
};
}  // namespace psxlab
