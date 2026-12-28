// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 ARMSX1 contributors
// Scheduled CD-ROM controller with data, XA and CD-DA access. C++ port of CdRom.java, XaDecoder.java and
// CdDriveTiming.java.
#pragma once
#include "disc.h"
#include <array>
#include <cstdint>
#include <deque>
#include <vector>

namespace psxlab {
class Bus;

/** XA sound-unit decoder and 7:6 polyphase resampler (XaDecoder.java). */
class XaDecoder {
    std::array<int,2> old{},older{};
    std::array<std::array<int,4032>,2> decoded{};
    std::array<std::array<int,32>,2> history{};
    std::array<int,2> counts{};
    int position=0,sixstep=0;
    int decodeSource(const uint8_t* raw);
    template<class Sink> int resample(int left,int right,Sink&& sink);
public:
    void reset(){old.fill(0);older.fill(0);for(auto& h:history)h.fill(0);position=sixstep=0;}
    template<class Sink> int decode(const uint8_t* raw,Sink&& sink);
    template<class Archive> void serialize(Archive& a){a(old,older,history,position,sixstep);}
};

class CdRom {
public:
    static constexpr int CommandTicks=20000,CompleteTicks=10000;
    explicit CdRom(Bus& b):bus(b){}
    void insert(SectorSource* source);
    void eject();
    /** Disc swap: the tray stays open briefly, the new disc spins up (insertReplacement). */
    void insertReplacement(SectorSource* source){bool opened=shellOpen;insert(source);shellOpen=opened;motor=false;driveTicks=spinUpTicks=Hz;}
    bool hasDisc()const{return disc!=nullptr;}
    /** The lid as the drive reports it (status bit 4): open from an eject until a Getstat after the new disc. */
    bool lidOpen()const{return disc==nullptr||shellOpen;}
    /** Open the tray for a disc change (CdRom.ejectForSwap): emulated clocks to wait before inserting the next disc. */
    int ejectForSwap();
    /** After a state load: the same disc, without touching drive state. */
    void attach(SectorSource* source){disc=source;}
    int read(int port);
    void write(int port,int value);
    int statusRegister()const{return bank|(parameterCount==0?8:0)|(parameterCount<16?16:0)|(!response.empty()?32:0)|(dataPosition<int(data.size())?64:0)|(pendingCommand>=0?128:0);}
    int interruptRegister()const{return 0xe0|((bank&1)==0?enable:interrupt);}
    int availableBytes()const{return int(data.size())-dataPosition;}
    int readDmaWord(){int value=0;for(int i=0;i<4;i++)if(dataPosition<int(data.size()))value|=data[dataPosition++]<<(i*8);return value;}
    /** One frame at the SPU's 44.1 kHz clock, with the controller's volume matrix applied. */
    int audioFrame();
    void tick(int cycles);
    void tickScheduled(int cycles);
    int clocksToEvent()const;
    std::string lastMediaError;
    template<class Archive> void serialize(Archive& a){
        a(bank,enable,interrupt,parameterCount,mode,file,channel,parameters,response,responseHistory,responseReadPosition,events,
          pendingCommand,commandTicks,location,readLocation,sectorTicks,commandParameters,motor,reading,playing,request,muted,
          dataSectorSerial,acceptedDataSerial,driveTicks,seekTicks,seekTarget,spinUpTicks,shellOpen,readAfterSeek,explicitSeek,seekReady,
          playStep,scexTotal,scexMatches,locationPending,lastSector,lastDataSector,data,dataPosition,sectorPending,irqAsserted,
          xa,audio,audioHead,audioSize,xaFile,xaChannel,xaMuted,pendingVolume,volume,audioRegisters);
    }
private:
    static constexpr int Hz=33868800,Init=4000000,Id=33868,Toc=Hz/2,SingleSectorTicks=33868800/75;
    struct Event {int ticks=0,irq=0;std::vector<int> bytes;template<class A> void serialize(A& a){a(ticks,irq,bytes);}};
    Bus& bus;
    SectorSource* disc=nullptr;
    int bank=0,enable=0,interrupt=0,parameterCount=0,mode=0,file=0,channel=0;
    std::array<int,16> parameters{};
    std::deque<int> response;
    std::array<int,16> responseHistory{};
    int responseReadPosition=0;
    std::deque<Event> events;
    int pendingCommand=-1,commandTicks=0,location=0,readLocation=0,sectorTicks=0;
    std::vector<int> commandParameters;
    bool motor=false,reading=false,playing=false,request=false,muted=false;
    int64_t dataSectorSerial=0,acceptedDataSerial=0;
    int driveTicks=0,seekTicks=0,seekTarget=0,spinUpTicks=0;
    bool shellOpen=false,readAfterSeek=false,explicitSeek=false,seekReady=false;
    int playStep=1,scexTotal=0,scexMatches=0;
    bool locationPending=false;
    std::vector<uint8_t> lastSector,lastDataSector,data;
    int dataPosition=0;
    bool sectorPending=false,irqAsserted=false;
    XaDecoder xa;
    std::vector<int16_t> audio=std::vector<int16_t>(65536);
    int audioHead=0,audioSize=0,xaFile=-1,xaChannel=-1;
    bool xaMuted=false;
    std::array<int,4> pendingVolume{128,0,128,0},volume{128,0,128,0};
    std::array<int,6> audioRegisters{};

    void resetAudio(){audioHead=audioSize=0;xaFile=xaChannel=-1;xa.reset();}
    bool enqueueAudio(int left,int right);
    void queueCdda(const std::vector<uint8_t>& pcm);
    void initializeScex(){scexTotal=scexMatches=disc&&disc->region!=' '?1:0;}
    static int binary(int n){if((n&15)>9||(n>>4)>9)return -1;return (n>>4)*10+(n&15);}
    int status()const{return (disc==nullptr||shellOpen?0x10:0)|(motor?2:0)|(seekTicks>0?0x40:0)|(reading?0x20:0)|(playing?0x80:0);}
    void irqLine();
    void event(int ticks,int irq,std::vector<int> bytes);
    void error(int code){event(0,5,{status()|1,code});}
    bool media(){if(!disc){error(0x80);return false;}return true;}
    void loadData();
    int readDataByte();
    void replaceResponse(const std::vector<int>& bytes);
    void tickDataTrackPlay(int cycles);
    bool count(const std::vector<int>& p,size_t n){if(p.size()!=n){error(0x20);return false;}return true;}
    void stopRead(){reading=playing=readAfterSeek=explicitSeek=seekReady=false;seekTicks=0;sectorPending=false;}
    void seek(int target,bool read);
    void process(int command,const std::vector<int>& p);
    void readSector(int lba,std::vector<uint8_t>& out){out.resize(2352);disc->readSector(lba,out.data());}
    void removeEvents(int irq){for(auto it=events.begin();it!=events.end();)if(it->irq==irq)it=events.erase(it);else ++it;}
};
}  // namespace psxlab
