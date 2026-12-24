#pragma once
// Side-by-side 3D, part 1: remember how far away each projected vertex was.
//
// The PS1 GPU only receives 2D positions; distance exists only in the GTE, which projects a vertex
// just before the game puts the result in a draw packet. While 3D output is on, every projection
// notes its depth under its screen position, and the depth is looked up again when a packet with
// that position reaches the GPU. Nothing here is visible to the emulated machine.
#include <atomic>
#include <cstdint>
#include <cstdlib>

// One entry per 11-bit x and y: frame stamp in the high half, depth (1..65535) in the low half.
inline std::atomic<uint32_t*> gteDepthTable{nullptr};
inline std::atomic<uint32_t> gteDepthStamp{1};
constexpr int GTE_DEPTH_ENTRIES=2048*2048;
// Games build a frame's packets before drawing them, and a 15 fps game takes four fields a frame.
constexpr uint32_t GTE_DEPTH_MAX_AGE=10;

inline uint32_t gteDepthKey(int x,int y){return (uint32_t(y)&2047)<<11|(uint32_t(x)&2047);}
inline void gteDepthRecord(int x,int y,int z){
    uint32_t* table=gteDepthTable.load(std::memory_order_relaxed);
    if(table&&z>0)table[gteDepthKey(x,y)]=gteDepthStamp.load(std::memory_order_relaxed)<<16|uint32_t(z);
}
inline int gteDepthFind(const uint32_t* table,uint32_t xy){
    uint32_t entry=table[gteDepthKey(int(xy&0xffff),int(xy>>16))];
    uint32_t age=(gteDepthStamp.load(std::memory_order_relaxed)-(entry>>16))&0xffff;
    return age<=GTE_DEPTH_MAX_AGE?int(entry&0xffff):0;
}
/** The table stays allocated once made, so turning 3D off never races the CPU thread. */
inline bool gteDepthEnable(bool enabled){
    static uint32_t* storage=nullptr;
    if(enabled&&!storage)storage=static_cast<uint32_t*>(std::calloc(GTE_DEPTH_ENTRIES,sizeof(uint32_t)));
    gteDepthTable.store(enabled?storage:nullptr);
    return !enabled||storage!=nullptr;
}
/**
 * Depths for a GPU draw batch ([length, packet..., 7 environment words] per primitive): four per
 * primitive, zero where a corner matches no recent projection. False when the batch is malformed.
 */
inline bool gteDepthMatch(const int* words,int count,int* out,int primitives){
    const uint32_t* table=gteDepthTable.load(std::memory_order_relaxed);
    int at=0;
    for(int n=0;n<primitives;n++,out+=4){
        out[0]=out[1]=out[2]=out[3]=0;
        if(at>=count)return false;
        int length=words[at++];
        if(length<1||length>12||at+length+7>count)return false;
        const int* p=words+at;at+=length+7;
        if(!table)continue;
        int op=uint32_t(p[0])>>24;
        if(op>=0x20&&op<0x40){
            int corners=op&8?4:3,stride=1+((op>>4)&1)+((op>>2)&1);
            if(1+(corners-1)*stride>=length)continue;
            for(int i=0;i<corners;i++)out[i]=gteDepthFind(table,uint32_t(p[1+i*stride]));
        }else if(op>=0x68&&op<0x70&&length>1)out[0]=gteDepthFind(table,uint32_t(p[1])); // a one-pixel particle
    }
    return at==count;
}
