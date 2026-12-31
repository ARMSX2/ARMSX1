#pragma once
// Original enhanced rasterizer: native VRAM remains authoritative for emulation.
static const char* HD_NATIVE_RESOLVE_SHADER=R"GLSL(#version 310 es
precision highp int;
layout(local_size_x=8,local_size_y=8) in;
layout(std430,binding=0) writeonly buffer Vram {uint ram[];};
layout(r32ui,binding=1) readonly uniform highp uimage2D hdImage;
uniform ivec4 bounds;
uniform uvec2 dirtyRows[32];
uniform int scale;
void main(){ivec2 p=ivec2(gl_GlobalInvocationID.xy)+bounds.xy;if(any(greaterThan(p,bounds.zw)))return;uvec2 row=dirtyRows[p.y>>4];uint mask=p.x<512?row.x:row.y;if((mask&(1u<<uint((p.x>>4)&31)))==0u)return;ram[p.y*1024+p.x]=imageLoad(hdImage,p*scale).r;}
)GLSL";
// Refreshes the HD texture-read copy for the dirty 16x16 tiles a draw is about to sample.
static const char* HD_READ_COPY_SHADER=R"GLSL(#version 310 es
precision highp int;
layout(local_size_x=8,local_size_y=8) in;
layout(r32ui,binding=1) readonly uniform highp uimage2D hdImage;
layout(r32ui,binding=2) writeonly uniform highp uimage2D readImage;
uniform ivec4 bounds;
uniform uvec2 tiles[32];
uniform int scale;
void main(){ivec2 p=ivec2(gl_GlobalInvocationID.xy)+bounds.xy*scale;if(any(greaterThan(p,(bounds.zw+1)*scale-1)))return;ivec2 n=p/scale;uvec2 row=tiles[n.y>>4];uint mask=n.x<512?row.x:row.y;if((mask&(1u<<uint((n.x>>4)&31)))==0u)return;imageStore(readImage,p,imageLoad(hdImage,p));}
)GLSL";
// PGXP corners are described in gpu_primitives.h.
static const char* HD_DRAW_SHADER=R"GLSL(#version 310 es
precision highp int;precision highp float;
layout(local_size_x=8,local_size_y=8) in;
layout(std430,binding=0) readonly buffer Vram {uint ram[];};
layout(r32ui,binding=1) uniform highp uimage2D hdImage;
layout(std430,binding=1) readonly buffer Commands {int q[];};
layout(std430,binding=2) buffer Statistics {uint pixels;};
uniform ivec4 bounds;
uniform int count;
uniform int countPixels;
uniform int serialMode;
uniform int scale;
uniform int replacementTextures;
uint readHd(int at){return imageLoad(hdImage,ivec2(at%(1024*scale),at/(1024*scale))).r;}
void writeHd(int at,uint value){imageStore(hdImage,ivec2(at%(1024*scale),at/(1024*scale)),uvec4(value,0,0,0));}
int e(int at,int n){return q[at+8+n];}
int floorDiv(int a,int b){return a/b-((a%b)<0?1:0);}
int blend(int back,int front,int mode){if(mode==0)return(back>>1)+(front>>1);if(mode==1)return min(31,back+front);if(mode==2)return max(0,back-front);return min(31,back+(front>>2));}
int texturePixel(int at,int u,int v,int clut,ivec2 fraction){int window=e(at,2),mx=(window&31)*8,my=((window>>5)&31)*8;
 u=((u&255)&~mx)|(((window>>10)&31)*8&mx);v=((v&255)&~my)|(((window>>15)&31)*8&my);
 int page=e(at,1),x=(page&15)*64,y=((page>>4)&1)*256+v,depth=(page>>7)&3;
 if(depth>=2){ivec2 p=ivec2((x+u)&1023,y&511);return replacementTextures!=0?int(imageLoad(hdImage,p*scale+(fraction*scale+ivec2(scale-1))/65536).r):int(ram[p.y*1024+p.x]);}
 ivec2 packedAt=ivec2((x+(u>>(depth==0?2:1)))&1023,y&511);
 int packed=replacementTextures!=0?int(imageLoad(hdImage,packedAt*scale).r):int(ram[packedAt.y*1024+packedAt.x]);
 int index=depth==0?(packed>>((u&3)*4))&15:(packed>>((u&1)*8))&255;
 ivec2 clutAt=ivec2(((clut&63)*16+index)&1023,(clut>>6)&511);
 return replacementTextures!=0?int(imageLoad(hdImage,clutAt*scale).r):int(ram[clutAt.y*1024+clutAt.x]);
}
vec3 texelColor(int texel){return vec3(texel&31,(texel>>5)&31,(texel>>10)&31);}
// Texture filtering, for a paletted texture on a 3D surface: `nearest` and its three neighbours towards the sample,
// never outside the triangle's own texture range. The nearest texel alone says whether the pixel is drawn and
// blended, and transparent neighbours are left out, so cut-out edges stay clean.
// Mode 1 is bilinear. Mode 2 joins the diagonal pair that is more alike and keeps to the closest texels.
vec3 smoothTexture(int at,ivec2 uv,vec2 part,int clut,int nearest,int mode){ivec4 range=ivec4(q[at+49],q[at+50],q[at+51],q[at+52]);
 vec2 p=part-0.5,w=abs(p);ivec2 other=clamp(uv+ivec2(p.x<0.0?-1:1,p.y<0.0?-1:1),range.xz,range.yw);
 int across=texturePixel(at,other.x,uv.y,clut,ivec2(0)),along=texturePixel(at,uv.x,other.y,clut,ivec2(0)),far=texturePixel(at,other.x,other.y,clut,ivec2(0));
 vec3 a=texelColor(nearest),b=texelColor(across),c=texelColor(along),d=texelColor(far);vec4 weight;
 if(mode==1)weight=vec4((1.0-w.x)*(1.0-w.y),w.x*(1.0-w.y),(1.0-w.x)*w.y,w.x*w.y);
 else{vec3 one=abs(a-d),two=abs(b-c);
  if(one.r+one.g+one.b<two.r+two.g+two.b)weight=vec4(1.0-max(w.x,w.y),max(w.x-w.y,0.0),max(w.y-w.x,0.0),min(w.x,w.y));else weight=vec4(1.0-w.x-w.y,w.x,w.y,0.0);
  weight*=weight*weight;}
 if(across==0)weight.y=0.0;if(along==0)weight.z=0.0;if(far==0)weight.w=0.0;float total=weight.x+weight.y+weight.z+weight.w;
 return total>0.0?(a*weight.x+b*weight.y+c*weight.z+d*weight.w)/total:a;}
