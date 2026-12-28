// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 ARMSX1 contributors
#include "mdec.h"
#include "bus.h"
#include "mdec_transform.h"
#include <algorithm>

namespace psxlab {
namespace {
const int Zigzag[64]={
    0,1,8,16,9,2,3,10,17,24,32,25,18,11,4,5,
    12,19,26,33,40,48,41,34,27,20,13,6,7,14,21,28,
    35,42,49,56,57,50,43,36,29,22,15,23,30,37,44,51,
    58,59,52,45,38,31,39,46,53,60,61,54,47,55,62,63};
}

void Mdec::control(int value){
    if(value<0)reset();
    controlBits=value&0x60000000;
    bus.dma.resumeMdec();
}

int Mdec::status()const{
    int current=output.empty()?(block<2?block+4:block-2):output.front().block;
    int depth=(uint32_t(format)>>25)&3;
    if(depth<2)current=4;
    // Synchronous IDCT queues macroblocks ahead of the hardware output stage; the last one may stay in the FIFO after busy clears.
    int finalWords=depth==0?8:depth==1?16:depth==2?192:128;
    bool busy=remaining>0||outputWords>finalWords;
    return int((outputWords==0?0x80000000u:0u)|(busy?0x20000000u:0u)|(inputRequest()?0x10000000u:0u)|(outputRequest()?0x08000000u:0u)
        |uint32_t(format)|uint32_t(current<<16)|uint32_t(remaining>0?(remaining-1)&65535:idleCount));
}

void Mdec::write(int value){
    if(remaining==0){
        command=value;kind=int(uint32_t(value)>>29);format=int((uint32_t(value)>>2)&0x07800000);parameterIndex=0;
        coefficient=-1;block=0;
        remaining=kind==1?value&65535:kind==2?((value&1)?32:16):kind==3?32:0;
        idleCount=remaining>0?65535:value&65535;
    }else{
        if(kind==2){for(int i=0;i<4;i++){int at=parameterIndex*4+i;(at<64?luma:chroma)[at&63]=(uint32_t(value)>>(i*8))&255;}}
        else if(kind==3){scale[parameterIndex*2]=int16_t(value);scale[parameterIndex*2+1]=int16_t(uint32_t(value)>>16);}
        else if(kind==1){halfword(value&65535);halfword(int(uint32_t(value)>>16));}
        parameterIndex++;remaining--;
        if(remaining==0)idleCount=65535;
    }
    bus.dma.resumeMdec();
}

void Mdec::halfword(int value){
    if(coefficient<0){
        if(value==0xfe00)return;
        coefficients.fill(0);coefficient=0;qScale=value>>10;
    }else{
        coefficient+=(value>>10)+1;
        if(coefficient>=64){
            PsxMdec::transform(coefficients.data(),scale.data(),blocks[block].data());
            int depth=(uint32_t(format)>>25)&3;
            if(depth<2){packMono(blocks[block],depth);block=0;}
            else{if(block>=2)packColor(block-2,depth);block=(block+1)%6;}
            coefficient=-1;return;
        }
    }
    int sign=int(uint32_t(value)<<22)>>22;
    const auto& quant=((uint32_t(format)>>25)&3)>=2&&block<2?chroma:luma;
    int v=qScale==0?sign*2:coefficient==0?sign*quant[0]:(sign*quant[coefficient]*qScale+4)>>3;
    coefficients[qScale==0?coefficient:Zigzag[coefficient]]=std::max(-1024,std::min(1023,v));
}

void Mdec::packMono(const std::array<int32_t,64>& pixels,int depth){
    int perWord=depth==0?8:4,bits=depth==0?4:8;
    std::vector<int32_t> words(64/perWord,0);
    for(int i=0;i<64;i++){int v=sample(pixels[i]);if(bits==4)v>>=4;words[i/perWord]|=v<<((i%perWord)*bits);}
    enqueue(std::move(words),4,depth);
}

void Mdec::packColor(int quadrant,int depth){
    std::vector<uint8_t> pixels(depth==3?128:192);int at=0;
    int xOffset=(quadrant&1)*8,yOffset=(quadrant>>1)*8;
    for(int y=0;y<8;y++)for(int x=0;x<8;x++){
        int uv=(y+yOffset)/2*8+(x+xOffset)/2;
        int cr=blocks[0][uv],cb=blocks[1][uv],l=blocks[quadrant+2][y*8+x];
        int r=component(l+((1436*cr+512)>>10));
        int g=component(l+((-352*cb-731*cr+512)>>10));
        int b=component(l+((1815*cb+512)>>10));
        if(depth==3){int rgb=(r>>3)|((g>>3)<<5)|((b>>3)<<10)|((format&0x800000)?0x8000:0);pixels[at++]=uint8_t(rgb);pixels[at++]=uint8_t(rgb>>8);}
        else{pixels[at++]=uint8_t(r);pixels[at++]=uint8_t(g);pixels[at++]=uint8_t(b);}
    }
    std::vector<int32_t> words(pixels.size()/4,0);
    for(size_t i=0;i<pixels.size();i++)words[i/4]|=int32_t(pixels[i])<<((i&3)*8);
    enqueue(std::move(words),quadrant,depth);
}

int Mdec::read(){
    if(outputWords==0)return lastRead;
    Output& first=output.front();lastRead=first.words[outputIndex++];outputWords--;
    if(outputIndex==int(first.words.size())){output.pop_front();outputIndex=0;}
    return lastRead;
}

int Mdec::dmaAddressOffset()const{
    if(output.empty()||output.front().depth<2)return 0;
    const Output& first=output.front();
    int rowWords=first.depth==3?4:6;
    int linear=first.block*rowWords*8+outputIndex;
    int raster=((first.block/2)*8+outputIndex/rowWords)*rowWords*2+(first.block&1)*rowWords+outputIndex%rowWords;
    return (raster-linear)*4;
}
}  // namespace psxlab
