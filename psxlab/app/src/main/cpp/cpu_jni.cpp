// Original PSX Lab native MIPS-I core and coherent block cache.
#include <jni.h>
#include "native_timing.h"
#include "cpu_runner.h"
#include <stdexcept>
#include <limits>

namespace {
// The Java Bus as the CPU runner's host (cpu_runner.h). env is the calling thread's, set for each run.
struct JniHost {
    JNIEnv* env=nullptr;jobject bus;jmethodID clockMethod,finishMethod,readMethod,writeMethod,biosWaitMethod,cdWaitMethod;
    JniHost(JNIEnv* e,jobject b):env(e),bus(e->NewGlobalRef(b)){
        jclass cls=e->GetObjectClass(b);clockMethod=e->GetMethodID(cls,"nativeClock","(II)J");finishMethod=e->GetMethodID(cls,"nativeFinish","(II)J");readMethod=e->GetMethodID(cls,"nativeRead","(IIII)J");writeMethod=e->GetMethodID(cls,"nativeWrite","(IIIII)J");biosWaitMethod=e->GetMethodID(cls,"nativeBiosReadWaits","()I");cdWaitMethod=e->GetMethodID(cls,"nativeCdReadWaits","()I");e->DeleteLocalRef(cls);
    }
    uint64_t clockCall(jmethodID method,int elapsed,bool isolated){jvalue args[2]{};args[0].i=elapsed;args[1].i=int(isolated);return uint64_t(env->CallLongMethodA(bus,method,args));}
    uint64_t clock(int elapsed,bool isolated){return clockCall(clockMethod,elapsed,isolated);}
    uint64_t finish(int elapsed,bool isolated){return clockCall(finishMethod,elapsed,isolated);}
    uint64_t read(uint32_t address,int width,int elapsed,bool isolated){jvalue args[4]{};args[0].i=jint(address);args[1].i=width;args[2].i=elapsed;args[3].i=int(isolated);return uint64_t(env->CallLongMethodA(bus,readMethod,args));}
    uint64_t write(uint32_t address,int width,uint32_t value,int elapsed,bool isolated){jvalue args[5]{};args[0].i=jint(address);args[1].i=width;args[2].i=jint(value);args[3].i=elapsed;args[4].i=int(isolated);return uint64_t(env->CallLongMethodA(bus,writeMethod,args));}
    int biosReadWaits(){return env->CallIntMethod(bus,biosWaitMethod);}
    int cdReadWaits(){return env->CallIntMethod(bus,cdWaitMethod);}
    bool failed(){return env->ExceptionCheck();}
    void unsupported(const char* message){env->ThrowNew(env->FindClass("java/lang/UnsupportedOperationException"),message);}
};
struct CpuCore:JniHost,psxcpu::CpuRunner<JniHost,NativeTiming> {
    CpuCore(JNIEnv* e,jobject b,CpuState* state,uint8_t* mem,int options):JniHost(e,b),psxcpu::CpuRunner<JniHost,NativeTiming>(this,state,mem,options){}
    int run(JNIEnv* e,int budget,bool stopFrame){env=e;return psxcpu::CpuRunner<JniHost,NativeTiming>::run(budget,stopFrame);}
};
}

