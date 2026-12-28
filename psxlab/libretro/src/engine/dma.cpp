// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 ARMSX1 contributors
#include "bus.h"
#include <algorithm>

namespace psxlab {

void Dma::write(uint32_t address,int value,int mask){
    int offset=int(address-0x1f801080);
    if(offset<0x70){
        int ch=offset/16,reg=(offset&15)/4;
        if(reg<3){
            channels[ch][reg]=(channels[ch][reg]&~mask)|(value&mask);
            if(reg==0)channels[ch][reg]&=0xffffff;
            if(reg==2){chopped[ch].reset();choppedMask&=~(1<<ch);if(ch==1)mdecOutput.reset();if(ch==2)linkedDelay=linkedCompletion=0;if(ch==4)spuRequest.reset();start(ch);}
        }
    }
    else if((offset&~3)==0x70){priority=(priority&~mask)|(value&mask);for(int ch=0;ch<7;ch++)start(ch);}
    else if((offset&~3)==0x74){int controls=mask&0xffffff;interrupt=(interrupt&~controls)|(value&controls);interrupt&=~(value&mask&0x7f000000);updateInterrupt();}
}

void Dma::updateInterrupt(){
    bool previous=interrupt<0;
    bool active=(interrupt&0x8000)||((interrupt&0x800000)&&(interrupt&0x7f000000));
    if(active){interrupt|=int(0x80000000u);if(!previous)bus.raiseInterrupt(3);}else interrupt&=0x7fffffff;
}

void Dma::transfer(int ch){
    if(chopped[ch]||(ch==1&&mdecOutput)||(ch==2&&(linkedDelay>0||linkedCompletion>0))||(ch==4&&spuRequest))return;
    int control=channels[ch][2],mode=(uint32_t(control)>>9)&3;
    if((priority&(8<<(ch*4)))==0||(control&0x1000000)==0||(mode==0&&(control&0x10000000)==0))return;
    if(ch==5)throw Unsupported("DMA channel 5 is not implemented");
    bool chopping=(control&0x100)!=0;
    if(chopping&&mode!=0)throw Unsupported("DMA chopping is only supported in burst mode");
    int address=channels[ch][0]&0x1ffffc,step=(control&2)?-4:4;
    if(mode==2){
        if(ch!=2||(control&1)==0)throw Unsupported("Invalid GPU linked-list DMA direction");
        std::unordered_set<int> visited;int64_t sent=0;
        while(true){
            if(!visited.insert(address).second){
                // Re-read RAM after yielding: a cycle is neither a host exception nor a completed DMA.
                linkedDelay=int(std::max<int64_t>(LinkedRetryClocks,std::min<int64_t>(sent,LinkedMaxRetryClocks)));linkedYields++;
                return;
            }
            int header=bus.read32(uint32_t(address)),words=int(uint32_t(header)>>24);
            linkedLastAddress=address;linkedLastHeader=header;sent+=words+1;
            for(int i=0;i<words;i++){address=(address+4)&0x1ffffc;bus.gpu.write(bus.read32(uint32_t(address)));}
            // Test the end bit before masking the RAM mirror/address bits.
            if(header&0x800000){
                // MADR shows the end marker at once; busy and IRQ3 follow the transfer time.
                channels[ch][0]=0xffffff;linkedCompletion=int(std::max<int64_t>(LinkedCompleteMinClocks,std::min<int64_t>(sent,LinkedMaxRetryClocks)));return;
            }
            channels[ch][0]=header&0xfffffc;address=header&0x1ffffc;
        }
    }else{
        if(mode>1)throw Unsupported("Reserved DMA synchronization mode");
        int64_t words=channels[ch][1]&65535;if(words==0)words=65536;
        if(mode==1){int64_t blocks=(uint32_t(channels[ch][1])>>16)&65535;words*=blocks==0?65536:blocks;}
        if(words>1048576)throw Unsupported("DMA transfer exceeds diagnostic limit");
        if(ch==6&&(mode!=0||(control&1)))throw Unsupported("Unsupported OTC DMA mode");
        if(ch==0){
            if((control&1)==0)throw Unsupported("MDEC input DMA must read RAM");
            if(!bus.mdec.inputRequest())return;
        }
        if(ch==1){
            if((control&1)||step!=4)throw Unsupported("Unsupported MDEC output DMA direction");
            if(!chopping){
                // Output DMA must not finish inside the CHCR write; movie callbacks publish state after starting it.
                mdecOutput=OutputTransfer{address,int(words),control,0,0};armMdecOutput();return;
            }
            if(!bus.mdec.outputRequest())return;
        }
        if(ch==3){
            if(mode!=0||(control&1))throw Unsupported("Unsupported CD-ROM DMA mode");
            // DREQ starts a burst when the sector buffer has data; overreads are zero-filled.
            if(bus.cdrom.availableBytes()==0)return;
        }
        if(chopping){
            int wordCycles=ch==3?40:ch==4?4:1;
            chopped[ch]=Chopped(address,int(words),control,wordCycles);choppedMask|=1<<ch;
            channels[ch][2]&=~0x10000000;choppedTransfers++;return;
        }
        if(ch==4&&mode==1){
            int blockWords=channels[ch][1]&65535;if(blockWords==0)blockWords=65536;
            // Request DMA yields while the SPU drains its transfer FIFO.
            SpuRequest state{address,int(words),0,blockWords,control};
            transferSpuBlock(state);
            if(state.remaining>0)spuRequest=state;else complete(4);
            return;
        }
        for(int64_t i=0;i<words;i++){
            transferWord(ch,address,control,i==words-1);
            address=(address+step)&0x1ffffc;
        }
        if(mode==1){
            // Request mode decrements BA to zero; publish completion before IRQ3. Burst BCR is retained.
            channels[ch][0]=address;channels[ch][1]&=65535;
        }
    }
    complete(ch);
}

void Dma::transferSpuBlock(SpuRequest& state){
    int n=std::min(state.blockWords,state.remaining),step=(state.control&2)?-4:4;
    for(int i=0;i<n;i++){transferWord(4,state.address,state.control,false);state.address=(state.address+step)&0x1ffffc;}
    state.remaining-=n;state.delay=n*32; // 16 CPU clocks per SPU halfword.
    channels[4][0]=state.address;
    channels[4][1]=(channels[4][1]&65535)|((state.remaining/state.blockWords)<<16);
}

void Dma::armMdecOutput(){
    if(!mdecOutput||mdecOutput->chunkWords!=0||!bus.mdec.outputRequest())return;
    int block=channels[1][1]&65535;if(block==0)block=65536;
    mdecOutput->chunkWords=std::min(mdecOutput->words,std::min(block,bus.mdec.availableWords()));
    mdecOutput->delay=mdecOutput->chunkWords;
}

void Dma::transferWord(int ch,int address,int control,bool last){
    if(ch==0)bus.mdec.write(bus.read32(uint32_t(address)));
    else if(ch==1){int destination=(address+bus.mdec.dmaAddressOffset())&0x1ffffc;bus.dmaWrite32(destination,bus.mdec.read());}
    else if(ch==6)bus.dmaWrite32(address,last?0xffffff:(address-4)&0x1fffff);
    else if(ch==3)bus.dmaWrite32(address,bus.cdrom.readDmaWord());
    else if(ch==4){
        if(control&1){int word=bus.read32(uint32_t(address));bus.spu.writeTransfer(word&65535);bus.spu.writeTransfer(int(uint32_t(word)>>16));}
        else{int lo=bus.spu.readTransfer();int hi=bus.spu.readTransfer();bus.dmaWrite32(address,lo|(hi<<16));}
    }
    else if(control&1)bus.gpu.write(bus.read32(uint32_t(address)));else bus.dmaWrite32(address,bus.gpu.read());
}

void Dma::tick(int cycles){
    int spuElapsed=cycles;
    while(spuRequest&&(priority&0x80000)){
        SpuRequest& state=*spuRequest;
        if(spuElapsed<state.delay){state.delay-=spuElapsed;break;}
        spuElapsed-=state.delay;transferSpuBlock(state);
        if(state.remaining==0){spuRequest.reset();complete(4);}
    }
    if(linkedCompletion>0&&(priority&0x800)){
        if(cycles<linkedCompletion)linkedCompletion-=cycles;else{linkedCompletion=0;complete(2);}
    }
    int linkedElapsed=cycles;
    while(linkedDelay>0&&(priority&0x800)){
        if(linkedElapsed<linkedDelay){linkedDelay-=linkedElapsed;break;}
        linkedElapsed-=linkedDelay;linkedDelay=0;start(2);
    }
    int mdecElapsed=cycles;
    while(mdecOutput&&(priority&0x80)&&bus.mdec.outputRequest()){
        armMdecOutput();OutputTransfer& state=*mdecOutput;if(state.chunkWords==0)break;
        if(mdecElapsed<state.delay){state.delay-=mdecElapsed;break;}
        mdecElapsed-=state.delay;
        int n=std::min(state.chunkWords,std::min(state.words,bus.mdec.availableWords()));
        for(int i=0;i<n;i++){transferWord(1,state.address,state.control,state.words==1);state.address=(state.address+4)&0x1ffffc;state.words--;}
        state.chunkWords=state.delay=0;
        if(((uint32_t(state.control)>>9)&3)==1){
            channels[1][0]=state.address;int block=channels[1][1]&65535;if(block==0)block=65536;
            channels[1][1]=(channels[1][1]&65535)|(((state.words+block-1)/block)<<16);
        }
        if(state.words==0){mdecOutput.reset();complete(1);break;}
        armMdecOutput();
    }
    if(choppedMask==0)return;
    for(int ch=0;ch<7;ch++){
        if(!chopped[ch]||(priority&(8<<(ch*4)))==0)continue;
        int elapsed=cycles;bool alive=true;
        while(alive&&elapsed>=chopped[ch]->delay){
            Chopped& state=*chopped[ch];
            elapsed-=state.delay;
            if(state.cpuWindow){
                state.cpuWindow=false;state.delay=std::min(state.window,state.remaining)*state.wordCycles;
            }else{
                int n=std::min(state.window,state.remaining);
                if((ch==0&&!bus.mdec.inputRequest())||(ch==1&&(!bus.mdec.outputRequest()||bus.mdec.availableWords()<n))){
                    state.delay=0;elapsed=0;break;
                }
                for(int i=0;i<n;i++){
                    transferWord(ch,state.address,state.control,state.remaining==1);
                    state.address=(state.address+state.step)&0x1ffffc;state.remaining--;
                }
                channels[ch][0]=state.address;
                channels[ch][1]=(channels[ch][1]&int(0xffff0000u))|(state.remaining&65535);
                choppedWindows++;
                if(state.remaining==0){chopped[ch].reset();choppedMask&=~(1<<ch);complete(ch);alive=false;}
                else{state.cpuWindow=true;state.delay=state.cpuCycles;}
            }
        }
        if(alive&&chopped[ch])chopped[ch]->delay-=elapsed;
    }
}

void Dma::complete(int ch){
    channels[ch][2]&=~0x11000000;
    if((interrupt&0x800000)&&(interrupt&(1<<(16+ch))))interrupt|=1<<(24+ch);
    updateInterrupt();
}

int Dma::clocksToEvent()const{
    int n=mdecOutput&&(priority&0x80)&&bus.mdec.outputRequest()?std::max(1,mdecOutput->delay):INT32_MAX;
    if(spuRequest&&(priority&0x80000))n=std::min(n,std::max(1,spuRequest->delay));
    if(linkedDelay>0&&(priority&0x800))n=std::min(n,linkedDelay);
    if(linkedCompletion>0&&(priority&0x800))n=std::min(n,linkedCompletion);
    for(int ch=0;ch<7;ch++)if(chopped[ch]&&(priority&(8<<(ch*4))))n=std::min(n,std::max(1,chopped[ch]->delay));
    return n;
}
}  // namespace psxlab
