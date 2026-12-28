// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 ARMSX1 contributors
#include "cdrom.h"
#include "bus.h"
#include <algorithm>
#include <cmath>

namespace psxlab {
namespace {
inline int clamp16(int v){return v<-32768?-32768:v>32767?32767:v;}

// ---- CdDriveTiming.java -------------------------------------------------------------------------------
namespace timing {
constexpr int Hz=33868800,Init=4000000;
const int Minutes[]={0,4,7,11,16,23,27,32,39,44,52,60,67,74,80};
int revolution(int lba){int minute=std::min(80,std::max(0,lba)/4500);for(int i=0;i<15;i++)if(minute<=Minutes[i])return 8+i;return 23;}
int sector(bool doubled){return Hz/(doubled?150:75);}
int stop(bool motor,bool doubled){return motor?(doubled?25000000:13000000):7000;}
int pause(bool active,bool doubled,int lba,int remaining){
    if(!active)return 7400;
    int period=sector(doubled),elapsed=std::max(0,period-std::min(period,remaining));
    return std::max(doubled?1000000:2000000,(revolution(lba)-2)*period-elapsed);
}
int seek(int from,int to,bool doubled){
    int64_t distance=std::llabs(int64_t(to)-from);int rotation=revolution(from),period=sector(doubled);
    int64_t clocks;
    if(to>from&&distance<=rotation)clocks=std::max<int64_t>(2,distance)*period;
    else if(to<=from&&distance<=rotation)clocks=std::max<int64_t>(1,rotation-distance)*period;
    else if(distance<7200){double threshold=330-63.1333*std::log(std::max(1.0,std::min(72.0,from/4500.0)));clocks=distance<threshold?Hz/20:Hz/10;}
    else{double fraction=distance/(72.0*4500);clocks=int64_t(Hz*(0.05+0.85*(0.4*std::log(double(distance))/std::log(72.0*4500)+0.6*fraction)));}
    // Sub-millisecond phase offset for the addressed track positions.
    int phase=int((uint64_t(uint32_t(from))*31+uint64_t(uint32_t(to))*17)%16934);
    return int(std::min<int64_t>(INT32_MAX,clocks+16934+phase));
}
}

// ---- XaDecoder.java ROM -----------------------------------------------------------------------------
const int Pos[4]={0,60,115,98},Neg[4]={0,0,-52,-55};
const int Rom[29][7]={
    {0,0,0,0,-1,2,-5},{0,0,0,-1,3,-8,17},{0,0,-1,3,-8,16,-35},
    {0,-2,3,-8,17,-35,70},{0,0,-2,6,-16,43,-23},{-2,3,-5,5,10,26,-68},
    {10,-19,31,-27,107,-235,347},{-34,60,-74,166,-365,635,-839},
    {65,-75,179,-424,848,-1352,2062},{-84,162,-402,882,-1571,2810,-4681},
    {52,-227,689,-1471,3021,-5882,15367},{9,306,-926,2488,-6016,21472,21472},
    {-266,-67,1272,-4532,26516,15367,-5882},{1024,-615,-1446,29883,9036,-4681,2810},
    {-2680,3229,31033,3229,-2680,2062,-1352},{9036,29883,-1446,-615,1024,-839,635},
    {26516,-4532,1272,-67,-266,347,-235},{-6016,2488,-926,306,9,-68,26},
    {3021,-1471,689,-227,52,-23,43},{-1571,882,-402,162,-84,70,-35},
    {848,-424,179,-75,65,-35,16},{-365,166,-74,60,-34,17,-8},
    {107,-27,31,-19,10,-5,2},{10,5,-5,3,-1,0,0},{-16,6,-2,0,0,0,0},
    {17,-8,3,-2,1,0,0},{-8,3,-1,0,0,0,0},{3,-1,0,0,0,0,0},{-1,0,0,0,0,0,0}
};
}

int XaDecoder::decodeSource(const uint8_t* raw){
    int coding=raw[19];bool stereo=(coding&1)!=0,eight=(coding&16)!=0;
    counts[0]=counts[1]=0;
    for(int group=0;group<18;group++){
        int base=24+group*128,units=eight?4:8;
        for(int unit=0;unit<units;unit++){
            int ch=stereo?unit&1:0,header=raw[base+4+unit],shift=header&15,filter=(header>>4)&3;
            if(shift>12)shift=9;
            for(int i=0;i<28;i++){
                int packed=raw[base+16+i*4+(eight?unit:unit/2)];
                int sample=eight?int(int16_t(packed<<8))>>shift:int(int16_t(((packed>>((unit&1)*4))&15)<<12))>>shift;
                sample=clamp16(sample+((old[ch]*Pos[filter]+older[ch]*Neg[filter]+32)>>6));
                older[ch]=old[ch];old[ch]=sample;decoded[ch][counts[ch]++]=sample;
            }
        }
    }
    if(!stereo)std::copy(decoded[0].begin(),decoded[0].begin()+counts[0],decoded[1].begin());
    return counts[0];
}
template<class Sink> int XaDecoder::resample(int left,int right,Sink&& sink){
    history[0][position]=left;history[1][position]=right;position=(position+1)&31;
    if(++sixstep<6)return 0;sixstep=0;
    for(int phase=0;phase<7;phase++){
        int64_t l=0,r=0;for(int tap=0;tap<29;tap++){int index=(position-1-tap)&31,weight=Rom[tap][phase];l+=int64_t(history[0][index])*weight;r+=int64_t(history[1][index])*weight;}
        sink(clamp16(int(l>>15)),clamp16(int(r>>15)));
    }
    return 7;
}
template<class Sink> int XaDecoder::decode(const uint8_t* raw,Sink&& sink){
    int frames=decodeSource(raw),outputs=0;bool half=(raw[19]&4)!=0;
    for(int i=0;i<frames;i++){
        outputs+=resample(decoded[0][i],decoded[1][i],sink);
        if(half)outputs+=resample(decoded[0][i],decoded[1][i],sink);
    }
    return outputs;
}

// ---- CdRom.java ---------------------------------------------------------------------------------------
void CdRom::insert(SectorSource* source){disc=source;stopRead();driveTicks=spinUpTicks=0;motor=true;shellOpen=false;lastSector.clear();lastDataSector.clear();resetAudio();location=readLocation=0;locationPending=false;data.clear();dataPosition=0;initializeScex();}

int CdRom::ejectForSwap(){
    if(!disc)return 0;
    int delay=2*Hz+timing::stop(motor,(mode&128)!=0);
    eject();
    return delay;
}

void CdRom::eject(){
    stopRead();disc=nullptr;motor=false;shellOpen=true;locationPending=false;driveTicks=spinUpTicks=0;
    pendingCommand=-1;commandTicks=0;parameterCount=0;events.clear();response.clear();interrupt=0;irqLine();
    lastSector.clear();lastDataSector.clear();data.clear();dataPosition=0;resetAudio();initializeScex();
    event(0,5,{0x01,8});
}

bool CdRom::enqueueAudio(int left,int right){
    if(audioSize==int(audio.size()))return false;
    int tail=(audioHead+audioSize)%int(audio.size());audio[tail]=int16_t(left);audio[(tail+1)%audio.size()]=int16_t(right);audioSize+=2;return true;
}
void CdRom::queueCdda(const std::vector<uint8_t>& pcm){
    // Binary CD audio is signed little-endian stereo. At 2x the controller takes alternate frames.
    int step=(mode&128)?8:4;
    for(int at=0;at<2352;at+=step){int left=int16_t(pcm[at]|(pcm[at+1]<<8)),right=int16_t(pcm[at+2]|(pcm[at+3]<<8));enqueueAudio(left,right);}
}
int CdRom::audioFrame(){
    if(audioSize==0)return 0;
    int left=audio[audioHead],right=audio[(audioHead+1)%audio.size()];audioHead=(audioHead+2)%int(audio.size());audioSize-=2;
    if(muted||xaMuted)return 0;
    int l=clamp16((left*volume[0]+right*volume[3])>>7),r=clamp16((left*volume[1]+right*volume[2])>>7);
    return (l&65535)|int(uint32_t(r)<<16);
}

void CdRom::irqLine(){bool active=(interrupt&enable&31)!=0;if(active&&!irqAsserted)bus.raiseInterrupt(2);irqAsserted=active;}
void CdRom::event(int ticks,int irq,std::vector<int> bytes){if(events.size()>=16)throw Unsupported("CD-ROM response queue overflow");events.push_back(Event{ticks,irq,std::move(bytes)});}

int CdRom::read(int port){
    switch(port&3){
        case 0:return statusRegister();
        case 1:{int value=responseHistory[responseReadPosition++&15];if(!response.empty())response.pop_front();return value;}
        case 2:return readDataByte();
        default:return interruptRegister();
    }
}

void CdRom::write(int port,int value){
    value&=255;port&=3;
    if(port==0&&bank==(value&3))return;
    if(port==0){bank=value&3;return;}
    if(bank==0){
        if(port==1){
            // COMMAND is a single latch: an early write replaces the unhandled command and restarts its delay.
            pendingCommand=value;commandTicks=CommandTicks;commandParameters.assign(parameters.begin(),parameters.begin()+parameterCount);parameterCount=0;
        }else if(port==2){if(parameterCount<16)parameters[parameterCount++]=value;}
        else{
            if(value&0x20)throw Unsupported("CD-ROM sound-map writes are not implemented");
            bool previous=request;request=(value&0x80)!=0;
            if(request&&(!previous||dataPosition>=int(data.size())||acceptedDataSerial!=dataSectorSerial)&&!lastDataSector.empty())loadData();
            else if(!request){data.clear();dataPosition=0;}
        }
    }else if(bank==1){
        if(port==2){enable=value&31;irqLine();}
        else if(port==3){interrupt&=~(value&31);if(value&0x40)parameterCount=0;irqLine();}
        else if(value!=0)throw Unsupported("CD-ROM sound-map upload is not implemented");
    }else{
        if(bank==2){if(port==1)audioRegisters[0]=value;else pendingVolume[port-2]=value;}
        else if(port==1)pendingVolume[2]=value;
        else if(port==2)pendingVolume[3]=value;
        else{xaMuted=(value&1)!=0;if(value&32)volume=pendingVolume;}
    }
}

void CdRom::loadData(){
    acceptedDataSerial=dataSectorSerial;
    int offset=(mode&32)?12:lastDataSector[15]==1?16:24;
    int bytes=(mode&32)?2340:2048;
    data.assign(lastDataSector.begin()+offset,lastDataSector.begin()+offset+bytes);dataPosition=0;bus.dma.resumeCdrom();
}
int CdRom::readDataByte(){if(dataPosition>=int(data.size()))return data.empty()?0:data[data.size()-(data.size()==2048?8:4)];return data[dataPosition++];}
void CdRom::replaceResponse(const std::vector<int>& bytes){response.clear();responseHistory.fill(0);responseReadPosition=0;for(size_t i=0;i<bytes.size()&&i<16;i++){response.push_back(bytes[i]&255);responseHistory[i]=bytes[i]&255;}}

void CdRom::tick(int cycles){
    bool wasSeeking=seekTicks>0,wasReading=reading;driveTicks=std::max(0,driveTicks-cycles);
    if(spinUpTicks>0){spinUpTicks=std::max(0,spinUpTicks-cycles);if(spinUpTicks==0)motor=true;}
    irqLine();
    if(pendingCommand>=0){commandTicks=std::max(0,commandTicks-cycles);if(commandTicks==0&&interrupt==0){int command=pendingCommand;pendingCommand=-1;process(command,commandParameters);}}
    if(!events.empty()){
        Event& head=events.front();head.ticks=std::max(0,head.ticks-cycles);
        if(head.ticks==0&&interrupt==0){Event e=std::move(head);events.pop_front();replaceResponse(e.bytes);interrupt=e.irq;irqLine();}
    }
    int readCycles=reading&&!wasReading?0:cycles;
    if(seekTicks>0){
        if(!wasSeeking)readCycles=0;
        else{int before=seekTicks;seekTicks=std::max(0,seekTicks-cycles);readCycles=std::max(0,cycles-before);
            if(seekTicks==0){readLocation=seekTarget;reading=readAfterSeek;readAfterSeek=false;seekReady=!reading;sectorTicks=timing::sector((mode&128)!=0);if(explicitSeek){explicitSeek=false;event(0,2,{status()});}}
        }
    }
    if(reading&&disc&&readCycles>0){
        sectorTicks-=readCycles;
        if(sectorTicks<=0){
            sectorTicks+=SingleSectorTicks/((mode&128)?2:1);
            try{
                readSector(readLocation++,lastSector);
                if(disc->audioTrack(readLocation-1)){if(mode&1)queueCdda(lastSector);}
                else{
                    int submode=lastSector[18];
                    bool realtimeAudio=lastSector[15]==2&&(submode&0x44)==0x44;
                    bool filtered=(mode&8)!=0,matches=lastSector[16]==file&&lastSector[17]==channel;
                    if(realtimeAudio&&(mode&64)){
                        if((!filtered||matches)&&lastSector[17]<32){
                            int f=lastSector[16],c=lastSector[17];
                            if(xaFile<0){xaFile=f;xaChannel=c;}
                            if(f==xaFile&&c==xaChannel){xa.decode(lastSector.data(),[this](int l,int r){enqueueAudio(l,r);});if(submode&128){xaFile=xaChannel=-1;}}
                        }
                    }else if(!(realtimeAudio&&filtered)){
                        // BFRD accepts a sector into a separate, locked host FIFO; incoming sectors replace the drive buffer only.
                        lastDataSector=lastSector;dataSectorSerial++;sectorPending=true;
                    }
                }
            }catch(const DiscError& e){reading=false;lastMediaError=e.what();error(0x80);}
        }
        // An incoming command has priority over a queued data-ready IRQ.
        if(sectorPending&&pendingCommand<0&&interrupt==0&&events.empty()){
            sectorPending=false;replaceResponse({status()});interrupt=1;irqLine();
        }
    }
    if(playing)tickDataTrackPlay(cycles);
}

int CdRom::clocksToEvent()const{
    int n=INT32_MAX;
    if(pendingCommand>=0&&(commandTicks>0||interrupt==0))n=std::min(n,std::max(1,commandTicks));
    if(!events.empty()&&(events.front().ticks>0||interrupt==0))n=std::min(n,std::max(1,events.front().ticks));
    if(reading||playing)n=std::min(n,std::max(1,sectorTicks));
    if(seekTicks>0)n=std::min(n,seekTicks);
    if(driveTicks>0)n=std::min(n,driveTicks);
    if(spinUpTicks>0)n=std::min(n,spinUpTicks);
    if(sectorPending&&pendingCommand<0&&interrupt==0&&events.empty())return 1;
    return n;
}

void CdRom::tickScheduled(int cycles){
    if(cycles<=32){tick(cycles);return;}
    int prefix=((cycles-1)/32)*32;
    if(prefix<clocksToEvent()){tick(prefix);tick(cycles-prefix);}
    else{while(cycles>32){tick(32);cycles-=32;}if(cycles>0)tick(cycles);}
}

void CdRom::tickDataTrackPlay(int cycles){
    sectorTicks-=cycles;
    int period=SingleSectorTicks/((mode&128)?2:1);
    while(playing&&sectorTicks<=0){
        sectorTicks+=period;
        int current=readLocation;
        if(current>=0&&current<disc->sectorCount()&&disc->audioTrack(current)){
            try{std::vector<uint8_t> pcm;readSector(current,pcm);queueCdda(pcm);}
            catch(const DiscError& e){playing=false;lastMediaError=e.what();error(0x80);break;}
        }
        readLocation+=playStep;
        if(readLocation<0){readLocation=0;playStep=1;}
        if(readLocation>=disc->sectorCount()){readLocation=disc->sectorCount();playing=false;motor=false;event(0,4,{status()});break;}
        if((mode&2)&&disc->trackNumber(readLocation)!=disc->trackNumber(current)){playing=false;event(0,4,{status()});break;}
        int absolute=readLocation+149,frame=bcd(absolute%75);
        if((mode&4)&&(frame&15)==0&&interrupt==0&&events.empty()){
            bool relative=(frame&16)!=0;int position=relative?disc->trackRelative(current):absolute;
            replaceResponse({status(),bcd(disc->trackNumber(current)),bcd(disc->trackIndex(current)),bcd(position/4500),bcd(position/75%60)|(relative?128:0),bcd(position%75),0,0});
            interrupt=1;irqLine();
        }
    }
}

void CdRom::seek(int target,bool read){
    if(!motor){driveTicks=std::max(driveTicks,spinUpTicks==0?Hz:spinUpTicks);motor=spinUpTicks==0;}
    seekTarget=target;seekTicks=driveTicks+timing::seek(readLocation,target,(mode&128)!=0);readAfterSeek=read;explicitSeek=!read;
}

void CdRom::process(int command,const std::vector<int>& p){
    switch(command){
        case 1:if(count(p,0)){event(0,3,{status()});if(disc)shellOpen=false;}break;
        case 2:{
            if(!count(p,3))break;
            int m=binary(p[0]),s=binary(p[1]),f=binary(p[2]);
            if(m<0||s<0||s>=60||f<0||f>=75){error(0x10);break;}
            location=(m*60+s)*75+f-150;locationPending=true;if(location!=readLocation)seekReady=false;event(0,3,{status()});
            break;
        }
        case 3:{
            if(p.size()>1){error(0x20);break;}
            if(!media())break;
            int track=p.empty()?0:binary(p[0]);if(track<0||track>disc->lastTrack()){error(0x10);break;}
            if(disc->sectorCount()<=0){error(0x80);break;}
            int accepted=status();
            stopRead();resetAudio();
            if(track!=0){readLocation=disc->trackStart(track);locationPending=false;}
            else if(locationPending){readLocation=location;locationPending=false;}
            motor=spinUpTicks==0;playing=true;playStep=1;sectorTicks=spinUpTicks+timing::sector((mode&128)!=0);event(0,3,{accepted});
            break;
        }
        case 4:case 5:
            if(!count(p,0))break;
            if(!playing){error(0x80);break;}
            playStep=command==4?std::min(std::max(1,playStep)+4,255):std::max(std::min(-1,playStep)-4,-255);
            event(0,3,{status()});break;
        case 6:case 0x1b:{
            if(!count(p,0)||!media())break;
            // The acknowledge carries the status from when the command was accepted (libcd's CdSync result).
            int accepted=status();
            if(reading&&!locationPending){event(0,3,{accepted});break;}
            int target=locationPending?location:readLocation;bool positioned=seekReady&&target==readLocation;
            stopRead();resetAudio();locationPending=false;
            if(positioned&&driveTicks==0){reading=true;sectorTicks=timing::sector((mode&128)!=0);}
            else if(positioned){seekTarget=target;seekTicks=driveTicks;readAfterSeek=true;}
            else seek(target,true);
            event(0,3,{accepted});
            break;
        }
        case 7:case 8:case 9:case 0x0a:{
            if(!count(p,0))break;
            int old=status(),completion=command==9?timing::pause(reading||playing,(mode&128)!=0,readLocation,sectorTicks):command==0x0a?std::max(Init,(mode&128)?Hz*7/10:0):command==8?timing::stop(motor,(mode&128)!=0):std::max(400000,spinUpTicks);
            stopRead();resetAudio();removeEvents(2);driveTicks=std::max(driveTicks,completion);
            if(command==8){motor=false;spinUpTicks=0;}else if(command==7||command==0x0a)motor=disc&&spinUpTicks==0;
            if(command==0x0a){mode=file=channel=0;xaMuted=false;pendingVolume={128,0,128,0};volume=pendingVolume;location=readLocation=0;locationPending=false;data.clear();dataPosition=0;request=false;muted=false;}
            event(0,3,{old});event(completion,2,{status()});
            break;
        }
        case 0x0b:case 0x0c:if(count(p,0)){muted=command==0x0b;event(0,3,{status()});}break;
        case 0x0d:if(count(p,2)){if(file!=p[0]||channel!=p[1])resetAudio();file=p[0];channel=p[1];event(0,3,{status()});}break;
        case 0x0e:
            if(count(p,1)){
                bool changed=((mode^p[0])&128)!=0;mode=p[0];
                if(changed){int delay=Hz*((mode&128)?6:7)/10;driveTicks=delay;if(seekTicks>0)seekTicks+=delay;else if(reading||playing)sectorTicks+=delay;}
                event(0,3,{status()});
            }
            break;
        case 0x0f:if(count(p,0))event(0,3,{status(),mode,0,file,channel});break;
        case 0x10:if(count(p,0)){if(lastSector.empty())error(0x80);else{std::vector<int> header(8);for(int i=0;i<8;i++)header[i]=lastSector[12+i];event(0,3,header);}}break;
        case 0x11:{
            if(!count(p,0)||!media())break;int at=std::max(0,readLocation-1);
            // LibCrypt sectors keep reporting the last sector whose Q was valid.
            while(at>0&&disc->subchannelQ(at))at--;
            int absolute=at+150,relative=disc->trackRelative(at);
            event(0,3,{bcd(disc->trackNumber(at)),bcd(disc->trackIndex(at)),bcd(relative/4500),bcd(relative/75%60),bcd(relative%75),bcd(absolute/4500),bcd(absolute/75%60),bcd(absolute%75)});
            break;
        }
        case 0x12:if(count(p,1)&&media()){if(p[0]!=1)error(0x10);else{event(0,3,{status()});event(CompleteTicks,2,{status()});}}break;
        case 0x13:if(count(p,0)&&media())event(0,3,{status(),1,bcd(disc->lastTrack())});break;
        case 0x14:{
            if(!count(p,1)||!media())break;int track=binary(p[0]);if(track<0||track>disc->lastTrack()){error(0x10);break;}
            if(track==0&&disc->sectorCount()<=0)throw Unsupported("Disc lead-out length is unavailable");
            int frames=disc->trackStart(track)+150;event(0,3,{status(),bcd(frames/4500),bcd(frames/75%60)});
            break;
        }
        case 0x15:case 0x16:{
            if(!count(p,0)||!media())break;int accepted=status();stopRead();resetAudio();locationPending=false;removeEvents(2);
            seek(location,false);event(0,3,{accepted});
            break;
        }
        case 0x19:
            if(p.size()!=1){error(0x20);break;}
            switch(p[0]){
                case 0x04:motor=true;scexTotal=scexMatches=0;event(0,3,{status()});break;
                case 0x05:event(0,3,{scexTotal,scexMatches});break;
                case 0x20:event(0,3,{0x95,0x07,0x24,0xc1});break;
                case 0x21:event(0,3,{0});break;
                case 0x22:event(0,3,{'f','o','r',' ','U','/','C'});break;
                default:error(0x10);
            }
            break;
        case 0x1a:
            if(!count(p,0))break;removeEvents(2);event(0,3,{status()});
            if(!disc)event(Id,5,{8,0x40,0,0,0,0,0,0});
            else{char region=disc->region;event(Id,2,{status(),0,0x20,0,region==' '?' ':'S',region==' '?' ':'C',region==' '?' ':'E',region});}
            break;
        case 0x1c:if(count(p,0)){stopRead();resetAudio();initializeScex();mode=0;event(0,3,{status()});}break;
        case 0x1e:if(count(p,0)&&media()){removeEvents(2);driveTicks=std::max(driveTicks,Toc);event(0,3,{status()});event(Toc,2,{status()});}break;
        default:error(0x40);
    }
}
}  // namespace psxlab
