// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 ARMSX1 contributors
// ArmSX1 (the PSX Lab engine) as a libretro core: the C++ engine (src/engine) behind RetroArch's video, audio, input, saves,
// save states, core options and disc control.
#include "libretro.h"
#include "engine/machine.h"
#include <algorithm>
#include <cstdarg>
#include <cstdio>
#include <cstring>
#include <dirent.h>
#include <memory>
#include <string>
#include <vector>

using namespace psxlab;

namespace {
retro_environment_t environ_cb;
retro_video_refresh_t video_cb;
retro_audio_sample_batch_t audio_batch_cb;
retro_input_poll_t input_poll_cb;
retro_input_state_t input_state_cb;
retro_log_printf_t log_cb;

std::unique_ptr<Machine> machine;
/** One disc for disc control: an image, and which disc of a multi-disc PBP. */
struct DiscEntry {std::string path;int index=0;};
std::vector<DiscEntry> discPaths;   // every disc of the game (M3U or multi-disc PBP), for disc control
unsigned discIndex=0;
bool trayOpen=false;
std::vector<uint32_t> frame;
int frameWidth=320,frameHeight=240;
bool lastPal=false;
int cropMode=0;
bool reportedError=false;
std::string systemDirectory;

void log(retro_log_level level,const char* format,...){
    char text[1024];va_list args;va_start(args,format);vsnprintf(text,sizeof text,format,args);va_end(args);
    if(log_cb)log_cb(level,"[ArmSX1] %s\n",text);else fprintf(stderr,"[ArmSX1] %s\n",text);
}

const char* option(const char* key){retro_variable v{key,nullptr};return environ_cb&&environ_cb(RETRO_ENVIRONMENT_GET_VARIABLE,&v)&&v.value?v.value:nullptr;}

void declareOptions(){
    static retro_core_option_v2_category categories[]={{nullptr,nullptr,nullptr}};
    static retro_core_option_v2_definition definitions[]={
        {"armsx1_cpu_mode","CPU execution","CPU execution","The ARM64 recompiler is fastest on Android and other ARM64 devices; elsewhere both use the cached interpreter. Applies when the game starts.",nullptr,nullptr,
            {{"recompiler","Recompiler"},{"cached","Cached interpreter"},{nullptr,nullptr}},"recompiler"},
        {"armsx1_overclock","CPU overclock","CPU overclock","Percent of the PlayStation's 33.8688 MHz CPU clock. Above 100% can smooth games that slow down; some games run too fast or break.",nullptr,nullptr,
            {{"100","100% (original)"},{"50","50%"},{"75","75%"},{"125","125%"},{"150","150%"},{"200","200%"},{"300","300%"},{"400","400%"},{nullptr,nullptr}},"100"},
        {"armsx1_crop","Crop TV border","Crop TV border","Hides the black border many games leave around the picture.",nullptr,nullptr,
            {{"off","Off"},{"small","Small"},{"large","Large"},{nullptr,nullptr}},"off"},
        {"armsx1_analog","Controller type","Controller type","DualShock starts in digital mode, as on a real console, and games that use the sticks switch it to analog. \"Analog at start\" turns the sticks on from the beginning for games that never ask.",nullptr,nullptr,
            {{"dualshock","DualShock (digital at start)"},{"dualshock_analog","DualShock (analog at start)"},{"digital","Digital pad"},{nullptr,nullptr}},"dualshock"},
        {nullptr,nullptr,nullptr,nullptr,nullptr,nullptr,{{nullptr,nullptr}},nullptr},
    };
    static retro_core_options_v2 options{categories,definitions};
    unsigned version=0;
    if(environ_cb(RETRO_ENVIRONMENT_GET_CORE_OPTIONS_VERSION,&version)&&version>=2)environ_cb(RETRO_ENVIRONMENT_SET_CORE_OPTIONS_V2,&options);
    else{
        static retro_variable legacy[]={
            {"armsx1_cpu_mode","CPU execution; recompiler|cached"},
            {"armsx1_overclock","CPU overclock; 100|50|75|125|150|200|300|400"},
            {"armsx1_crop","Crop TV border; off|small|large"},
            {"armsx1_analog","Controller type; dualshock|dualshock_analog|digital"},
            {nullptr,nullptr}};
        environ_cb(RETRO_ENVIRONMENT_SET_VARIABLES,legacy);
    }
}

void applyOptions(){
    if(!machine)return;
    const char* v;
    if((v=option("armsx1_overclock")))machine->setOverclock(atoi(v));
    if((v=option("armsx1_crop")))cropMode=strcmp(v,"small")==0?1:strcmp(v,"large")==0?2:0;
    if((v=option("armsx1_analog"))){
        bool changed=false;
        for(auto& pad:machine->pads){int type=strcmp(v,"digital")==0?1:0;bool analog=strcmp(v,"dualshock_analog")==0;if(pad.controllerType!=3&&(pad.controllerType!=type||pad.startAnalog!=analog)){pad.controllerType=type;pad.startAnalog=analog;changed=true;}}
        if(changed)machine->controllersChanged();
    }
}

std::vector<uint8_t> readFile(const std::string& path){
    FILE* f=fopen(path.c_str(),"rb");if(!f)return {};
    std::vector<uint8_t> data;fseek(f,0,SEEK_END);long size=ftell(f);fseek(f,0,SEEK_SET);
    if(size>0&&size<64*1024*1024){data.resize(size_t(size));if(fread(data.data(),1,data.size(),f)!=data.size())data.clear();}
    fclose(f);return data;
}

/** A BIOS from the system directory, the disc's region first (RetroArch's usual PlayStation names). */
std::vector<uint8_t> findBios(char region,std::string& used){
    static const char* america[]={"scph5501.bin","scph7001.bin","scph1001.bin","scph7003.bin","scph101.bin","scph7501.bin"};
    static const char* europe[]={"scph5502.bin","scph7002.bin","scph7502.bin","scph1002.bin","scph5552.bin"};
    static const char* japan[]={"scph5500.bin","scph7000.bin","scph3500.bin","scph3000.bin","scph1000.bin"};
    std::vector<const char*> order;
    auto add=[&](const char* const* names,size_t n){order.insert(order.end(),names,names+n);};
    constexpr size_t A=sizeof america/sizeof*america,E=sizeof europe/sizeof*europe,J=sizeof japan/sizeof*japan;
    if(region=='E'){add(europe,E);add(america,A);add(japan,J);}
    else if(region=='I'){add(japan,J);add(america,A);add(europe,E);}
    else{add(america,A);add(europe,E);add(japan,J);}
    // Names are matched without case: BIOS files are often upper case (SCPH1001.BIN) and storage may be case-sensitive.
    std::vector<std::string> present;
    if(DIR* dir=opendir(systemDirectory.c_str())){while(dirent* entry=readdir(dir))present.emplace_back(entry->d_name);closedir(dir);}
    auto lower=[](std::string s){for(char& c:s)c=char(tolower(static_cast<unsigned char>(c)));return s;};
    for(const char* name:order){
        for(const std::string& file:present){
            if(lower(file)!=name)continue;
            auto data=readFile(systemDirectory+"/"+file);
            if(data.size()==512*1024){used=file;return data;}
        }
    }
    return {};
}

/** The discs of an image: each disc of a multi-disc PBP, each image of an M3U (expanded the same way). */
std::vector<DiscEntry> discsOf(const std::string& path){
    std::string lower=path;for(char& c:lower)c=char(tolower(static_cast<unsigned char>(c)));
    if(lower.size()<4||lower.compare(lower.size()-4,4,".m3u")!=0){
        int count=1;try{count=discCountOf(path);}catch(const std::exception&){}
        std::vector<DiscEntry> discs;for(int i=0;i<count;i++)discs.push_back({path,i});return discs;
    }
    std::vector<DiscEntry> discs;FILE* f=fopen(path.c_str(),"rb");if(!f)return discs;
    std::string base=path.substr(0,path.find_last_of("/\\")+1);char line[2048];
    while(fgets(line,sizeof line,f)){
        std::string entry=line;while(!entry.empty()&&(entry.back()=='\n'||entry.back()=='\r'||entry.back()==' '))entry.pop_back();
        if(entry.empty()||entry[0]=='#')continue;
        bool absolute=entry[0]=='/'||entry[0]=='\\'||(entry.size()>1&&entry[1]==':');
        for(const DiscEntry& disc:discsOf(absolute?entry:base+entry))discs.push_back(disc);
    }
    fclose(f);return discs;
}

// ---- disc control ----
bool RETRO_CALLCONV setEjectState(bool ejected){
    if(!machine)return false;trayOpen=ejected;
    if(ejected)machine->ejectDisc();
    else if(discIndex<discPaths.size()){try{machine->swapDisc(openDisc(discPaths[discIndex].path,discPaths[discIndex].index));}catch(const std::exception& e){log(RETRO_LOG_ERROR,"%s",e.what());return false;}}
    return true;
}
bool RETRO_CALLCONV getEjectState(){return trayOpen;}
unsigned RETRO_CALLCONV getImageIndex(){return discIndex;}
bool RETRO_CALLCONV setImageIndex(unsigned index){if(!trayOpen)return false;if(index>discPaths.size())return false;discIndex=index;return true;}
unsigned RETRO_CALLCONV getNumImages(){return unsigned(discPaths.size());}
bool RETRO_CALLCONV replaceImageIndex(unsigned index,const retro_game_info* info){
    if(index>=discPaths.size())return false;
    if(!info)discPaths.erase(discPaths.begin()+index);else discPaths[index]=DiscEntry{info->path,0};
    return true;
}
bool RETRO_CALLCONV addImageIndex(){discPaths.emplace_back();return true;}
bool RETRO_CALLCONV getImagePath(unsigned index,char* path,size_t len){if(index>=discPaths.size())return false;snprintf(path,len,"%s",discPaths[index].path.c_str());return true;}
bool RETRO_CALLCONV getImageLabel(unsigned index,char* label,size_t len){
    if(index>=discPaths.size())return false;std::string name=discPaths[index].path;size_t slash=name.find_last_of("/\\");if(slash!=std::string::npos)name=name.substr(slash+1);
    bool shared=std::count_if(discPaths.begin(),discPaths.end(),[&](const DiscEntry& d){return d.path==discPaths[index].path;})>1;
    if(shared)name+=" (disc "+std::to_string(discPaths[index].index+1)+")";
    snprintf(label,len,"%s",name.c_str());return true;
}

void updateGeometry(bool force){
    bool pal=machine->pal();
    if(force||pal!=lastPal){
        lastPal=pal;retro_system_av_info info{};
        info.geometry={unsigned(frameWidth),unsigned(frameHeight),1024,512,4.0f/3.0f};
        info.timing={machine->fieldRate(),double(Spu::SampleRate)};
        environ_cb(RETRO_ENVIRONMENT_SET_SYSTEM_AV_INFO,&info);
    }
}
}  // namespace

