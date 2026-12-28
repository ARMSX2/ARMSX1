// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 ARMSX1 contributors
// Functional MDEC: streaming RLE, programmable IDCT (mdec_transform.h) and pixel packing. C++ port of Mdec.java.
#pragma once
#include <array>
#include <cstdint>
#include <deque>
#include <vector>

namespace psxlab {
class Bus;

class Mdec {
    struct Output {std::vector<int32_t> words;int block=0,depth=0;template<class A> void serialize(A& a){a(words,block,depth);}};
    Bus& bus;
    std::array<int32_t,64> luma{},chroma{},scale{},coefficients{};
    std::array<std::array<int32_t,64>,6> blocks{};
    std::deque<Output> output;
    int command=0,kind=0,remaining=0,parameterIndex=0,format=0,controlBits=0,block=0,coefficient=-1,qScale=0;
    int outputIndex=0,outputWords=0,idleCount=0,lastRead=0;
    void reset(){command=kind=remaining=parameterIndex=format=controlBits=block=outputIndex=outputWords=idleCount=0;coefficient=-1;lastRead=0;output.clear();}
    void halfword(int value);
    int component(int value)const{value=value<-128?-128:value>127?127:value;return (value&255)^((format&0x1000000)==0?128:0);}
    int sample(int value)const{value=int(uint32_t(value)<<23)>>23;return component(value);}
    void packMono(const std::array<int32_t,64>& pixels,int depth);
    void packColor(int quadrant,int depth);
    void enqueue(std::vector<int32_t> words,int quadrant,int depth){outputWords+=int(words.size());output.push_back(Output{std::move(words),quadrant,depth});}
public:
    explicit Mdec(Bus& b):bus(b){reset();}
    void control(int value);
    int status()const;
    bool inputRequest()const{return (controlBits&0x40000000)!=0;}
    bool outputRequest()const{return (controlBits&0x20000000)!=0&&outputWords>0;}
    int availableWords()const{return outputWords;}
    void write(int value);
    int read();
    int dmaAddressOffset()const;
    template<class Archive> void serialize(Archive& a){a(luma,chroma,scale,coefficients,blocks,output,command,kind,remaining,parameterIndex,format,controlBits,block,coefficient,qScale,outputIndex,outputWords,idleCount,lastRead);}
};
}  // namespace psxlab
