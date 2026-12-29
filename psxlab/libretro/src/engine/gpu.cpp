// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 ARMSX1 contributors
#include "gpu.h"
#include "bus.h"
#include "raster_core.h"
#include <algorithm>
#include <cmath>

namespace psxlab {
namespace {
uint32_t displayColor(int p){int r=p&31,g=(p>>5)&31,b=(p>>10)&31;return uint32_t(((r<<3|r>>2)<<16)|((g<<3|g>>2)<<8)|(b<<3|b>>2));}
struct ColorTable {uint32_t c[65536];ColorTable(){for(int i=0;i<65536;i++)c[i]=displayColor(i);}};
/** First line and line count of a PAL television's picture. */
constexpr int PalTop=0x23,PalLines=256;
const ColorTable& colors(){static ColorTable table;return table;}
}

Gpu::Gpu(){colors();}

int Gpu::packetSize(int op){
    if(op>=0x20&&op<0x40){int n=(op&8)?4:3;return (op&16)?n*(2+((op>>2)&1)):1+n*(1+((op>>2)&1));}
    if(op>=0x40&&op<0x60)return (op&16)?4:3;
    if(op>=0x60&&op<0x80)return 2+((op>>2)&1)+((op&24)==0?1:0);
    return op==2||(op>=0xa0&&op<=0xdf)?3:op>=0x80&&op<=0x9f?4:0;
}

void Gpu::draw(const int* p,int length){
    (void)length;
    int op=int(uint32_t(p[0])>>24);primitives++;
    if(op<0x40&&(op&4)){int page=int(uint32_t(p[(op&16)?5:4])>>16);environment[1]=(environment[1]&~0x9ff)|(page&0x9ff);gpuStatus=(gpuStatus&~0x81ff)|(page&511)|((page&0x800)<<4);}
    Raster raster{vram.data(),environment.data()};
    if(op<0x40)raster.polygon(p,op);else if(op<0x60)raster.line(p,op);else raster.rectangle(p,op);
}

void Gpu::write(int word){
    if(polyline){
        if(!polyHalf&&(word&int(0xf000f000u))==0x50005000){polyline=false;return;}
        if(polyShaded&&!polyHalf){pendingPolyColor=word;polyHalf=true;return;}
        if(polyShaded){int segment[4]={int((uint32_t(polyCommand)&0xff000000u)|(uint32_t(polyColor)&0xffffff)),polyXy,pendingPolyColor,word};draw(segment,4);}
        else{int segment[3]={polyCommand,polyXy,word};draw(segment,3);}
        polyXy=word;if(polyShaded)polyColor=pendingPolyColor;polyHalf=false;return;
    }
    if(uploaded<uploadW*uploadH){
        int total=uploadW*uploadH;
        for(int i=0;i<2&&uploaded<total;i++,uploaded++)
            store(((uploadY+uploaded/uploadW)&511)*1024+((uploadX+uploaded%uploadW)&1023),int((uint32_t(word)>>(i*16))&65535),environment[6]);
        return;
    }
    if(count==0){
        int op=int(uint32_t(word)>>24);
        if(op==0x1f){gpuStatus|=0x01000000;return;}
        if(op==0||op==1||op==3||(op>=4&&op<=0x1e)||op==0xe0||(op>=0xe7&&op<=0xef))return;
        if(op>=0xe1&&op<=0xe6){environment[op-0xe0]=word&0xffffff;if(op==0xe1)gpuStatus=(gpuStatus&~0x87ff)|(word&0x7ff)|((word&0x800)<<4);if(op==0xe6)gpuStatus=(gpuStatus&~0x1800)|((word&3)<<11);return;}
        expected=packetSize(op);
        // GP0 F0-FF: the console has no command there and ignores the word.
        if(expected==0)return;
    }
    packet[count++]=word;
    if(count==expected){
        int command=packet[0],xy=packet[1],wh=packet[2],extra=packet[3],op=int(uint32_t(command)>>24);count=0;
        if(op>=0x20&&op<0x80){
            draw(packet.data(),expected);
            if(op>=0x40&&op<0x60&&(op&8)){polyline=true;polyShaded=(op&16)!=0;polyHalf=false;polyCommand=command;polyXy=packet[polyShaded?3:2];polyColor=polyShaded?packet[2]:command;}
        }else if(op==2)fill(command,xy,wh);
        else if(op>=0x80&&op<=0x9f){
            int w=((extra-1)&1023)+1,h=(((uint32_t(extra)>>16)-1)&511)+1,mask=environment[6];
            int sx=xy&1023,sy=int(uint32_t(xy)>>16),dx=wh&1023,dy=int(uint32_t(wh)>>16);
            for(int y=0;y<h;y++)for(int x=0;x<w;x++)store((((dy+y)&511)*1024)+((dx+x)&1023),vram[(((sy+y)&511)*1024)+((sx+x)&1023)],mask);
        }else if(op>=0xa0&&op<=0xbf){uploadX=xy&1023;uploadY=int(uint32_t(xy)>>16)&511;uploadW=((wh-1)&1023)+1;uploadH=(((uint32_t(wh)>>16)-1)&511)+1;uploaded=0;}
        else{readX=xy&1023;readY=int(uint32_t(xy)>>16)&511;readW=((wh-1)&1023)+1;readH=(((uint32_t(wh)>>16)-1)&511)+1;readPixels=0;}
    }
}

int Gpu::read(){
    if(readPixels>=readW*readH)return gpuRead;
    int value=0;for(int i=0;i<2;i++){int at=readPixels++;value|=(vram[((readY+at/readW)&511)*1024+((readX+at%readW)&1023)]&0xffff)<<(16*i);}
    return gpuRead=value;
}

void Gpu::control(int word){
    int op=int(uint32_t(word)>>24)&63;
    switch(op){
        case 0:count=uploadW=uploadH=readW=readH=0;polyline=polyHalf=false;displayX=displayY=0;gpuStatus=0x14802000;horizontalStart=0x200;horizontalEnd=0xc00;verticalStart=0x10;verticalEnd=0x100;environment.fill(0);break;
        case 1:count=uploadW=uploadH=0;polyline=polyHalf=false;break;
        case 2:gpuStatus&=~0x01000000;break;
        case 3:gpuStatus=(gpuStatus&~0x800000)|((word&1)<<23);if((word&1)&&staleTopLines){fill(0,0,(8<<16)|256);fill(0,256<<16,(8<<16)|256);}break;
        case 4:gpuStatus=(gpuStatus&~0x60000000)|((word&3)<<29);break;
        case 5:displayX=word&1023;displayY=(word>>10)&511;break;
        case 6:horizontalStart=word&4095;horizontalEnd=(word>>12)&4095;break;
        case 7:verticalStart=word&1023;verticalEnd=(word>>10)&1023;break;
        case 8:gpuStatus=(gpuStatus&~0x7f4000)|((word&63)<<17)|((word&64)<<10);break;
        case 9:break;
        default:
            if(op>=16&&op<=31){int query=word&15;switch(query){case 2:gpuRead=environment[2];break;case 3:gpuRead=environment[3];break;case 4:gpuRead=environment[4];break;case 5:gpuRead=environment[5];break;case 7:gpuRead=2;break;case 8:gpuRead=0;break;default:break;}}
            // Any other GP1 command does not exist, and the console ignores it.
    }
}

int Gpu::clocksToEvent(const Timers& timers)const{
    if(!videoInitialized||(gpuStatus&0x01000000))return 1;
    bool isPal=pal();int period=isPal?6810:6825;
    int boundary=period;if(halfCycle<horizontalStart*2)boundary=std::min(boundary,horizontalStart*2);if(halfCycle<horizontalEnd*2)boundary=std::min(boundary,horizontalEnd*2);
    int64_t halves=std::max(1,boundary-halfCycle);int dots=timers.dotClocksToEvent();
    if(dots!=INT32_MAX)halves=std::min<int64_t>(halves,int64_t(dots)*divider()*2-dotHalfCycles);
    int64_t numerator=((halves+1)/2)*33868800-videoRemainder,frequency=isPal?53203425:53693175;
    return int(std::max<int64_t>(1,(numerator+frequency-1)/frequency));
}

void Gpu::tickVideo(Bus& bus,int cpuCycles){
    if(gpuStatus&0x01000000)bus.raiseInterrupt(1);
    bool isPal=pal();
    videoRemainder+=int64_t(cpuCycles)*(isPal?53203425:53693175);
    int remaining=int(videoRemainder/33868800)*2;videoRemainder%=33868800;
    if(!videoInitialized){videoInitialized=true;hblank=halfCycle<horizontalStart*2||halfCycle>=horizontalEnd*2;vblank=line<verticalStart||line>=verticalEnd;bus.timers.hblank(hblank);bus.timers.vblank(vblank);}
    int period=isPal?6810:6825,totalLines=isPal?314:263,div=divider();
    while(remaining>0){
        int boundary=period;if(halfCycle<horizontalStart*2)boundary=std::min(boundary,horizontalStart*2);if(halfCycle<horizontalEnd*2)boundary=std::min(boundary,horizontalEnd*2);
        int amount=std::min(remaining,boundary-halfCycle);
        if(amount<=0){halfCycle=0;line=(line+1)%totalLines;continue;}
        halfCycle+=amount;remaining-=amount;dotHalfCycles+=amount;
        int dots=dotHalfCycles/(div*2);dotHalfCycles%=div*2;if(dots>0)bus.timers.dotClocks(dots);
        if(halfCycle>=period){halfCycle=0;line++;if(line>=totalLines){line=0;fields++;field=!field;}}
        bool nextHblank=horizontalStart>=horizontalEnd||halfCycle<horizontalStart*2||halfCycle>=horizontalEnd*2;
        bool nextVblank=verticalStart>=verticalEnd||line<verticalStart||line>=verticalEnd;
        if(nextHblank!=hblank){hblank=nextHblank;bus.timers.hblank(hblank);}
        if(nextVblank!=vblank){vblank=nextVblank;bus.timers.vblank(vblank);if(vblank){vblanks++;bus.raiseInterrupt(0);}}
    }
    bool interlace=interlaced();
    gpuStatus=int((uint32_t(gpuStatus)&0x7fffdfffu)|((interlace?field:(line&1)!=0)?0x80000000u:0u)|(interlace?(field?0x2000u:0u):0x2000u));
}

void Gpu::fill(int c,int xy,int wh){
    int x=xy&0x3f0,y=int(uint32_t(xy)>>16)&511;
    int w=((wh&1023)+15)&~15,h=int(uint32_t(wh)>>16)&511;
    if(w==0||h==0)return;
    int r=(c&255)>>3,g=((c>>8)&255)>>3,b=((c>>16)&255)>>3;
    int pixel=r|(g<<5)|(b<<10);
    int first=std::min(w,1024-x),wrapped=w-first;
    for(int j=0;j<h;j++){
        int row=((y+j)&511)*1024;
        std::fill(vram.begin()+row+x,vram.begin()+row+x+first,pixel);
        if(wrapped)std::fill(vram.begin()+row,vram.begin()+row+wrapped,pixel);
    }
}

bool Gpu::beam(double x,double y,int& clocks,int& scanline)const{
    clocks=1;scanline=10;
    if(!(x>=0&&x<=1&&y>=0&&y<=1)||horizontalStart>=horizontalEnd||verticalStart>=verticalEnd||(gpuStatus&0x800000))return false;
    clocks=int(std::lround((horizontalStart+x*(horizontalEnd-horizontalStart))*8000000/(pal()?53203425.0:53693175.0)));
    scanline=std::min(verticalEnd-1,int(verticalStart+y*(verticalEnd-verticalStart)));
    return true;
}

void Gpu::capture(std::vector<uint32_t>& out,int& width,int& height,int crop)const{
    int status=gpuStatus,dx=displayX,dy=displayY,hs=horizontalStart,he=horizontalEnd,vs=verticalStart,ve=verticalEnd,div=divider();
    // A PAL movie on an NTSC-style range (Gpu.palMovieLead in Gpu.java): the lines above the PAL picture are out of
    // sight on a television, and what is left sits at the top of it with black below.
    double shown=1;
    if((status&0x300000)==0x300000&&vs<PalTop&&ve>PalTop){
        dy=(dy+(PalTop-vs)*((status&0x480000)==0x480000?2:1))&511;vs=PalTop;
        if(hs<he)shown=std::min(1.0,double(ve-PalTop)/PalLines);
    }
    if(crop==1||crop==2){
        int w=std::max(1,std::min(1024,(he-hs)/div)),lines=ve-vs,d=crop==2?16:32;
        if(w>16&&lines>16){
            int x=w/d,y=(lines+d-1)/d;bool rgb24=(status&0x200000)!=0;if(rgb24)x&=~1;
            dx=(dx+(rgb24?x*3/2:x))&1023;dy=(dy+y*((status&0x480000)==0x480000?2:1))&511;
            hs+=x*div;he-=x*div;vs+=y;ve-=y;
        }
    }
    width=std::max(1,std::min(1024,(he-hs)/div));
    height=std::max(1,std::min(512,(ve-vs)*((status&0x480000)==0x480000?2:1)));
    const int lines=height;
    if(shown<1)height=std::min(512,int(std::lround(height/shown)));
    out.resize(size_t(width)*height);
    std::fill(out.begin()+size_t(width)*lines,out.end(),0u);
    if(status&0x800000){std::fill(out.begin(),out.end(),0u);return;}
    const ColorTable& table=colors();
    if(!(status&0x200000)){
        for(int y=0;y<lines;y++){
            int row=((dy+y)&511)*1024;uint32_t* destination=&out[size_t(y)*width];
            for(int x=0;x<width;x++)destination[x]=table.c[vram[row+((dx+x)&1023)]&65535];
        }
    }else{
        for(int y=0;y<lines;y++)for(int x=0;x<width;x++){
            int row=((dy+y)&511)*1024,byteX=dx*2+x*3;
            int r=(vram[row+((byteX>>1)&1023)]>>((byteX&1)*8))&255;byteX++;
            int g=(vram[row+((byteX>>1)&1023)]>>((byteX&1)*8))&255;byteX++;
            int b=(vram[row+((byteX>>1)&1023)]>>((byteX&1)*8))&255;
            out[size_t(y)*width+x]=uint32_t((r<<16)|(g<<8)|b);
        }
    }
}
}  // namespace psxlab