int cornerX(int at,int i){return q[at+43+i*2]*64+((q[at+53+i]<<24)>>24);}
int cornerY(int at,int i){return q[at+44+i*2]*64+((q[at+53+i]<<16)>>24);}
ivec2 cornerUv(int at,int i){int uv=i==0?q[at+56]:i==1?q[at+56]>>16:q[at+57];return ivec2(uv&255,(uv>>8)&255);}
vec3 cornerColor(int at,int i){int c=(q[at+1]&16)!=0?q[at+61+i]:(q[at+28]>>16)|((q[at+29]>>16)<<8)|((q[at+30]>>16)<<16);return vec3(c&255,(c>>8)&255,(c>>16)&255);}
float cornerDepth(int at,int i){return(q[at+57]&131072)!=0?float((q[at+53+i]>>16)&65535):1.0;}
void drawAt(int x,int y,uint liveMask){
 while(liveMask!=0u){int n=findLSB(liveMask);liveMask&=liveMask-1u;int at=n*64;if(x<q[at+4]*scale||y<q[at+5]*scale||x>=(q[at+6]+1)*scale||y>=(q[at+7]+1)*scale)continue;
  int dx=x/scale-q[at+4],dy=y/scale-q[at+5],sx=x%scale,sy=y%scale,type=q[at],op=q[at+1];bool exact=(q[at+57]&65536)!=0;vec3 weight=vec3(0);ivec3 color;ivec2 uv=ivec2(0),fraction=ivec2(0);
  if(exact){ivec2 l=ivec2(x,y)-ivec2(q[at+4],q[at+5])*scale;bool inside=true;for(int edge=0;edge<3;edge++){int from=(edge+1)%3,to=(edge+2)%3;
    int w=q[at+58+edge]+(cornerX(at,to)-cornerX(at,from))*l.y-(cornerY(at,to)-cornerY(at,from))*l.x;if(w<0||(w==0&&(q[at+57]&(262144<<edge))==0))inside=false;weight[edge]=float(max(w,0));}if(!inside)continue;}
  else if(type==0){bool inside=true;for(int edge=0;edge<3;edge++){int p=at+16+edge*4;int w=(q[p]+q[p+1]*dx+q[p+2]*dy)*scale+q[p+1]*sx+q[p+2]*sy;if(w<0||(w==0&&q[p+3]==0))inside=false;}if(!inside)continue;}
  if(exact){float total=0.0,near=0.0;vec3 rgb=vec3(0);vec2 st=vec2(0);
   // Colour runs evenly across the screen, as on the console; texture evenly across the surface.
   for(int i=0;i<3;i++){total+=weight[i];rgb+=weight[i]*cornerColor(at,i);float n=weight[i]/cornerDepth(at,i);near+=n;st+=n*vec2(cornerUv(at,i));}
   const float bias=0.5+1.0/1024.0;color=ivec3(total>0.0?rgb/total+bias:cornerColor(at,0));
   vec2 t=clamp((near>0.0?st/near:vec2(cornerUv(at,0)))+bias,vec2(q[at+49],q[at+51]),vec2(q[at+50],q[at+52])+0.999),whole=floor(t);uv=ivec2(whole);fraction=ivec2((t-whole)*65535.0);}
  else if(type<2){int values[5];for(int i=0;i<5;i++){int fixedValue=int(uint(q[at+28+i])+uint(q[at+33+i])*uint(dx)+uint(q[at+38+i])*uint(dy)+uint((q[at+33+i]/scale)*sx+(q[at+33+i]%scale)*sx/scale+(q[at+38+i]/scale)*sy+(q[at+38+i]%scale)*sy/scale));values[i]=fixedValue>>16;if(i>=3)fraction[i-3]=fixedValue&65535;}color=ivec3(values[0],values[1],values[2]);uv=ivec2(values[3],values[4]);
   // Keep reads inside the triangle's UV range, as HD_RASTER_FRAGMENT does (rectangles get an unbounded range).
   ivec2 low=ivec2(q[at+49],q[at+51]),high=ivec2(q[at+50],q[at+52]);for(int k=0;k<2;k++){if(uv[k]<low[k]){uv[k]=low[k];fraction[k]=0;}else if(uv[k]>high[k]){uv[k]=high[k];fraction[k]=65535;}}}
  else{int ax=q[at+16],ay=q[at+17],lx=q[at+18],ly=q[at+19],steps=q[at+20];int i=abs(lx)>=abs(ly)?(x/scale-ax)*(lx<0?-1:1):(y/scale-ay)*(ly<0?-1:1);if(i<0||i>steps)continue;
   int px=steps==0?ax:ax+floorDiv(lx*i+steps/2,steps),py=steps==0?ay:ay+floorDiv(ly*i+steps/2,steps);if(px!=x/scale||py!=y/scale)continue;
   for(int k=0;k<3;k++)color[k]=q[at+28+k]+(steps==0?0:q[at+33+k]*i/steps);
  }
  int address=y*(1024*scale)+x,back=int(readHd(address));if((e(at,6)&2)!=0&&(back&32768)!=0)continue;
  bool textured=(op&4)!=0,semi=(op&2)!=0;int mask=0;
  if(textured){int texel=texturePixel(at,uv.x,uv.y,q[at+2],fraction);if(texel==0)continue;mask=texel&32768;semi=semi&&mask!=0;int smoothing=(q[at+57]>>21)&3;
   if(smoothing!=0)color=ivec3(smoothTexture(at,uv,vec2(fraction)/65536.0,q[at+2],texel,smoothing)*((op&1)!=0?vec3(8.0):vec3(color)/16.0)+1.0/256.0);
   else{ivec3 tex=ivec3(texel&31,(texel>>5)&31,(texel>>10)&31);color=(op&1)!=0?tex*8:(tex*color)>>4;}}
  const int dither[16]=int[16](-4,0,-3,1,2,-2,3,-1,-3,1,-4,0,3,-1,2,-2);int delta=q[at+3]!=0?dither[((y/scale)&3)*4+((x/scale)&3)]:0;color=clamp((color+delta)>>3,ivec3(0),ivec3(31));
  if(semi){int mode=(e(at,1)>>5)&3;for(int k=0;k<3;k++)color[k]=blend((back>>(k*5))&31,color[k],mode);}
  writeHd(address,uint(color.r|(color.g<<5)|(color.b<<10)|mask|((e(at,6)&1)<<15)));if(countPixels!=0)atomicAdd(pixels,1u);
 }
}
shared uint tileMask;
void main(){
 if(serialMode!=0){if(any(notEqual(gl_GlobalInvocationID,uvec3(0))))return;uint liveMask=count==32?0xffffffffu:(1u<<uint(count))-1u;for(int y=bounds.y;y<=bounds.w;y++)for(int x=bounds.x;x<=bounds.z;x++)drawAt(x,y,liveMask);return;}
 if(gl_LocalInvocationIndex==0u){ivec2 lo=ivec2(gl_WorkGroupID.xy)*8+bounds.xy,hi=lo+ivec2(7);uint liveMask=0u;for(int n=0;n<count;n++){int at=n*64;if(q[at+4]*scale<=hi.x&&(q[at+6]+1)*scale>lo.x&&q[at+5]*scale<=hi.y&&(q[at+7]+1)*scale>lo.y)liveMask|=1u<<uint(n);}tileMask=liveMask;}
 barrier();ivec2 xy=ivec2(gl_GlobalInvocationID.xy)+bounds.xy;if(any(greaterThan(xy,bounds.zw)))return;drawAt(xy.x,xy.y,tileMask);
})GLSL";
static const char* HD_TRANSFER_SHADER=R"GLSL(#version 310 es
precision highp int;
layout(local_size_x=8,local_size_y=8) in;
layout(std430,binding=0) readonly buffer NativeVram {uint ram[];};
layout(std430,binding=1) readonly buffer Data {uint words[];};
layout(r32ui,binding=1) uniform highp uimage2D hdImage;
uniform ivec4 shape;
uniform ivec4 data;
uniform int operation;
uniform int scale;
uint readHd(int at){return imageLoad(hdImage,ivec2(at%(1024*scale),at/(1024*scale))).r;}
void writeHd(int at,uint value){imageStore(hdImage,ivec2(at%(1024*scale),at/(1024*scale)),uvec4(value,0,0,0));}
int address(int x,int y){return ((y%(512*scale)+512*scale)%(512*scale))*(1024*scale)+(x%(1024*scale)+1024*scale)%(1024*scale);}
void copyPixel(int x,int y){int dst=address(shape.x*scale+x,shape.y*scale+y);if((data.z&2)!=0&&(readHd(dst)&32768u)!=0u)return;writeHd(dst,readHd(address(data.x*scale+x,data.y*scale+y))|uint((data.z&1)<<15));}
void main(){
 if(operation==3){if(gl_GlobalInvocationID.y!=0u)return;int i=int(gl_GlobalInvocationID.x);if(data.y==shape.y){if(i>=shape.w*scale)return;for(int x=0;x<shape.z*scale;x++)copyPixel(x,i);}else if(data.x==shape.x){if(i>=shape.z*scale)return;for(int y=0;y<shape.w*scale;y++)copyPixel(i,y);}return;}
 int x=int(gl_GlobalInvocationID.x),y=int(gl_GlobalInvocationID.y);if(x>=shape.z*scale||y>=shape.w*scale)return;
 int dst=address(shape.x*scale+x,shape.y*scale+y);uint value;int mask=0;
 if(operation==0)value=uint(data.x);
 else if(operation==1){int i=(y/scale)*shape.z+x/scale;if(i>=data.w)return;int index=data.z+i;dst=address(((shape.x+index%shape.z)&1023)*scale+x%scale,((shape.y+index/shape.z)&511)*scale+y%scale);value=(words[i/2]>>uint((i&1)*16))&65535u;mask=data.y;}
 else if(operation==4){int nx=(shape.x+x/scale)&1023,ny=(shape.y+y/scale)&511;value=ram[ny*1024+nx];}
 else{value=readHd(address(data.x*scale+x,data.y*scale+y));mask=data.z;}
 if((mask&2)!=0&&(readHd(dst)&32768u)!=0u)return;writeHd(dst,value|uint((mask&1)<<15));
})GLSL";
static const char* HD_SCANOUT_SHADER=R"GLSL(#version 310 es
precision highp int;precision highp float;
layout(local_size_x=8,local_size_y=8) in;
layout(std430,binding=0) readonly buffer NativeVram {uint ram[];};
layout(r32ui,binding=1) readonly uniform highp uimage2D hdImage;
layout(rgba8,binding=0) writeonly uniform highp image2D frameImage;
uniform ivec4 display;
// Downsampling (downsample.h): x 0 off, 1 box, 2 adaptive; y the resolution to average down to.
uniform ivec4 data;
uniform int status;
uniform int scale;
uint readByte(int row,int x){return(ram[row+((x>>1)&1023)]>>uint((x&1)*8))&255u;}
ivec3 pixelAt(ivec2 p){
 if((status&0x200000)==0){uint v=imageLoad(hdImage,ivec2((display.x*scale+p.x)%(1024*scale),(display.y*scale+p.y)%(512*scale))).r;ivec3 c=ivec3(int(v)&31,int(v>>5)&31,int(v>>10)&31);return(c<<3)|(c>>2);}
 int row=((display.y+p.y/scale)&511)*1024,x=display.x*2+(p.x/scale)*3;return ivec3(readByte(row,x),readByte(row,x+1),readByte(row,x+2));}
