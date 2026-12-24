// Side-by-side 3D: the depth map's Java side (GPU worker, except configure and status).
#include "stereo_output.h"
#include <jni.h>
#include <mutex>
#include <string>

namespace psxstereo {
Settings& settings(){static Settings value;return value;}
namespace {Depth& depth(){static Depth value;return value;}Map shown;std::atomic<bool> flat{true};}
const Map& currentMap(){return shown;}
}
using namespace psxstereo;

extern "C" JNIEXPORT void JNICALL Java_dev_psxlab_core_StereoDepth_configureNative(JNIEnv*,jclass,jint layout,jfloat strength,jfloat popOut){auto& s=settings();s.strength=std::clamp(strength,0.0f,0.08f);s.popOut=std::clamp(popOut,0.0f,1.0f);s.layout=std::clamp(int(layout),0,3);}
extern "C" JNIEXPORT void JNICALL Java_dev_psxlab_core_StereoDepth_resetNative(JNIEnv*,jclass){depth().reset();shown=Map{};flat=true;}
extern "C" JNIEXPORT void JNICALL Java_dev_psxlab_core_StereoDepth_batchNative(JNIEnv* env,jclass,jintArray commands,jintArray depths,jint primitives){
    int length=env->GetArrayLength(commands);if(primitives<1||env->GetArrayLength(depths)<primitives*4)return;
    std::vector<jint> words(length),found(size_t(primitives)*4);env->GetIntArrayRegion(commands,0,length,words.data());env->GetIntArrayRegion(depths,0,primitives*4,found.data());
    if(!env->ExceptionCheck())depth().batch(words.data(),length,found.data(),primitives);
}
extern "C" JNIEXPORT void JNICALL Java_dev_psxlab_core_StereoDepth_fillNative(JNIEnv*,jclass,jint xy,jint wh){depth().fill(xy,wh);}
extern "C" JNIEXPORT void JNICALL Java_dev_psxlab_core_StereoDepth_uploadNative(JNIEnv*,jclass,jint x,jint y,jint w,jint h){if(w>0&&h>0)depth().upload(x,y,w,h);}
extern "C" JNIEXPORT void JNICALL Java_dev_psxlab_core_StereoDepth_copyNative(JNIEnv*,jclass,jint from,jint to,jint wh){depth().copy(from,to,wh);}
extern "C" JNIEXPORT void JNICALL Java_dev_psxlab_core_StereoDepth_prepareNative(JNIEnv* env,jclass,jintArray state){
    if(env->GetArrayLength(state)!=8)return;jint words[8];env->GetIntArrayRegion(state,0,8,words);
    shown=depth().prepare(words,settings().strength,settings().popOut);flat=shown.flat;
}
extern "C" JNIEXPORT jboolean JNICALL Java_dev_psxlab_core_StereoDepth_flatNative(JNIEnv*,jclass){return flat;}
