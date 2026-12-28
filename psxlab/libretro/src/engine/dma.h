// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 ARMSX1 contributors
// Functional device DMA with scheduled burst chopping. C++ port of Dma.java.
#pragma once
#include <algorithm>
#include <array>
#include <cstdint>
#include <optional>
#include <stdexcept>
#include <string>
#include <unordered_set>

namespace psxlab {
class Bus;

/** Guest behaviour the engine does not implement (UnsupportedOperationException in PSX Lab). */
struct Unsupported:std::runtime_error {using std::runtime_error::runtime_error;};

class Dma {
    struct OutputTransfer {int address=0,words=0,control=0,delay=0,chunkWords=0;template<class A> void serialize(A& a){a(address,words,control,delay,chunkWords);}};
    struct SpuRequest {int address=0,remaining=0,delay=0,blockWords=0,control=0;template<class A> void serialize(A& a){a(address,remaining,delay,blockWords,control);}};
    struct Chopped {
        int address=0,remaining=0,window=0,cpuCycles=0,wordCycles=0,delay=0,control=0,step=0;bool cpuWindow=false;
        Chopped()=default;
        Chopped(int a,int words,int c,int wc):address(a),remaining(words),control(c),step((c&2)?-4:4){window=1<<((uint32_t(c)>>16)&7);cpuCycles=1<<((uint32_t(c)>>20)&7);wordCycles=wc;delay=std::min(window,remaining)*wordCycles;}
        template<class A> void serialize(A& a){a(address,remaining,window,cpuCycles,wordCycles,delay,control,step,cpuWindow);}
    };
    static constexpr int LinkedRetryClocks=1024,LinkedMaxRetryClocks=1<<20;
    Bus& bus;
    std::array<std::array<int,3>,7> channels{};
    std::array<bool,7> running{};
    std::array<std::optional<Chopped>,7> chopped;
    int choppedMask=0;
    std::optional<OutputTransfer> mdecOutput;
    std::optional<SpuRequest> spuRequest;
    int linkedDelay=0;
    // A finished list must not complete inside the CHCR write: DrawSync callbacks set a flag the game clears
    // after DrawOTag returns, and an immediate IRQ3 is erased by that clear.
    static constexpr int LinkedCompleteMinClocks=1024;
    int linkedCompletion=0;
    uint64_t linkedYields=0;
    int linkedLastAddress=0,linkedLastHeader=0;
    int priority=0x07654321,interrupt=0;
    void updateInterrupt();
    void start(int ch){if(running[ch])return;running[ch]=true;try{transfer(ch);}catch(...){running[ch]=false;throw;}running[ch]=false;}
    void transfer(int ch);
    void transferSpuBlock(SpuRequest& state);
    void armMdecOutput();
    void transferWord(int ch,int address,int control,bool last);
    void complete(int ch);
public:
    uint64_t choppedTransfers=0,choppedWindows=0;
    explicit Dma(Bus& b):bus(b){}
    void resumeCdrom(){start(3);}
    void resumeMdec(){start(0);start(1);armMdecOutput();}
    int read(uint32_t address)const{
        int offset=int(address-0x1f801080);
        if(offset<0x70){int reg=(offset&15)/4;return reg<3?channels[offset/16][reg]:0;}
        return (offset&~3)==0x70?priority:(offset&~3)==0x74?interrupt:0;
    }
    void write(uint32_t address,int value,int mask);
    void tick(int cycles);
    int clocksToEvent()const;
    /** Kept apart from serialize(): states before version 3 do not hold it. */
    template<class Archive> void serializeCompletion(Archive& a){a(linkedCompletion);}
    void clearCompletion(){linkedCompletion=0;}
    template<class Archive> void serialize(Archive& a){a(channels,chopped,choppedMask,mdecOutput,spuRequest,linkedDelay,linkedYields,linkedLastAddress,linkedLastHeader,priority,interrupt);}
};
}  // namespace psxlab