// Every drawn pixel under this output pixel, weighted by how much of it is covered (5x to 3x has part pixels).
vec3 box(ivec2 p){int to=data.y;ivec2 from=p*scale,end=from+scale;ivec3 sum=ivec3(0);
 for(int y=from.y/to;y*to<end.y;y++)for(int x=from.x/to;x*to<end.x;x++){ivec2 q=ivec2(x,y),cover=min((q+1)*to,end)-max(q*to,from);sum+=pixelAt(q)*(cover.x*cover.y);}
 return vec3(sum)/(255.0*float(scale*scale));}
// 2D art covers whole console pixels with one colour each and stays as it is. A console pixel holding
// several colours has a polygon edge or a busy texture in it, and is smoothed over its surroundings.
vec3 adaptive(ivec2 p){ivec3 own=pixelAt(p);ivec2 cell=p/scale*scale;int far=scale-1;
 if(pixelAt(cell)==own&&pixelAt(cell+far)==own&&pixelAt(cell+ivec2(far,0))==own&&pixelAt(cell+ivec2(0,far))==own&&pixelAt(cell+scale/2)==own)return vec3(own)/255.0;
 int reach=(scale+data.y-1)/data.y,step=reach>3?2:1,total=0;ivec3 sum=ivec3(0);
 for(int y=1-reach;y<reach;y+=step)for(int x=1-reach;x<reach;x+=step){int weight=(reach-abs(x))*(reach-abs(y));sum+=pixelAt(clamp(p+ivec2(x,y),ivec2(0),display.zw-1))*weight;total+=weight;}
 return vec3(sum)/(255.0*float(total));}
