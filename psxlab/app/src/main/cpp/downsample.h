#pragma once
// Downsampling: the game is drawn at the internal resolution and averaged down for display.
// Written by the settings, read by the GPU worker at each scanout; video memory never sees it.
#include <algorithm>
#include <atomic>

inline std::atomic<int> psxDownsampleSetting{0}; // mode | target<<8

struct Downsample {
    enum Mode {OFF,BOX,ADAPTIVE};
    int mode=OFF,target=0;
    bool operator==(const Downsample& other)const{return mode==other.mode&&target==other.target;}
    bool operator!=(const Downsample& other)const{return !(*this==other);}
    /** Averaging to the resolution already being drawn, or above it, is no downsampling at all. */
    static Downsample of(int mode,int target,int scale){
        target=std::max(1,target);
        if((mode!=BOX&&mode!=ADAPTIVE)||target>=scale)return {};
        return {mode,target};
    }
    static Downsample current(int scale){int packed=psxDownsampleSetting.load(std::memory_order_relaxed);return of(packed&255,packed>>8,scale);}
    /** Size of the finished picture, in multiples of the console's own. Adaptive keeps every pixel. */
    int outputScale(int scale)const{return mode==BOX?target:scale;}
};
inline void psxConfigureDownsample(int mode,int target){psxDownsampleSetting.store((mode&255)|(std::clamp(target,1,5)<<8));}
