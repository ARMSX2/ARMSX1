#pragma once
// How finished pictures reach the screen. Written by the settings, read by whichever display is in use
// before each picture; nothing the game can see depends on it.
#include <algorithm>
#include <atomic>
#include <cstdint>

inline std::atomic<int> psxOutputSetting{4}; // quarter turns | vsync<<2

struct PsxOutputOptions {
    int turns=0;bool vsync=true;
    bool operator!=(const PsxOutputOptions& other)const{return turns!=other.turns||vsync!=other.vsync;}
    static PsxOutputOptions current(){int packed=psxOutputSetting.load(std::memory_order_relaxed);return {packed&3,(packed&4)!=0};}
    /** Size of the picture before it is turned to fit a w x h window. */
    void layout(int& w,int& h)const{if(turns&1)std::swap(w,h);}
};
inline void psxConfigureOutput(int turns,bool vsync){psxOutputSetting.store((turns&3)|(vsync?4:0));}

/** The pixel of an upright w x h picture that lands on (x,y) after turning it clockwise. The rotation shaders do the same. */
inline void psxTurnedSource(int turns,int w,int h,int x,int y,int& sourceX,int& sourceY){
    switch(turns&3){
        case 1:sourceX=y;sourceY=h-1-x;break;
        case 2:sourceX=w-1-x;sourceY=h-1-y;break;
        case 3:sourceX=w-1-y;sourceY=x;break;
        default:sourceX=x;sourceY=y;
    }
}
