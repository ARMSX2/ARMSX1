#pragma once
// Side-by-side 3D, part 2: a depth picture of video memory, drawn beside the real one.
//
// GPU worker only. Primitives arrive with the depths stereo_vertices.h found for their corners and
// wait in a list until the buffer they draw to is shown; the list is then drawn in order into
// `nearness` (1/depth, which is what stays linear across a triangle on screen, and what the shift
// between the eyes is proportional to). It is separate from every renderer, so all of them get 3D.
//
// Games draw back to front, so order says what an unmatched primitive (a sprite, a health bar) is:
//   before the first 3D primitive of a frame   a backdrop: as far away as possible
//   between 3D primitives                      part of the scene, at the depth reached so far
//   after the last one                         the HUD: flat on the screen
#include "raster_core.h"
#include <algorithm>
#include <cmath>
#include <cstdint>
#include <cstring>
#include <vector>

namespace psxstereo {
constexpr float BACKDROP=0,HUD=-1;

struct Map {
    int width=0,height=0;
    std::vector<uint8_t> shift;   // lo..hi over 0..255, as a fraction of the picture's width
    float lo=0,hi=0;              // positive is behind the screen
    float nearest=0,furthest=0;   // the range really present
    bool flat=true;
    uint64_t serial=0;
};

class Depth {
    enum Kind:uint8_t{POLYGON,SPRITE,FILL,COPY};
    struct Item {
        int16_t x[4],y[4];float q[4];
        int16_t left,top,right,bottom;      // inclusive drawing area, or the target rectangle
        int sourceX=0,sourceY=0;uint32_t age=0;
        Kind kind=POLYGON;uint8_t corners=0;bool matched=false,translucent=false;
    };
    std::vector<Item> items;
    std::vector<float> nearness=std::vector<float>(1024*512,BACKDROP);
    std::vector<float> samples,row;
    uint32_t prepared=0;float focus=0;Map map;
    static constexpr size_t LIMIT=40000;

