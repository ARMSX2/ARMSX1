#include "display_layout.h"
#include "output_options.h"
#include "native_timing.h"
// Original OpenGL ES compute backend for PSX Lab's integer raster rules.
#include "raster_core.h"
#include "gpu_shaders.h"
#include "hd_gpu_shaders.h"
#include <EGL/egl.h>
#include <EGL/eglext.h>
#include <GLES3/gl31.h>
#include "frame_generation_gl.h"
#include "frame_generation_log.h"
#include <android/native_window_jni.h>
#include <array>
#include <tuple>
#include <string>
#include <stdexcept>
#include <mutex>
#include <cstring>
#include <atomic>
#include "shared_output.h"
#include "gpu_stage_timer.h"
#include "gpu_primitives.h"
#include "downsample.h"
#include "gpu_command_upload.h"
#include <deque>
extern bool psxVulkanSharedSupported(jlong);
extern bool psxVulkanSharedAsyncSupported(jlong);
extern bool psxVulkanPresentShared(JNIEnv*,jlong,jobject,AHardwareBuffer*,int,int,bool,int);
extern bool psxVulkanPresentRgba(JNIEnv*,jlong,jobject,const uint32_t*,int,int,bool);

bool psxVulkanNeedsPresent(jlong handle);
void psxVulkanNativeDimensions(jlong handle,int w,int h);
namespace {
std::mutex eglMutex;EGLDisplay sharedDisplay=EGL_NO_DISPLAY;int displayUsers=0;
EGLDisplay acquireDisplay(){std::lock_guard<std::mutex> lock(eglMutex);if(displayUsers==0){sharedDisplay=eglGetDisplay(EGL_DEFAULT_DISPLAY);if(sharedDisplay==EGL_NO_DISPLAY||!eglInitialize(sharedDisplay,nullptr,nullptr))throw std::runtime_error("EGL display initialization failed");}displayUsers++;return sharedDisplay;}
void releaseDisplay(){std::lock_guard<std::mutex> lock(eglMutex);if(--displayUsers==0){eglTerminate(sharedDisplay);sharedDisplay=EGL_NO_DISPLAY;}}
GLuint shader(GLenum type,const char* source){GLuint s=glCreateShader(type);glShaderSource(s,1,&source,nullptr);glCompileShader(s);GLint ok;glGetShaderiv(s,GL_COMPILE_STATUS,&ok);if(!ok){char text[4096]{};glGetShaderInfoLog(s,sizeof(text),nullptr,text);glDeleteShader(s);throw std::runtime_error(std::string("GPU shader: ")+text);}return s;}
GLuint program(const char* compute,const char* vertex=nullptr,const char* fragment=nullptr){
    GLuint p=glCreateProgram(),a=0,b=0;
    try{
        a=shader(compute?GL_COMPUTE_SHADER:GL_VERTEX_SHADER,compute?compute:vertex);glAttachShader(p,a);
        if(!compute){b=shader(GL_FRAGMENT_SHADER,fragment);glAttachShader(p,b);}
        glLinkProgram(p);glDeleteShader(a);a=0;if(b){glDeleteShader(b);b=0;}
        GLint ok=0;glGetProgramiv(p,GL_LINK_STATUS,&ok);
        if(!ok){char text[4096]{};glGetProgramInfoLog(p,sizeof(text),nullptr,text);throw std::runtime_error(std::string("GPU program: ")+text);}
        return p;
    }catch(...){if(a)glDeleteShader(a);if(b)glDeleteShader(b);glDeleteProgram(p);throw;}
}
std::string scaledShader(const char* source,int scale){std::string text(source),uniform="uniform int scale;";size_t at=text.find(uniform);if(at==std::string::npos)throw std::runtime_error("HD scale declaration missing");text.replace(at,uniform.size(),"const int scale="+std::to_string(scale)+";");return text;}
void glCheck(){GLenum error=glGetError();if(error!=GL_NO_ERROR)throw std::runtime_error("OpenGL ES error "+std::to_string(error));}
class HardwareGpu:private GpuPrimitiveBuilder {
    NativeTiming timing;
public:
    GpuStageTimer gpuTimer;
    std::atomic<i64> nativeDrawCalls{0},hdDrawCalls{0};
    // Why each HD draw batch ended: a texture read of freshly drawn VRAM, a VRAM transfer, a full batch, or anything else (display, readback).
    enum HdBreak {BREAK_TEXTURE,BREAK_TRANSFER,BREAK_FULL,BREAK_OTHER};std::array<std::atomic<i64>,4> hdBreaks{};
    static constexpr size_t HD_BATCH=2048;
    std::string description; // GPU, driver and HD drawing path, for reports
    // Presented frames whose GPU work may still be running; capped so a slow GPU cannot queue
    // seconds of drawing behind each present (the backlog showed as 250 ms presents on a Moto G75).
    static constexpr size_t FRAMES_IN_FLIGHT=2;
    std::deque<GLsync> inFlight;std::atomic<int64_t> limitWaitNanos{0},limitWaits{0};
private:
    // Uniform locations belong to a linked program and remain valid for its lifetime.
    struct Uniforms { GLint dirtyRows=-1,bounds=-1,count=-1,countPixels=-1,data=-1,dimensions=-1,display=-1,enhanced=-1,flip=-1,frameTexture=-1,operation=-1,serialMode=-1,shape=-1,smoothImage=-1,status=-1,replacementTextures=-1,snapshot=-1; };
    Uniforms transferProgramUniforms,hdNativeResolveProgramUniforms,hdTransferProgramUniforms,hdDrawProgramUniforms,drawProgramUniforms,hdPresentProgramUniforms,presentProgramUniforms,scanoutProgramUniforms,hdScanoutProgramUniforms;
    EGLDisplay display=EGL_NO_DISPLAY;EGLConfig config=nullptr;EGLContext context=EGL_NO_CONTEXT;EGLSurface pbuffer=EGL_NO_SURFACE,windowSurface=EGL_NO_SURFACE;ANativeWindow* window=nullptr;
    GLuint snapshotBuffer=0,ramBuffer=0,commandBuffer=0,counterBuffer=0,drawProgram=0,transferProgram=0,scanoutProgram=0,presentProgram=0,frameTexture=0,vao=0;
    std::array<Primitive,32> pending{};int pendingCount=0;std::vector<Rect> reads,writes;bool countEnabled=false;
    GpuCommandUpload commandUploads;
    std::array<int,1024*512> cpu{};i64 fallbackPixels=0;
    std::atomic<i64> draws{0},feedbackDraws{0},readbacks{0},passes{0},presented{0},nativeCopies{0},sharedFrames{0},asyncFrames{0},feedbackBatches{0},feedbackResolvedTiles{0},snapshotBytes{0};
    bool serialDispatch=false,windowSwapConfigured=false;
    double outputAspect=4.0/3.0;bool outputStretch=false,outputInteger=false,outputVsync=false;PsxDisplayWindow outputWindow;PsxOutputOptions outputOptions;
    GLuint turnTexture=0,turnFramebuffer=0,turnProgram=0;int turnWidth=0,turnHeight=0;
    std::atomic<i64> uploadBytes{0},scanouts{0},reusedFrames{0},nativeMovies{0};
    bool softwareUploadKnown=false;jlong softwareRevision=0;std::array<int,8> softwareState{};
    Downsample downsample;
    const int scale;GLuint hdTexture=0,hdDrawProgram=0,hdTransferProgram=0,hdScanoutProgram=0,hdRasterProgram=0,hdFramebuffer=0,hdCommandBuffer=0,hdPresentProgram=0,resolveFramebuffer=0,hdNativeResolveProgram=0;
    int frameWidth=0,frameHeight=0;std::vector<uint32_t> resolved;ANativeWindow* softwareWindow=nullptr;SharedOutput sharedOutput,sharedOutputNext;SharedOutput* activeShared=&sharedOutput;bool sharedFlip=false;int sharedReadyFd=-1;
    std::vector<Primitive> hdPending;std::vector<Rect> hdReads,hdWrites;Rect nativeDirty{1023,511,0,0};std::array<uint64_t,32> nativeDirtyTiles{};bool fastHd=false,texturePacks=false;
    // HD triangles sample textures from hdReadTexture, a copy of the HD image refreshed per 16x16 tile when a draw reads a tile changed since.
    GLuint hdReadTexture=0,hdReadCopyProgram=0;Uniforms hdReadCopyProgramUniforms;std::array<uint64_t,32> hdReadDirtyTiles{};std::atomic<i64> hdReadCopies{0};
    uint64_t contentRevision=0,presentRevision=~uint64_t(0);std::array<int,8> presentedState{};std::vector<Rect> presentedReads;bool displayChanged=true;ANativeWindow* presentedWindow=nullptr;int presentedWidth=0,presentedHeight=0;jweak presentedSurface=nullptr;
    bool unchanged(JNIEnv* env,jobject surface,ANativeWindow* target,const int* state,int w,int h)const{return presentRevision!=~uint64_t(0)&&!displayChanged&&presentedWindow==target&&presentedWidth==w&&presentedHeight==h&&presentedSurface&&env->IsSameObject(presentedSurface,surface)&&((presentedState[0]^state[0])&0x00ff0000)==0&&std::equal(presentedState.begin()+1,presentedState.end(),state+1);}
    void remember(JNIEnv* env,jobject surface,ANativeWindow* target,const int* state,int w,int h){if(!presentedSurface||!env->IsSameObject(presentedSurface,surface)){if(presentedSurface)env->DeleteWeakGlobalRef(presentedSurface);presentedSurface=env->NewWeakGlobalRef(surface);}presentRevision=contentRevision;presentedWindow=target;presentedWidth=w;presentedHeight=h;std::copy_n(state,8,presentedState.begin());displayChanged=false;presentedReads.clear();if(state[0]&0x800000)return;auto [width,height]=enhancedDimensions(state);int words=width/scale;if(state[0]&0x200000)words=std::min(1024,(words*3+1)/2);split(presentedReads,state[1]&1023,state[2]&511,words,height/scale);}
    void dirtyDisplay(const Rect& bounds){softwareUploadKnown=false;if(displayChanged||!bounds.valid())return;for(const auto& read:presentedReads)if(bounds.intersects(read)){displayChanged=true;return;}}
    void dirtyDisplayRegion(int x,int y,int w,int h){softwareUploadKnown=false;if(displayChanged||w<1||h<1)return;x&=1023;y&=511;w=std::min(w,1024);h=std::min(h,512);int firstW=std::min(w,1024-x),firstH=std::min(h,512-y);dirtyDisplay({x,y,x+firstW-1,y+firstH-1});if(w>firstW)dirtyDisplay({0,y,w-firstW-1,y+firstH-1});if(h>firstH){dirtyDisplay({x,0,x+firstW-1,h-firstH-1});if(w>firstW)dirtyDisplay({0,0,w-firstW-1,h-firstH-1});}}
    bool deferredNative()const{return scale>1&&fastHd&&!countEnabled;}
    static void include(Rect& a,const Rect& b){if(!b.valid())return;a={std::min(a.x0,b.x0),std::min(a.y0,b.y0),std::max(a.x1,b.x1),std::max(a.y1,b.y1)};}
    static uint64_t tileMask(const Rect& bounds){int first=bounds.x0>>4,last=bounds.x1>>4;return (~uint64_t(0)<<first)&(~uint64_t(0)>>(63-last));}
    void markNativeDirty(const Rect& bounds){if(!bounds.valid())return;include(nativeDirty,bounds);uint64_t mask=tileMask(bounds);for(int row=bounds.y0>>4;row<=bounds.y1>>4;row++)nativeDirtyTiles[row]|=mask;}
    static void addTiles(std::array<uint64_t,32>& tiles,const Rect& bounds){if(!bounds.valid())return;uint64_t mask=tileMask(bounds);for(int row=bounds.y0>>4;row<=bounds.y1>>4;row++)tiles[row]|=mask;}
    // Runahead (hold): VRAM kept aside. Only HD tiles drawn since the two last matched are copied either way.
    GLuint heldRam=0,heldHd=0,holdProgram=0;std::array<uint64_t,32> heldChanged{},heldNativeTiles{};Rect heldNativeDirty{1023,511,0,0};
    void markHdRead(const Rect& bounds){addTiles(hdReadDirtyTiles,bounds);addTiles(heldChanged,bounds);}
    void markHdReadRegion(int x,int y,int w,int h){if(w<1||h<1)return;RectList area;split(area,x&1023,y&511,std::min(w,1024),std::min(h,512));for(const Rect& r:area)markHdRead(r);}
    bool hdReadStale(const Rect& bounds)const{if(!bounds.valid())return false;uint64_t mask=tileMask(bounds);for(int row=bounds.y0>>4;row<=bounds.y1>>4;row++)if(hdReadDirtyTiles[row]&mask)return true;return false;}
    // Only called with no HD batch pending, so the copy sees every queued write.
    void refreshHdRead(const std::array<uint64_t,32>& wanted){
        std::array<GLuint,64> rows{};Rect area{1023,511,0,0};
        for(int row=0;row<32;row++){uint64_t copy=hdReadDirtyTiles[row]&wanted[row];if(!copy)continue;hdReadDirtyTiles[row]&=~copy;rows[row*2]=GLuint(copy);rows[row*2+1]=GLuint(copy>>32);include(area,{__builtin_ctzll(copy)*16,row*16,(63-__builtin_clzll(copy))*16+15,row*16+15});}
        if(!area.valid())return;NativeTiming::Scope measured(timing,NativeTiming::GPU_RESOLVE);GpuStageTimer::Scope gpuTime(gpuTimer,GpuStageTimer::RESOLVE);
        bindBuffers();glBindImageTexture(2,hdReadTexture,0,GL_FALSE,0,GL_WRITE_ONLY,GL_R32UI);glUseProgram(hdReadCopyProgram);glUniform4i(hdReadCopyProgramUniforms.bounds,area.x0,area.y0,area.x1,area.y1);glUniform2uiv(hdReadCopyProgramUniforms.dirtyRows,32,rows.data());
        glDispatchCompute(((area.x1-area.x0+1)*scale+7)/8,((area.y1-area.y0+1)*scale+7)/8,1);glMemoryBarrier(GL_TEXTURE_FETCH_BARRIER_BIT|GL_SHADER_IMAGE_ACCESS_BARRIER_BIT);hdReadCopies++;
    }
    bool nativeIntersects(const Rect& bounds)const{if(!bounds.intersects(nativeDirty))return false;uint64_t mask=tileMask(bounds);for(int row=bounds.y0>>4;row<=bounds.y1>>4;row++)if(nativeDirtyTiles[row]&mask)return true;return false;}
    void current(){if(eglGetCurrentContext()!=context&&!eglMakeCurrent(display,pbuffer,pbuffer,context))throw std::runtime_error("EGL context unavailable");}
    void bindBuffers(){glBindBufferBase(GL_SHADER_STORAGE_BUFFER,0,ramBuffer);glBindBufferBase(GL_SHADER_STORAGE_BUFFER,1,commandBuffer);glBindBufferBase(GL_SHADER_STORAGE_BUFFER,2,counterBuffer);glBindBufferBase(GL_SHADER_STORAGE_BUFFER,3,snapshotBuffer);if(hdTexture)glBindImageTexture(1,hdTexture,0,GL_FALSE,0,GL_READ_WRITE,GL_R32UI);}
    void barrier(){glMemoryBarrier(GL_SHADER_STORAGE_BARRIER_BIT|GL_BUFFER_UPDATE_BARRIER_BIT|GL_SHADER_IMAGE_ACCESS_BARRIER_BIT|GL_FRAMEBUFFER_BARRIER_BIT|GL_TEXTURE_FETCH_BARRIER_BIT);}
    // Between draw batches only storage-buffer VRAM (and HD images) is consumed. The full barrier after
    // every batch also flushed framebuffer and texture caches, which mid-range Adreno GPUs pay for heavily;
    // scanout, readback, transfers and uploads keep their own wider barriers.
    void drawBarrier(bool images){glMemoryBarrier(GL_SHADER_STORAGE_BARRIER_BIT|(images?GL_SHADER_IMAGE_ACCESS_BARRIER_BIT:0));}
    // CPU writes into a buffer that shaders wrote earlier.
    void updateBarrier(){glMemoryBarrier(GL_BUFFER_UPDATE_BARRIER_BIT);}
    /** Called after a frame is handed to the display: keep at most FRAMES_IN_FLIGHT frames of GPU work queued. */
    void limitFrames(){
        gpuTimer.poll();
        GLsync fence=glFenceSync(GL_SYNC_GPU_COMMANDS_COMPLETE,0);if(fence)inFlight.push_back(fence);
        while(inFlight.size()>FRAMES_IN_FLIGHT){
            uint64_t start=NativeTiming::now(CLOCK_MONOTONIC);
            GLenum result=glClientWaitSync(inFlight.front(),GL_SYNC_FLUSH_COMMANDS_BIT,200000000ull);
            if(result==GL_TIMEOUT_EXPIRED||result==GL_CONDITION_SATISFIED){limitWaits++;limitWaitNanos+=int64_t(NativeTiming::now(CLOCK_MONOTONIC)-start);}
            glDeleteSync(inFlight.front());inFlight.pop_front();
        }
    }
    void streamCommands(GLuint buffer,GLsizeiptr bytes,const void* data){
        NativeTiming::Scope measured(timing,NativeTiming::GL_COMMAND_UPLOAD);
        commandUploads.upload(buffer,buffer==hdCommandBuffer?GLsizeiptr(sizeof(Primitive)*HD_BATCH):GLsizeiptr(sizeof(pending)),bytes,data);
    }
    void download(){NativeTiming::Scope measured(timing,NativeTiming::GPU_READBACK);flush();resolveNative();readbacks++;barrier();glBindBuffer(GL_SHADER_STORAGE_BUFFER,ramBuffer);void* p=glMapBufferRange(GL_SHADER_STORAGE_BUFFER,0,sizeof(cpu),GL_MAP_READ_BIT);if(!p)throw std::runtime_error("VRAM readback failed");std::memcpy(cpu.data(),p,sizeof(cpu));glUnmapBuffer(GL_SHADER_STORAGE_BUFFER);}
    void uploadCpu(bool seedHd=true){softwareUploadKnown=false;uploadBytes+=sizeof(cpu);contentRevision++;displayChanged=true;flushHd();nativeDirty={1023,511,0,0};nativeDirtyTiles.fill(0);updateBarrier();GpuStageTimer::Scope gpuTime(gpuTimer,GpuStageTimer::UPLOAD);glBindBuffer(GL_SHADER_STORAGE_BUFFER,ramBuffer);glBufferSubData(GL_SHADER_STORAGE_BUFFER,0,sizeof(cpu),cpu.data());barrier();if(seedHd&&hdTexture)transferHd(4,0,0,1024,512,0,0,0,0);}
    RectList textureReads(const Primitive& p)const{return GpuPrimitiveBuilder::textureReads(p,scale>1);}
    void add(const Primitive& p,const RectList& newReads){if(!p.bounds().valid())return;bool hazard=false;for(const auto& r:newReads)for(const auto& w:writes)hazard|=r.intersects(w);for(const auto& w:reads)hazard|=w.intersects(p.bounds());if(hazard||pendingCount==32)flush();pending[pendingCount++]=p;reads.insert(reads.end(),newReads.begin(),newReads.end());writes.push_back(p.bounds());}
    // A transfer resolves native VRAM only when it reads native pixels that HD drawing has made stale: a copy's
    // source, or a destination checked for the mask bit. Fills and plain uploads overwrite the area in both
    // copies, so a later resolve of those tiles reproduces the same values. Resolving on every transfer cost
    // a compute pass and a full barrier per fill or upload.
    bool transferReadsStale(int op,int x,int y,int w,int h,int a,int b,int c)const{
        if(!nativeDirty.valid()||op==0)return false;RectList area;
        if(op==1){if(!(b&2))return false;split(area,x&1023,y&511,std::min(w,1024),std::min(h,512));}
        else{split(area,a&1023,b&511,std::min(w,1024),std::min(h,512));if(c&2)split(area,x&1023,y&511,std::min(w,1024),std::min(h,512));}
        for(const Rect& r:area)if(nativeIntersects(r))return true;return false;
    }
    void transfer(int op,int x,int y,int w,int h,int a,int b,int c,int d){NativeTiming::Scope measured(timing,NativeTiming::GPU_TRANSFER);GpuStageTimer::Scope gpuTime(gpuTimer,GpuStageTimer::TRANSFER);contentRevision++;if(op!=1)dirtyDisplayRegion(x,y,w,h);flushHd(BREAK_TRANSFER);if(transferReadsStale(op,x,y,w,h,a,b,c))resolveNative();glUseProgram(transferProgram);bindBuffers();glUniform4i(transferProgramUniforms.shape,x,y,w,h);glUniform4i(transferProgramUniforms.data,a,b,c,d);glUniform1i(transferProgramUniforms.operation,op);glDispatchCompute(op==3?(std::max(w,h)+7)/8:(w+7)/8,op==3?1:(h+7)/8,1);barrier();transferHd(op,x,y,w,h,a,b,c,d);}
    void flushHd(HdBreak reason=BREAK_OTHER){
        if(!fastHd||hdPending.empty())return;hdBreaks[reason]++;current();GpuStageTimer::Scope gpuTime(gpuTimer,GpuStageTimer::DRAW);bindBuffers();streamCommands(hdCommandBuffer,hdPending.size()*sizeof(Primitive),hdPending.data());glBindBufferBase(GL_SHADER_STORAGE_BUFFER,1,hdCommandBuffer);glBindFramebuffer(GL_FRAMEBUFFER,hdFramebuffer);glViewport(0,0,1024*scale,512*scale);glDisable(GL_BLEND);glDisable(GL_DEPTH_TEST);glDisable(GL_STENCIL_TEST);
        // Clip to the batch's own area. Without a scissor, tile-based GPUs load and store the whole
        // 1024x512*scale target for every small batch (CTR at 4x spent seconds of GPU time a second on a Thor).
        // Primitives never write outside their bounds, and VRAM (x,y) maps to target (x*scale,y*scale).
        Rect area{1023,511,0,0};for(const auto& p:hdPending)include(area,p.bounds());glEnable(GL_SCISSOR_TEST);glScissor(area.x0*scale,area.y0*scale,(area.x1-area.x0+1)*scale,(area.y1-area.y0+1)*scale);
        glUseProgram(hdRasterProgram);glActiveTexture(GL_TEXTURE1);glBindTexture(GL_TEXTURE_2D,hdReadTexture);glActiveTexture(GL_TEXTURE0);glBindVertexArray(vao);glDrawArraysInstanced(GL_TRIANGLES,0,6,int(hdPending.size()));hdDrawCalls++;glDisable(GL_SCISSOR_TEST);glBindFramebuffer(GL_FRAMEBUFFER,0);barrier();if(deferredNative())for(const auto& bounds:hdWrites)markNativeDirty(bounds);hdPending.clear();hdReads.clear();hdWrites.clear();bindBuffers();
    }
    void resolveNative(){
        flushHd();if(!nativeDirty.valid())return;NativeTiming::Scope measured(timing,NativeTiming::GPU_RESOLVE);current();GpuStageTimer::Scope gpuTime(gpuTimer,GpuStageTimer::RESOLVE);bindBuffers();glUseProgram(hdNativeResolveProgram);glUniform4i(hdNativeResolveProgramUniforms.bounds,nativeDirty.x0,nativeDirty.y0,nativeDirty.x1,nativeDirty.y1);std::array<GLuint,64> rows;for(int row=0;row<32;row++){rows[row*2]=GLuint(nativeDirtyTiles[row]);rows[row*2+1]=GLuint(nativeDirtyTiles[row]>>32);}glUniform2uiv(hdNativeResolveProgramUniforms.dirtyRows,32,rows.data());glDispatchCompute((nativeDirty.x1-nativeDirty.x0+8)/8,(nativeDirty.y1-nativeDirty.y0+8)/8,1);barrier();nativeDirty={1023,511,0,0};nativeDirtyTiles.fill(0);nativeCopies++;
    }
    // A feedback batch needs native VRAM only where it samples texels and where its primitives draw (it blends
    // with, and then re-upscales, those). Resolving every dirty tile of a freshly drawn HD frame
    // for each of CTR's ~20 feedback batches a frame cost several ms each on the Thor; the rest stays dirty
    // and is resolved by whichever later batch, transfer, readback or scanout needs it.
    void resolveNative(const std::array<uint64_t,32>& wanted){
        flushHd();if(!nativeDirty.valid())return;
        std::array<GLuint,64> rows{};Rect area{1023,511,0,0};bool remaining=false;i64 tiles=0;
        for(int row=0;row<32;row++){uint64_t take=nativeDirtyTiles[row]&wanted[row];nativeDirtyTiles[row]&=~take;remaining|=nativeDirtyTiles[row]!=0;if(!take)continue;
            rows[row*2]=GLuint(take);rows[row*2+1]=GLuint(take>>32);tiles+=__builtin_popcountll(take);include(area,{__builtin_ctzll(take)*16,row*16,(63-__builtin_clzll(take))*16+15,row*16+15});}
        area={std::max(area.x0,nativeDirty.x0),std::max(area.y0,nativeDirty.y0),std::min(area.x1,nativeDirty.x1),std::min(area.y1,nativeDirty.y1)};
        if(!remaining)nativeDirty={1023,511,0,0};
        if(!area.valid())return;
        NativeTiming::Scope measured(timing,NativeTiming::GPU_RESOLVE);current();GpuStageTimer::Scope gpuTime(gpuTimer,GpuStageTimer::RESOLVE);bindBuffers();glUseProgram(hdNativeResolveProgram);glUniform4i(hdNativeResolveProgramUniforms.bounds,area.x0,area.y0,area.x1,area.y1);glUniform2uiv(hdNativeResolveProgramUniforms.dirtyRows,32,rows.data());glDispatchCompute((area.x1-area.x0+8)/8,(area.y1-area.y0+8)/8,1);barrier();nativeCopies++;feedbackResolvedTiles+=tiles;
    }
    // Tiles a pending feedback batch reads (padded a row each way) or draws. Only these are resolved, so the HD
    // refresh after the draw must cover just the primitives too (refreshHdWrites): refreshing the batch's whole
    // bounding box put stale native pixels between spread-out primitives into HD (black specks beside CTR's
    // skid smoke), and resolving that whole box instead cost ~1.8 s of GPU time a second in a race.
    std::array<uint64_t,32> feedbackTiles()const{std::array<uint64_t,32> tiles{};for(const Rect& r:reads)addTiles(tiles,{r.x0,std::max(0,r.y0-1),r.x1,std::min(511,r.y1+1)});for(const Rect& w:writes)addTiles(tiles,w);return tiles;}
    // Re-upscale each rectangle a feedback batch drew, in one barrier.
    void refreshHdWrites(){
        if(!hdTexture||writes.empty())return;flushHd(BREAK_TRANSFER);glUseProgram(hdTransferProgram);bindBuffers();glUniform4i(hdTransferProgramUniforms.data,0,0,0,0);glUniform1i(hdTransferProgramUniforms.operation,4);
        for(const Rect& w:writes){if(!w.valid())continue;glUniform4i(hdTransferProgramUniforms.shape,w.x0,w.y0,w.x1-w.x0+1,w.y1-w.y0+1);glDispatchCompute(((w.x1-w.x0+1)*scale+7)/8,((w.y1-w.y0+1)*scale+7)/8,1);}
        barrier();for(const Rect& w:writes)if(w.valid())markHdReadRegion(w.x0,w.y0,w.x1-w.x0+1,w.y1-w.y0+1);
    }
    // The draw shader reads only texels (texture page and CLUT) through the snapshot; the destination comes from
    // live VRAM. Copy whole rows spanning those reads, padded a row each way, instead of all 2 MB of VRAM.
    void copySnapshot(){
        std::array<bool,512> wanted{};for(const Rect& r:reads)for(int y=std::max(0,r.y0-1);y<=std::min(511,r.y1+1);y++)wanted[y]=true;
        glBindBuffer(GL_COPY_READ_BUFFER,ramBuffer);glBindBuffer(GL_COPY_WRITE_BUFFER,snapshotBuffer);
        for(int y=0;y<512;){if(!wanted[y]){y++;continue;}int end=y;while(end<512&&wanted[end])end++;GLintptr offset=GLintptr(y)*1024*sizeof(int);GLsizeiptr bytes=GLsizeiptr(end-y)*1024*sizeof(int);glCopyBufferSubData(GL_COPY_READ_BUFFER,GL_COPY_WRITE_BUFFER,offset,offset,bytes);snapshotBytes+=bytes;y=end;}
    }
    void queueHd(){
        // Each group from add() is free of read-after-write hazards. Before it samples a tile drawn or written
        // since the last copy (including by batches still queued), draw the queue and refresh those tiles.
        std::array<uint64_t,32> wanted{};bool stale=false;
        for(int i=0;i<pendingCount;i++)for(const Rect& read:textureReads(pending[i]))if(hdReadStale(read)){stale=true;addTiles(wanted,read);}
        if(stale){flushHd(BREAK_TEXTURE);refreshHdRead(wanted);}else if(hdPending.size()+pendingCount>HD_BATCH)flushHd(BREAK_FULL);
        for(int i=0;i<pendingCount;i++){hdPending.push_back(pending[i]);hdWrites.push_back(pending[i].bounds());markHdRead(pending[i].bounds());}
    }
    void transferHd(int op,int x,int y,int w,int h,int a,int b,int c,int d){if(!hdTexture)return;flushHd(BREAK_TRANSFER);glUseProgram(hdTransferProgram);bindBuffers();glUniform4i(hdTransferProgramUniforms.shape,x,y,w,h);glUniform4i(hdTransferProgramUniforms.data,a,b,c,d);glUniform1i(hdTransferProgramUniforms.operation,op);glDispatchCompute(op==3?(std::max(w,h)*scale+7)/8:(w*scale+7)/8,op==3?1:(h*scale+7)/8,1);barrier();markHdReadRegion(x,y,w,op==1?(c+d+w-1)/w:h);}
    bool enhanced()const{return scale>1||texturePacks;}
    void ensureHd(){if(hdTexture)return;try{
GLint maxTexture=0;GLint64 maxStorage=0;glGetIntegerv(GL_MAX_TEXTURE_SIZE,&maxTexture);glGetInteger64v(GL_MAX_SHADER_STORAGE_BLOCK_SIZE,&maxStorage);if(maxTexture<1024*scale||maxStorage<GLint64(sizeof(Primitive)*HD_BATCH))throw std::runtime_error("GPU does not support the selected HD resolution");std::string drawSource=scaledShader(HD_DRAW_SHADER,scale),transferSource=scaledShader(HD_TRANSFER_SHADER,scale),scanoutSource=scaledShader(HD_SCANOUT_SHADER,scale);hdDrawProgram=program(drawSource.c_str());hdDrawProgramUniforms.replacementTextures=glGetUniformLocation(hdDrawProgram,"replacementTextures");hdDrawProgramUniforms.bounds=glGetUniformLocation(hdDrawProgram,"bounds");hdDrawProgramUniforms.count=glGetUniformLocation(hdDrawProgram,"count");hdDrawProgramUniforms.countPixels=glGetUniformLocation(hdDrawProgram,"countPixels");hdDrawProgramUniforms.serialMode=glGetUniformLocation(hdDrawProgram,"serialMode");hdTransferProgram=program(transferSource.c_str());hdTransferProgramUniforms.data=glGetUniformLocation(hdTransferProgram,"data");hdTransferProgramUniforms.operation=glGetUniformLocation(hdTransferProgram,"operation");hdTransferProgramUniforms.shape=glGetUniformLocation(hdTransferProgram,"shape");hdScanoutProgram=program(scanoutSource.c_str());hdScanoutProgramUniforms.display=glGetUniformLocation(hdScanoutProgram,"display");hdScanoutProgramUniforms.status=glGetUniformLocation(hdScanoutProgram,"status");hdScanoutProgramUniforms.data=glGetUniformLocation(hdScanoutProgram,"data");std::string nativeSource=scaledShader(HD_NATIVE_RESOLVE_SHADER,scale);hdNativeResolveProgram=program(nativeSource.c_str());hdNativeResolveProgramUniforms.bounds=glGetUniformLocation(hdNativeResolveProgram,"bounds");hdNativeResolveProgramUniforms.dirtyRows=glGetUniformLocation(hdNativeResolveProgram,"dirtyRows[0]");std::string presentVertex=HD_PRESENT_VERTEX,presentFragment=scaledShader(HD_PRESENT_FRAGMENT,scale);hdPresentProgram=program(nullptr,presentVertex.c_str(),presentFragment.c_str());hdPresentProgramUniforms.display=glGetUniformLocation(hdPresentProgram,"display");hdPresentProgramUniforms.enhanced=glGetUniformLocation(hdPresentProgram,"enhanced");hdPresentProgramUniforms.flip=glGetUniformLocation(hdPresentProgram,"flip");hdPresentProgramUniforms.smoothImage=glGetUniformLocation(hdPresentProgram,"smoothImage");hdPresentProgramUniforms.status=glGetUniformLocation(hdPresentProgram,"status");
        glGenTextures(1,&hdTexture);glBindTexture(GL_TEXTURE_2D,hdTexture);glTexStorage2D(GL_TEXTURE_2D,1,GL_R32UI,1024*scale,512*scale);glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_MIN_FILTER,GL_NEAREST);glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_MAG_FILTER,GL_NEAREST);
        std::string extensions=reinterpret_cast<const char*>(glGetString(GL_EXTENSIONS));fastHd=scale>1&&extensions.find("GL_EXT_shader_framebuffer_fetch ")!=std::string::npos;
        if(fastHd)try{std::string vertex=scaledShader(HD_RASTER_VERTEX,scale),fragment=scaledShader(HD_RASTER_FRAGMENT,scale);hdRasterProgram=program(nullptr,vertex.c_str(),fragment.c_str());glGenFramebuffers(1,&hdFramebuffer);glBindFramebuffer(GL_FRAMEBUFFER,hdFramebuffer);glFramebufferTexture2D(GL_FRAMEBUFFER,GL_COLOR_ATTACHMENT0,GL_TEXTURE_2D,hdTexture,0);if(glCheckFramebufferStatus(GL_FRAMEBUFFER)!=GL_FRAMEBUFFER_COMPLETE)throw std::runtime_error("HD integer framebuffer unavailable");glBindFramebuffer(GL_FRAMEBUFFER,0);glGenBuffers(1,&hdCommandBuffer);glBindBuffer(GL_SHADER_STORAGE_BUFFER,hdCommandBuffer);glBufferData(GL_SHADER_STORAGE_BUFFER,sizeof(Primitive)*HD_BATCH,nullptr,GL_DYNAMIC_DRAW);hdPending.reserve(HD_BATCH);hdReads.reserve(2048);
            glGenTextures(1,&hdReadTexture);glBindTexture(GL_TEXTURE_2D,hdReadTexture);glTexStorage2D(GL_TEXTURE_2D,1,GL_R32UI,1024*scale,512*scale);glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_MIN_FILTER,GL_NEAREST);glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_MAG_FILTER,GL_NEAREST);
            std::string copySource=scaledShader(HD_READ_COPY_SHADER,scale);hdReadCopyProgram=program(copySource.c_str());hdReadCopyProgramUniforms.bounds=glGetUniformLocation(hdReadCopyProgram,"bounds");hdReadCopyProgramUniforms.dirtyRows=glGetUniformLocation(hdReadCopyProgram,"tiles[0]");
            glUseProgram(hdRasterProgram);glUniform1i(glGetUniformLocation(hdRasterProgram,"hdRead"),1);hdReadDirtyTiles.fill(~uint64_t(0));glCheck();
        }catch(const std::exception&){
            // Keep the compute HD renderer rather than failing the game on a driver that rejects the fast path.
            while(glGetError()!=GL_NO_ERROR){}dropFastHd();
        }
        transferHd(4,0,0,1024,512,0,0,0,0);
        }catch(...){dropHd();throw;}
    }
    void dropFastHd(){
        if(hdRasterProgram)glDeleteProgram(hdRasterProgram);hdRasterProgram=0;if(hdReadCopyProgram)glDeleteProgram(hdReadCopyProgram);hdReadCopyProgram=0;
        if(hdReadTexture)glDeleteTextures(1,&hdReadTexture);hdReadTexture=0;if(hdFramebuffer)glDeleteFramebuffers(1,&hdFramebuffer);hdFramebuffer=0;
        if(hdCommandBuffer)glDeleteBuffers(1,&hdCommandBuffer);hdCommandBuffer=0;fastHd=false;hdReadDirtyTiles.fill(0);
    }
    void dropHd(){
        dropFastHd();
        GLuint programs[]={hdDrawProgram,hdTransferProgram,hdScanoutProgram,hdRasterProgram,hdPresentProgram,hdNativeResolveProgram};for(GLuint p:programs)if(p)glDeleteProgram(p);
        hdDrawProgram=hdTransferProgram=hdScanoutProgram=hdRasterProgram=hdPresentProgram=hdNativeResolveProgram=0;
        if(hdTexture)glDeleteTextures(1,&hdTexture);hdTexture=0;if(heldHd)glDeleteTextures(1,&heldHd);heldHd=0;if(heldRam)glDeleteBuffers(1,&heldRam);heldRam=0;if(holdProgram)glDeleteProgram(holdProgram);holdProgram=0;
        if(hdFramebuffer)glDeleteFramebuffers(1,&hdFramebuffer);hdFramebuffer=0;
        if(hdCommandBuffer)glDeleteBuffers(1,&hdCommandBuffer);hdCommandBuffer=0;
        fastHd=false;std::vector<Primitive>().swap(hdPending);std::vector<Rect>().swap(hdReads);std::vector<Rect>().swap(hdWrites);
    }
    void detachWindow(){windowSwapConfigured=false;if(windowSurface!=EGL_NO_SURFACE){eglMakeCurrent(display,pbuffer,pbuffer,context);eglDestroySurface(display,windowSurface);windowSurface=EGL_NO_SURFACE;}if(window){ANativeWindow_release(window);window=nullptr;}}
