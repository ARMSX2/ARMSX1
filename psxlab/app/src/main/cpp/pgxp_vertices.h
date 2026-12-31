// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 ARMSX1 contributors
#pragma once
// PGXP geometry precision, part 1: remember what the GTE rounded away.
//
// The console's GPU receives whole-pixel corners with no distance, so models wobble and textures bend.
// While this is on, every projection notes the corner's exact position and distance beside the rounded
// one. The note follows the corner into RAM when the game stores it with SWC2, and is found again by the
// address a draw packet's word was read from. A game that moves its corners another way is served by a
// lookup on the rounded position. Nothing here is visible to the emulated machine or a save state.
// Tables are used on the emulation thread only; the switch may be thrown from any thread.
#include <algorithm>
#include <atomic>
#include <cmath>
#include <cstdint>
#include <cstdlib>

// A note: the rounded xy in the low half, the "corner" in the high half, zero when there is none.
// Corner: exact minus rounded x and y, signed 64ths of a pixel, then distance << 16.
struct PgxpTables {
    static constexpr int RAM_WORDS=0x200000/4,CACHE=1<<17;
    // Games build a frame's packets before drawing them, and a 15 fps game takes four fields a frame.
    static constexpr uint32_t MAX_AGE=10;
    struct Cached {uint64_t note;uint32_t stamp;};
    uint64_t registers[3];uint64_t ram[RAM_WORDS];Cached cache[CACHE];
    uint32_t stamp;

    static uint32_t slot(uint32_t xy){return (xy*0x9e3779b1u)>>15;}
    void push(uint32_t xy,int32_t corner){
        uint64_t note=uint64_t(uint32_t(corner))<<32|xy;
        registers[0]=registers[1];registers[1]=registers[2];registers[2]=note;cache[slot(xy)]={note,stamp};
    }
    /** SWC2 of a screen-position register, 12 to 15. A game may have moved or written it itself, so the value decides. */
    void store(uint32_t address,uint32_t value,int from){
        address&=0x1fffffff;
        if(address>=0x800000)return;
        uint64_t note=registers[std::min(from,14)-12];
        if(uint32_t(note)!=value){note=0;for(uint64_t candidate:registers)if(uint32_t(candidate)==value)note=candidate;}
        ram[(address&0x1ffffc)>>2]=note;
    }
    int32_t stored(int address,uint32_t xy)const{
        if(address<0)return 0;
        uint64_t note=ram[(address&0x1ffffc)>>2];return uint32_t(note)==xy?int32_t(note>>32):0;
    }
    int32_t recent(uint32_t xy)const{
        const Cached& entry=cache[slot(xy)];return uint32_t(entry.note)==xy&&stamp-entry.stamp<=MAX_AGE?int32_t(entry.note>>32):0;
    }
    /**
     * Corners for a GPU draw batch ([length, packet..., 7 environment words] per primitive): four per
     * primitive, zero where nothing is known. `sources` holds the RAM address of each batch word, or -1.
     */
    bool match(const int* words,const int* sources,int count,int* out,int primitives)const{
        int at=0;
        for(int n=0;n<primitives;n++,out+=4){
            std::fill_n(out,4,0);if(at>=count)return false;
            int length=words[at++];if(length<1||length>12||at+length+7>count)return false;
            const int start=at;at+=length+7;const int op=uint32_t(words[start])>>24;
            if(op<0x20||op>=0x40)continue;
            const int corners=op&8?4:3,stride=1+((op>>4)&1)+((op>>2)&1);if(1+(corners-1)*stride>=length)continue;
            bool whole=true;int other[4]{};
            for(int i=0;i<corners;i++){int word=start+1+i*stride;uint32_t xy=uint32_t(words[word]);out[i]=stored(sources[word],xy);other[i]=out[i]?out[i]:recent(xy);whole&=other[i]!=0;}
            // A position alone can belong to something else, so it only counts when every corner has one:
            // otherwise flat art would be nudged whenever a corner happened to match a model's.
            if(whole)std::copy_n(other,corners,out);
            // Distance is only useful for the whole polygon.
            else for(int i=0;i<corners;i++)out[i]&=0xffff;
        }
        return at==count;
    }
};
inline std::atomic<PgxpTables*> pgxpTables{nullptr};
/** The tables stay allocated once made, so turning this off never races the CPU thread. */
inline bool pgxpEnable(bool enabled){
    static PgxpTables* storage=nullptr;
    if(enabled&&!storage)storage=static_cast<PgxpTables*>(std::calloc(1,sizeof(PgxpTables)));
    pgxpTables.store(enabled?storage:nullptr);return !enabled||storage!=nullptr;
}
/**
 * After a projection. sx, sy: what the console keeps; x, y: the same with 16 fraction bits, unlimited;
 * camera: the corner in camera space with 12 fraction bits; exact: whether the console's rounded camera
 * position was that one; z: the console's distance; h: the projection plane.
 */
inline void pgxpRecord(int sx,int sy,int64_t x,int64_t y,const int64_t* camera,bool exact,int z,int h,int ofx,int ofy,int xScale){
    PgxpTables* tables=pgxpTables.load(std::memory_order_relaxed);if(!tables)return;
    int dx=0,dy=0;
    // Off the edge of what the console can hold, its own limited position is the one to draw.
    const bool heldX=(x>>16)==sx,heldY=(y>>16)==sy;
    if(exact&&z*2>h){
        const double ratio=double(h)/double(camera[2]);
        if(heldX)dx=int(std::lround(std::clamp((ofx/65536.0+ratio*double(camera[0])*xScale/65536.0-sx)*64,-128.0,127.0)));
        if(heldY)dy=int(std::lround(std::clamp((ofy/65536.0+ratio*double(camera[1])-sy)*64,-128.0,127.0)));
    }else{
        if(heldX)dx=int((x-int64_t(sx)*65536)>>10);
        if(heldY)dy=int((y-int64_t(sy)*65536)>>10);
    }
    // Nearer than half the plane the console stops scaling, so its position belongs to that distance.
    const int distance=std::clamp(std::max(z,h/2),1,65535);
    tables->push((uint32_t(sx)&65535)|uint32_t(sy)<<16,(dx&255)|(dy&255)<<8|int32_t(uint32_t(distance)<<16));
}
