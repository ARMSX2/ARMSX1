#pragma once
#include "raster_core.h"
#include "gpu_texture_range.h"
#include <atomic>
#include <array>
#include <stdexcept>

struct Rect {int x0,y0,x1,y1;bool valid()const{return x0<=x1&&y0<=y1;}bool intersects(const Rect& b)const{return valid()&&b.valid()&&x0<=b.x1&&x1>=b.x0&&y0<=b.y1&&y1>=b.y0;}};
// A wrapped texture rectangle and CLUT each split into at most four regions.
// This fixed scratch storage avoids a heap allocation for each primitive.
struct RectList {
    std::array<Rect,8> values{};size_t count=0;
    void push_back(const Rect& value){if(count==values.size())throw std::runtime_error("GPU texture region capacity exceeded");values[count++]=value;}
    const Rect* begin()const{return values.data();}
    const Rect* end()const{return values.data()+count;}
};
struct Primitive {int q[64]{};Rect bounds()const{return{q[4],q[5],q[6],q[7]};}};
/** Texture filtering of pictures drawn above 1x: 0 nearest, 1 bilinear, 2 edge-directed. Read as each triangle is built. */
inline std::atomic<int> psxTextureFilter{0};
struct GpuPrimitiveBuilder {
    template<class Regions> static void split(Regions& out,int x,int y,int w,int h){int firstW=std::min(w,1024-x),firstH=std::min(h,512-y);out.push_back({x,y,x+firstW-1,y+firstH-1});if(w>firstW)out.push_back({0,y,w-firstW-1,y+firstH-1});if(h>firstH){out.push_back({x,0,x+firstW-1,h-firstH-1});if(w>firstW)out.push_back({0,0,w-firstW-1,h-firstH-1});}}
    static std::pair<int,int> textureRange(const Primitive& p,int component,int mask,int offset,bool enhanced){
        if(!(p.q[57]&(PRECISE|FILTERED)))return psxTextureRange(p.q,component,mask,offset,enhanced);
        // Exact corners do not follow the rounded plane, but the HD shaders hold them to the corners' own range.
        int q[64]{};const int low=p.q[component==3?49:51],high=p.q[component==3?50:52];q[0]=1;q[28+component]=low*65536;q[33+component]=(high-low)*65536;
        auto range=psxTextureRange(q,component,mask,offset,true);if(p.q[16]==-1&&!p.q[17]&&!p.q[18])return range;
        auto native=psxTextureRange(p.q,component,mask,offset,enhanced);return{std::min(range.first,native.first),std::max(range.second,native.second)};
    }
    static RectList textureReads(const Primitive& p,bool enhanced){RectList out;if(!(p.q[1]&4)||!p.bounds().valid())return out;int page=p.q[9],depth=(page>>7)&3,window=p.q[10],mx=(window&31)*8,my=((window>>5)&31)*8,shift=depth>=2?0:depth==1?1:2;
        auto [u0,u1]=textureRange(p,3,mx,((window>>10)&31)*8&mx,enhanced);auto [v0,v1]=textureRange(p,4,my,((window>>15)&31)*8&my,enhanced);
        split(out,((page&15)*64+(u0>>shift))&1023,(((page>>4)&1)*256+v0)&511,(u1>>shift)-(u0>>shift)+1,v1-v0+1);
        if(depth<2){int clut=p.q[2];split(out,(clut&63)*16,(clut>>6)&511,depth==0?16:256,1);}return out;}
    static bool feedback(const Primitive& p,const RectList& ranges){for(const Rect& r:ranges)if(r.intersects(p.bounds()))return true;return false;}
    static Primitive base(int op,int clut,bool dither,const int* env,Rect bounds,int type){Primitive p;p.q[0]=type;p.q[1]=op;p.q[2]=clut;p.q[3]=dither;p.q[4]=bounds.x0;p.q[5]=bounds.y0;p.q[6]=bounds.x1;p.q[7]=bounds.y1;std::copy_n(env,7,p.q+8);return p;}
    static Rect clip(Rect bounds,const int* env){return{std::max(bounds.x0,env[3]&1023),std::max(bounds.y0,(env[3]>>10)&511),std::min(bounds.x1,env[4]&1023),std::min(bounds.y1,(env[4]>>10)&511)};}
    static Rect vertexBounds(Vertex a,Vertex b,Vertex c){return{std::min({a.x,b.x,c.x}),std::min({a.y,b.y,c.y}),std::max({a.x,b.x,c.x})-1,std::max({a.y,b.y,c.y})-1};}
    static bool drawable(const Rect& bounds){return bounds.x1-bounds.x0+1<1024&&bounds.y1-bounds.y0+1<512;}
    static Primitive triangle(Vertex a,Vertex b,Vertex c,int op,int clut,const int* env){Rect bounds=vertexBounds(a,b,c);if(!edge(a,b,c.x,c.y)||!drawable(bounds)){Primitive p;p.q[6]=-1;return p;}return triangle(a,b,c,op,clut,env,clip(bounds,env));}
    enum PreciseFlags {PRECISE=1<<16,PERSPECTIVE=1<<17,OWNS_EDGE=1<<18,FILTER_SHIFT=21,FILTERED=3<<FILTER_SHIFT};
    static Primitive triangle(Vertex a,Vertex b,Vertex c,int op,int clut,const int* env,const int* corners,int scale){
        Primitive p=cornered(a,b,c,op,clut,env,corners,scale);const int filter=scale>1&&(op&4)&&((env[1]>>7)&3)<2?psxTextureFilter.load(std::memory_order_relaxed):0;
        // Drawn one texel to a pixel it is a flat picture, such as a menu or the HUD, and stays exact.
        const bool flat=std::abs(p.q[36])==65536&&std::abs(p.q[42])==65536&&!p.q[37]&&!p.q[41];
        if(filter&&!flat)p.q[57]|=filter<<FILTER_SHIFT;return p;
    }
    /**
     * A triangle with PGXP corners (pgxp_vertices.h; zero = unknown, drawn where the console puts it). The
     * native picture is still drawn from the rounded corners. For the HD one, all in 1/64 pixel:
     * q[43..48] corners in drawing order, q[53..55] their offsets and distances, q[56..57] their texture
     * coordinates and the flags, q[58..60] edge constants, q[61..63] their colours.
     */
    static Primitive cornered(Vertex a,Vertex b,Vertex c,int op,int clut,const int* env,const int* corners,int scale){
        struct Corner {Vertex v;int packed;i64 x,y;};
        auto corner=[](const Vertex& v,int packed){return Corner{v,packed,i64(v.x)*64+int8_t(packed),i64(v.y)*64+int8_t(packed>>8)};};
        Corner p0=corner(a,corners[0]),p1=corner(b,corners[1]),p2=corner(c,corners[2]);
        Rect bounds=vertexBounds(a,b,c);const i64 area=(p1.x-p0.x)*(p2.y-p0.y)-(p1.y-p0.y)*(p2.x-p0.x);
        if(scale<2||!(corners[0]|corners[1]|corners[2])||!area||!drawable(bounds))return triangle(a,b,c,op,clut,env);
        if(area<0)std::swap(p1,p2);
        auto low=[](i64 u,i64 v,i64 w){return int(std::min({u,v,w})>>6);};auto high=[](i64 u,i64 v,i64 w){return int((std::max({u,v,w})+63)>>6)-1;};
        bounds=clip({std::min(bounds.x0,low(p0.x,p1.x,p2.x)),std::min(bounds.y0,low(p0.y,p1.y,p2.y)),std::max(bounds.x1,high(p0.x,p1.x,p2.x)),std::max(bounds.y1,high(p0.y,p1.y,p2.y))},env);
        Primitive p=triangle(a,b,c,op,clut,env,bounds);const Corner* order[3]={&p0,&p1,&p2};
        int flags=PRECISE;if((uint32_t(p0.packed)>>16)&&(uint32_t(p1.packed)>>16)&&(uint32_t(p2.packed)>>16))flags|=PERSPECTIVE;
        for(int i=0;i<3;i++){
            const Corner &from=*order[(i+1)%3],&to=*order[(i+2)%3],&own=*order[i];const i64 dx=to.x-from.x,dy=to.y-from.y;
            const i64 constant=scale*(dy*(from.x-i64(bounds.x0)*64)-dx*(from.y-i64(bounds.y0)*64)),whole=constant>>6;
            // A sample exactly on an edge belongs to one of its two triangles, as on the console.
            if((constant&63)||dy<0||(dy==0&&dx>0))flags|=OWNS_EDGE<<i;
            p.q[58+i]=int(whole);p.q[43+i*2]=own.v.x;p.q[44+i*2]=own.v.y;p.q[53+i]=own.packed;p.q[61+i]=own.v.r|own.v.g<<8|own.v.b<<16;
        }
        p.q[56]=p0.v.u|p0.v.v<<8|p1.v.u<<16|int(uint32_t(p1.v.v)<<24);p.q[57]=p2.v.u|p2.v.v<<8|flags;return p;
    }
    static Primitive triangle(Vertex a,Vertex b,Vertex c,int op,int clut,const int* env,Rect bounds){i64 area=edge(a,b,c.x,c.y);if(area<0){std::swap(b,c);area=-area;}bool shade=op&16,tex=op&4;Primitive p=base(op,clut,(env[1]&512)&&(shade||(tex&&!(op&1))),env,bounds,0);
        Vertex starts[3]={b,c,a},ends[3]={c,a,b};i64 weights[3];for(int i=0;i<3;i++){int at=16+i*4;weights[i]=edge(starts[i],ends[i],bounds.x0,bounds.y0);if(!area){p.q[at]=-1;continue;}p.q[at]=int(weights[i]);p.q[at+1]=-(ends[i].y-starts[i].y);p.q[at+2]=ends[i].x-starts[i].x;p.q[at+3]=topLeft(starts[i],ends[i]);}
        // q[49..52]: the triangle's texture-coordinate range, which the HD shader clamps to (see HD_RASTER_FRAGMENT).
        p.q[49]=std::min({a.u,b.u,c.u});p.q[50]=std::max({a.u,b.u,c.u});p.q[51]=std::min({a.v,b.v,c.v});p.q[52]=std::max({a.v,b.v,c.v});
        p.q[43]=a.x;p.q[44]=a.y;p.q[45]=b.x;p.q[46]=b.y;p.q[47]=c.x;p.q[48]=c.y;int av[5]={a.r,a.g,a.b,a.u,a.v},bv[5]={b.r,b.g,b.b,b.u,b.v},cv[5]={c.r,c.g,c.b,c.u,c.v};for(int i=0;i<5;i++){bool interpolate=area&&(i<3?shade:tex);p.q[28+i]=interpolate?start(weights[0],weights[1],weights[2],av[i],bv[i],cv[i],area):i<3?av[i]*65536:0;p.q[33+i]=interpolate?gx(a,b,c,av[i],bv[i],cv[i],area):0;p.q[38+i]=interpolate?gy(a,b,c,av[i],bv[i],cv[i],area):0;}
        // For a mirrored 1:1 quad the exclusive screen edge is at the low
        // texture coordinate. Exclude that adjacent texel from HD sampling.
        if(p.q[50]>p.q[49]){
            if((op&8)&&p.q[36]==-65536&&p.q[41]==0)++p.q[49];
            else --p.q[50];
        }
        if(p.q[52]>p.q[51]){
            if((op&8)&&p.q[37]==0&&p.q[42]==-65536)++p.q[51];
            else --p.q[52];
        }
        return p;
    }
    static Primitive rectangle(const int* packet,int op,const int* env){int size=(op>>3)&3;bool tex=op&4;int uv=tex?packet[2]:0,wh=size==0?packet[tex?3:2]:0,w=size==0?wh&1023:size==1?1:size==2?8:16,h=size==0?(uint32_t(wh)>>16)&511:size==1?1:size==2?8:16;Vertex a(packet[1],packet[0],uv,env[5]);a.x=s11(a.x);a.y=s11(a.y);Rect bounds=clip({a.x,a.y,a.x+w-1,a.y+h-1},env);Primitive p=base(op,uint32_t(uv)>>16,false,env,bounds,1);int dx=(env[1]&4096)?-1:1,dy=(env[1]&8192)?-1:1;p.q[28]=a.r*65536;p.q[29]=a.g*65536;p.q[30]=a.b*65536;p.q[31]=(a.u+(bounds.x0-a.x)*dx)*65536;p.q[32]=(a.v+(bounds.y0-a.y)*dy)*65536;p.q[36]=dx*65536;p.q[42]=dy*65536;p.q[49]=p.q[51]=-(1<<20);p.q[50]=p.q[52]=1<<20;return p;}
    static Primitive line(const int* packet,int op,const int* env){bool shade=op&16;Vertex a(packet[1],packet[0],0,env[5]),b(packet[shade?3:2],shade?packet[2]:packet[0],0,env[5]);int dx=b.x-a.x,dy=b.y-a.y;Rect bounds=clip({std::min(a.x,b.x),std::min(a.y,b.y),std::max(a.x,b.x),std::max(a.y,b.y)},env);if(std::abs(dx)>=1024||std::abs(dy)>=512)bounds.x1=-1;Primitive p=base(op&~4,0,env[1]&512,env,bounds,2);p.q[16]=a.x;p.q[17]=a.y;p.q[18]=dx;p.q[19]=dy;p.q[20]=std::max(std::abs(dx),std::abs(dy));p.q[28]=a.r;p.q[29]=a.g;p.q[30]=a.b;p.q[33]=b.r-a.r;p.q[34]=b.g-a.g;p.q[35]=b.b-a.b;return p;}
};