public:
    void textures(bool enabled){
        if(enabled==texturePacks)return;current();flush();resolveNative();
        if(enabled){ensureHd();fastHd=false;texturePacks=true;}
        else{texturePacks=false;fastHd=hdRasterProgram!=0;}
        transferHd(4,0,0,1024,512,0,0,0,0);displayChanged=true;contentRevision++;
        if(!enabled&&scale==1)dropHd();
    }
    // The enhanced layer is host-only: no changed pixels enter canonical guest VRAM.
    void replacement(JNIEnv* env,jintArray image,int iw,int ih,int x,int y,int w,int h,int mask){
        if(!texturePacks)return;
        if(iw<1||ih<1||w<1||h<1||w>1024||h>512||iw%w||ih%h||iw/w!=ih/h||iw/w>8||int64_t(iw)*ih>4*1024*1024||env->GetArrayLength(image)!=int64_t(iw)*ih)throw std::runtime_error("Invalid texture replacement dimensions");
        current();flush();bindBuffers();barrier();glMemoryBarrier(GL_TEXTURE_UPDATE_BARRIER_BIT);glBindTexture(GL_TEXTURE_2D,hdTexture);
        std::vector<jint> source(iw);std::vector<uint32_t> row(w*scale);int previous=-1;
        for(int dy=0;dy<h*scale;dy++){
            int sy=int(int64_t(dy)*ih/(h*scale));
            if(sy!=previous){env->GetIntArrayRegion(image,sy*iw,iw,source.data());if(env->ExceptionCheck())return;previous=sy;
                for(int dx=0;dx<w*scale;dx++){uint32_t p=uint32_t(source[int(int64_t(dx)*iw/(w*scale))]);int alpha=p>>24;uint32_t value=alpha?((p>>19)&31)|(((p>>11)&31)<<5)|(((p>>3)&31)<<10)|(alpha<192?32768:0):0;
                    if(alpha&&value==0)value=32768;row[dx]=value|((mask&1)<<15);}}
            int ox=(x&1023)*scale,oy=((y*scale+dy)%(512*scale)),first=std::min(w*scale,1024*scale-ox);
            glTexSubImage2D(GL_TEXTURE_2D,0,ox,oy,first,1,GL_RED_INTEGER,GL_UNSIGNED_INT,row.data());
            if(first<w*scale)glTexSubImage2D(GL_TEXTURE_2D,0,0,oy,w*scale-first,1,GL_RED_INTEGER,GL_UNSIGNED_INT,row.data()+first);
        }
        barrier();markHdReadRegion(x,y,w,h);dirtyDisplayRegion(x,y,w,h);contentRevision++;glCheck();
    }
    void profile(bool enabled){if(gpuTimer.enabled!=enabled){current();gpuTimer.setEnabled(enabled);}timing.enabled.store(enabled);}
    jlongArray timings(JNIEnv* env){return timing.snapshot(env);}
    void configureDisplay(float aspect,bool stretch,bool integerScale){
        double next=std::isfinite(aspect)&&aspect>=0.1f&&aspect<=10.f?aspect:4.0/3.0;
        if(outputAspect==next&&outputStretch==stretch&&outputInteger==integerScale)return;
        outputAspect=next;outputStretch=stretch;outputInteger=integerScale;displayChanged=true;
    }
    void configureWindow(float x,float y,float w,float h){PsxDisplayWindow next{x,y,w,h};if(next.x==outputWindow.x&&next.y==outputWindow.y&&next.w==outputWindow.w&&next.h==outputWindow.h)return;outputWindow=next;displayChanged=true;}
    HardwareGpu(int requestedScale=1):scale(requestedScale){if(scale<1||scale>5)throw std::runtime_error("Invalid internal resolution scale");reads.reserve(128);writes.reserve(32);try{display=acquireDisplay();const EGLint attrs[]={EGL_SURFACE_TYPE,EGL_PBUFFER_BIT|EGL_WINDOW_BIT,EGL_RENDERABLE_TYPE,EGL_OPENGL_ES3_BIT_KHR,EGL_RED_SIZE,8,EGL_GREEN_SIZE,8,EGL_BLUE_SIZE,8,EGL_ALPHA_SIZE,8,EGL_NONE};EGLint count=0;if(!eglChooseConfig(display,attrs,&config,1,&count)||!count)throw std::runtime_error("No GLES3 EGL config");const EGLint contextAttrs[]={EGL_CONTEXT_CLIENT_VERSION,3,EGL_NONE};context=eglCreateContext(display,config,EGL_NO_CONTEXT,contextAttrs);if(context==EGL_NO_CONTEXT)throw std::runtime_error("GLES3 context unavailable");const EGLint surfaceAttrs[]={EGL_WIDTH,1,EGL_HEIGHT,1,EGL_NONE};pbuffer=eglCreatePbufferSurface(display,config,surfaceAttrs);current();GLint major=0,minor=0;glGetIntegerv(GL_MAJOR_VERSION,&major);glGetIntegerv(GL_MINOR_VERSION,&minor);if(major<3||(major==3&&minor<1))throw std::runtime_error("OpenGL ES 3.1 is required");gpuTimer.init(reinterpret_cast<const char*>(glGetString(GL_EXTENSIONS)));
        drawProgram=program(DRAW_SHADER);drawProgramUniforms.bounds=glGetUniformLocation(drawProgram,"bounds");drawProgramUniforms.count=glGetUniformLocation(drawProgram,"count");drawProgramUniforms.countPixels=glGetUniformLocation(drawProgram,"countPixels");drawProgramUniforms.serialMode=glGetUniformLocation(drawProgram,"serialMode");drawProgramUniforms.snapshot=glGetUniformLocation(drawProgram,"snapshot");transferProgram=program(TRANSFER_SHADER);transferProgramUniforms.data=glGetUniformLocation(transferProgram,"data");transferProgramUniforms.operation=glGetUniformLocation(transferProgram,"operation");transferProgramUniforms.shape=glGetUniformLocation(transferProgram,"shape");scanoutProgram=program(SCANOUT_SHADER);scanoutProgramUniforms.display=glGetUniformLocation(scanoutProgram,"display");scanoutProgramUniforms.status=glGetUniformLocation(scanoutProgram,"status");presentProgram=program(nullptr,PRESENT_VERTEX,PRESENT_FRAGMENT);presentProgramUniforms.dimensions=glGetUniformLocation(presentProgram,"dimensions");presentProgramUniforms.frameTexture=glGetUniformLocation(presentProgram,"frameTexture");
        glGenBuffers(1,&ramBuffer);glBindBuffer(GL_SHADER_STORAGE_BUFFER,ramBuffer);glBufferData(GL_SHADER_STORAGE_BUFFER,sizeof(cpu),cpu.data(),GL_DYNAMIC_COPY);glGenBuffers(1,&snapshotBuffer);glBindBuffer(GL_SHADER_STORAGE_BUFFER,snapshotBuffer);glBufferData(GL_SHADER_STORAGE_BUFFER,sizeof(cpu),nullptr,GL_DYNAMIC_COPY);glGenBuffers(1,&commandBuffer);glBindBuffer(GL_SHADER_STORAGE_BUFFER,commandBuffer);glBufferData(GL_SHADER_STORAGE_BUFFER,sizeof(pending),nullptr,GL_DYNAMIC_DRAW);glGenBuffers(1,&counterBuffer);glBindBuffer(GL_SHADER_STORAGE_BUFFER,counterBuffer);uint32_t zero=0;glBufferData(GL_SHADER_STORAGE_BUFFER,4,&zero,GL_DYNAMIC_READ);
        if(scale>1)ensureHd();
        description=std::string(reinterpret_cast<const char*>(glGetString(GL_RENDERER)))+", "+reinterpret_cast<const char*>(glGetString(GL_VERSION))+(scale==1?", 1x compute rasterizer":fastHd?", HD triangles with framebuffer fetch":", HD compute fallback (no framebuffer fetch)")+(gpuTimer.supported?", GPU timers available":", no GPU timers");
        glGenTextures(1,&frameTexture);glBindTexture(GL_TEXTURE_2D,frameTexture);frameWidth=1024*scale;frameHeight=512*scale;glTexStorage2D(GL_TEXTURE_2D,1,GL_RGBA8,frameWidth,frameHeight);glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_WRAP_S,GL_CLAMP_TO_EDGE);glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_WRAP_T,GL_CLAMP_TO_EDGE);glGenVertexArrays(1,&vao);bindBuffers();glCheck();
        }catch(...){destroy();throw;}}
    ~HardwareGpu(){destroy();}
    void destroy(){if(display==EGL_NO_DISPLAY)return;if(context!=EGL_NO_CONTEXT){if(pbuffer!=EGL_NO_SURFACE)eglMakeCurrent(display,pbuffer,pbuffer,context);gpuTimer.release();frameGen.release();for(GLsync fence:inFlight)glDeleteSync(fence);inFlight.clear();detachWindow();sharedOutput.destroy(display);sharedOutputNext.destroy(display);GLuint buffers[]={ramBuffer,commandBuffer,counterBuffer,hdCommandBuffer,snapshotBuffer};glDeleteBuffers(5,buffers);GLuint programs[]={drawProgram,transferProgram,scanoutProgram,presentProgram,hdDrawProgram,hdTransferProgram,hdScanoutProgram,hdRasterProgram,hdPresentProgram,hdNativeResolveProgram,hdReadCopyProgram};for(GLuint p:programs)if(p)glDeleteProgram(p);if(turnProgram)glDeleteProgram(turnProgram);if(turnFramebuffer)glDeleteFramebuffers(1,&turnFramebuffer);if(turnTexture)glDeleteTextures(1,&turnTexture);if(hdReadTexture)glDeleteTextures(1,&hdReadTexture);if(frameTexture)glDeleteTextures(1,&frameTexture);if(hdTexture)glDeleteTextures(1,&hdTexture);if(hdFramebuffer)glDeleteFramebuffers(1,&hdFramebuffer);if(resolveFramebuffer)glDeleteFramebuffers(1,&resolveFramebuffer);if(softwareWindow){ANativeWindow_release(softwareWindow);softwareWindow=nullptr;}if(vao)glDeleteVertexArrays(1,&vao);eglMakeCurrent(display,EGL_NO_SURFACE,EGL_NO_SURFACE,EGL_NO_CONTEXT);eglDestroyContext(display,context);context=EGL_NO_CONTEXT;}if(pbuffer!=EGL_NO_SURFACE)eglDestroySurface(display,pbuffer);display=EGL_NO_DISPLAY;releaseDisplay();}
    void flush(){
        current();if(!pendingCount)return;NativeTiming::Scope measured(timing,NativeTiming::GPU_DRAW);passes++;
        if(scale>1&&fastHd&&!serialDispatch){queueHd();if(deferredNative()){pendingCount=0;reads.clear();writes.clear();return;}}if(serialDispatch)feedbackBatches++;if(enhanced()&&serialDispatch)resolveNative(feedbackTiles());
        // Deferred HD batches above only queue CPU records. Timing those empty
        // batches inserted thousands of query boundaries into the GPU stream.
        GpuStageTimer::Scope gpuTime(gpuTimer,GpuStageTimer::DRAW);
        bindBuffers();streamCommands(commandBuffer,pendingCount*sizeof(Primitive),pending.data());
        Rect bounds{1023,511,0,0};for(int i=0;i<pendingCount;i++)include(bounds,pending[i].bounds());
        if(enhanced()&&!fastHd&&!serialDispatch){glUseProgram(hdDrawProgram);glUniform4i(hdDrawProgramUniforms.bounds,bounds.x0*scale,bounds.y0*scale,(bounds.x1+1)*scale-1,(bounds.y1+1)*scale-1);glUniform1i(hdDrawProgramUniforms.count,pendingCount);glUniform1i(hdDrawProgramUniforms.countPixels,0);glUniform1i(hdDrawProgramUniforms.serialMode,0);glUniform1i(hdDrawProgramUniforms.replacementTextures,texturePacks);hdDrawCalls++;glDispatchCompute(((bounds.x1-bounds.x0+1)*scale+7)/8,((bounds.y1-bounds.y0+1)*scale+7)/8,1);drawBarrier(true);}
        glUseProgram(drawProgram);glUniform4i(drawProgramUniforms.bounds,bounds.x0,bounds.y0,bounds.x1,bounds.y1);glUniform1i(drawProgramUniforms.count,pendingCount);glUniform1i(drawProgramUniforms.countPixels,countEnabled);// A feedback primitive reads its texture from VRAM it also draws into. Drawing it on one GPU thread kept
        // raster order but cost tens of ms each (CTR's race: ~50 a second, 3-8 s of GPU time per second on a
        // Thor). Texels now come from a copy taken just before the draw, so every pixel runs in parallel.
        if(serialDispatch){updateBarrier();copySnapshot();}
        glUniform1i(drawProgramUniforms.serialMode,0);glUniform1i(drawProgramUniforms.snapshot,serialDispatch);nativeDrawCalls++;glDispatchCompute((bounds.x1-bounds.x0+8)/8,(bounds.y1-bounds.y0+8)/8,1);drawBarrier(false);
        // Self-feedback keeps exact native serial ordering; refresh just that region.
        if(enhanced()&&serialDispatch)refreshHdWrites();
        pendingCount=0;reads.clear();writes.clear();serialDispatch=false;
    }
    void draw(const int* packet,const int* env,const int* corners=nullptr){current();int op=uint32_t(packet[0])>>24;Primitive p[2];int n=1;if(op<0x40){int at=1,color=packet[0],clut=0;bool shade=op&16,tex=op&4;Vertex v[4];int vertices=(op&8)?4:3;for(int i=0;i<vertices;i++){if(i&&shade)color=packet[at++];int xy=packet[at++],uv=tex?packet[at++]:0;if(tex&&i==0)clut=uint32_t(uv)>>16;v[i]=Vertex(xy,color,uv,env[5]);}static constexpr int unknown[4]{};if(!corners)corners=unknown;p[0]=triangle(v[0],v[1],v[2],op,clut,env,corners,scale);if(vertices==4){p[1]=triangle(v[1],v[2],v[3],op,clut,env,corners+1,scale);n=2;}}else if(op<0x60)p[0]=line(packet,op,env);else p[0]=rectangle(packet,op,env);
        draws++;contentRevision++;for(int i=0;i<n;i++)dirtyDisplay(p[i].bounds());RectList ranges[2];bool overlap=false;for(int i=0;i<n;i++)if(p[i].bounds().valid()){ranges[i]=textureReads(p[i]);overlap|=this->feedback(p[i],ranges[i]);}if(overlap){
            // Consecutive feedback primitives share one snapshot and one dispatch. Each pixel still applies them
            // in order; a primitive reading pixels an earlier one in the group drew starts a new group. One
            // dispatch per primitive cost CTR ~1,400 setups and 2 MB copies a frame after resuming a race.
            feedbackDraws++;if(!serialDispatch)flush();
            for(int i=0;i<n;i++)if(p[i].bounds().valid()){
                bool dependent=false;for(const Rect& r:ranges[i])for(const Rect& w:writes)dependent|=r.intersects(w);
                if(pendingCount==32||dependent)flush();
                serialDispatch=true;pending[pendingCount++]=p[i];writes.push_back(p[i].bounds());reads.insert(reads.end(),ranges[i].begin(),ranges[i].end());
            }
        }else{if(serialDispatch)flush();for(int i=0;i<n;i++)add(p[i],ranges[i]);}
    }
    void batch(const int* words,int length,const int* corners=nullptr,int cornerCount=0){int index=0;for(int at=0;at<length;){int n=words[at++];if(n<2||n>12||at+n+7>length)throw std::runtime_error("Invalid hardware raster batch");int op=uint32_t(words[at])>>24,expected=op>=0x20&&op<0x40?((op&16)?((op&8)?4:3)*(2+((op>>2)&1)):1+((op&8)?4:3)*(1+((op>>2)&1))):op>=0x40&&op<0x60?((op&16)?4:3):op>=0x60&&op<0x80?2+((op>>2)&1)+((op&24)==0?1:0):0;if(n!=expected)throw std::runtime_error("Invalid hardware packet length");draw(words+at,words+at+n,corners&&index+4<=cornerCount?corners+index:nullptr);index+=4;at+=n+7;}} // Keep pending primitives across JNI batches; hazards, capacity, transfers and scanout flush them.
    void readRam(int* out){current();download();std::copy(cpu.begin(),cpu.end(),out);}
    void setRam(const int* in){current();flush();std::copy_n(in,cpu.size(),cpu.begin());uploadCpu();}
    void readToJava(JNIEnv* env,jintArray out){current();download();env->SetIntArrayRegion(out,0,cpu.size(),cpu.data());}
    void setFromJava(JNIEnv* env,jintArray in){current();flush();env->GetIntArrayRegion(in,0,cpu.size(),cpu.data());if(!env->ExceptionCheck())uploadCpu();}
    // Software rendering owns canonical VRAM. Scanout needs only the selected rows,
    // not a 2 MiB copy/upload of all 512 rows on every vblank.
    void setDisplayFromJava(JNIEnv* env,jintArray in,const int* state,jlong revision){
        if(scale!=1)throw std::runtime_error("Software display upload requires native scale");
        if(softwareUploadKnown&&softwareRevision==revision&&((softwareState[0]^state[0])&0x00ff0000)==0&&std::equal(softwareState.begin()+1,softwareState.begin()+7,state+1))return;
        current();flush();
        if(!(state[0]&0x800000)){
            int height=std::clamp((state[6]-state[5])*((state[0]&0x480000)==0x480000?2:1),1,512);
            int y=state[2]&511,first=std::min(height,512-y);
            updateBarrier();GpuStageTimer::Scope gpuTime(gpuTimer,GpuStageTimer::UPLOAD);glBindBuffer(GL_SHADER_STORAGE_BUFFER,ramBuffer);
            auto rows=[&](int start,int count){if(!count)return;int offset=start*1024,length=count*1024;env->GetIntArrayRegion(in,offset,length,cpu.data()+offset);if(env->ExceptionCheck())return;glBufferSubData(GL_SHADER_STORAGE_BUFFER,offset*sizeof(int),length*sizeof(int),cpu.data()+offset);uploadBytes+=length*sizeof(int);};
            rows(y,first);if(env->ExceptionCheck())return;rows(0,height-first);if(env->ExceptionCheck())return;barrier();
        }
        contentRevision++;displayChanged=true;softwareRevision=revision;std::copy_n(state,8,softwareState.begin());softwareUploadKnown=true;
    }
    // Frame generation (frame_generation_gl.h): requestCapture() turns the next present() into a draw into the
    // history; presentFrameGen() shows an interpolated or the newest picture.
    psxfg::GlFrameGen frameGen;psxfg::FrameGenLog fgLog;int captureMode=0;bool captureFailed=false,captureReset=false,captureFilter=false;std::string frameGenError;uint64_t generatedFrames=0;
    void requestCapture(bool estimate,bool reset){captureMode=estimate?2:1;captureReset=captureReset||reset;}
    // A failed setup is not a capture: false here makes Java read frameGenError and show it in the status.
    bool finishCapture(){bool taken=captureMode==0&&!captureFailed;captureMode=0;captureFailed=false;return taken;}
    bool presentFrameGen(JNIEnv* env,jobject surface,float t){
        takeDownsample();
        if(frameGen.width()<1||!beginWindow(env,surface))return false;
        EGLint sw=0,sh=0;eglQuerySurface(display,windowSurface,EGL_WIDTH,&sw);eglQuerySurface(display,windowSurface,EGL_HEIGHT,&sh);
        bool generated=t<1.0f&&frameGen.canInterpolate();if(generated)frameGen.interpolate(t,!captureFilter);
        fgLog.presented(generated);if(fgLog.due()){uint32_t e=0,b=0,z=0;frameGen.readStats(&e,&b,&z);fgLog.report("gles",frameGen.width(),frameGen.height(),frameGen.canInterpolate(),e,b,z);}
        const int windowWidth=sw,windowHeight=sh;std::tie(sw,sh)=beginOutput(sw,sh);
        auto rect=psxDisplayRect(sw,sh,frameGen.width(),frameGen.height(),outputAspect,outputStretch,outputInteger,outputWindow);
        glDisable(GL_SCISSOR_TEST);glViewport(0,0,sw,sh);glClearColor(0,0,0,1);glClear(GL_COLOR_BUFFER_BIT);glViewport(rect.x,sh-rect.y-rect.h,rect.w,rect.h);
        frameGen.draw(generated?frameGen.output():frameGen.newest(),captureFilter);bindBuffers();glCheck();finishOutput(windowWidth,windowHeight);
        if(!swapWindow()){detachWindow();return false;}displayChanged=true;presented++;if(generated)generatedFrames++;return true;
    }
    void releaseSurface(JNIEnv* env){if(presentedSurface)env->DeleteWeakGlobalRef(presentedSurface);presentedSurface=nullptr;}
    void stats(jlong* out)const{out[0]=draws.load();out[1]=feedbackDraws.load();out[2]=readbacks.load();out[3]=passes.load();out[4]=presented.load();out[5]=nativeCopies.load();out[6]=sharedFrames.load();out[7]=asyncFrames.load();out[8]=uploadBytes.load();out[9]=scanouts.load();out[10]=reusedFrames.load();out[11]=nativeMovies.load();out[12]=feedbackBatches.load();out[13]=feedbackResolvedTiles.load();out[14]=snapshotBytes.load();}
    void verifyComputePath(){current();flush();resolveNative();fastHd=false;}
    void fill(int color,int xy,int wh){current();flush();int x=xy&0x3f0,y=(uint32_t(xy)>>16)&511,w=((wh&1023)+15)&~15,h=(uint32_t(wh)>>16)&511;if(!w||!h)return;int value=((color&255)>>3)|(((color>>8)&255)>>3<<5)|(((color>>16)&255)>>3<<10);transfer(0,x,y,w,h,value,0,0,0);}
    void upload(const int* words,int n,int start,int x,int y,int w,int total,int mask){current();flush();int count=std::min(n*2,total-start);if(count<=0)return;dirtyDisplayRegion(x,y,w,(total+w-1)/w);streamCommands(commandBuffer,n*4,words);transfer(1,x,y,w,(count+w-1)/w,0,mask,start,count);}
    void copy(int from,int to,int wh,int mask){current();flush();int x=to&1023,y=(uint32_t(to)>>16)&511,sx=from&1023,sy=(uint32_t(from)>>16)&511,w=((wh-1)&1023)+1,h=(((uint32_t(wh)>>16)-1)&511)+1;RectList source,dest;split(source,sx,sy,w,h);split(dest,x,y,w,h);bool overlap=false;for(const auto& a:source)for(const auto& b:dest)overlap|=a.intersects(b);if(overlap&&(sx==x||sy==y)){transfer(3,x,y,w,h,sx,sy,mask,0);}else if(overlap){download();for(int row=0;row<h;row++)for(int col=0;col<w;col++){int at=((y+row)&511)*1024+((x+col)&1023);if(!(mask&2)||!(cpu[at]&32768))cpu[at]=cpu[((sy+row)&511)*1024+((sx+col)&1023)]|((mask&1)<<15);}uploadCpu(false);transferHd(4,x,y,w,h,0,0,0,0);}else transfer(2,x,y,w,h,sx,sy,mask,0);}
    void hold(bool putBack){
        current();flush();flushHd();
        if(!heldRam||(hdTexture&&!heldHd)){
            if(putBack)return;while(glGetError()!=GL_NO_ERROR){}
            GLuint memory=heldRam;if(!memory)glGenBuffers(1,&memory);glBindBuffer(GL_COPY_WRITE_BUFFER,memory);glBufferData(GL_COPY_WRITE_BUFFER,sizeof(cpu),nullptr,GL_DYNAMIC_COPY);
            if(hdTexture&&!heldHd){glGenTextures(1,&heldHd);glBindTexture(GL_TEXTURE_2D,heldHd);glTexStorage2D(GL_TEXTURE_2D,1,GL_R32UI,1024*scale,512*scale);glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_MIN_FILTER,GL_NEAREST);glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_MAG_FILTER,GL_NEAREST);
                std::string source=scaledShader(HD_READ_COPY_SHADER,scale);holdProgram=program(source.c_str());heldChanged.fill(~uint64_t(0));}
            if(glGetError()!=GL_NO_ERROR){glDeleteBuffers(1,&memory);heldRam=0;throw std::runtime_error("Not enough graphics memory for runahead");}
            heldRam=memory;
        }
        barrier();glBindBuffer(GL_COPY_READ_BUFFER,putBack?heldRam:ramBuffer);glBindBuffer(GL_COPY_WRITE_BUFFER,putBack?ramBuffer:heldRam);glCopyBufferSubData(GL_COPY_READ_BUFFER,GL_COPY_WRITE_BUFFER,0,0,sizeof(cpu));
        if(heldHd){
            // The compute path (no framebuffer fetch) does not note its tiles, so there the whole picture is copied.
            if(!fastHd)heldChanged.fill(~uint64_t(0));
            std::array<GLuint,64> rows{};Rect area{1023,511,0,0};
            for(int row=0;row<32;row++){uint64_t copy=heldChanged[row];if(!copy)continue;rows[row*2]=GLuint(copy);rows[row*2+1]=GLuint(copy>>32);include(area,{__builtin_ctzll(copy)*16,row*16,(63-__builtin_clzll(copy))*16+15,row*16+15});}
            if(area.valid()){
                glUseProgram(holdProgram);glBindImageTexture(1,putBack?heldHd:hdTexture,0,GL_FALSE,0,GL_READ_ONLY,GL_R32UI);glBindImageTexture(2,putBack?hdTexture:heldHd,0,GL_FALSE,0,GL_WRITE_ONLY,GL_R32UI);
                glUniform4i(glGetUniformLocation(holdProgram,"bounds"),area.x0,area.y0,area.x1,area.y1);glUniform2uiv(glGetUniformLocation(holdProgram,"tiles[0]"),32,rows.data());
                glDispatchCompute(((area.x1-area.x0+1)*scale+7)/8,((area.y1-area.y0+1)*scale+7)/8,1);
            }
            // With deferred resolves the native copy lags the HD one; it goes back lagging by the same tiles.
            if(putBack){for(int row=0;row<32;row++)hdReadDirtyTiles[row]|=heldChanged[row];nativeDirty=heldNativeDirty;nativeDirtyTiles=heldNativeTiles;}
            else{heldNativeDirty=nativeDirty;heldNativeTiles=nativeDirtyTiles;}
            heldChanged.fill(0);
        }
        barrier();bindBuffers();if(putBack){contentRevision++;displayChanged=true;softwareUploadKnown=false;}
    }
    void setCounting(bool on){current();flush();resolveNative();countEnabled=on;fallbackPixels=0;uint32_t zero=0;updateBarrier();glBindBuffer(GL_SHADER_STORAGE_BUFFER,counterBuffer);glBufferSubData(GL_SHADER_STORAGE_BUFFER,0,4,&zero);}
    i64 pixels(){current();flush();barrier();glBindBuffer(GL_SHADER_STORAGE_BUFFER,counterBuffer);auto* p=static_cast<uint32_t*>(glMapBufferRange(GL_SHADER_STORAGE_BUFFER,0,4,GL_MAP_READ_BIT));if(!p)throw std::runtime_error("Counter readback failed");uint32_t v=*p;glUnmapBuffer(GL_SHADER_STORAGE_BUFFER);return fallbackPixels+v;}
    void takeDownsample(){
        auto next=Downsample::current(scale);if(next!=downsample){downsample=next;displayChanged=true;}
        auto output=PsxOutputOptions::current();if(output!=outputOptions){outputOptions=output;windowSwapConfigured=false;displayChanged=true;}
    }
    /** Start the picture for a w x h window and return its size before turning; finishOutput() puts it on the window. */
    std::pair<int,int> beginOutput(int w,int h){
        outputOptions.layout(w,h);if(!outputOptions.turns)return {w,h};
        if(turnTexture&&(turnWidth!=w||turnHeight!=h)){glDeleteTextures(1,&turnTexture);turnTexture=0;}
        if(!turnTexture){glGenTextures(1,&turnTexture);glBindTexture(GL_TEXTURE_2D,turnTexture);glTexStorage2D(GL_TEXTURE_2D,1,GL_RGBA8,w,h);glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_MIN_FILTER,GL_NEAREST);glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_MAG_FILTER,GL_NEAREST);turnWidth=w;turnHeight=h;}
        if(!turnFramebuffer)glGenFramebuffers(1,&turnFramebuffer);
        glBindFramebuffer(GL_FRAMEBUFFER,turnFramebuffer);glFramebufferTexture2D(GL_FRAMEBUFFER,GL_COLOR_ATTACHMENT0,GL_TEXTURE_2D,turnTexture,0);
        if(glCheckFramebufferStatus(GL_FRAMEBUFFER)!=GL_FRAMEBUFFER_COMPLETE){glBindFramebuffer(GL_FRAMEBUFFER,0);throw std::runtime_error("Rotated output framebuffer unavailable");}
        return {w,h};
    }
    void finishOutput(int windowWidth,int windowHeight){
        if(!outputOptions.turns)return;
        if(!turnProgram)turnProgram=program(nullptr,TURN_VERTEX,TURN_FRAGMENT);
        glBindFramebuffer(GL_FRAMEBUFFER,0);glViewport(0,0,windowWidth,windowHeight);glUseProgram(turnProgram);
        glActiveTexture(GL_TEXTURE0);glBindTexture(GL_TEXTURE_2D,turnTexture);glUniform1i(glGetUniformLocation(turnProgram,"picture"),0);glUniform1i(glGetUniformLocation(turnProgram,"turns"),outputOptions.turns);
        glBindVertexArray(vao);glDrawArrays(GL_TRIANGLES,0,3);bindBuffers();glCheck();
    }
    /** Whether the display pass reads the HD image itself; downsampling averages into frameTexture first. */
    bool drawsHd(bool nativeMovie)const{return enhanced()&&!nativeMovie&&downsample.mode==Downsample::OFF;}
    std::pair<int,int> scanout(const int* state,bool nativeMovie=false){return scanout(state,nativeMovie,downsample);}
    std::pair<int,int> scanout(const int* state,bool nativeMovie,const Downsample& reduce){
        scanouts++;
        flushHd();if(scale>1&&(state[0]&0x200000))resolveNative();int status=state[0],divider=(status&0x10000)?7:((status>>17)&3)==0?10:((status>>17)&3)==1?8:((status>>17)&3)==2?5:4,width=std::clamp((state[4]-state[3])/divider,1,1024),height=std::clamp((state[6]-state[5])*((status&0x480000)==0x480000?2:1),1,512);
        const int sampleScale=nativeMovie?1:reduce.outputScale(scale);const bool enhancedScan=enhanced()&&!nativeMovie;width*=sampleScale;height*=sampleScale;GLuint scan=enhancedScan?hdScanoutProgram:scanoutProgram;bindBuffers();glUseProgram(scan);glBindImageTexture(0,frameTexture,0,GL_FALSE,0,GL_WRITE_ONLY,GL_RGBA8);glUniform4i((enhancedScan?hdScanoutProgramUniforms:scanoutProgramUniforms).display,state[1],state[2],width,height);glUniform1i((enhancedScan?hdScanoutProgramUniforms:scanoutProgramUniforms).status,status);if(enhancedScan)glUniform4i(hdScanoutProgramUniforms.data,reduce.mode,reduce.target,0,0);glDispatchCompute((width+7)/8,(height+7)/8,1);glMemoryBarrier(GL_TEXTURE_FETCH_BARRIER_BIT|GL_FRAMEBUFFER_BARRIER_BIT);
        return{width,height};
    }
    std::pair<int,int> enhancedDimensions(const int* state){int status=state[0],divider=(status&0x10000)?7:((status>>17)&3)==0?10:((status>>17)&3)==1?8:((status>>17)&3)==2?5:4;return{std::clamp((state[4]-state[3])/divider,1,1024)*scale,std::clamp((state[6]-state[5])*((status&0x480000)==0x480000?2:1),1,512)*scale};}
    void drawEnhanced(const int* state,bool flip){if(state[0]&0x200000)resolveNative();auto [w,h]=enhancedDimensions(state);bindBuffers();glUseProgram(hdPresentProgram);glActiveTexture(GL_TEXTURE0);glBindTexture(GL_TEXTURE_2D,hdTexture);glUniform1i(hdPresentProgramUniforms.enhanced,0);glUniform4i(hdPresentProgramUniforms.display,state[1],state[2],w,h);glUniform1i(hdPresentProgramUniforms.status,state[0]);glUniform1i(hdPresentProgramUniforms.smoothImage,state[7]);glUniform1i(hdPresentProgramUniforms.flip,flip);glBindVertexArray(vao);glDrawArrays(GL_TRIANGLES,0,3);}
    void resolve(const int* state,int w,int h){
        current();flush();flushHd();
        auto nativeSize=enhancedDimensions(state);bool nativeMovie=(state[0]&0x200000)!=0;
        const int finished=downsample.outputScale(scale);bool reduced=!nativeMovie&&downsample.mode!=Downsample::OFF&&w==nativeSize.first/scale*finished&&h==nativeSize.second/scale*finished;
        if(scale==1||reduced||(nativeMovie&&w==nativeSize.first/scale&&h==nativeSize.second/scale)){
            auto native=scanout(state,nativeMovie);if(native.first!=w||native.second!=h)throw std::runtime_error("Native shader input dimensions changed");
            if(!resolveFramebuffer)glGenFramebuffers(1,&resolveFramebuffer);glBindFramebuffer(GL_FRAMEBUFFER,resolveFramebuffer);glFramebufferTexture2D(GL_FRAMEBUFFER,GL_COLOR_ATTACHMENT0,GL_TEXTURE_2D,frameTexture,0);
            if(glCheckFramebufferStatus(GL_FRAMEBUFFER)!=GL_FRAMEBUFFER_COMPLETE)throw std::runtime_error("Native shader input framebuffer unavailable");
            resolved.resize(size_t(w)*h);glReadPixels(0,0,w,h,GL_RGBA,GL_UNSIGNED_BYTE,resolved.data());glBindFramebuffer(GL_FRAMEBUFFER,0);glCheck();return;
        }
        if(w>frameWidth||h>frameHeight){frameWidth=std::max(w,frameWidth);frameHeight=std::max(h,frameHeight);glDeleteTextures(1,&frameTexture);glGenTextures(1,&frameTexture);glBindTexture(GL_TEXTURE_2D,frameTexture);glTexStorage2D(GL_TEXTURE_2D,1,GL_RGBA8,frameWidth,frameHeight);glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_WRAP_S,GL_CLAMP_TO_EDGE);glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_WRAP_T,GL_CLAMP_TO_EDGE);}
        if(!resolveFramebuffer)glGenFramebuffers(1,&resolveFramebuffer);glBindFramebuffer(GL_FRAMEBUFFER,resolveFramebuffer);glFramebufferTexture2D(GL_FRAMEBUFFER,GL_COLOR_ATTACHMENT0,GL_TEXTURE_2D,frameTexture,0);if(glCheckFramebufferStatus(GL_FRAMEBUFFER)!=GL_FRAMEBUFFER_COMPLETE)throw std::runtime_error("HD output framebuffer unavailable");glViewport(0,0,w,h);drawEnhanced(state,false);resolved.resize(size_t(w)*h);glReadPixels(0,0,w,h,GL_RGBA,GL_UNSIGNED_BYTE,resolved.data());glBindFramebuffer(GL_FRAMEBUFFER,0);glCheck();
    }
    bool renderShared(const int* state,int w,int h,bool cpu,bool asynchronous){NativeTiming::Scope measured(timing,NativeTiming::GPU_SCANOUT);
        current();flush();flushHd();if(!activeShared->ensure(display,w,h,cpu))return false;GpuStageTimer::Scope gpuTime(gpuTimer,GpuStageTimer::OUTPUT);
        if(scale==1||(state[0]&0x200000)!=0||downsample.mode!=Downsample::OFF){
            auto native=scanout(state,(state[0]&0x200000)!=0);
            if(!resolveFramebuffer)glGenFramebuffers(1,&resolveFramebuffer);glBindFramebuffer(GL_READ_FRAMEBUFFER,resolveFramebuffer);glFramebufferTexture2D(GL_READ_FRAMEBUFFER,GL_COLOR_ATTACHMENT0,GL_TEXTURE_2D,frameTexture,0);
            glBindFramebuffer(GL_DRAW_FRAMEBUFFER,activeShared->framebuffer);glBlitFramebuffer(0,0,native.first,native.second,0,0,w,h,GL_COLOR_BUFFER_BIT,state[7]?GL_LINEAR:GL_NEAREST);glBindFramebuffer(GL_FRAMEBUFFER,0);
        }else{glBindFramebuffer(GL_FRAMEBUFFER,activeShared->framebuffer);glViewport(0,0,w,h);drawEnhanced(state,false);glBindFramebuffer(GL_FRAMEBUFFER,0);}
        glCheck();sharedReadyFd=-1;
        if(asynchronous){auto create=reinterpret_cast<PFNEGLCREATESYNCKHRPROC>(eglGetProcAddress("eglCreateSyncKHR"));auto duplicate=reinterpret_cast<PFNEGLDUPNATIVEFENCEFDANDROIDPROC>(eglGetProcAddress("eglDupNativeFenceFDANDROID"));auto release=reinterpret_cast<PFNEGLDESTROYSYNCKHRPROC>(eglGetProcAddress("eglDestroySyncKHR"));if(create&&duplicate&&release){EGLSyncKHR fence=create(display,EGL_SYNC_NATIVE_FENCE_ANDROID,nullptr);if(fence!=EGL_NO_SYNC_KHR){glFlush();sharedReadyFd=duplicate(display,fence);release(display,fence);}}}
        // A sync fd lets Vulkan wait on the GPU; older drivers retain the blocking fallback.
        if(sharedReadyFd<0){NativeTiming::Scope measured(timing,NativeTiming::GL_PRODUCER);glFinish();}return true;
    }
    bool presentResolved(JNIEnv* env,jobject surface,const int* state,jlong vulkan){
        takeDownsample();
        ANativeWindow* target=ANativeWindow_fromSurface(env,surface);if(!target)return false;int sw=ANativeWindow_getWidth(target),sh=ANativeWindow_getHeight(target);auto dimensions=enhancedDimensions(state);int layoutWidth=sw,layoutHeight=sh;outputOptions.layout(layoutWidth,layoutHeight);auto rect=psxDisplayRect(layoutWidth,layoutHeight,dimensions.first,dimensions.second,outputAspect,outputStretch,outputInteger,outputWindow);bool nativeMovie=(state[0]&0x200000)!=0;const bool finishedSize=vulkan&&(scale==1||nativeMovie||downsample.mode!=Downsample::OFF);const int finished=nativeMovie?1:downsample.outputScale(scale);int w=finishedSize?dimensions.first/scale*finished:rect.w,h=finishedSize?dimensions.second/scale*finished:rect.h;if(w<1||h<1){ANativeWindow_release(target);throw std::runtime_error("HD target surface has no dimensions");}
        if(unchanged(env,surface,target,state,sw,sh)&&(!vulkan||!psxVulkanNeedsPresent(vulkan))){reusedFrames++;ANativeWindow_release(target);return true;}
        ANativeWindow* identity=target;
        sharedFlip=!sharedFlip;activeShared=sharedFlip?&sharedOutput:&sharedOutputNext;bool shared=(!vulkan||psxVulkanSharedSupported(vulkan))&&renderShared(state,w,h,!vulkan,vulkan&&psxVulkanSharedAsyncSupported(vulkan));
        if(vulkan){auto native=enhancedDimensions(state);psxVulkanNativeDimensions(vulkan,native.first/scale,native.second/scale);ANativeWindow_release(target);bool shown;if(shared)shown=psxVulkanPresentShared(env,vulkan,surface,activeShared->buffer,w,h,state[7],sharedReadyFd);else{resolve(state,w,h);shown=psxVulkanPresentRgba(env,vulkan,surface,resolved.data(),w,h,state[7]);}if(shown){remember(env,surface,identity,state,sw,sh);presented++;if(nativeMovie)nativeMovies++;if(shared){sharedFrames++;if(sharedReadyFd>=0)asyncFrames++;}current();limitFrames();}return shown;}
        SharedOutputRead read(shared?activeShared->buffer:nullptr);const uint32_t* pixels=read.pixels;int stride=activeShared->stride;
        if(!pixels){resolve(state,w,h);pixels=resolved.data();stride=w;shared=false;}
        if(target!=softwareWindow){if(softwareWindow)ANativeWindow_release(softwareWindow);softwareWindow=target;ANativeWindow_setBuffersGeometry(softwareWindow,0,0,WINDOW_FORMAT_RGBA_8888);}else ANativeWindow_release(target);
        ANativeWindow_Buffer buffer{};int lockResult=ANativeWindow_lock(softwareWindow,&buffer,nullptr);if(lockResult!=0)throw std::runtime_error("Software HD window lock failed: "+std::to_string(lockResult));int left=(buffer.width-w)/2,top=(buffer.height-h)/2;if(left<0||top<0){ANativeWindow_unlockAndPost(softwareWindow);throw std::runtime_error("Software HD buffer dimensions changed");}
        auto* out=static_cast<uint32_t*>(buffer.bits);for(int y=0;y<buffer.height;y++){auto* row=out+size_t(y)*buffer.stride;if(y<top||y>=top+h)std::fill_n(row,buffer.width,0xff000000u);else{std::fill_n(row,left,0xff000000u);std::memcpy(row+left,pixels+size_t(y-top)*stride,size_t(w)*4);std::fill_n(row+left+w,buffer.width-left-w,0xff000000u);}}
        ANativeWindow_unlockAndPost(softwareWindow);remember(env,surface,identity,state,sw,sh);presented++;if(shared)sharedFrames++;return true;
    }
    jintArray capture(JNIEnv* env,const int* state){current();flush();auto [w,h]=scanout(state,false,Downsample{});GLuint fbo=0;glGenFramebuffers(1,&fbo);glBindFramebuffer(GL_FRAMEBUFFER,fbo);glFramebufferTexture2D(GL_FRAMEBUFFER,GL_COLOR_ATTACHMENT0,GL_TEXTURE_2D,frameTexture,0);if(glCheckFramebufferStatus(GL_FRAMEBUFFER)!=GL_FRAMEBUFFER_COMPLETE){glBindFramebuffer(GL_FRAMEBUFFER,0);glDeleteFramebuffers(1,&fbo);throw std::runtime_error("Scanout framebuffer incomplete");}std::vector<uint32_t> rgba(w*h);glReadPixels(0,0,w,h,GL_RGBA,GL_UNSIGNED_BYTE,rgba.data());glBindFramebuffer(GL_FRAMEBUFFER,0);glDeleteFramebuffers(1,&fbo);glCheck();std::vector<jint> argb(w*h);for(size_t i=0;i<rgba.size();i++){uint32_t v=rgba[i];argb[i]=int32_t((v&0xff00ff00u)|((v&255)<<16)|((v>>16)&255));}jintArray result=env->NewIntArray(w*h);if(result)env->SetIntArrayRegion(result,0,w*h,argb.data());return result;}
    void setOutputVsync(bool enabled){if(outputVsync!=enabled){outputVsync=enabled;windowSwapConfigured=false;}}
    void detachPresentation(){detachWindow();displayChanged=true;}
    bool beginWindow(JNIEnv* env,jobject surface){current();flush();NativeTiming::Scope measured(timing,NativeTiming::GL_WINDOW);ANativeWindow* requested=ANativeWindow_fromSurface(env,surface);if(!requested)return false;if(requested!=window){detachWindow();window=requested;EGLint format=0;eglGetConfigAttrib(display,config,EGL_NATIVE_VISUAL_ID,&format);ANativeWindow_setBuffersGeometry(window,0,0,format);windowSurface=eglCreateWindowSurface(display,config,window,nullptr);if(windowSurface==EGL_NO_SURFACE){detachWindow();return false;}}else ANativeWindow_release(requested);
        if((eglGetCurrentSurface(EGL_DRAW)!=windowSurface||eglGetCurrentSurface(EGL_READ)!=windowSurface)&&!eglMakeCurrent(display,windowSurface,windowSurface,context)){detachWindow();return false;}if(!windowSwapConfigured){eglSwapInterval(display,outputVsync||outputOptions.vsync?1:0);windowSwapConfigured=true;}
return true;}
    bool swapWindow(){NativeTiming::Scope measured(timing,NativeTiming::GL_SWAP);return eglSwapBuffers(display,windowSurface);}
    bool presentBlack(JNIEnv* env,jobject surface){if(!beginWindow(env,surface))return false;EGLint w=0,h=0;eglQuerySurface(display,windowSurface,EGL_WIDTH,&w);eglQuerySurface(display,windowSurface,EGL_HEIGHT,&h);glDisable(GL_SCISSOR_TEST);glViewport(0,0,w,h);glClearColor(0,0,0,1);glClear(GL_COLOR_BUFFER_BIT);if(!swapWindow()){detachWindow();return false;}displayChanged=true;presented++;return true;}
    bool present(JNIEnv* env,jobject surface,const int* state){NativeTiming::Scope measured(timing,NativeTiming::GLES_PRESENT);takeDownsample();if(!beginWindow(env,surface))return false;
        if(captureMode){flushHd();bool movie=(state[0]&0x200000)!=0;std::pair<int,int> captureSize;if(drawsHd(movie))captureSize=enhancedDimensions(state);else captureSize=scanout(state,movie);
            try{frameGen.init();frameGen.resize(captureSize.first,captureSize.second);}catch(const std::exception& error){frameGenError=error.what();frameGen.release();captureMode=0;captureFailed=true;}
            if(captureMode){if(captureReset)frameGen.reset();captureReset=false;frameGen.beginCapture();
                if(drawsHd(movie))drawEnhanced(state,true);else{glUseProgram(presentProgram);glActiveTexture(GL_TEXTURE0);glBindTexture(GL_TEXTURE_2D,frameTexture);glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_MIN_FILTER,GL_NEAREST);glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_MAG_FILTER,GL_NEAREST);glUniform1i(presentProgramUniforms.frameTexture,0);glUniform2f(presentProgramUniforms.dimensions,float(captureSize.first),float(captureSize.second));glBindVertexArray(vao);glDrawArrays(GL_TRIANGLES,0,3);}
                frameGen.endCapture(captureMode==2);fgLog.captured(captureMode==2);bindBuffers();glCheck();captureMode=0;captureFilter=state[7]!=0;displayChanged=true;return true;}}
        EGLint sw=0,sh=0;eglQuerySurface(display,windowSurface,EGL_WIDTH,&sw);eglQuerySurface(display,windowSurface,EGL_HEIGHT,&sh);if(unchanged(env,surface,window,state,sw,sh)){reusedFrames++;return true;}
        flushHd();GpuStageTimer::Scope gpuTime(gpuTimer,GpuStageTimer::OUTPUT);
        bool nativeMovie=(state[0]&0x200000)!=0;std::pair<int,int> size;if(drawsHd(nativeMovie)){flushHd();size=enhancedDimensions(state);}else size=scanout(state,nativeMovie);auto [width,height]=size;
        const int windowWidth=sw,windowHeight=sh;std::tie(sw,sh)=beginOutput(sw,sh);
        auto rect=psxDisplayRect(sw,sh,width,height,outputAspect,outputStretch,outputInteger,outputWindow);int dw=rect.w,dh=rect.h;glViewport(0,0,sw,sh);glClearColor(0,0,0,1);glClear(GL_COLOR_BUFFER_BIT);glViewport(rect.x,sh-rect.y-dh,dw,dh);if(drawsHd(nativeMovie))drawEnhanced(state,true);else{glUseProgram(presentProgram);glActiveTexture(GL_TEXTURE0);glBindTexture(GL_TEXTURE_2D,frameTexture);glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_MIN_FILTER,state[7]?GL_LINEAR:GL_NEAREST);glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_MAG_FILTER,state[7]?GL_LINEAR:GL_NEAREST);glUniform1i(presentProgramUniforms.frameTexture,0);glUniform2f(presentProgramUniforms.dimensions,float(width),float(height));glBindVertexArray(vao);glDrawArrays(GL_TRIANGLES,0,3);}glCheck();finishOutput(windowWidth,windowHeight);if(!swapWindow()){detachWindow();return false;}remember(env,surface,window,state,windowWidth,windowHeight);presented++;if(nativeMovie)nativeMovies++;limitFrames();return true;
    }
};
void failure(JNIEnv* env,const std::exception& e){env->ThrowNew(env->FindClass("java/lang/IllegalStateException"),e.what());}
HardwareGpu* gpu(jlong handle){return reinterpret_cast<HardwareGpu*>(handle);}
}
extern "C" JNIEXPORT void JNICALL Java_dev_psxlab_core_HardwareRasterizer_requestCaptureNative(JNIEnv*,jclass,jlong h,jboolean estimate,jboolean reset){gpu(h)->requestCapture(estimate,reset);}
extern "C" JNIEXPORT jboolean JNICALL Java_dev_psxlab_core_HardwareRasterizer_finishCaptureNative(JNIEnv*,jclass,jlong h){return gpu(h)->finishCapture();}
extern "C" JNIEXPORT jboolean JNICALL Java_dev_psxlab_core_HardwareRasterizer_presentGeneratedNative(JNIEnv* env,jclass,jlong h,jobject surface,jfloat t){try{return gpu(h)->presentFrameGen(env,surface,t);}catch(const std::exception& e){failure(env,e);return false;}}
extern "C" JNIEXPORT jstring JNICALL Java_dev_psxlab_core_HardwareRasterizer_frameGenerationErrorNative(JNIEnv* env,jclass,jlong h){return env->NewStringUTF(gpu(h)->frameGenError.c_str());}
extern "C" JNIEXPORT jlong JNICALL Java_dev_psxlab_core_HardwareRasterizer_create(JNIEnv* env,jclass,jint scale){try{return reinterpret_cast<jlong>(new HardwareGpu(scale));}catch(const std::exception& e){failure(env,e);return 0;}}
extern "C" JNIEXPORT void JNICALL Java_dev_psxlab_core_HardwareRasterizer_destroy(JNIEnv* env,jclass,jlong handle){gpu(handle)->releaseSurface(env);delete gpu(handle);}
extern "C" JNIEXPORT void JNICALL Java_dev_psxlab_core_HardwareRasterizer_verifyComputePathNative(JNIEnv* env,jclass,jlong handle){try{gpu(handle)->verifyComputePath();}catch(const std::exception& e){failure(env,e);}}
extern "C" JNIEXPORT void JNICALL Java_dev_psxlab_core_HardwareRasterizer_batchNative(JNIEnv* env,jclass,jlong handle,jintArray data,jintArray precision){try{int n=env->GetArrayLength(data);if(n<=0||n>2048)throw std::runtime_error("Invalid GPU batch length");int words[2048];env->GetIntArrayRegion(data,0,n,words);int corners[256],known=precision?std::min<int>(256,env->GetArrayLength(precision)):0;if(known)env->GetIntArrayRegion(precision,0,known,corners);if(!env->ExceptionCheck())gpu(handle)->batch(words,n,corners,known);}catch(const std::exception& e){failure(env,e);}}
extern "C" JNIEXPORT void JNICALL Java_dev_psxlab_core_HardwareRasterizer_readNative(JNIEnv* env,jclass,jlong handle,jintArray out){try{if(env->GetArrayLength(out)!=524288)throw std::runtime_error("Invalid VRAM readback size");gpu(handle)->readToJava(env,out);}catch(const std::exception& e){failure(env,e);}}
extern "C" JNIEXPORT void JNICALL Java_dev_psxlab_core_HardwareRasterizer_setNative(JNIEnv* env,jclass,jlong handle,jintArray in){try{if(env->GetArrayLength(in)!=524288)throw std::runtime_error("Invalid VRAM upload size");gpu(handle)->setFromJava(env,in);}catch(const std::exception& e){failure(env,e);}}
extern "C" JNIEXPORT void JNICALL Java_dev_psxlab_core_HardwareRasterizer_setDisplayNative(JNIEnv* env,jclass,jlong h,jintArray in,jintArray state,jlong revision){try{if(env->GetArrayLength(in)!=524288||env->GetArrayLength(state)!=8)throw std::runtime_error("Invalid software display upload");int values[8];env->GetIntArrayRegion(state,0,8,values);if(!env->ExceptionCheck())gpu(h)->setDisplayFromJava(env,in,values,revision);}catch(const std::exception& e){failure(env,e);}}
extern "C" JNIEXPORT void JNICALL Java_dev_psxlab_core_HardwareRasterizer_fillNative(JNIEnv* env,jclass,jlong h,jint c,jint xy,jint wh){try{gpu(h)->fill(c,xy,wh);}catch(const std::exception& e){failure(env,e);}}
extern "C" JNIEXPORT void JNICALL Java_dev_psxlab_core_HardwareRasterizer_holdNative(JNIEnv* env,jclass,jlong h,jboolean putBack){try{gpu(h)->hold(putBack);}catch(const std::exception& e){failure(env,e);}}
extern "C" JNIEXPORT void JNICALL Java_dev_psxlab_core_HardwareRasterizer_copyNative(JNIEnv* env,jclass,jlong h,jint a,jint b,jint wh,jint mask){try{gpu(h)->copy(a,b,wh,mask);}catch(const std::exception& e){failure(env,e);}}
extern "C" JNIEXPORT void JNICALL Java_dev_psxlab_core_HardwareRasterizer_uploadNative(JNIEnv* env,jclass,jlong h,jintArray input,jint start,jint x,jint y,jint w,jint total,jint mask){try{int n=env->GetArrayLength(input);if(n<1||n>512||w<1||w>1024||start<0||start>=total)throw std::runtime_error("Invalid GPU upload");int words[512];env->GetIntArrayRegion(input,0,n,words);if(!env->ExceptionCheck())gpu(h)->upload(words,n,start,x,y,w,total,mask);}catch(const std::exception& e){failure(env,e);}}
extern "C" JNIEXPORT void JNICALL Java_dev_psxlab_core_HardwareRasterizer_countNative(JNIEnv* env,jclass,jlong h,jboolean enabled){try{gpu(h)->setCounting(enabled);}catch(const std::exception& e){failure(env,e);}}
extern "C" JNIEXPORT jlong JNICALL Java_dev_psxlab_core_HardwareRasterizer_pixelsNative(JNIEnv* env,jclass,jlong h){try{return gpu(h)->pixels();}catch(const std::exception& e){failure(env,e);return 0;}}
extern "C" JNIEXPORT jboolean JNICALL Java_dev_psxlab_core_HardwareRasterizer_presentNative(JNIEnv* env,jclass,jlong h,jobject surface,jintArray state){try{if(env->GetArrayLength(state)!=8)throw std::runtime_error("Invalid display state");int values[8];env->GetIntArrayRegion(state,0,8,values);return !env->ExceptionCheck()&&gpu(h)->present(env,surface,values);}catch(const std::exception& e){failure(env,e);return false;}}
extern "C" JNIEXPORT jintArray JNICALL Java_dev_psxlab_core_HardwareRasterizer_captureNative(JNIEnv* env,jclass,jlong h,jintArray state){try{if(env->GetArrayLength(state)!=8)throw std::runtime_error("Invalid capture state");int values[8];env->GetIntArrayRegion(state,0,8,values);return env->ExceptionCheck()?nullptr:gpu(h)->capture(env,values);}catch(const std::exception& e){failure(env,e);return nullptr;}}
extern "C" JNIEXPORT jstring JNICALL Java_dev_psxlab_core_HardwareRasterizer_describeNative(JNIEnv* env,jclass,jlong h){return env->NewStringUTF(gpu(h)->description.c_str());}
// GPU totals: {status (0 unsupported, 1 collecting, 2 disabled), ns x5, spans x5, skipped, disjoint, frame-limit wait ns, waits, native draw calls, HD draw calls, HD batch breaks x4}.
extern "C" JNIEXPORT void JNICALL Java_dev_psxlab_core_HardwareRasterizer_gpuTimesNative(JNIEnv* env,jclass,jlong h,jlongArray out){int n=env->GetArrayLength(out);if(n!=15&&n!=17&&n!=21){env->ThrowNew(env->FindClass("java/lang/IllegalArgumentException"),"GPU time array length");return;}auto* g=gpu(h);jlong v[21];v[0]=g->gpuTimer.available.load();for(int i=0;i<5;i++){v[1+i]=g->gpuTimer.nanos[i].load();v[6+i]=g->gpuTimer.spans[i].load();}v[11]=g->gpuTimer.skipped.load();v[12]=g->gpuTimer.disjoint.load();v[13]=g->limitWaitNanos.load();v[14]=g->limitWaits.load();v[15]=g->nativeDrawCalls.load();v[16]=g->hdDrawCalls.load();for(int i=0;i<4;i++)v[17+i]=g->hdBreaks[i].load();env->SetLongArrayRegion(out,0,n,v);}
extern "C" JNIEXPORT void JNICALL Java_dev_psxlab_core_HardwareRasterizer_statsNative(JNIEnv* env,jclass,jlong h,jlongArray out){int n=env->GetArrayLength(out);if(n!=8&&n!=12&&n!=15){env->ThrowNew(env->FindClass("java/lang/IllegalArgumentException"),"Invalid GPU statistics");return;}jlong values[15];gpu(h)->stats(values);env->SetLongArrayRegion(out,0,n,values);}