void main(){ivec2 p=ivec2(gl_GlobalInvocationID.xy);if(p.x>=display.z||p.y>=display.w)return;vec3 rgb=vec3(0);
 if((status&0x800000)==0)rgb=data.x==1?box(p):data.x==2?adaptive(p):vec3(pixelAt(p))/255.0;
 imageStore(frameImage,p,vec4(rgb,1));
})GLSL";

static const char* HD_RASTER_VERTEX=R"GLSL(#version 310 es
precision highp int;precision highp float;
layout(std430,binding=1) readonly buffer Commands {int q[];};
// Per-primitive constants for the fragment shader. Reading them here, six times per primitive, replaces
// ~30 storage-buffer loads per pixel, which mid-range Adreno GPUs pay for heavily at 3x and above.
flat out ivec4 pInfo,pBounds,pStart,pGx,pEnv,pUvRange;flat out ivec4 pEdge[3];
// Colour and texture coordinates of triangles and rectangles are affine in screen position, so the GPU's
// interpolators produce them per pixel for free instead of ~75 integer operations per pixel.
out highp vec3 vColor;out highp vec3 vUv;
uniform int scale;
int cornerX(int at,int i){return q[at+43+i*2]*64+((q[at+53+i]<<24)>>24);}
int cornerY(int at,int i){return q[at+44+i*2]*64+((q[at+53+i]<<16)>>24);}
ivec2 cornerUv(int at,int i){int uv=i==0?q[at+56]:i==1?q[at+56]>>16:q[at+57];return ivec2(uv&255,(uv>>8)&255);}
vec3 cornerColor(int at,int i){int c=(q[at+1]&16)!=0?q[at+61+i]:(q[at+28]>>16)|((q[at+29]>>16)<<8)|((q[at+30]>>16)<<16);return vec3(c&255,(c>>8)&255,(c>>16)&255);}
float cornerDepth(int at,int i){return(q[at+57]&131072)!=0?float((q[at+53+i]>>16)&65535):1.0;}
void main(){int at=gl_InstanceID*64;bool exact=(q[at+57]&65536)!=0;
 pInfo=ivec4(q[at],q[at+1],q[at+2],(q[at+3]!=0?1:0)|(((q[at+57]>>21)&3)<<1));pBounds=ivec4(q[at+4],q[at+5],q[at+6],q[at+7]);for(int i=0;i<3;i++)pEdge[i]=ivec4(q[at+16+i*4],q[at+17+i*4],q[at+18+i*4],q[at+19+i*4]);
 pStart=ivec4(q[at+28],q[at+29],q[at+30],q[at+31]);pGx=ivec4(q[at+33],q[at+34],q[at+35],q[at+36]);pEnv=ivec4(q[at+10],q[at+14],q[at+9],exact?1:0);
 if(exact)for(int i=0;i<3;i++){int from=(i+1)%3,to=(i+2)%3;pEdge[i]=ivec4(q[at+58+i],cornerY(at,from)-cornerY(at,to),cornerX(at,to)-cornerX(at,from),q[at+57]&(262144<<i));}
 pUvRange=ivec4(q[at+49],q[at+50],q[at+51],q[at+52]);
 const ivec2 corners[6]=ivec2[6](ivec2(0,0),ivec2(1,0),ivec2(0,1),ivec2(0,1),ivec2(1,0),ivec2(1,1));ivec2 c=corners[gl_VertexID];vec2 p=vec2(c.x==0?q[at+4]*scale:(q[at+6]+1)*scale,c.y==0?q[at+5]*scale:(q[at+7]+1)*scale);if(q[at]==0){int vertex=gl_VertexID<3?gl_VertexID:0;vec2 a=vec2(q[at+43],q[at+44]),b=vec2(q[at+45],q[at+46]),d=vec2(q[at+47],q[at+48]);if(exact){a=vec2(cornerX(at,0),cornerY(at,0))/64.0;b=vec2(cornerX(at,1),cornerY(at,1))/64.0;d=vec2(cornerX(at,2),cornerY(at,2))/64.0;}vec2 ab=b-a,ad=d-a,bd=d-b;float area=ab.x*ad.y-ab.y*ad.x,longest=max(dot(ab,ab),max(dot(ad,ad),dot(bd,bd)));
 // Very thin triangles retain their bounding quad to avoid precision loss in mitres.
 if(area*area>=longest*longest*0.0004){vec2 v=vertex==0?a:vertex==1?b:d,previous=vertex==0?d:vertex==1?a:b,next=vertex==0?b:vertex==1?d:a;
 // Rasterize the triangle conservatively, then retain the exact integer edge tests.
 // The half-pixel shift aligns GLES sample centres with PS1 integer sample positions.
 vec2 before=normalize(v-previous),after=normalize(next-v),n1=vec2(before.y,-before.x),n2=vec2(after.y,-after.x),outward=n1+n2;
 p=v*float(scale)+vec2(0.5)+outward*(0.5/dot(outward,n1));}}
 // Values are PS1 16.16 fixed point at native offsets from the bounds origin; pixel (x,y) samples at x/scale.
 vec2 o=(p-vec2(0.5))/float(scale)-vec2(q[at+4],q[at+5]);float v[5];for(int i=0;i<5;i++)v[i]=(float(q[at+28+i])+float(q[at+33+i])*o.x+float(q[at+38+i])*o.y)*(1.0/65536.0);
 vColor=vec3(v[0],v[1],v[2]);vUv=vec3(v[3],v[4],1.0);
 // Exact corners: colour runs evenly across the screen, as on the console. Texture runs evenly across the
 // surface, so it is interpolated divided by distance (vUv.z = nearest distance / distance).
 if(exact){vec2 a=vec2(cornerX(at,0),cornerY(at,0)),ab=vec2(cornerX(at,1),cornerY(at,1))-a,ad=vec2(cornerX(at,2),cornerY(at,2))-a,r=(p-vec2(0.5))*(64.0/float(scale))-a;
  float area=ab.x*ad.y-ab.y*ad.x,wb=(r.x*ad.y-r.y*ad.x)/area,wd=(ab.x*r.y-ab.y*r.x)/area;vec3 depth=vec3(cornerDepth(at,0),cornerDepth(at,1),cornerDepth(at,2)),n=min(depth.x,min(depth.y,depth.z))/depth;
  vec3 c0=cornerColor(at,0),t0=vec3(vec2(cornerUv(at,0)),1.0)*n.x;
  vColor=c0+(cornerColor(at,1)-c0)*wb+(cornerColor(at,2)-c0)*wd+0.5;vUv=t0+(vec3(vec2(cornerUv(at,1)),1.0)*n.y-t0)*wb+(vec3(vec2(cornerUv(at,2)),1.0)*n.z-t0)*wd;}
 gl_Position=vec4(p/vec2(1024*scale,512*scale)*2.0-1.0,0,1);}
)GLSL";
static const char* HD_PRESENT_VERTEX=R"GLSL(#version 310 es
precision highp float;
out highp vec2 uv;
uniform int flip;
void main(){vec2 p=vec2((gl_VertexID<<1)&2,gl_VertexID&2);gl_Position=vec4(p*2.0-1.0,0,1);uv=vec2(p.x,flip!=0?1.0-p.y:p.y);}
)GLSL";
static const char* HD_PRESENT_FRAGMENT=R"GLSL(#version 310 es
precision highp int;precision highp float;
layout(std430,binding=0) readonly buffer NativeVram {uint ram[];};
uniform highp usampler2D enhanced;
uniform ivec4 display;
uniform int status;
uniform int smoothImage;
uniform int scale;
in highp vec2 uv;
out vec4 color;
uint readByte(int row,int x){return(ram[row+((x>>1)&1023)]>>uint((x&1)*8))&255u;}
vec3 samplePixel(ivec2 p){p=clamp(p,ivec2(0),display.zw-ivec2(1));if((status&0x200000)!=0){int row=((display.y+p.y/scale)&511)*1024,x=display.x*2+(p.x/scale)*3;return vec3(readByte(row,x),readByte(row,x+1),readByte(row,x+2))/255.0;}
 ivec2 at=(display.xy*scale+p)%ivec2(1024*scale,512*scale);uint v=texelFetch(enhanced,at,0).r;uvec3 c=uvec3(v&31u,(v>>5)&31u,(v>>10)&31u);return vec3((c<<3)|(c>>2))/255.0;}
