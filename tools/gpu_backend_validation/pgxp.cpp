// PGXP without a GPU: what the GTE notes, how it is found again, and the console's own results staying put.
#include "gte_core.h"
#include "gpu_primitives.h"
#include <cassert>
#include <cmath>
#include <cstdio>
#include <cstring>
#include <random>

namespace {
int pair(int low,int high){return int(uint32_t(low&65535)|uint32_t(high)<<16);}
int offsetX(int corner){return int8_t(corner);}int offsetY(int corner){return int8_t(corner>>8);}int distance(int corner){return int(uint32_t(corner)>>16);}
}
int main(){
    std::mt19937 random(0x50475850);auto range=[&](int low,int high){return low+int(random()%unsigned(high-low+1));};
    unsigned exact=0,fallback=0;double worst=0;
    assert(pgxpEnable(true));auto* tables=pgxpTables.load();
    for(int fixture=0;fixture<200000;fixture++){
        int state[64]{},plain[64];const int h=range(200,600),tz=range(50,9000);
        double angle=range(0,6283)/1000.0;int c=int(std::cos(angle)*4096),s=int(std::sin(angle)*4096);
        state[32]=pair(c,0);state[33]=pair(s,0);state[34]=pair(4096,0);state[35]=pair(-s,0);state[36]=c;
        state[37]=range(-300,300);state[38]=range(-300,300);state[39]=tz;state[56]=160<<16;state[57]=120<<16;state[58]=h;
        int point[3][3];for(int v=0;v<3;v++){for(int& axis:point[v])axis=range(-400,400);state[v*2]=pair(point[v][0],point[v][1]);state[v*2+1]=point[v][2];}
        std::memcpy(plain,state,sizeof(state));
        GteCore on{state,state+32,0,false};on.execute(0x80030);
        // The console's registers must not depend on the setting.
        pgxpTables.store(nullptr);GteCore off{plain,plain+32,0,false};off.execute(0x80030);pgxpTables.store(tables);assert(!std::memcmp(plain,state,sizeof(state)));
        // Store the corners as games do, then draw them from there and from words with no known address.
        int packet[1+4+7]{4,0x20ffffff,state[12],state[13],state[14]},from[12],nowhere[12],found[4],recent[4];std::fill_n(nowhere,12,-1);std::fill_n(from,12,-1);
        for(int v=0;v<3;v++){from[2+v]=0x1000+v*8;tables->store(0x80001000u+v*8,uint32_t(state[12+v]),12+v);}
        assert(tables->match(packet,from,12,found,1)&&tables->match(packet,nowhere,12,recent,1)&&!found[3]);
        for(int v=0;v<3;v++){
            assert(distance(found[v]));
            double camera[3];const int m[3][3]={{int16_t(state[32]),int16_t(uint32_t(state[32])>>16),int16_t(state[33])},{int16_t(uint32_t(state[33])>>16),int16_t(state[34]),int16_t(uint32_t(state[34])>>16)},{int16_t(state[35]),int16_t(uint32_t(state[35])>>16),int16_t(state[36])}};
            for(int row=0;row<3;row++)camera[row]=state[37+row]+(m[row][0]*point[v][0]+m[row][1]*point[v][1]+m[row][2]*point[v][2])/4096.0;
            const int sx=int16_t(state[12+v]),sy=int16_t(uint32_t(state[12+v])>>16);const double px=160+camera[0]*h/camera[2],py=120+camera[1]*h/camera[2];
            if(camera[2]>h/2.0+1&&std::abs(px)<1000&&std::abs(py)<1000&&std::abs(px-sx)<1.9&&std::abs(py-sy)<1.9){
                exact++;assert(distance(found[v])==int(camera[2]));
                worst=std::max({worst,std::abs(sx+offsetX(found[v])/64.0-px),std::abs(sy+offsetY(found[v])/64.0-py)});
            }else fallback++;
        }
        auto slot=[&](int v){return PgxpTables::slot(uint32_t(state[12+v]));};
        if(slot(0)!=slot(1)&&slot(1)!=slot(2)&&slot(0)!=slot(2))for(int v=0;v<3;v++)assert(recent[v]==found[v]);
        // A corner nobody projected takes the distance away from the rest, and is never guessed alone.
        packet[3]=pair(777,-777);assert(tables->match(packet,from,12,found,1)&&!found[1]&&!distance(found[0])&&!distance(found[2]));
        assert(tables->match(packet,nowhere,12,recent,1)&&!recent[0]&&!recent[1]&&!recent[2]);
        if(fixture%512==0)for(int age=0;age<12;age++)tables->stamp++;
    }
    assert(worst<0.02&&exact>100000&&fallback);
    // Old positions are forgotten; malformed batches are refused.
    int old[12]{4,0x20ffffff,pair(5,6),pair(50,6),pair(5,60)},nowhere[12],out[4];std::fill_n(nowhere,12,-1);
    for(int v=2;v<5;v++)tables->push(uint32_t(old[v]),1<<16);
    assert(tables->match(old,nowhere,12,out,1)&&out[0]&&out[1]&&out[2]);tables->stamp+=11;assert(tables->match(old,nowhere,12,out,1)&&!out[0]);
    assert(!tables->match(old,nowhere,11,out,1)&&!tables->match(old,nowhere,12,out,2));
    // Exact triangles: same native pixels, and no corners or 1x means nothing changes at all.
    unsigned flipped=0;
    for(int fixture=0;fixture<20000;fixture++){
        int env[7]={0,0,0,range(0,40)|(range(0,40)<<10),range(90,140)|(range(90,140)<<10),0,0};auto vertex=[&]{return Vertex(pair(range(-10,150),range(-10,150)),int(random()&0xffffff),int(random()&65535));};
        Vertex a=vertex(),b=vertex(),c=fixture%4?vertex():Vertex(pair(a.x+range(-2,2),a.y+range(-2,2)),0,0);
        int corners[3];for(int& corner:corners)corner=int(random()&0xffff)|range(1,65535)<<16;const int none[3]{};const int op=fixture&1?0x34:0x24;
        Primitive plain=GpuPrimitiveBuilder::triangle(a,b,c,op,0,env),same=GpuPrimitiveBuilder::triangle(a,b,c,op,0,env,none,4),single=GpuPrimitiveBuilder::triangle(a,b,c,op,0,env,corners,1),fine=GpuPrimitiveBuilder::triangle(a,b,c,op,0,env,corners,4);
        assert(!std::memcmp(&plain,&same,sizeof(plain))&&!std::memcmp(&plain,&single,sizeof(plain)));
        auto covers=[](const Primitive& p,int x,int y){if(!p.bounds().valid()||x<p.q[4]||y<p.q[5]||x>p.q[6]||y>p.q[7])return false;for(int e=0;e<3;e++){const int* q=p.q+16+e*4;i64 w=i64(q[0])+i64(q[1])*(x-p.q[4])+i64(q[2])*(y-p.q[5]);if(w<0||(!w&&!q[3]))return false;}return true;};
        for(int i=0;i<60;i++){int x=range(0,140),y=range(0,140);assert(covers(plain,x,y)==covers(fine,x,y));}
        flipped+=fine.bounds().valid()&&!plain.bounds().valid();
        // Every texel the HD shaders may read is announced, or a texture being drawn could be read half done.
        if(fine.bounds().valid()&&(fine.q[57]&GpuPrimitiveBuilder::PRECISE)){auto [low,high]=GpuPrimitiveBuilder::textureRange(fine,3,0,0,true);assert(low<=std::max(0,fine.q[49])&&high>=std::min(255,fine.q[50]));}
    }
    std::printf("PGXP: %u projections within %.4f of a pixel (%u at the console's own precision); lookups, native coverage and texture ranges passed (%u triangles only exist above 1x).\n",exact,worst,fallback,flipped);
}