extern "C" JNIEXPORT jboolean JNICALL Java_dev_psxlab_core_HardwareRasterizer_presentResolvedNative(JNIEnv* env,jclass,jlong h,jobject surface,jintArray state,jlong vk){try{if(env->GetArrayLength(state)!=8)throw std::runtime_error("Invalid HD display state");int values[8];env->GetIntArrayRegion(state,0,8,values);return !env->ExceptionCheck()&&gpu(h)->presentResolved(env,surface,values,vk);}catch(const std::exception& e){failure(env,e);return false;}}

extern "C" JNIEXPORT void JNICALL Java_dev_psxlab_core_HardwareRasterizer_configureWindowNative(JNIEnv*,jclass,jlong h,jfloat x,jfloat y,jfloat w,jfloat height){gpu(h)->configureWindow(x,y,w,height);}
extern "C" JNIEXPORT void JNICALL Java_dev_psxlab_core_HardwareRasterizer_configureTextureFilterNative(JNIEnv*,jclass,jint mode){psxTextureFilter.store(mode<0||mode>2?0:mode);}
extern "C" JNIEXPORT void JNICALL Java_dev_psxlab_core_HardwareRasterizer_configureOutputNative(JNIEnv*,jclass,jint turns,jboolean vsync){psxConfigureOutput(turns,vsync);}
extern "C" JNIEXPORT void JNICALL Java_dev_psxlab_core_HardwareRasterizer_configureDownsampleNative(JNIEnv*,jclass,jint mode,jint target){psxConfigureDownsample(mode,target);}
extern "C" JNIEXPORT void JNICALL Java_dev_psxlab_core_HardwareRasterizer_configureDisplayNative(JNIEnv*,jclass,jlong h,jfloat aspect,jboolean stretch,jboolean integerScale){gpu(h)->configureDisplay(aspect,stretch,integerScale);}