extern "C" {
RETRO_API unsigned retro_api_version(void){return RETRO_API_VERSION;}
RETRO_API void retro_set_environment(retro_environment_t cb){
    environ_cb=cb;
    retro_log_callback logging{};if(cb(RETRO_ENVIRONMENT_GET_LOG_INTERFACE,&logging))log_cb=logging.log;
    bool noGame=false;cb(RETRO_ENVIRONMENT_SET_SUPPORT_NO_GAME,&noGame);
    declareOptions();
    static retro_disk_control_ext_callback disk{setEjectState,getEjectState,getImageIndex,setImageIndex,getNumImages,replaceImageIndex,addImageIndex,nullptr,getImagePath,getImageLabel};
    cb(RETRO_ENVIRONMENT_SET_DISK_CONTROL_EXT_INTERFACE,&disk);
    static const retro_controller_description pads[]={{"DualShock",RETRO_DEVICE_ANALOG},{"Digital pad",RETRO_DEVICE_JOYPAD},{"None",RETRO_DEVICE_NONE}};
    static const retro_controller_info ports[]={{pads,3},{pads,3},{nullptr,0}};
    cb(RETRO_ENVIRONMENT_SET_CONTROLLER_INFO,(void*)ports);
}
RETRO_API void retro_set_video_refresh(retro_video_refresh_t cb){video_cb=cb;}
RETRO_API void retro_set_audio_sample(retro_audio_sample_t){}
RETRO_API void retro_set_audio_sample_batch(retro_audio_sample_batch_t cb){audio_batch_cb=cb;}
RETRO_API void retro_set_input_poll(retro_input_poll_t cb){input_poll_cb=cb;}
RETRO_API void retro_set_input_state(retro_input_state_t cb){input_state_cb=cb;}
RETRO_API void retro_set_controller_port_device(unsigned port,unsigned device){
    if(!machine||port>1)return;
    machine->pads[port].controllerType=device==RETRO_DEVICE_NONE?3:device==RETRO_DEVICE_JOYPAD?1:0;
    machine->controllersChanged();
}

RETRO_API void retro_get_system_info(retro_system_info* info){
    memset(info,0,sizeof *info);
    info->library_name="ArmSX1";
    info->library_version="0.1.0";
    info->valid_extensions="chd|cue|bin|img|iso|pbp|m3u";
    info->need_fullpath=true;
    info->block_extract=false;
}
RETRO_API void retro_get_system_av_info(retro_system_av_info* info){
    info->geometry={unsigned(frameWidth),unsigned(frameHeight),1024,512,4.0f/3.0f};
    info->timing={machine?machine->fieldRate():53693175.0/(3412.5*263),double(Spu::SampleRate)};
}

RETRO_API void retro_init(void){
    const char* dir=nullptr;
    if(environ_cb&&environ_cb(RETRO_ENVIRONMENT_GET_SYSTEM_DIRECTORY,&dir)&&dir)systemDirectory=dir;else systemDirectory=".";
}
RETRO_API void retro_deinit(void){machine.reset();}
RETRO_API void retro_reset(void){if(machine){machine->reset();reportedError=false;}}

RETRO_API bool retro_load_game(const retro_game_info* game){
    if(!game||!game->path)return false;
    retro_pixel_format format=RETRO_PIXEL_FORMAT_XRGB8888;
    if(!environ_cb(RETRO_ENVIRONMENT_SET_PIXEL_FORMAT,&format)){log(RETRO_LOG_ERROR,"XRGB8888 is not supported by this frontend");return false;}
    discPaths=discsOf(game->path);discIndex=0;trayOpen=false;
    if(discPaths.empty()){log(RETRO_LOG_ERROR,"The playlist lists no discs");return false;}
    std::unique_ptr<SectorSource> disc;
    try{disc=openDisc(discPaths[0].path,discPaths[0].index);}catch(const std::exception& e){log(RETRO_LOG_ERROR,"Cannot open disc: %s",e.what());return false;}
    std::string biosName;auto bios=findBios(disc->region,biosName);
    if(bios.empty()){
        log(RETRO_LOG_ERROR,"No PlayStation BIOS found in %s (for example scph5501.bin, scph1001.bin or scph5502.bin)",systemDirectory.c_str());
        retro_message message{"ArmSX1 needs a PlayStation BIOS (such as scph5501.bin) in RetroArch's system folder.",600};
        environ_cb(RETRO_ENVIRONMENT_SET_MESSAGE,&message);
        return false;
    }
    MachineOptions options;
    if(const char* v=option("armsx1_cpu_mode"))options.recompile=strcmp(v,"cached")!=0;
    if(const char* v=option("armsx1_overclock"))options.overclock=atoi(v);
    try{machine=std::make_unique<Machine>(bios,options);}catch(const std::exception& e){log(RETRO_LOG_ERROR,"%s",e.what());return false;}
    log(RETRO_LOG_INFO,"BIOS %s, disc %s region %c, boot %s",biosName.c_str(),disc->serial.c_str(),disc->region,disc->bootPath.c_str());
    machine->insertDisc(std::move(disc));
    applyOptions();
    static retro_input_descriptor inputs[]={
#define PAD(port) \
        {port,RETRO_DEVICE_JOYPAD,0,RETRO_DEVICE_ID_JOYPAD_LEFT,"D-Pad Left"},{port,RETRO_DEVICE_JOYPAD,0,RETRO_DEVICE_ID_JOYPAD_UP,"D-Pad Up"}, \
        {port,RETRO_DEVICE_JOYPAD,0,RETRO_DEVICE_ID_JOYPAD_DOWN,"D-Pad Down"},{port,RETRO_DEVICE_JOYPAD,0,RETRO_DEVICE_ID_JOYPAD_RIGHT,"D-Pad Right"}, \
        {port,RETRO_DEVICE_JOYPAD,0,RETRO_DEVICE_ID_JOYPAD_B,"Cross"},{port,RETRO_DEVICE_JOYPAD,0,RETRO_DEVICE_ID_JOYPAD_A,"Circle"}, \
        {port,RETRO_DEVICE_JOYPAD,0,RETRO_DEVICE_ID_JOYPAD_X,"Triangle"},{port,RETRO_DEVICE_JOYPAD,0,RETRO_DEVICE_ID_JOYPAD_Y,"Square"}, \
        {port,RETRO_DEVICE_JOYPAD,0,RETRO_DEVICE_ID_JOYPAD_L,"L1"},{port,RETRO_DEVICE_JOYPAD,0,RETRO_DEVICE_ID_JOYPAD_R,"R1"}, \
        {port,RETRO_DEVICE_JOYPAD,0,RETRO_DEVICE_ID_JOYPAD_L2,"L2"},{port,RETRO_DEVICE_JOYPAD,0,RETRO_DEVICE_ID_JOYPAD_R2,"R2"}, \
        {port,RETRO_DEVICE_JOYPAD,0,RETRO_DEVICE_ID_JOYPAD_L3,"L3"},{port,RETRO_DEVICE_JOYPAD,0,RETRO_DEVICE_ID_JOYPAD_R3,"R3"}, \
        {port,RETRO_DEVICE_JOYPAD,0,RETRO_DEVICE_ID_JOYPAD_SELECT,"Select"},{port,RETRO_DEVICE_JOYPAD,0,RETRO_DEVICE_ID_JOYPAD_START,"Start"}, \
        {port,RETRO_DEVICE_ANALOG,RETRO_DEVICE_INDEX_ANALOG_LEFT,RETRO_DEVICE_ID_ANALOG_X,"Left Analog X"},{port,RETRO_DEVICE_ANALOG,RETRO_DEVICE_INDEX_ANALOG_LEFT,RETRO_DEVICE_ID_ANALOG_Y,"Left Analog Y"}, \
        {port,RETRO_DEVICE_ANALOG,RETRO_DEVICE_INDEX_ANALOG_RIGHT,RETRO_DEVICE_ID_ANALOG_X,"Right Analog X"},{port,RETRO_DEVICE_ANALOG,RETRO_DEVICE_INDEX_ANALOG_RIGHT,RETRO_DEVICE_ID_ANALOG_Y,"Right Analog Y"}
        PAD(0),PAD(1),
#undef PAD
        {0,0,0,0,nullptr}};
    environ_cb(RETRO_ENVIRONMENT_SET_INPUT_DESCRIPTORS,inputs);
    lastPal=machine->pal();reportedError=false;
    return true;
}
RETRO_API bool retro_load_game_special(unsigned,const retro_game_info*,size_t){return false;}
RETRO_API void retro_unload_game(void){machine.reset();discPaths.clear();}
RETRO_API unsigned retro_get_region(void){return machine&&machine->pal()?RETRO_REGION_PAL:RETRO_REGION_NTSC;}

RETRO_API void retro_run(void){
    if(!machine)return;
    bool updated=false;
    if(environ_cb(RETRO_ENVIRONMENT_GET_VARIABLE_UPDATE,&updated)&&updated)applyOptions();
    input_poll_cb();
    // PadState bits: Select L3 R3 Start Up Right Down Left L2 R2 L1 R1 Triangle Circle Cross Square.
    static const unsigned map[16]={RETRO_DEVICE_ID_JOYPAD_SELECT,RETRO_DEVICE_ID_JOYPAD_L3,RETRO_DEVICE_ID_JOYPAD_R3,RETRO_DEVICE_ID_JOYPAD_START,
        RETRO_DEVICE_ID_JOYPAD_UP,RETRO_DEVICE_ID_JOYPAD_RIGHT,RETRO_DEVICE_ID_JOYPAD_DOWN,RETRO_DEVICE_ID_JOYPAD_LEFT,
        RETRO_DEVICE_ID_JOYPAD_L2,RETRO_DEVICE_ID_JOYPAD_R2,RETRO_DEVICE_ID_JOYPAD_L,RETRO_DEVICE_ID_JOYPAD_R,
        RETRO_DEVICE_ID_JOYPAD_X,RETRO_DEVICE_ID_JOYPAD_A,RETRO_DEVICE_ID_JOYPAD_B,RETRO_DEVICE_ID_JOYPAD_Y};
    for(unsigned port=0;port<2;port++){
        int pressed=0;
        for(int i=0;i<16;i++)if(input_state_cb(port,RETRO_DEVICE_JOYPAD,0,map[i]))pressed|=1<<i;
        auto axis=[&](unsigned index,unsigned id){int v=input_state_cb(port,RETRO_DEVICE_ANALOG,index,id);return std::clamp((v+32768)>>8,0,255);};
        machine->pads[port].update(pressed,axis(RETRO_DEVICE_INDEX_ANALOG_RIGHT,RETRO_DEVICE_ID_ANALOG_X),axis(RETRO_DEVICE_INDEX_ANALOG_RIGHT,RETRO_DEVICE_ID_ANALOG_Y),
            axis(RETRO_DEVICE_INDEX_ANALOG_LEFT,RETRO_DEVICE_ID_ANALOG_X),axis(RETRO_DEVICE_INDEX_ANALOG_LEFT,RETRO_DEVICE_ID_ANALOG_Y));
    }
    if(!machine->runField()&&!reportedError){
        reportedError=true;log(RETRO_LOG_ERROR,"Emulation stopped: %s",machine->error.c_str());
        std::string text="ArmSX1 stopped: "+machine->error;retro_message message{text.c_str(),600};environ_cb(RETRO_ENVIRONMENT_SET_MESSAGE,&message);
    }
    int w=0,h=0;machine->bus.gpu.capture(frame,w,h,cropMode);
    if(w!=frameWidth||h!=frameHeight){frameWidth=w;frameHeight=h;retro_game_geometry geometry{unsigned(w),unsigned(h),1024,512,4.0f/3.0f};environ_cb(RETRO_ENVIRONMENT_SET_GEOMETRY,&geometry);}
    updateGeometry(false);
    video_cb(frame.data(),unsigned(w),unsigned(h),size_t(w)*4);
    auto& pcm=machine->bus.spu.output;
    for(size_t done=0;done<pcm.size()/2;){size_t n=audio_batch_cb(pcm.data()+done*2,pcm.size()/2-done);if(n==0)break;done+=n;}
    pcm.clear();
}

RETRO_API size_t retro_serialize_size(void){
    if(!machine)return 0;
    // States vary slightly in size (queued CD events, MDEC output); leave room so RetroArch's buffer always fits.
    return machine->saveState().size()+256*1024;
}
RETRO_API bool retro_serialize(void* data,size_t size){
    if(!machine)return false;
    try{auto state=machine->saveState();if(state.size()>size)return false;memcpy(data,state.data(),state.size());memset(static_cast<uint8_t*>(data)+state.size(),0,size-state.size());return true;}
    catch(const std::exception& e){log(RETRO_LOG_ERROR,"Save state failed: %s",e.what());return false;}
}
RETRO_API bool retro_unserialize(const void* data,size_t size){
    if(!machine)return false;
    try{machine->loadState(static_cast<const uint8_t*>(data),size);reportedError=false;return true;}
    catch(const std::exception& e){log(RETRO_LOG_ERROR,"Load state failed: %s",e.what());return false;}
}
RETRO_API void retro_cheat_reset(void){}
RETRO_API void retro_cheat_set(unsigned,bool,const char*){}

RETRO_API void* retro_get_memory_data(unsigned id){
    if(!machine)return nullptr;
    if(id==RETRO_MEMORY_SAVE_RAM)return machine->cards[0].data.data();
    if(id==RETRO_MEMORY_SYSTEM_RAM)return machine->bus.ram();
    return nullptr;
}
RETRO_API size_t retro_get_memory_size(unsigned id){
    if(!machine)return 0;
    if(id==RETRO_MEMORY_SAVE_RAM)return MemoryCard::Size;
    if(id==RETRO_MEMORY_SYSTEM_RAM)return 0x200000;
    return 0;
}
}  // extern "C"
