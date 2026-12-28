// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 ARMSX1 contributors
// Headless libretro frontend for testing the core without RetroArch:
//   retro_runner <core> <system dir> <game> <frames> <output prefix> [press-start-at-frame] [state-test]
// Writes <prefix>-<frame>.ppm every 60 frames and at the end, <prefix>.wav with the audio, and prints timing.
#include "libretro.h"
#include <chrono>
#include <cstdarg>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <string>
#include <vector>
#ifdef _WIN32
#include <windows.h>
#define LOAD(path) LoadLibraryA(path)
#define SYMBOL(lib,name) reinterpret_cast<void*>(GetProcAddress(static_cast<HMODULE>(lib),name))
#else
#include <dlfcn.h>
#define LOAD(path) dlopen(path,RTLD_NOW)
#define SYMBOL(lib,name) dlsym(lib,name)
#endif

static std::string systemDir;
static std::vector<uint32_t> lastFrame;static unsigned lastWidth=0,lastHeight=0;
static std::vector<int16_t> audio;
static int pressStart=-1,frameNumber=0;

static void RETRO_CALLCONV logger(retro_log_level level,const char* fmt,...){va_list a;va_start(a,fmt);fprintf(stderr,"core[%d]: ",int(level));vfprintf(stderr,fmt,a);va_end(a);}
static bool RETRO_CALLCONV environment(unsigned cmd,void* data){
    switch(cmd){
        case RETRO_ENVIRONMENT_GET_LOG_INTERFACE:static_cast<retro_log_callback*>(data)->log=logger;return true;
        case RETRO_ENVIRONMENT_GET_SYSTEM_DIRECTORY:case RETRO_ENVIRONMENT_GET_SAVE_DIRECTORY:*static_cast<const char**>(data)=systemDir.c_str();return true;
        case RETRO_ENVIRONMENT_SET_PIXEL_FORMAT:return *static_cast<retro_pixel_format*>(data)==RETRO_PIXEL_FORMAT_XRGB8888;
        case RETRO_ENVIRONMENT_GET_CORE_OPTIONS_VERSION:*static_cast<unsigned*>(data)=2;return true;
        case RETRO_ENVIRONMENT_GET_VARIABLE:{auto* v=static_cast<retro_variable*>(data);const char* env=getenv(v->key);v->value=env;return env!=nullptr;}
        case RETRO_ENVIRONMENT_GET_VARIABLE_UPDATE:*static_cast<bool*>(data)=false;return true;
        case RETRO_ENVIRONMENT_SET_MESSAGE:fprintf(stderr,"message: %s\n",static_cast<retro_message*>(data)->msg);return true;
        case RETRO_ENVIRONMENT_SET_GEOMETRY:case RETRO_ENVIRONMENT_SET_SYSTEM_AV_INFO:case RETRO_ENVIRONMENT_SET_CORE_OPTIONS_V2:case RETRO_ENVIRONMENT_SET_VARIABLES:
        case RETRO_ENVIRONMENT_SET_DISK_CONTROL_EXT_INTERFACE:case RETRO_ENVIRONMENT_SET_CONTROLLER_INFO:case RETRO_ENVIRONMENT_SET_INPUT_DESCRIPTORS:case RETRO_ENVIRONMENT_SET_SUPPORT_NO_GAME:return true;
        default:return false;
    }
}
static void RETRO_CALLCONV video(const void* data,unsigned w,unsigned h,size_t pitch){
    if(!data)return;lastWidth=w;lastHeight=h;lastFrame.resize(size_t(w)*h);
    for(unsigned y=0;y<h;y++)memcpy(&lastFrame[size_t(y)*w],static_cast<const uint8_t*>(data)+y*pitch,w*4);
}
static size_t RETRO_CALLCONV audioBatch(const int16_t* data,size_t frames){audio.insert(audio.end(),data,data+frames*2);return frames;}
static void RETRO_CALLCONV audioSample(int16_t,int16_t){}
static void RETRO_CALLCONV inputPoll(){}
static int16_t RETRO_CALLCONV inputState(unsigned port,unsigned device,unsigned,unsigned id){
    if(port==0&&device==RETRO_DEVICE_JOYPAD&&id==RETRO_DEVICE_ID_JOYPAD_START&&pressStart>=0&&frameNumber>=pressStart&&frameNumber<pressStart+6)return 1;
    if(port==0&&device==RETRO_DEVICE_JOYPAD&&id==RETRO_DEVICE_ID_JOYPAD_B&&pressStart>=0&&frameNumber>=pressStart+180&&(frameNumber-pressStart)%120<6)return 1;
    return 0;
}
static void writePpm(const std::string& path){
    FILE* f=fopen(path.c_str(),"wb");if(!f)return;fprintf(f,"P6\n%u %u\n255\n",lastWidth,lastHeight);
    for(uint32_t p:lastFrame){uint8_t rgb[3]={uint8_t(p>>16),uint8_t(p>>8),uint8_t(p)};fwrite(rgb,1,3,f);}fclose(f);
}
static void writeWav(const std::string& path){
    FILE* f=fopen(path.c_str(),"wb");if(!f)return;uint32_t bytes=uint32_t(audio.size()*2),rate=44100;
    auto u32=[&](uint32_t v){fwrite(&v,4,1,f);};auto u16=[&](uint16_t v){fwrite(&v,2,1,f);};
    fwrite("RIFF",1,4,f);u32(36+bytes);fwrite("WAVEfmt ",1,8,f);u32(16);u16(1);u16(2);u32(rate);u32(rate*4);u16(4);u16(16);fwrite("data",1,4,f);u32(bytes);
    fwrite(audio.data(),2,audio.size(),f);fclose(f);
}

