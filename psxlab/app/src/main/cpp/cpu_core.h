// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 ARMSX1 contributors
#pragma once
#include <cstdint>
#include <cstddef>
#include <cstring>
#include <vector>
#include <memory>
#include <unordered_map>
// Executable pages are only made by the ARM64 translator (cpu_arm64.cpp, Linux/Android). Elsewhere
// (the libretro core on Windows or x86) the block cache still exists but never runs generated code.
#if defined(__aarch64__) && !defined(_WIN32) && !defined(__APPLE__)
#include <sys/mman.h>
#include <unistd.h>
#define PSX_CPU_MMAP 1
#else
#include <cstdlib>
#ifndef MAP_FAILED
#define MAP_FAILED (reinterpret_cast<void*>(-1))
#endif
#endif
#include <atomic>
#include <algorithm>

// Shared with NativeCpu.java. All state and memory belong to the core thread.
struct CpuState {
    int32_t r[32],cop0[32];
    uint32_t pc,next;int32_t hi,lo;uint32_t loadReg;int32_t loadValue;
    uint32_t branchPending,branchTaken,faultBranchTaken,faultBranchTarget;
    uint32_t lastException,faultPc,faultInstruction,cacheIsolated;
    uint64_t instructions,exceptions;
    int32_t gte[64];
};
static_assert(offsetof(CpuState,instructions)==312 && offsetof(CpuState,gte)==328 && sizeof(CpuState)==584);
struct Decoded {
    uint32_t word,at;int op,s,t,d,imm,u,fun,shift;
    Decoded(uint32_t w,uint32_t p):word(w),at(p),op(w>>26),s((w>>21)&31),t((w>>16)&31),d((w>>11)&31),imm(int16_t(w)),u(w&65535),fun(w&63),shift((w>>6)&31){}
    bool store()const{return op==40||op==41||op==42||op==43||op==46||op==58;}
    bool gte()const {
        if(op!=18)return false;if(s<16)return s==0||s==2||s==4||s==6;
        switch(fun){case 1:case 6:case 0xc:case 0x10:case 0x11:case 0x12:case 0x13:case 0x14:case 0x16:case 0x1b:case 0x1c:case 0x1e:case 0x20:case 0x28:case 0x29:case 0x2a:case 0x2d:case 0x2e:case 0x30:case 0x3d:case 0x3e:case 0x3f:return true;default:return false;}
    }
    bool compilable()const {
        if(gte())return true;
        if(op==0)return fun==0||fun==2||fun==3||fun==4||fun==6||fun==7||fun==16||fun==17||fun==18||fun==19||fun==24||fun==25||fun==26||fun==27||fun==33||fun==35||fun==36||fun==37||fun==38||fun==39||fun==42||fun==43;
        return op==9||op==10||op==11||op==12||op==13||op==14||op==15||op==32||op==33||op==35||op==36||op==37||op==40||op==41||op==43;
    }
    bool memory()const{return op>=32;}
    bool branch()const{return (op>=1&&op<=7)||(op==0&&(fun==8||fun==9));}
};
struct CpuCodePage {
    inline static std::atomic<size_t> allocatedBytes{0};
    void* memory;size_t bytes,used=0;bool executable=false;
#if PSX_CPU_MMAP
    explicit CpuCodePage(size_t n):memory(mmap(nullptr,n,PROT_READ|PROT_WRITE,MAP_PRIVATE|MAP_ANONYMOUS,-1,0)),bytes(n){if(memory!=MAP_FAILED)allocatedBytes.fetch_add(bytes,std::memory_order_relaxed);}
    ~CpuCodePage(){if(memory!=MAP_FAILED){munmap(memory,bytes);allocatedBytes.fetch_sub(bytes,std::memory_order_relaxed);}}
#else
    explicit CpuCodePage(size_t n):memory(std::malloc(n)),bytes(n){if(!memory)memory=MAP_FAILED;else allocatedBytes.fetch_add(bytes,std::memory_order_relaxed);}
    ~CpuCodePage(){if(memory!=MAP_FAILED){std::free(memory);allocatedBytes.fetch_sub(bytes,std::memory_order_relaxed);}}
#endif
};
struct CpuBlock {
    static constexpr int MaximumInstructions=64;
    uint32_t pc;uint64_t version;int page;
    std::vector<Decoded> code;
    std::vector<int> ramReadClocks;
    void* executable=nullptr;size_t executableBytes=0;
    std::shared_ptr<CpuCodePage> codePage;
    using Function=int(*)(CpuState*,uint8_t*,uint64_t*,uint8_t*,int,int);
    Function function=nullptr;
    bool compilePending=false; // Built but not yet compiled: this slice's compile budget was spent.
    bool retiring=false;
    int instructionLimit(int clocks,int instructionClocks,bool ramWaitStates)const{
        int lo=0,hi=std::min(int(code.size()),std::max(0,clocks/instructionClocks));
        if(hi*instructionClocks+(ramWaitStates?ramReadClocks[size_t(hi)]:0)<=clocks)return hi;
        while(lo<hi){int mid=(lo+hi+1)/2,cost=mid*instructionClocks+(ramWaitStates?ramReadClocks[size_t(mid)]:0);if(cost<=clocks)lo=mid;else hi=mid-1;}return lo;
    }
    CpuBlock* links[2]={};
    explicit CpuBlock(uint32_t p):pc(p),version(0),page(-1){}
};
bool compileArm64(CpuBlock& block);
