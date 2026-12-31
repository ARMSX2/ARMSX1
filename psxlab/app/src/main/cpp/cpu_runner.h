// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 ARMSX1 contributors
// Original PSX Lab native MIPS-I core and coherent block cache, independent of its host.
//
// The Android app drives it through JNI (cpu_jni.cpp, Host = the Java Bus) and the libretro core
// through C++ (psxlab/libretro, Host = the C++ Bus). A Host provides the six calls that used to be
// Java methods, each returning the packed bus status described at status():
//   uint64_t clock(int elapsed,bool isolated)      Bus.nativeClock
//   uint64_t finish(int elapsed,bool isolated)     Bus.nativeFinish
//   uint64_t read(uint32_t address,int width,int elapsed,bool isolated)              Bus.nativeRead
//   uint64_t write(uint32_t address,int width,uint32_t value,int elapsed,bool isolated) Bus.nativeWrite
//   int biosReadWaits(), int cdReadWaits()
// plus bool failed() (a host error is pending: stop at once) and void unsupported(const char*).
// Timing is NativeTiming on Android and any type with the same Path/Scope shape elsewhere.
#pragma once
#include "cpu_core.h"
#include "hardware_register_counters.h"
#include "cpu_gte.h"
#include "cpu_cache_eviction.h"
#include <chrono>
#include <cstring>
#include <deque>
#include <limits>