extern "C" JNIEXPORT void JNICALL Java_dev_psxlab_core_HardwareRasterizer_setVsyncNative(JNIEnv*,jclass,jlong h,jboolean enabled){gpu(h)->setOutputVsync(enabled);}
extern "C" JNIEXPORT void JNICALL Java_dev_psxlab_core_HardwareRasterizer_detachPresentationNative(JNIEnv*,jclass,jlong h){gpu(h)->detachPresentation();}
extern "C" JNIEXPORT jboolean JNICALL Java_dev_psxlab_core_HardwareRasterizer_presentBlackNative(JNIEnv* env,jclass,jlong h,jobject surface){try{return gpu(h)->presentBlack(env,surface);}catch(const std::exception& e){failure(env,e);return false;}}

extern "C" JNIEXPORT void JNICALL Java_dev_psxlab_core_HardwareRasterizer_setProfilingNative(JNIEnv*,jclass,jlong handle,jboolean enabled){gpu(handle)->profile(enabled);}
extern "C" JNIEXPORT jlongArray JNICALL Java_dev_psxlab_core_HardwareRasterizer_timingsNative(JNIEnv* env,jclass,jlong handle){return gpu(handle)->timings(env);}

extern "C" JNIEXPORT void JNICALL Java_dev_psxlab_core_HardwareRasterizer_texturesNative(JNIEnv* env,jclass,jlong h,jboolean enabled){try{gpu(h)->textures(enabled);}catch(const std::exception& e){failure(env,e);}}
extern "C" JNIEXPORT void JNICALL Java_dev_psxlab_core_HardwareRasterizer_replacementNative(JNIEnv* env,jclass,jlong h,jintArray pixels,jint iw,jint ih,jint x,jint y,jint w,jint height,jint mask){try{gpu(h)->replacement(env,pixels,iw,ih,x,y,w,height,mask);}catch(const std::exception& e){failure(env,e);}}