extern "C" JNIEXPORT jlong JNICALL Java_dev_psxlab_core_NativeCpu_create(JNIEnv* env,jclass,jobject bus,jobject state,jobject memory,jint options){
    auto* s=static_cast<CpuState*>(env->GetDirectBufferAddress(state));auto* mem=static_cast<uint8_t*>(env->GetDirectBufferAddress(memory));
    if(!s||!mem||env->GetDirectBufferCapacity(state)<jlong(sizeof(CpuState))||env->GetDirectBufferCapacity(memory)<0x291430){env->ThrowNew(env->FindClass("java/lang/IllegalArgumentException"),"Invalid native CPU shared buffers");return 0;}
    return reinterpret_cast<jlong>(new CpuCore(env,bus,s,mem,options));
}
extern "C" JNIEXPORT void JNICALL Java_dev_psxlab_core_NativeCpu_putBackRam(JNIEnv* env,jclass,jobject memory,jobject held){
    auto* live=static_cast<uint8_t*>(env->GetDirectBufferAddress(memory));auto* kept=static_cast<const uint8_t*>(env->GetDirectBufferAddress(held));
    if(live&&kept)psxcpu::putBackRam(live,kept);
}
extern "C" JNIEXPORT jint JNICALL Java_dev_psxlab_core_NativeCpu_runNative(JNIEnv* env,jclass,jlong handle,jint budget,jboolean stopFrame){return reinterpret_cast<CpuCore*>(handle)->run(env,budget,stopFrame);}
extern "C" JNIEXPORT void JNICALL Java_dev_psxlab_core_NativeCpu_destroy(JNIEnv* env,jclass,jlong handle){auto* core=reinterpret_cast<CpuCore*>(handle);if(core){env->DeleteGlobalRef(core->bus);delete core;}}
extern "C" JNIEXPORT jlongArray JNICALL Java_dev_psxlab_core_NativeCpu_statisticsNative(JNIEnv* env,jclass,jlong handle){auto* c=reinterpret_cast<CpuCore*>(handle);jlong values[]={jlong(c->compiled),jlong(c->jitInstructions),jlong(c->interpreted),jlong(c->cacheHits),jlong(c->linked),jlong(c->invalidations),jlong(c->bridges),jlong(c->compileFailures),jlong(c->revalidated),jlong(CpuCodePage::allocatedBytes.load(std::memory_order_relaxed)),jlong(c->changedPc),jlong(c->changedAddress),jlong(c->oldInstruction),jlong(c->newInstruction),jlong(c->cacheClears),jlong(c->cacheTrims)};jlongArray result=env->NewLongArray(16);env->SetLongArrayRegion(result,0,16,values);return result;}

extern "C" JNIEXPORT void JNICALL Java_dev_psxlab_core_NativeCpu_setProjectionNative(JNIEnv*,jclass,jlong handle,jint scale){reinterpret_cast<CpuCore*>(handle)->projectionScale=scale;}
extern "C" JNIEXPORT void JNICALL Java_dev_psxlab_core_NativeCpu_setOverclockNative(JNIEnv*,jclass,jlong handle,jint percent){auto* c=reinterpret_cast<CpuCore*>(handle);int value=percent<25?25:percent>1000?1000:int(percent);c->setOverclock(value);}

extern "C" JNIEXPORT void JNICALL Java_dev_psxlab_core_NativeCpu_setProfilingNative(JNIEnv*,jclass,jlong handle,jboolean enabled){auto* c=reinterpret_cast<CpuCore*>(handle);c->timing.enabled.store(enabled);}
// Register deltas since the previous call, top 8; VM (core) thread only, like every CpuCore access.
extern "C" JNIEXPORT jlongArray JNICALL Java_dev_psxlab_core_NativeCpu_registerDeltasNative(JNIEnv* env,jclass,jlong handle){auto values=reinterpret_cast<CpuCore*>(handle)->registers.deltas(8);jlongArray out=env->NewLongArray(jsize(values.size()));if(out)env->SetLongArrayRegion(out,0,jsize(values.size()),values.data());return out;}
extern "C" JNIEXPORT jlongArray JNICALL Java_dev_psxlab_core_NativeCpu_timingsNative(JNIEnv* env,jclass,jlong handle){return reinterpret_cast<CpuCore*>(handle)->timing.snapshot(env);}

extern "C" JNIEXPORT jlongArray JNICALL Java_dev_psxlab_core_NativeCpu_registersNative(JNIEnv* env,jclass,jlong handle){auto* c=reinterpret_cast<CpuCore*>(handle);auto values=c->registers.snapshot(c->timing.enabled.load());jlongArray out=env->NewLongArray(jsize(values.size()));if(out)env->SetLongArrayRegion(out,0,jsize(values.size()),reinterpret_cast<const jlong*>(values.data()));return out;}