void main(){if((status&0x800000)!=0){color=vec4(0,0,0,1);return;}vec2 p=clamp(uv*vec2(display.zw),vec2(0.5),vec2(display.zw)-vec2(0.5));vec3 rgb;
 if(smoothImage==0)rgb=samplePixel(ivec2(p));else{p-=vec2(0.5);ivec2 a=ivec2(floor(p));vec2 t=fract(p);rgb=mix(mix(samplePixel(a),samplePixel(a+ivec2(1,0)),t.x),mix(samplePixel(a+ivec2(0,1)),samplePixel(a+ivec2(1,1)),t.x),t.y);}color=vec4(rgb,1);}
)GLSL";
static const char* HD_RASTER_FRAGMENT=R"GLSL(#version 310 es
#extension GL_EXT_shader_framebuffer_fetch : require
precision highp int;precision highp float;
// Textures come from a copy of the HD image, as on DuckStation: what the game drew keeps its detail when
// sampled, and no 1x resolve is needed first. Paletted texels and CLUT entries use each texel's top-left
// sample, which is what the 1x resolve stored.
uniform highp usampler2D hdRead;
layout(location=0) inout highp uvec4 destination;
// type, op, clut, dither and texture filter | bounds | edges (lines: start, delta, steps) | line colour start and step | window, mask, page, PGXP.
flat in ivec4 pInfo,pBounds,pStart,pGx,pEnv,pUvRange;flat in ivec4 pEdge[3];
in highp vec3 vColor;in highp vec3 vUv;
uniform int scale;
int floorDiv(int a,int b){return a/b-((a%b)<0?1:0);}
int blend(int back,int front,int mode){if(mode==0)return(back>>1)+(front>>1);if(mode==1)return min(31,back+front);if(mode==2)return max(0,back-front);return min(31,back+(front>>2));}
int fetch(int x,int y,int sx,int sy){return int(texelFetch(hdRead,ivec2((x&1023)*scale+sx,(y&511)*scale+sy),0).r);}
int texturePixel(int u,int v,int clut,int su,int sv){int window=pEnv.x,mx=(window&31)*8,my=((window>>5)&31)*8;
 u=((u&255)&~mx)|(((window>>10)&31)*8&mx);v=((v&255)&~my)|(((window>>15)&31)*8&my);
 int page=pEnv.z,x=(page&15)*64,y=((page>>4)&1)*256+v,depth=(page>>7)&3;
 if(depth>=2)return fetch(x+u,y,su,sv);
 int packed=fetch(x+(u>>(depth==0?2:1)),y,0,0);
 int index=depth==0?(packed>>((u&3)*4))&15:(packed>>((u&1)*8))&255;
 return fetch((clut&63)*16+index,(clut>>6)&511,0,0);
}
vec3 texelColor(int texel){return vec3(texel&31,(texel>>5)&31,(texel>>10)&31);}
// Texture filtering, for a paletted texture on a 3D surface: `nearest` and its three neighbours towards the sample,
// never outside the triangle's own texture range. The nearest texel alone says whether the pixel is drawn and
// blended, and transparent neighbours are left out, so cut-out edges stay clean.
// Mode 1 is bilinear. Mode 2 joins the diagonal pair that is more alike and keeps to the closest texels.
vec3 smoothTexture(ivec2 uv,vec2 part,int clut,int nearest,int mode){ivec4 range=pUvRange;
 vec2 p=part-0.5,w=abs(p);ivec2 other=clamp(uv+ivec2(p.x<0.0?-1:1,p.y<0.0?-1:1),range.xz,range.yw);
 int across=texturePixel(other.x,uv.y,clut,0,0),along=texturePixel(uv.x,other.y,clut,0,0),far=texturePixel(other.x,other.y,clut,0,0);
 vec3 a=texelColor(nearest),b=texelColor(across),c=texelColor(along),d=texelColor(far);vec4 weight;
 if(mode==1)weight=vec4((1.0-w.x)*(1.0-w.y),w.x*(1.0-w.y),(1.0-w.x)*w.y,w.x*w.y);
 else{vec3 one=abs(a-d),two=abs(b-c);
  if(one.r+one.g+one.b<two.r+two.g+two.b)weight=vec4(1.0-max(w.x,w.y),max(w.x-w.y,0.0),max(w.y-w.x,0.0),min(w.x,w.y));else weight=vec4(1.0-w.x-w.y,w.x,w.y,0.0);
  weight*=weight*weight;}
 if(across==0)weight.y=0.0;if(along==0)weight.z=0.0;if(far==0)weight.w=0.0;float total=weight.x+weight.y+weight.z+weight.w;
 return total>0.0?(a*weight.x+b*weight.y+c*weight.z+d*weight.w)/total:a;}