    void span(const Item& t,int y,float x0,float x1,float q0,float q1){
        int first=std::max<int>(t.left,int(std::ceil(x0))),last=std::min<int>(t.right,int(std::ceil(x1))-1);
        if(first>last)return;
        float step=x1>x0?(q1-q0)/(x1-x0):0,q=q0+(first-x0)*step;float* out=&nearness[size_t(y)*1024];
        for(int x=first;x<=last;x++,q+=step)out[x]=q;
    }
    void triangle(const Item& t,int a,int b,int c){
        if(t.y[a]>t.y[b])std::swap(a,b);
        if(t.y[b]>t.y[c])std::swap(b,c);
        if(t.y[a]>t.y[b])std::swap(a,b);
        int height=t.y[c]-t.y[a];if(height<=0||height>=512)return;
        if(std::max({t.x[a],t.x[b],t.x[c]})-std::min({t.x[a],t.x[b],t.x[c]})>=1024)return;
        int first=std::max<int>(t.top,t.y[a]),last=std::min<int>(t.bottom,t.y[c]-1);
        for(int y=first;y<=last;y++){
            float f=float(y-t.y[a])/height,x0=t.x[a]+f*(t.x[c]-t.x[a]),q0=t.q[a]+f*(t.q[c]-t.q[a]),x1,q1;
            bool upper=y<t.y[b];int s=upper?a:b,e=upper?b:c,h=t.y[e]-t.y[s];if(h<=0)continue;
            float g=float(y-t.y[s])/h;x1=t.x[s]+g*(t.x[e]-t.x[s]);q1=t.q[s]+g*(t.q[e]-t.q[s]);
            if(x0<=x1)span(t,y,x0,x1,q0,q1);else span(t,y,x1,x0,q1,q0);
        }
    }
    void draw(const Item& t){
        if(t.kind==FILL){for(int y=t.top;y<=t.bottom;y++)for(int x=t.left;x<=t.right;x++)nearness[size_t(y&511)*1024+(x&1023)]=BACKDROP;return;}
        if(t.kind==COPY){
            int w=t.right-t.left+1;row.resize(w);
            for(int y=t.top;y<=t.bottom;y++){
                const float* from=&nearness[size_t((t.sourceY+y-t.top)&511)*1024];
                for(int x=0;x<w;x++)row[x]=from[(t.sourceX+x)&1023];
                for(int x=0;x<w;x++)nearness[size_t(y&511)*1024+((t.left+x)&1023)]=row[x];
            }
            return;
        }
        if(t.kind==SPRITE){
            int x0=std::max(t.x[0],t.left),x1=std::min<int>(t.x[1],t.right),y0=std::max(t.y[0],t.top),y1=std::min<int>(t.y[1],t.bottom);
            for(int y=y0;y<=y1&&x0<=x1;y++)std::fill_n(&nearness[size_t(y)*1024+x0],x1-x0+1,t.q[0]);
            return;
        }
        triangle(t,0,1,2);if(t.corners==4)triangle(t,1,2,3);
    }
    static bool overlaps(const Item& t,int x,int y,int w,int h){return t.left<x+w&&t.right>=x&&t.top<y+h&&t.bottom>=y;}
    /** Draw everything waiting that can reach the shown rectangle, and drop what never will. */
    void settle(int x,int y,int w,int h){
        bool copies=std::any_of(items.begin(),items.end(),[&](const Item& t){return t.kind==COPY&&overlaps(t,x,y,w,h);});
        std::vector<Item> now,later;
        for(Item& t:items){if(copies||overlaps(t,x,y,w,h))now.push_back(t);else if(prepared-t.age<16)later.push_back(t);}
        items.swap(later);
        size_t first=now.size(),last=0;
        for(size_t i=0;i<now.size();i++)if(now[i].matched){if(first==now.size())first=i;last=i;}
        float reached=BACKDROP;
        for(size_t i=0;i<now.size();i++){
            Item& t=now[i];
            if(t.kind==POLYGON||t.kind==SPRITE){
                if(t.matched){reached=0;for(int c=0;c<t.corners;c++)reached=std::max(reached,t.q[c]);}
                else{
                    // A see-through sheet over most of the picture is a fade or a tint, not an object.
                    if(t.translucent&&covers(t)>=0.6f)continue;
                    float q=first==now.size()?HUD:i<first?BACKDROP:i<last?reached:HUD;
                    std::fill(t.q,t.q+4,q);
                }
            }
            draw(t);
        }
    }
    static float covers(const Item& t){
        int n=t.kind==SPRITE?2:t.corners;int x0=*std::min_element(t.x,t.x+n),x1=*std::max_element(t.x,t.x+n),y0=*std::min_element(t.y,t.y+n),y1=*std::max_element(t.y,t.y+n);
        float w=std::min<int>(x1,t.right)-std::max<int>(x0,t.left)+1,h=std::min<int>(y1,t.bottom)-std::max<int>(y0,t.top)+1;
        return w<=0||h<=0?0:w*h/(float(t.right-t.left+1)*(t.bottom-t.top+1));
    }
    void add(Item t){if(items.size()>=LIMIT)items.clear();t.age=prepared;items.push_back(t);}
public:
    void reset(){items.clear();std::fill(nearness.begin(),nearness.end(),BACKDROP);focus=0;}
    /** Same layout as gteDepthMatch; `depths` has four entries per primitive. */
    void batch(const int* words,int count,const int* depths,int primitives){
        int at=0;
        for(int n=0;n<primitives&&at<count;n++,depths+=4){
            int length=words[at++];if(length<1||length>12||at+length+7>count)return;
            const int* p=words+at;const int* e=p+length;at+=length+7;
            int op=uint32_t(p[0])>>24;Item t{};
            t.left=e[3]&1023;t.top=(e[3]>>10)&511;t.right=e[4]&1023;t.bottom=(e[4]>>10)&511;t.translucent=op&2;
            if(t.left>t.right||t.top>t.bottom)continue;
            if(op>=0x20&&op<0x40){
                int corners=op&8?4:3,stride=1+((op>>4)&1)+((op>>2)&1),found=0;float sum=0;
                if(1+(corners-1)*stride>=length)continue;
                t.kind=POLYGON;t.corners=corners;
                for(int i=0;i<corners;i++){Vertex v(p[1+i*stride],0,0,e[5]);t.x[i]=v.x;t.y[i]=v.y;if(depths[i]>0){t.q[i]=1.0f/depths[i];sum+=t.q[i];found++;}}
                // One corner on its own is a coincidence; the odd corner a game moved itself takes the average.
                t.matched=found>=corners-1;
                if(t.matched)for(int i=0;i<corners;i++)if(depths[i]<=0)t.q[i]=sum/found;
            }else if(op>=0x60&&op<0x80){
                int size=(op>>3)&3,at2=op&4?3:2;if(size==0&&length<=at2)continue;
                int wh=size==0?p[at2]:0,w=size==0?wh&1023:size==1?1:size==2?8:16,h=size==0?(uint32_t(wh)>>16)&511:size==1?1:size==2?8:16;
                if(w<1||h<1||length<2)continue;
                Vertex v(p[1],0,0,e[5]);t.kind=SPRITE;t.corners=1;t.x[0]=s11(v.x);t.y[0]=s11(v.y);t.x[1]=int16_t(t.x[0]+w-1);t.y[1]=int16_t(t.y[0]+h-1);
                if(size==1&&depths[0]>0){t.matched=true;t.q[0]=1.0f/depths[0];}
            }else continue; // lines are too thin to matter
            add(t);
        }
    }
    void fill(int xy,int wh){Item t{};t.kind=FILL;t.left=xy&0x3f0;t.top=(xy>>16)&511;int w=((wh&1023)+15)&~15,h=(uint32_t(wh)>>16)&511;if(w<1||h<1)return;t.right=int16_t(t.left+w-1);t.bottom=int16_t(t.top+h-1);add(t);}
    void upload(int x,int y,int w,int h){Item t{};t.kind=FILL;t.left=x&1023;t.top=y&511;t.right=int16_t(t.left+w-1);t.bottom=int16_t(t.top+h-1);add(t);}
    void copy(int from,int to,int wh){Item t{};t.kind=COPY;t.sourceX=from&1023;t.sourceY=(uint32_t(from)>>16)&511;t.left=to&1023;t.top=(uint32_t(to)>>16)&511;t.right=int16_t(t.left+((wh-1)&1023));t.bottom=int16_t(t.top+(((uint32_t(wh)>>16)-1)&511));add(t);}
    /**
     * The shift map for the picture about to be shown. `state` is the presenter's display state;
     * strength is the furthest shift between the eyes (fraction of the width), popOut 0..1 how far
     * in front of the screen the nearest parts may come.
     */
    const Map& prepare(const int* state,float strength,float popOut){
        prepared++;
        int status=state[0],divider=status&0x10000?7:((status>>17)&3)==0?10:((status>>17)&3)==1?8:((status>>17)&3)==2?5:4;
        int w=std::clamp((state[4]-state[3])/divider,1,1024),h=std::clamp((state[6]-state[5])*((status&0x480000)==0x480000?2:1),1,512);
        settle(state[1]&1023,state[2]&511,w,h);
        map.width=w;map.height=h;map.serial++;map.shift.assign(size_t(w)*h,0);map.lo=map.hi=map.nearest=map.furthest=0;map.flat=true;
        if((status&0xa00000)||strength<=0)return map;     // blanked, or a 24-bit movie
        samples.clear();
        auto at=[&](int x,int y){return nearness[size_t((state[2]+y)&511)*1024+((state[1]+x)&1023)];};
        for(int y=0;y<h;y+=2)for(int x=0;x<w;x+=2){float q=at(x,y);if(q>0)samples.push_back(q);}
        if(samples.size()*4<size_t(w)*h/50){focus=0;return map;}    // under 2% 3D: a menu or 2D game
        // Put the screen at the near end of the scene, following it slowly so the world does not swim,
        // but jumping on a cut to a very different scene.
        auto nth=samples.begin()+samples.size()*19/20;std::nth_element(samples.begin(),nth,samples.end());
        float target=std::log(*nth);
        if(focus==0||std::abs(target-focus)>1.4f)focus=target;else focus+=(target-focus)*0.06f;
        float screen=std::exp(focus)/(1+popOut),front=strength*(0.25f+popOut);
        map.lo=-front;map.hi=strength;
        std::vector<float> line(w);
        float nearest=map.hi,furthest=map.lo;
        for(int y=0;y<h;y++){
            for(int x=0;x<w;x++){float q=at(x,y);if(q<0){line[x]=0;continue;}float d=strength*(1-q/screen);line[x]=d<0?-front*(1-std::exp(d/front)):d;}
            for(int x=0;x<w;x++){
                // Let the nearer surface win at edges: high-resolution outlines reach past this 1x map.
                float d=line[x];if(x>0)d=std::min(d,line[x-1]);if(x+1<w)d=std::min(d,line[x+1]);
                nearest=std::min(nearest,d);furthest=std::max(furthest,d);
                map.shift[size_t(y)*w+x]=uint8_t(std::lround((d-map.lo)/(map.hi-map.lo)*255));
            }
        }
        float quantum=(map.hi-map.lo)/255;map.nearest=std::max(map.lo,nearest-quantum);map.furthest=std::min(map.hi,furthest+quantum);map.flat=false;
        return map;
    }
};
}
