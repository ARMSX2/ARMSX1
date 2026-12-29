// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 ARMSX1 contributors
// GP0/GP1 command processing, VRAM transfers, video timing and scanout, drawing with PSX Lab's native
// software rasterizer (raster_core.h). C++ port of the machine-facing half of Gpu.java: the Android
// presentation (worker thread, OpenGL/Vulkan output, frame generation, shaders) is the frontend's job here.
#pragma once
#include <array>
#include <cstdint>
#include <vector>

namespace psxlab {
class Bus;
class Timers;

class Gpu {
public:
    std::vector<int32_t> vram=std::vector<int32_t>(1024*512);
    uint64_t fields=0,vblanks=0,primitives=0;
    /** Nage Libre leaves the menu's blue on the top 8 lines of its story screens (GameFixes.java); not machine state. */
    bool staleTopLines=false;
    Gpu();
    void write(int word);
    int read();
    int status()const{
        int result=gpuStatus|0x14000000|(readPixels<readW*readH?0x08000000:0),direction=(uint32_t(gpuStatus)>>29)&3;
        bool request=direction==1||direction==2||(direction==3&&(result&0x08000000));
        return (result&~0x02000000)|(request?0x02000000:0);
    }
    void control(int word);
    int clocksToEvent(const Timers& timers)const;
    void tickVideo(Bus& bus,int cpuCycles);
    bool pal()const{return (gpuStatus&0x100000)!=0;}
    bool interlaced()const{return (gpuStatus&0x400000)!=0;}
    /** Top-left of the displayed VRAM area; a game shows a new frame by moving it (frame generation's cue). */
    int displayStartX()const{return displayX;}
    int displayStartY()const{return displayY;}
    /** What a GunCon aimed at a point of the picture (0 to 1 from its top left) reports: 8 MHz clocks since the
     *  line began and the line number. False, with the no-light values, outside the picture. */
    bool beam(double x,double y,int& clocks,int& scanline)const;
    /** The displayed picture as 0RGB8888, `crop` 0 none, 1 small and 2 large TV border (DisplayCrop.java). */
    void capture(std::vector<uint32_t>& out,int& width,int& height,int crop=0)const;
    template<class Archive> void serialize(Archive& a){
        a(vram,fields,vblanks,packet,environment,polyline,polyShaded,polyHalf,polyCommand,polyXy,polyColor,pendingPolyColor,displayX,displayY,
          count,expected,gpuStatus,gpuRead,uploadX,uploadY,uploadW,uploadH,uploaded,readX,readY,readW,readH,readPixels,
          horizontalStart,horizontalEnd,verticalStart,verticalEnd,videoRemainder,line,halfCycle,dotHalfCycles,videoInitialized,hblank,vblank,field);
    }
private:
    std::array<int,12> packet{};
    std::array<int,7> environment{};
    bool polyline=false,polyShaded=false,polyHalf=false;
    int polyCommand=0,polyXy=0,polyColor=0,pendingPolyColor=0,displayX=0,displayY=0;
    int count=0,expected=0,gpuStatus=0x14802000,gpuRead=0;
    int uploadX=0,uploadY=0,uploadW=0,uploadH=0,uploaded=0;
    int readX=0,readY=0,readW=0,readH=0,readPixels=0;
    int horizontalStart=0x200,horizontalEnd=0xc00,verticalStart=0x10,verticalEnd=0x100;
    int64_t videoRemainder=0;
    int line=0,halfCycle=0,dotHalfCycles=0;
    bool videoInitialized=false,hblank=false,vblank=false,field=false;
    void draw(const int* p,int length);
    void fill(int c,int xy,int wh);
    void store(int address,int value,int mask){if((mask&2)==0||(vram[address]&0x8000)==0)vram[address]=value|((mask&1)<<15);}
    static int packetSize(int op);
    int divider()const{if(gpuStatus&0x10000)return 7;switch((uint32_t(gpuStatus)>>17)&3){case 0:return 10;case 1:return 8;case 2:return 5;default:return 4;}}
};
}  // namespace psxlab