namespace psxcpu {
constexpr int Bios=0x200000,Scratch=0x280000,Generations=0x280400,CodeMask=0x281400,CdStatus=0x291400,Latch=0x291410;
constexpr int MemoryBytes=0x291430;
struct AddressFault {uint32_t address;bool store;};
struct Stop {};

/** Runahead: 2 MB of kept RAM over the live one. A page's compiled code is dropped only if a word of it differs. */
inline void putBackRam(uint8_t* memory,const uint8_t* held){
    constexpr int Page=4096;auto* generations=reinterpret_cast<uint64_t*>(memory+Generations);
    for(int page=0;page<0x200000/Page;page++){
        uint8_t* live=memory+page*Page;const uint8_t* kept=held+page*Page;if(!memcmp(live,kept,Page))continue;
        const uint8_t* code=memory+CodeMask+page*(Page/32);
        for(int at=0;at<Page;at+=4)if((code[at>>5]&(1<<((at>>2)&7)))&&memcmp(live+at,kept+at,4)){generations[page]++;break;}
        memcpy(live,kept,Page);
    }
}

template<class Host,class Timing>
struct CpuRunner {
    Host* host;
    CpuState* s;uint8_t* memory;uint64_t* generations;
    int elapsed=0,deadline=32,biosReadWaits=0,cdReadWaits=0;bool irq=false,recompile,frameBoundary=false,ramWaitStates;int projectionScale=65536;
    // CPU overclock, percent of the 33.8688 MHz clock. Instruction and wait costs are charged to
    // the machine's clock (devices, timers, the frame budget) scaled by 100/overclock; the fraction
    // carries in clockUnits, so 100 is exactly the unscaled path and no cycles are lost or gained.
    int overclock=100,clockUnits=0,stepClocks=1;
    std::unordered_map<uint32_t,std::unique_ptr<CpuBlock>> blocks;
    std::deque<uint32_t> blockOrder;
    CpuBlock* previous=nullptr;Timing timing;HardwareRegisterCounters registers;
    uint64_t cacheClears=0,cacheTrims=0;uint32_t changedPc=0,changedAddress=0,oldInstruction=0,newInstruction=0;
    uint64_t cacheHits=0,compiled=0,jitInstructions=0,interpreted=0,invalidations=0,linked=0,bridges=0,compileFailures=0,revalidated=0;
    uint32_t currentAt=0,currentWord=0;
    CpuRunner(Host* h,CpuState* state,uint8_t* mem,int options):host(h),s(state),memory(mem),generations(reinterpret_cast<uint64_t*>(mem+Generations)),recompile((options&1)!=0),ramWaitStates((options&2)!=0){
        biosReadWaits=host->biosReadWaits();cdReadWaits=host->cdReadWaits();
    }
    void setOverclock(int percent){int value=percent<25?25:percent>1000?1000:percent;if(value!=overclock){overclock=value;clockUnits=0;}}
    // Packed status: low 32 bits a read value, bits 32-60 clocks to the next device event, 61 a frame boundary, 62 IRQ.
    void status(uint64_t packed){deadline=int((packed>>32)&0x1fffffff);irq=(packed>>62)&1;frameBoundary=(packed>>61)&1;elapsed=0;bridges++;if(host->failed()){s->faultPc=currentAt;s->faultInstruction=currentWord;throw Stop{};}}
    uint64_t clockCall(){return host->clock(elapsed,s->cacheIsolated!=0);}
    int charge(int cpuClocks){if(overclock==100)return cpuClocks;int64_t units=int64_t(cpuClocks)*100+clockUnits;clockUnits=int(units%overclock);return int(units/overclock);}
    // CPU clocks that charge() turns into at most this many machine clocks, whatever the carry.
    int cpuClocksWithin(int clocks)const{return overclock==100||clocks<=0?clocks:int(std::min<int64_t>(INT32_MAX,int64_t(clocks)*overclock/100));}
    void tick(){stepClocks=charge(1);elapsed+=stepClocks;if(elapsed>=deadline)status(clockCall());}
    void wait(int clocks){clocks=charge(clocks);elapsed+=clocks;s->instructions+=clocks;if(elapsed>=deadline)status(clockCall());}
    int biosWait(int width)const{return (biosReadWaits>>(width==4?16:width==2?8:0))&255;}
    int fetchWait(uint32_t pc)const{return ramWaitStates && pc>=0xbfc00000 && pc<0xbfc80000?biosWait(4):0;}
    // Bus.writeLatch: JOY_STAT, GPUSTAT, timer counts and GPU DMA CHCR, exact for latch[0] clocks after the last host boundary.
    bool latched(uint32_t a,int width,uint32_t& value)const{
        int32_t latch[7];memcpy(latch,memory+Latch,sizeof latch);if(elapsed>=latch[0])return false;
        if(a>=0x1f801044&&a<0x1f801048){value=(uint32_t(latch[1])>>((a-0x1f801044)*8))&(width==4?~0u:width==2?0xffffu:0xffu);return true;}
        if(a==0x1f801814&&width==4){value=uint32_t(latch[2]);return true;}
        if(a==0x1f8010a8&&width==4){value=uint32_t(latch[6]);return true;}
        if((a==0x1f801100||a==0x1f801110||a==0x1f801120)&&width>=2){
            int32_t t=latch[3+((a>>4)&3)];if(t<0)return false;int advance=(t>>16)&15,count=t&65535;
            value=uint32_t(advance==1?count+elapsed:advance==8?count+(((t>>20)&7)+elapsed)/8:count)&65535u;return true;
        }
        return false;
    }
    uint32_t read(uint32_t address,int width,bool instruction=false){
        if(width>1 && (address&uint32_t(width-1)))throw AddressFault{address,false};uint32_t a=address&0x1fffffff,offset;
        // Data RAM reads consume six bus clocks in addition to the instruction.
        // Cached instruction fetches and scratchpad accesses do not use this wait.
        if(a<0x800000){offset=a&0x1fffff;if(ramWaitStates&&!instruction)wait(6);}
        else if(a>=0x1fc00000&&a<0x1fc80000){offset=Bios+a-0x1fc00000;if(ramWaitStates&&!instruction)wait(biosWait(width));}
        else if(a>=0x1f800000&&a<0x1f800400)offset=Scratch+a-0x1f800000;
        else{
            registers.record(a,width,false,currentAt); // Always: reports name the registers a stuck game polls.
            if(ramWaitStates&&a>=0x1f801800&&a<0x1f801804){
                wait((cdReadWaits>>(width==4?16:width==2?8:0))&255);
                // Read-only status latches are refreshed at every device/MMIO
                // boundary. Result/data ports still take the synchronized path.
                if(width==1&&(a==0x1f801800||a==0x1f801803))return memory[CdStatus+(a&3)];
            }
            uint32_t cached;if(latched(a,width,cached))return cached;
            uint64_t result=host->read(address,width,elapsed,s->cacheIsolated!=0);status(result);return uint32_t(result);
        }
        uint32_t value=0;memcpy(&value,memory+offset,size_t(width));return value;
    }
    void write(uint32_t address,uint32_t value,int width){
        if(width>1 && (address&uint32_t(width-1)))throw AddressFault{address,true};uint32_t a=address&0x1fffffff;
        // Rewriting decoded code with identical bytes leaves it valid: only a real change invalidates its page.
        if(a<0x800000){if(!s->cacheIsolated){uint32_t offset=a&0x1fffff;bool changed=memcmp(memory+offset,&value,size_t(width))!=0;memcpy(memory+offset,&value,size_t(width));if(changed&&(memory[CodeMask+(offset>>5)]&(1<<((offset>>2)&7))))generations[offset>>12]++;}return;}
        if(a>=0x1f800000&&a<0x1f800400){memcpy(memory+Scratch+a-0x1f800000,&value,size_t(width));return;}
        if(a>=0x1fc00000&&a<0x1fc80000)return;
        registers.record(a,width,true,currentAt);
        if(ramWaitStates&&width==1&&a==0x1f801800&&(value&3)==(memory[CdStatus]&3))return;
        status(host->write(address,width,value,elapsed,s->cacheIsolated!=0));
        if(a>=0x1f801000&&a<=0x1f801023){biosReadWaits=host->biosReadWaits();cdReadWaits=host->cdReadWaits();}
    }
    GteCore geometry(){return GteCore{s->gte,s->gte+32,0,false,projectionScale};}
    int gteRead(int r){return cpuGteRead(s,r);}
    void gteWrite(int r,int v){cpuGteWrite(s,r,v);}
    void gteControl(int r,int v){cpuGteControl(s,r,v);}
    void gteExecute(uint32_t word){auto g=geometry();if(!g.execute(int(word))){host->unsupported("Unsupported native CPU GTE command");throw Stop{};}}
    void commit(){if(s->loadReg)s->r[s->loadReg]=s->loadValue;s->loadReg=0;}
    void load(int r,int v){s->loadReg=r;s->loadValue=v;}
    void branch(bool taken,uint32_t target){s->branchPending=1;s->branchTaken=taken;if(taken)s->next=target;}
    void trap(int code,uint32_t at,bool delay,uint32_t bad=0){
        if(code==4||code==5)s->cop0[8]=int(bad);
        s->cop0[13]=(s->cop0[13]&0xff00)|(code<<2)|(delay?int32_t(0x80000000u):0)|(delay&&s->faultBranchTaken?0x40000000:0);
        if(delay&&s->faultBranchTaken)s->cop0[6]=int(s->faultBranchTarget);
        s->cop0[14]=int(delay?at-4:at);s->cop0[12]=(s->cop0[12]&~63)|((uint32_t(s->cop0[12])<<2)&63);
        s->pc=(s->cop0[12]&0x400000)?0xbfc00180:0x80000080;s->next=s->pc+4;s->branchPending=s->branchTaken=0;s->lastException=code;s->exceptions++;s->r[0]=0;
    }
    int add(int a,int b,bool subtract=false){int64_t value=subtract?int64_t(a)-b:int64_t(a)+b;if(value>INT32_MAX||value<INT32_MIN)throw 12;return int(value);}
    void step(const Decoded* cached=nullptr){
        currentAt=s->pc;currentWord=0;tick();uint32_t at=s->pc;bool delay=s->branchPending;
        s->faultBranchTaken=s->branchTaken;s->faultBranchTarget=s->next;
        if(irq)s->cop0[13]|=0x400;else s->cop0[13]&=~0x400;
        if((s->cop0[12]&1)&&(s->cop0[12]&s->cop0[13]&0xff00)){
            commit();if(s->cop0[12]&0x40000000){try{uint32_t w=read(at,4,true);if((w&0xfe000000)==0x4a000000)gteExecute(w);}catch(AddressFault&){} }
            trap(0,at,delay);s->instructions+=stepClocks;interpreted++;return;
        }
        uint32_t word;
        // Decoded/JIT host caches do not turn KSEG1 ROM into guest cached memory.
        wait(fetchWait(at));
        try{word=cached?cached->word:read(at,4,true);}catch(AddressFault& e){commit();trap(4,at,delay,e.address);s->instructions+=stepClocks;interpreted++;return;}
        currentWord=word;Decoded d=cached?*cached:Decoded(word,at);int a=s->r[d.s],b=s->r[d.t];uint32_t merge=s->loadReg==uint32_t(d.t)&&d.t?s->loadValue:b;
        commit();s->pc=s->next;s->next+=4;s->branchPending=s->branchTaken=0;
        try{
            switch(d.op){
                case 0:switch(d.fun){
                    case 0:s->r[d.d]=uint32_t(b)<<d.shift;break;case 2:s->r[d.d]=uint32_t(b)>>d.shift;break;case 3:s->r[d.d]=b>>d.shift;break;
                    case 4:s->r[d.d]=uint32_t(b)<<(a&31);break;case 6:s->r[d.d]=uint32_t(b)>>(a&31);break;case 7:s->r[d.d]=b>>(a&31);break;
                    case 8:branch(true,uint32_t(a));break;case 9:s->r[d.d]=int(at+8);branch(true,uint32_t(a));break;
                    case 12:trap(8,at,delay);break;case 13:trap(9,at,delay);break;
                    case 16:s->r[d.d]=s->hi;break;case 17:s->hi=a;break;case 18:s->r[d.d]=s->lo;break;case 19:s->lo=a;break;
                    case 24:{int64_t p=int64_t(a)*b;s->lo=int(p);s->hi=int(p>>32);break;}
                    case 25:{uint64_t p=uint64_t(uint32_t(a))*uint32_t(b);s->lo=int(p);s->hi=int(p>>32);break;}
                    case 26:if(!b){s->lo=a>=0?-1:1;s->hi=a;}else if(a==INT32_MIN&&b==-1){s->lo=INT32_MIN;s->hi=0;}else{s->lo=a/b;s->hi=a%b;}break;
                    case 27:if(!b){s->lo=-1;s->hi=a;}else{s->lo=int(uint32_t(a)/uint32_t(b));s->hi=int(uint32_t(a)%uint32_t(b));}break;
                    case 32:s->r[d.d]=add(a,b);break;case 33:s->r[d.d]=uint32_t(a)+uint32_t(b);break;case 34:s->r[d.d]=add(a,b,true);break;case 35:s->r[d.d]=uint32_t(a)-uint32_t(b);break;
                    case 36:s->r[d.d]=a&b;break;case 37:s->r[d.d]=a|b;break;case 38:s->r[d.d]=a^b;break;case 39:s->r[d.d]=~(a|b);break;case 42:s->r[d.d]=a<b;break;case 43:s->r[d.d]=uint32_t(a)<uint32_t(b);break;
                    default:trap(10,at,delay);break;
                }break;
                case 1:if(d.t==16||d.t==17)s->r[31]=int(at+8);branch((d.t&1)?a>=0:a<0,at+4+uint32_t(d.imm*4));break;
                case 2:case 3:if(d.op==3)s->r[31]=int(at+8);branch(true,((at+4)&0xf0000000)|((word&0x3ffffff)<<2));break;
                case 4:branch(a==b,at+4+uint32_t(d.imm*4));break;case 5:branch(a!=b,at+4+uint32_t(d.imm*4));break;case 6:branch(a<=0,at+4+uint32_t(d.imm*4));break;case 7:branch(a>0,at+4+uint32_t(d.imm*4));break;
                case 8:s->r[d.t]=add(a,d.imm);break;case 9:s->r[d.t]=uint32_t(a)+uint32_t(d.imm);break;case 10:s->r[d.t]=a<d.imm;break;case 11:s->r[d.t]=uint32_t(a)<uint32_t(d.imm);break;
                case 12:s->r[d.t]=a&d.u;break;case 13:s->r[d.t]=a|d.u;break;case 14:s->r[d.t]=a^d.u;break;case 15:s->r[d.t]=uint32_t(d.u)<<16;break;
                case 16:
                    if((s->cop0[12]&0x10000002)==2){trap(11,at,delay);break;}
                    if(d.s==0){if(d.d==0||d.d==1||d.d==2||d.d==4||d.d==10)trap(10,at,delay);else load(d.t,s->cop0[d.d]);}
                    else if(d.s==4){if(d.d==13)s->cop0[13]=(s->cop0[13]&~0x300)|(b&0x300);else if(d.d!=8&&d.d!=14&&d.d!=15)s->cop0[d.d]=b;s->cacheIsolated=(s->cop0[12]&0x10000)!=0;}
                    else if(d.s==16&&d.fun==16)s->cop0[12]=(s->cop0[12]&~15)|((uint32_t(s->cop0[12])>>2)&15);else trap(10,at,delay);break;
                case 17:case 19:trap(11,at,delay);s->cop0[13]|=(d.op&3)<<28;break;
                case 18:
                    if(!(s->cop0[12]&0x40000000)){trap(11,at,delay);s->cop0[13]|=2<<28;break;}
                    if(d.s>=16)gteExecute(word);else switch(d.s){case 0:load(d.t,gteRead(d.d));break;case 2:load(d.t,s->gte[32+d.d]);break;case 4:gteWrite(d.d,b);break;case 6:gteControl(d.d,b);break;case 8:branch((d.t&1)==0,at+4+uint32_t(d.imm*4));break;default:trap(10,at,delay);break;}break;
                case 50:case 58:
                    if(!(s->cop0[12]&0x40000000)){trap(11,at,delay);s->cop0[13]|=2<<28;break;}
                    if(d.op==50)gteWrite(d.t,int(read(uint32_t(a)+d.imm,4)));else{const uint32_t value=uint32_t(gteRead(d.t));write(uint32_t(a)+d.imm,value,4);if(d.t>=12&&d.t<16)if(auto* tables=pgxpTables.load(std::memory_order_relaxed))tables->store(uint32_t(a)+d.imm,value,d.t);}break;
                case 32:load(d.t,int8_t(read(uint32_t(a)+d.imm,1)));break;case 33:load(d.t,int16_t(read(uint32_t(a)+d.imm,2)));break;
                case 34:{uint32_t address=uint32_t(a)+d.imm;load(d.t,int((merge&(0xffffffu>>((address&3)*8)))|(read(address&~3u,4)<<((3-(address&3))*8))));break;}
                case 35:load(d.t,int(read(uint32_t(a)+d.imm,4)));break;case 36:load(d.t,int(read(uint32_t(a)+d.imm,1)));break;case 37:load(d.t,int(read(uint32_t(a)+d.imm,2)));break;
                case 38:{uint32_t address=uint32_t(a)+d.imm;load(d.t,int((merge&(0xffffff00u<<((3-(address&3))*8)))|(read(address&~3u,4)>>((address&3)*8))));break;}
                case 40:write(uint32_t(a)+d.imm,uint32_t(b),1);break;case 41:write(uint32_t(a)+d.imm,uint32_t(b),2);break;
                case 42:{uint32_t address=uint32_t(a)+d.imm;for(unsigned i=0;i<=(address&3);i++)write((address&~3u)+i,uint32_t(b)>>((3-(address&3)+i)*8),1);break;}
                case 43:write(uint32_t(a)+d.imm,uint32_t(b),4);break;
                case 46:{uint32_t address=uint32_t(a)+d.imm;for(unsigned i=address&3;i<4;i++)write((address&~3u)+i,uint32_t(b)>>((i-(address&3))*8),1);break;}
                default:trap(10,at,delay);break;
            }
        }catch(int code){trap(code,at,delay);}catch(AddressFault& fault){trap(fault.store?5:4,at,delay,fault.address);}
        s->r[0]=0;s->instructions+=stepClocks;interpreted++;
    }
    bool valid(CpuBlock* block)const{return block && block->pc==s->pc && (block->page<0||block->version==generations[block->page]);}
    bool revalidate(CpuBlock* block){
        if(block->code.empty()||block->page<0)return false;typename Timing::Scope measured(timing,Timing::CPU_CHECK,s->pc);
        // A page generation covers every block on that 4 KiB page. Only discard
        // this block if one of its own decoded instructions actually changed,
        // including an included branch delay slot. RAM is owned by this thread.
        for(const Decoded& instruction:block->code){
            uint32_t word;memcpy(&word,memory+(instruction.at&0x1fffff),4);
            if(word!=instruction.word){changedPc=s->pc;changedAddress=instruction.at;oldInstruction=instruction.word;newInstruction=word;return false;}
        }
        block->version=generations[block->page];revalidated++;return true;
    }
    void trimCache(CpuBlock* protectedBlock=nullptr){
        typename Timing::Scope measured(timing,Timing::CPU_CLEAR,s->pc);
        previous=nullptr;
        if(evictCpuBlocks(blocks,blockOrder,128,protectedBlock))cacheTrims++;
        // Keep the conservative code-word mask: retained blocks still require
        // write tracking, and stale bits only cause extra generation checks.
    }
    // Compiling every block of newly loaded code in one frame froze Valkyrie Profile's first battle for
    // 140 ms (3,662 blocks). Each emulation slice (~6 a frame) may spend this long compiling; further
    // blocks run interpreted and compile in a later slice.
    static constexpr int64_t CompileBudgetNs=1'500'000;
    int64_t compileSpentNs=0;
    static int64_t monotonicNs(){return std::chrono::duration_cast<std::chrono::nanoseconds>(std::chrono::steady_clock::now().time_since_epoch()).count();}
    void compile(CpuBlock* block){
        if(compileSpentNs>=CompileBudgetNs){if(!block->compilePending)deferredCompiles++;block->compilePending=true;return;}
        block->compilePending=false;int64_t started=monotonicNs();
        {typename Timing::Scope compiling(timing,Timing::CPU_COMPILE,s->pc);if(compileArm64(*block))compiled++;else compileFailures++;}
        compileSpentNs+=monotonicNs()-started;
    }
    uint64_t deferredCompiles=0;
    CpuBlock* findBlock(){
        if(previous)for(CpuBlock* link:previous->links)if(valid(link)){linked++;if(link->compilePending&&!link->function)compile(link);return link;}
        auto it=blocks.find(s->pc);CpuBlock* block=it==blocks.end()?nullptr:it->second.get();
        if(block&&!valid(block)){invalidations++;if(!revalidate(block)){block->function=nullptr;block->codePage.reset();block->executable=nullptr;block->code.clear();}}
        if(block&&!block->code.empty()){cacheHits++;if(block->compilePending&&!block->function)compile(block);}
        else{
            typename Timing::Scope building(timing,Timing::CPU_BUILD,s->pc);
            if(CpuCodePage::allocatedBytes.load(std::memory_order_relaxed)>32*1024*1024)trimCache(block);
            uint32_t p=s->pc&0x1fffffff;if((s->pc&3)||!(p<0x800000 || (p>=0x1fc00000&&p<0x1fc80000)))return nullptr;
            if(!block){if(blocks.size()>=65536)trimCache();auto owner=std::make_unique<CpuBlock>(s->pc);block=owner.get();blocks.emplace(s->pc,std::move(owner));blockOrder.push_back(s->pc);}
            block->page=p<0x800000?int((p&0x1fffff)>>12):-1;block->version=block->page<0?0:generations[block->page];
            for(int i=0;i<CpuBlock::MaximumInstructions;i++){
                uint32_t at=s->pc+uint32_t(i*4),physical=at&0x1fffffff;if((physical>>12)!=(p>>12))break;
                uint32_t word=0;uint32_t offset=p<0x800000?(physical&0x1fffff):Bios+physical-0x1fc00000;memcpy(&word,memory+offset,4);Decoded d(word,at);
                if(p<0x800000)memory[CodeMask+(offset>>5)]|=uint8_t(1<<((offset>>2)&7));
                if(!d.compilable()){
                    if(d.branch()&&i<CpuBlock::MaximumInstructions-1&&((physical+4)>>12)==(p>>12)){
                        uint32_t slot;memcpy(&slot,memory+offset+4,4);
                        Decoded delay(slot,at+4);if(delay.compilable()&&!delay.memory()&&!delay.gte()){if(p<0x800000)memory[CodeMask+((offset+4)>>5)]|=uint8_t(1<<(((offset+4)>>2)&7));block->code.push_back(d);block->code.push_back(delay);break;}
                    }
                    if(block->code.empty())block->code.push_back(d);break;
                }
                block->code.push_back(d);if(d.store())break;
            }
            // Generated memory operations only complete for RAM. Prefix costs
            // exclude an instruction which exits to the interpreter for MMIO,
            // scratchpad or an address fault.
            block->ramReadClocks.assign(1,0);for(const Decoded& d:block->code)block->ramReadClocks.push_back(block->ramReadClocks.back()+((d.memory()&&!d.store()&&d.compilable())?6:0));
            block->compilePending=false;if(recompile&&(block->code.front().compilable()||(block->code.size()>=2&&block->code.front().branch())))compile(block);
        }
        if(previous){if(!previous->links[0]||previous->links[0]->pc==block->pc)previous->links[0]=block;else previous->links[1]=block;}
        return block;
    }
    int run(int budget,bool stopFrame){
        currentAt=s->pc;currentWord=0;uint64_t start=s->instructions;compileSpentNs=0;
        try{
            status(host->clock(0,s->cacheIsolated!=0));
            while(s->instructions-start<uint64_t(budget)){
                if(stopFrame&&frameBoundary)break;
                CpuBlock* block=findBlock();int remaining=budget-int(s->instructions-start);
                int cause=(s->cop0[13]&~0x400)|(irq?0x400:0);
                bool pendingIrq=(s->cop0[12]&1)&&(s->cop0[12]&cause&0xff00);
                int instructionClocks=1+fetchWait(s->pc);
                int blockClocks=block?int(block->code.size())*instructionClocks+(ramWaitStates?block->ramReadClocks.back():0):0;
                if(block&&block->function&&block->codePage->executable&&!s->branchPending&&!s->cacheIsolated&&!pendingIrq&&remaining>0&&deadline-elapsed>instructionClocks){
                    if(irq)s->cop0[13]|=0x400;else s->cop0[13]&=~0x400;
                    int available=cpuClocksWithin(std::min(remaining,deadline-elapsed-1)),limit=int(block->code.size());
                    if(blockClocks>available)limit=block->instructionLimit(available,instructionClocks,ramWaitStates);
                    int count=block->function(s,memory,generations,memory+CodeMask,limit,projectionScale);int clocks=charge(count*instructionClocks+(ramWaitStates?block->ramReadClocks[size_t(count)]:0));s->instructions+=clocks;elapsed+=clocks;jitInstructions+=count;
                    if(count<int(block->code.size())&&s->instructions-start<uint64_t(budget)){if(elapsed+1>=deadline)step();else step(&block->code[size_t(count)]);}
                }else if(block){
                    for(const Decoded& d:block->code){if(s->pc!=d.at||s->instructions-start>=uint64_t(budget))break;
                        bool delay=s->branchPending;
                        // A device callback can DMA new code immediately before this instruction.
                        if(elapsed+1>=deadline)step();else step(&d);
                        if(delay||(stopFrame&&frameBoundary)||d.store() || (block->page>=0&&block->version!=generations[block->page]))break;
                    }
                }else step();
                previous=block;
            }
            status(host->finish(elapsed,s->cacheIsolated!=0));
        }catch(Stop&){}
        return int(s->instructions-start);
    }
};
}  // namespace psxcpu