void drawAt(int x,int y){
 {if(x<pBounds.x*scale||y<pBounds.y*scale||x>=(pBounds.z+1)*scale||y>=(pBounds.w+1)*scale)discard;
  int type=pInfo.x,op=pInfo.y;ivec3 color;ivec2 uv=ivec2(0),sub=ivec2(0);vec2 part=vec2(0);
  // Exact PS1 edge functions, rewritten as c*scale + a*localX + b*localY (the same integers, fewer multiplies).
  // PGXP edges arrive already scaled.
  if(type==0){ivec2 l=ivec2(x,y)-pBounds.xy*scale;bool inside=true;for(int edge=0;edge<3;edge++){ivec4 c=pEdge[edge];int w=c.x*(pEnv.w!=0?1:scale)+c.y*l.x+c.z*l.y;if(w<0||(w==0&&c.w==0))inside=false;}if(!inside)discard;}
  if(type<2){
   // A small bias keeps exact integer values (flat colours, 1:1 sprites) from rounding down through float error.
   const float bias=1.0/1024.0;color=ivec3(floor(vColor+bias));vec2 t=(pEnv.w!=0?vUv.xy/vUv.z+0.5:vUv.xy)+bias;
   // Like DuckStation, keep texture reads inside the triangle's own UV range. Slivers too thin to cover a
   // 1x pixel still cover HD pixels, and their ill-conditioned gradients sampled texels from outside the
   // sprite, drawing stray lines (Hercules' menu and sprite edges). Rectangles get an unbounded range.
   t=clamp(t,vec2(pUvRange.xz),vec2(pUvRange.yw)+0.999);vec2 whole=floor(t);uv=ivec2(whole);part=t-whole;
   // The fraction of u/v picks the HD sample within the texel.
   sub=min(ivec2(scale-1),ivec2((t-whole)*float(scale)+0.5));}
  else{int ax=pEdge[0].x,ay=pEdge[0].y,lx=pEdge[0].z,ly=pEdge[0].w,steps=pEdge[1].x;int i=abs(lx)>=abs(ly)?(x/scale-ax)*(lx<0?-1:1):(y/scale-ay)*(ly<0?-1:1);if(i<0||i>steps)discard;
   int px=steps==0?ax:ax+floorDiv(lx*i+steps/2,steps),py=steps==0?ay:ay+floorDiv(ly*i+steps/2,steps);if(px!=x/scale||py!=y/scale)discard;
   for(int k=0;k<3;k++)color[k]=pStart[k]+(steps==0?0:pGx[k]*i/steps);
  }
  int back=int(destination.r);if((pEnv.y&2)!=0&&(back&32768)!=0)discard;
  bool textured=(op&4)!=0,semi=(op&2)!=0;int mask=0;
  if(textured){int texel=texturePixel(uv.x,uv.y,pInfo.z,sub.x,sub.y);if(texel==0)discard;mask=texel&32768;semi=semi&&mask!=0;int smoothing=pInfo.w>>1;
   if(smoothing!=0)color=ivec3(smoothTexture(uv,part,pInfo.z,texel,smoothing)*((op&1)!=0?vec3(8.0):vec3(color)/16.0)+1.0/256.0);
   else{ivec3 tex=ivec3(texel&31,(texel>>5)&31,(texel>>10)&31);color=(op&1)!=0?tex*8:(tex*color)>>4;}}
  const int dither[16]=int[16](-4,0,-3,1,2,-2,3,-1,-3,1,-4,0,3,-1,2,-2);int delta=(pInfo.w&1)!=0?dither[((y/scale)&3)*4+((x/scale)&3)]:0;color=clamp((color+delta)>>3,ivec3(0),ivec3(31));
  if(semi){int mode=(pEnv.z>>5)&3;for(int k=0;k<3;k++)color[k]=blend((back>>(k*5))&31,color[k],mode);}
  destination=uvec4(uint(color.r|(color.g<<5)|(color.b<<10)|mask|((pEnv.y&1)<<15)),0,0,0);
 }
}

void main(){drawAt(int(gl_FragCoord.x),int(gl_FragCoord.y));}
)GLSL";
