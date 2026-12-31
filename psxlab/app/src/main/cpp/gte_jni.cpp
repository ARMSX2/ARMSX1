#include <jni.h>
#include "gte_core.h"
extern "C" JNIEXPORT void JNICALL Java_dev_psxlab_core_NativeGte_executeNative(JNIEnv* env,jclass,jintArray registers,jint instruction,jint projectionScale){if(env->GetArrayLength(registers)!=64){env->ThrowNew(env->FindClass("java/lang/IllegalArgumentException"),"Invalid GTE state");return;}auto* state=static_cast<jint*>(env->GetPrimitiveArrayCritical(registers,nullptr));if(!state)return;GteCore core{state,state+32,0,false,int(projectionScale)};bool ok=core.execute(instruction);env->ReleasePrimitiveArrayCritical(registers,state,0);if(!ok)env->ThrowNew(env->FindClass("java/lang/UnsupportedOperationException"),"Unsupported GTE command");}

extern "C" JNIEXPORT jboolean JNICALL Java_dev_psxlab_core_Pgxp_recordNative(JNIEnv*,jclass,jboolean enabled){return pgxpEnable(enabled);}
extern "C" JNIEXPORT void JNICALL Java_dev_psxlab_core_Pgxp_fieldNative(JNIEnv*,jclass){if(auto* tables=pgxpTables.load())tables->stamp++;}
extern "C" JNIEXPORT jintArray JNICALL Java_dev_psxlab_core_Pgxp_matchNative(JNIEnv* env,jclass,jintArray commands,jintArray sources,jint primitives){
    auto* tables=pgxpTables.load();int length=env->GetArrayLength(commands);if(!tables||primitives<1||primitives>length||env->GetArrayLength(sources)<length)return nullptr;
    jintArray result=env->NewIntArray(primitives*4);if(!result)return nullptr;
    auto* words=static_cast<jint*>(env->GetPrimitiveArrayCritical(commands,nullptr));if(!words)return nullptr;
    auto* from=static_cast<jint*>(env->GetPrimitiveArrayCritical(sources,nullptr));auto* out=from?static_cast<jint*>(env->GetPrimitiveArrayCritical(result,nullptr)):nullptr;bool ok=false;
    if(out){ok=tables->match(words,from,length,out,primitives);env->ReleasePrimitiveArrayCritical(result,out,0);}
    if(from)env->ReleasePrimitiveArrayCritical(sources,from,JNI_ABORT);env->ReleasePrimitiveArrayCritical(commands,words,JNI_ABORT);return ok?result:nullptr;
}

extern "C" JNIEXPORT jboolean JNICALL Java_dev_psxlab_core_StereoDepth_recordNative(JNIEnv*,jclass,jboolean enabled){return gteDepthEnable(enabled);}
extern "C" JNIEXPORT void JNICALL Java_dev_psxlab_core_StereoDepth_fieldNative(JNIEnv*,jclass){gteDepthStamp.fetch_add(1);}
extern "C" JNIEXPORT jintArray JNICALL Java_dev_psxlab_core_StereoDepth_matchNative(JNIEnv* env,jclass,jintArray commands,jint primitives){
    int length=env->GetArrayLength(commands);if(primitives<1||primitives>length)return nullptr;
    jintArray result=env->NewIntArray(primitives*4);if(!result)return nullptr;
    auto* words=static_cast<jint*>(env->GetPrimitiveArrayCritical(commands,nullptr));if(!words)return nullptr;
    auto* out=static_cast<jint*>(env->GetPrimitiveArrayCritical(result,nullptr));bool ok=false;
    if(out){ok=gteDepthMatch(words,length,out,primitives);env->ReleasePrimitiveArrayCritical(result,out,0);}
    env->ReleasePrimitiveArrayCritical(commands,words,JNI_ABORT);return ok?result:nullptr;
}
