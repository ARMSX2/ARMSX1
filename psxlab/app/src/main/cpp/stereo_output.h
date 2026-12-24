#pragma once
// Side-by-side 3D: settings shared by the depth map and the Vulkan display.
#include "stereo_depth.h"
#include "display_layout.h"
#include <atomic>

namespace psxstereo {
enum Layout{OFF,AUTO,HALF,FULL};
struct Settings {std::atomic<int> layout{OFF};std::atomic<float> strength{0.02f},popOut{0};};
Settings& settings();
/** GPU worker only. */
const Map& currentMap();
inline bool enabled(){return settings().layout.load()!=OFF;}

/** Left eye's picture; the right eye's is `offset` further along. */
struct Eyes {PsxDisplayRect rect;int offset;bool full;};
/**
 * Glasses take 3D in one of two shapes. A double-wide display (3840x1080) shows each half as it is,
 * so each eye gets a normal picture. An ordinary one (1920x1080) has each half stretched to full
 * width by the glasses, so each eye's picture is squeezed to half. AUTO tells them apart by shape:
 * double-wide is 32:9, while no phone, tablet or TV is wider than about 2.4:1.
 */
inline Eyes eyes(int sw,int sh,int sourceW,int sourceH,double aspect,bool stretch,bool integerScale,const PsxDisplayWindow& window,int layout){
    int half=std::max(1,sw/2);bool full=layout==FULL||(layout==AUTO&&double(sw)/std::max(1,sh)>=2.8);
    if(full)return {psxDisplayRect(half,sh,sourceW,sourceH,aspect,stretch,integerScale,window),half,true};
    PsxDisplayRect r=psxDisplayRect(sw,sh,sourceW,sourceH,aspect,stretch,integerScale,window);
    int left=r.x/2,right=(r.x+r.w)/2;return {{left,r.y,std::max(1,right-left),r.h},half,false};
}
}