int main(int argc,char** argv){
    if(argc<6){fprintf(stderr,"usage: retro_runner core system game frames prefix [start-frame] [state-test]\n");return 2;}
    void* lib=LOAD(argv[1]);if(!lib){fprintf(stderr,"cannot load core\n");return 1;}
    systemDir=argv[2];int frames=atoi(argv[4]);std::string prefix=argv[5];if(argc>6)pressStart=atoi(argv[6]);bool stateTest=argc>7;
#define F(name) auto name=reinterpret_cast<decltype(&::name)>(SYMBOL(lib,#name))
    F(retro_set_environment);F(retro_set_video_refresh);F(retro_set_audio_sample);F(retro_set_audio_sample_batch);F(retro_set_input_poll);F(retro_set_input_state);
    F(retro_init);F(retro_load_game);F(retro_run);F(retro_unload_game);F(retro_deinit);F(retro_get_system_av_info);F(retro_serialize_size);F(retro_serialize);F(retro_unserialize);
    retro_set_environment(environment);retro_set_video_refresh(video);retro_set_audio_sample(audioSample);retro_set_audio_sample_batch(audioBatch);retro_set_input_poll(inputPoll);retro_set_input_state(inputState);
    retro_init();
    retro_game_info game{argv[3],nullptr,0,nullptr};
    if(!retro_load_game(&game)){fprintf(stderr,"load failed\n");return 1;}
    retro_system_av_info av{};retro_get_system_av_info(&av);printf("fps %.3f rate %.0f\n",av.timing.fps,av.timing.sample_rate);
    auto started=std::chrono::steady_clock::now();
    std::vector<uint8_t> state;
    for(frameNumber=0;frameNumber<frames;frameNumber++){
        retro_run();
        if(stateTest&&frameNumber==frames/2){size_t n=retro_serialize_size();state.resize(n);printf("state %zu bytes: save %d\n",n,int(retro_serialize(state.data(),n)));}
        if((frameNumber+1)%300==0||frameNumber==frames-1){char name[32];snprintf(name,sizeof name,"-%05d.ppm",frameNumber+1);writePpm(prefix+name);}
    }
    double seconds=std::chrono::duration<double>(std::chrono::steady_clock::now()-started).count();
    printf("%d frames in %.2f s = %.1f fps (%.0f%% of real time), last frame %ux%u, audio %zu frames (%.1f s)\n",frames,seconds,frames/seconds,frames/seconds/av.timing.fps*100,lastWidth,lastHeight,audio.size()/2,audio.size()/2/44100.0);
    if(stateTest){
        printf("load %d\n",int(retro_unserialize(state.data(),state.size())));
        for(int i=0;i<120;i++)retro_run();writePpm(prefix+"-after-load.ppm");
    }
    writeWav(prefix+".wav");
    retro_unload_game();retro_deinit();
    return 0;
}
