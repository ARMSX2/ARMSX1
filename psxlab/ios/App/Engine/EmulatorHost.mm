#import "EmulatorHost.h"
#import "AppLog.h"
#import <AVFoundation/AVFoundation.h>
#include "engine/machine.h"
#include "frame_generation.h"
#include "FrameGenSchedule.h"
#include <algorithm>
#include <atomic>
#include <chrono>
#include <memory>
#include <mutex>
#include <thread>
#include <string>
#include <vector>

using namespace psxlab;

namespace {
/** Single-producer single-consumer stereo PCM ring between the emulation thread and the audio render thread. */
class AudioRing {
    static constexpr size_t Frames=16384;
    std::vector<int16_t> data=std::vector<int16_t>(Frames*2);
    std::atomic<size_t> head{0},tail{0};
public:
    std::atomic<uint64_t> underrunFrames{0},droppedFrames{0};
    size_t buffered()const{return tail.load(std::memory_order_acquire)-head.load(std::memory_order_acquire);}
    void push(const int16_t* pcm,size_t frames){
        size_t t=tail.load(std::memory_order_relaxed),h=head.load(std::memory_order_acquire);
        size_t room=Frames-(t-h);if(frames>room){droppedFrames+=frames-room;frames=room;}
        for(size_t i=0;i<frames;i++){size_t at=((t+i)%Frames)*2;data[at]=pcm[i*2];data[at+1]=pcm[i*2+1];}
        tail.store(t+frames,std::memory_order_release);
    }
    size_t pop(float* left,float* right,size_t frames){
        size_t h=head.load(std::memory_order_relaxed),t=tail.load(std::memory_order_acquire);
        size_t n=std::min(frames,t-h);
        for(size_t i=0;i<n;i++){size_t at=((h+i)%Frames)*2;left[i]=data[at]/32768.0f;right[i]=data[at+1]/32768.0f;}
        for(size_t i=n;i<frames;i++)left[i]=right[i]=0;
        if(n<frames)underrunFrames+=frames-n;
        head.store(h+n,std::memory_order_release);
        return n;
    }
    void clear(){head.store(tail.load());}
};

NSError* failure(NSString* text){return [NSError errorWithDomain:@"ArmSX1" code:1 userInfo:@{NSLocalizedDescriptionKey:text}];}

std::vector<uint8_t> readAll(NSString* path){
    NSData* data=[NSData dataWithContentsOfFile:path];
    if(!data)return {};
    const uint8_t* bytes=static_cast<const uint8_t*>(data.bytes);
    return std::vector<uint8_t>(bytes,bytes+data.length);
}

/** A 512 KiB BIOS, by RetroArch's usual names for the disc's region first, else any 512 KiB file. */
std::vector<uint8_t> findBios(NSString* directory,char region,NSString** used){
    NSArray<NSString*>* america=@[@"scph5501.bin",@"scph7001.bin",@"scph1001.bin",@"scph7003.bin",@"scph101.bin",@"scph7501.bin"];
    NSArray<NSString*>* europe=@[@"scph5502.bin",@"scph7002.bin",@"scph7502.bin",@"scph1002.bin",@"scph5552.bin"];
    NSArray<NSString*>* japan=@[@"scph5500.bin",@"scph7000.bin",@"scph3500.bin",@"scph3000.bin",@"scph1000.bin"];
    NSMutableArray<NSString*>* order=[NSMutableArray array];
    if(region=='E'){[order addObjectsFromArray:europe];[order addObjectsFromArray:america];[order addObjectsFromArray:japan];}
    else if(region=='I'){[order addObjectsFromArray:japan];[order addObjectsFromArray:america];[order addObjectsFromArray:europe];}
    else{[order addObjectsFromArray:america];[order addObjectsFromArray:europe];[order addObjectsFromArray:japan];}
    NSArray<NSString*>* files=[[NSFileManager defaultManager] contentsOfDirectoryAtPath:directory error:nil]?:@[];
    for(NSString* wanted in order)for(NSString* file in files){
        if([file.lowercaseString isEqualToString:wanted]){
            auto data=readAll([directory stringByAppendingPathComponent:file]);
            if(data.size()==512*1024){*used=file;return data;}
        }
    }
    for(NSString* file in files){
        auto data=readAll([directory stringByAppendingPathComponent:file]);
        if(data.size()==512*1024){*used=file;return data;}
    }
    return {};
}
}

@implementation EmulatorHost {
    std::unique_ptr<Machine> _machine;
    std::vector<std::vector<uint32_t>> _cheatGroups;
    std::mutex _machineLock;
    std::thread _thread;
    std::atomic<bool> _running,_paused;
    std::atomic<uint32_t> _buttons[8];
    std::atomic<int> _rumble[8];
    std::atomic<int> _mouseX,_mouseY,_mouseButtons;  // movement in 1/256 points
    std::atomic<int> _devices[2];                     // setDevice:port:
    std::atomic<uint32_t> _triggers[8];               // left, then right in the next byte
    std::atomic<float> _touchAimX,_touchAimY;
    std::atomic<int> _touchGun,_gunShot,_gunButtons;  // bits: 1 fire, 2 reload, 4 A, 8 B; _gunShot holds a quick tap for a few fields
    std::atomic<float> _crosshairX[2],_crosshairY[2];
    std::atomic<uint32_t> _sticks[8];   // lx | ly<<8 | rx<<16 | ry<<24
    std::atomic<bool> _analog;
    AudioRing _audio;
    AVAudioEngine* _audioEngine;
    std::mutex _frameLock;
    // The pictures of the latest field, shown one after another _frameSlot seconds apart from _frameTime: the
    // field itself, or with frame generation its in-between pictures (and then possibly the newest frame).
    std::vector<uint32_t> _frames[4];
    int _frameCount;
    double _frameSlot;
    std::chrono::steady_clock::time_point _frameTime;
    int _frameWidth,_frameHeight;
    std::atomic<uint64_t> _frameCounter;
    std::atomic<bool> _frameGeneration,_frameGenerationReset,_frameGenerationRunning,_frameGenerationPal,_smoothPicture;
    std::atomic<double> _displayHz;
    std::atomic<int> _frameGenerationCadence,_frameGenerationMultiple,_frameGenerationLimit,_cpuOverclock;
    std::atomic<uint64_t> _generatedShown;
    std::atomic<double> _fps;
    NSString* _savePath;
    NSString* _sharedCardPath;
    std::atomic<bool> _sharedCardInUse;  // a game wrote to memory card 2 this session
    NSString* _statePrefix;
    NSArray<NSString*>* _discPaths;
    std::vector<int> _discIndexes;   // which disc of a multi-disc PBP each entry is
    NSInteger _currentDisc;
    NSString* _failure;
    dispatch_queue_t _ioQueue;
    double _clockSeconds;
    std::atomic<double> _speed;
}

/** Every disc to offer: one per image, except a multi-disc PBP, which gives one entry per disc inside it. */
- (void)expandDiscs:(NSArray<NSString*>*)images{
    NSMutableArray<NSString*>* paths=[NSMutableArray array];_discIndexes.clear();
    for(NSString* image in images){
        int count=1;
        try{count=discCountOf(image.fileSystemRepresentation);}catch(const std::exception&){}
        for(int i=0;i<count;i++){[paths addObject:image];_discIndexes.push_back(i);}
    }
    _discPaths=paths;
}

+ (NSArray<NSString*>*)discsInPlaylist:(NSString*)path{
    NSString* text=[NSString stringWithContentsOfFile:path encoding:NSUTF8StringEncoding error:nil]?:[NSString stringWithContentsOfFile:path encoding:NSISOLatin1StringEncoding error:nil];
    NSMutableArray<NSString*>* discs=[NSMutableArray array];
    NSString* folder=[path stringByDeletingLastPathComponent];
    for(NSString* row in [text componentsSeparatedByCharactersInSet:[NSCharacterSet newlineCharacterSet]]){
        NSString* line=[row stringByTrimmingCharactersInSet:[NSCharacterSet whitespaceCharacterSet]];
        if(line.length&&[line characterAtIndex:0]==0xfeff)line=[line substringFromIndex:1];
        if(!line.length||[line hasPrefix:@"#"])continue;
        line=[line stringByReplacingOccurrencesOfString:@"\\" withString:@"/"];
        [discs addObject:[line hasPrefix:@"/"]?line:[[folder stringByAppendingPathComponent:line] stringByStandardizingPath]];
    }
    return discs;
}

+ (nullable NSString*)serialOfDisc:(NSString*)path{
    NSString* disc=path;
    if([path.pathExtension.lowercaseString isEqualToString:@"m3u"]){
        disc=nil;
        for(NSString* entry in [self discsInPlaylist:path])if([[NSFileManager defaultManager] fileExistsAtPath:entry]){disc=entry;break;}
        if(!disc)return nil;
    }
    try{auto source=openDisc(disc.fileSystemRepresentation);return source->serial.empty()?nil:[NSString stringWithUTF8String:source->serial.c_str()];}
    catch(const std::exception&){return nil;}
}

- (nullable instancetype)initWithDisc:(NSString*)requestedPath biosDirectory:(NSString*)biosDirectory saveDirectory:(NSString*)saveDirectory error:(NSError**)error{
    if(!(self=[super init]))return nil;
    [AppLog beginSession:[[requestedPath lastPathComponent] stringByDeletingPathExtension]];
    NSString* discPath=requestedPath;
    if([requestedPath.pathExtension.lowercaseString isEqualToString:@"m3u"]){
        NSArray<NSString*>* listed=[EmulatorHost discsInPlaylist:requestedPath];
        AppLogf("playlist %s: %lu image(s)",requestedPath.lastPathComponent.UTF8String,(unsigned long)listed.count);
        for(NSString* entry in listed)AppLogf("  %s%s",entry.lastPathComponent.UTF8String,[[NSFileManager defaultManager] fileExistsAtPath:entry]?"":" (MISSING)");
        [self expandDiscs:listed];
        if(!_discPaths.count){
            AppLogf("ERROR the playlist lists no discs");[AppLog endSession];
            if(error)*error=failure(@"The M3U playlist lists no discs.");return nil;
        }
        discPath=_discPaths.firstObject;
    }else [self expandDiscs:@[requestedPath]];
    if(_discPaths.count>1)AppLogf("%lu discs: change them from the pause menu",(unsigned long)_discPaths.count);
    NSNumber* bytes=[[NSFileManager defaultManager] attributesOfItemAtPath:discPath error:nil][NSFileSize];
    AppLogf("disc file %s (%s, %.1f MB)",discPath.lastPathComponent.UTF8String,discPath.pathExtension.uppercaseString.UTF8String,bytes.doubleValue/1048576.0);
    std::unique_ptr<SectorSource> disc;
    try{disc=openDisc(discPath.fileSystemRepresentation,_discIndexes.empty()?0:_discIndexes[0]);}
    catch(const std::exception& e){
        AppLogf("ERROR opening the disc: %s",e.what());[AppLog endSession];
        if(error)*error=failure([NSString stringWithFormat:@"Cannot open %@: %s",discPath.lastPathComponent,e.what()]);return nil;
    }
    AppLogf("disc serial %s, region %c, boot %s, %d sectors, %d track(s)",disc->serial.empty()?"unknown":disc->serial.c_str(),disc->region==' '?'?':disc->region,
        disc->bootPath.empty()?"unknown":disc->bootPath.c_str(),disc->sectorCount(),disc->lastTrack());
    NSString* biosName=nil;
    auto bios=findBios(biosDirectory,disc->region,&biosName);
    if(bios.empty()){
        NSArray* present=[[NSFileManager defaultManager] contentsOfDirectoryAtPath:biosDirectory error:nil]?:@[];
        AppLogf("ERROR no 512 KB BIOS in the BIOS folder (files there: %s)",[present componentsJoinedByString:@", "].UTF8String);[AppLog endSession];
        if(error)*error=failure(@"No PlayStation BIOS found. Import a BIOS (for example SCPH1001.BIN or SCPH5501.BIN) first.");return nil;
    }
    AppLogf("BIOS %s",biosName.UTF8String);
    MachineOptions options;
    options.recompile=false;  // iOS does not allow generated code without JIT; the cached interpreter is used.
    try{_machine=std::make_unique<Machine>(bios,options);}
    catch(const std::exception& e){AppLogf("ERROR starting the machine: %s",e.what());[AppLog endSession];if(error)*error=failure([NSString stringWithUTF8String:e.what()]);return nil;}
    _biosName=biosName;
    // Named after the playlist for a multi-disc game, so every disc shares one memory card and the save states.
    _gameName=[[requestedPath lastPathComponent] stringByDeletingPathExtension];
    _serial=disc->serial.empty()?_gameName:[NSString stringWithUTF8String:disc->serial.c_str()];
    _machine->insertDisc(std::move(disc));
    for(auto& b:_buttons)b=0;
    for(auto& r:_rumble)r=0;
    _mouseX=0;_mouseY=0;_mouseButtons=0;_touchAimX=0.5f;_touchAimY=0.5f;_touchGun=0;_gunShot=0;_gunButtons=0;
    for(auto& d:_devices)d=0;
    for(auto& t:_triggers)t=0;
    for(int i=0;i<2;i++){_crosshairX[i]=-1;_crosshairY[i]=-1;}
    for(auto& s:_sticks)s=0x80808080u;
    _analog=false;_running=false;_paused=false;_speed=1;_frameCounter=0;_fps=0;_frameWidth=_frameHeight=0;
    _frameCount=0;_frameSlot=1.0/60;_frameTime=std::chrono::steady_clock::now();
    _frameGeneration=false;_frameGenerationReset=false;_frameGenerationRunning=false;_frameGenerationPal=false;_smoothPicture=false;
    _displayHz=60;_frameGenerationCadence=1;_frameGenerationMultiple=1;_frameGenerationLimit=0;_generatedShown=0;_cpuOverclock=100;
    _ioQueue=dispatch_queue_create("armsx1.io",DISPATCH_QUEUE_SERIAL);
    [[NSFileManager defaultManager] createDirectoryAtPath:saveDirectory withIntermediateDirectories:YES attributes:nil error:nil];
    // One memory card per game, named after the file so discs of a game can share it through an M3U.
    _savePath=[saveDirectory stringByAppendingPathComponent:[_gameName stringByAppendingPathExtension:@"mcd"]];
    _statePrefix=[saveDirectory stringByAppendingPathComponent:_gameName];
    // Slot 2 is one card for every game, to move or share saves between them.
    _sharedCardPath=[saveDirectory stringByAppendingPathComponent:@"Shared Memory Card 2.mcd"];
    _sharedCardInUse=false;
    for(int slot=0;slot<2;slot++){
        NSString* path=slot==0?_savePath:_sharedCardPath;
        NSData* card=[NSData dataWithContentsOfFile:path];
        if(card.length==MemoryCard::Size){memcpy(_machine->cards[slot].data.data(),card.bytes,MemoryCard::Size);AppLogf("memory card %d: %s",slot+1,path.lastPathComponent.UTF8String);}
        else AppLogf("memory card %d: new formatted card %s%s",slot+1,path.lastPathComponent.UTF8String,card?" (existing file has the wrong size and is replaced on the next save)":"");
    }
    [[NSNotificationCenter defaultCenter] addObserver:self selector:@selector(audioInterrupted:) name:AVAudioSessionInterruptionNotification object:nil];
    [[NSNotificationCenter defaultCenter] addObserver:self selector:@selector(thermalChanged:) name:NSProcessInfoThermalStateDidChangeNotification object:nil];
    [[NSNotificationCenter defaultCenter] addObserver:self selector:@selector(memoryWarning:) name:@"UIApplicationDidReceiveMemoryWarningNotification" object:nil];
    return self;
}

- (void)dealloc{[[NSNotificationCenter defaultCenter] removeObserver:self];[self stop];}

- (void)audioInterrupted:(NSNotification*)note{
    NSUInteger type=[note.userInfo[AVAudioSessionInterruptionTypeKey] unsignedIntegerValue];
    if(type==AVAudioSessionInterruptionTypeBegan){AppLogf("audio interrupted by the system (call, alarm or another app)");return;}
    NSError* problem=nil;[[AVAudioSession sharedInstance] setActive:YES error:nil];
    BOOL ok=_paused.load()?YES:[_audioEngine startAndReturnError:&problem];
    AppLogf("audio interruption ended, restart %s %s",ok?"ok":"failed:",ok?"":problem.localizedDescription.UTF8String);
}
- (void)thermalChanged:(NSNotification*)note{AppLogf("thermal state now %ld (0 nominal, 1 fair, 2 serious, 3 critical)",(long)[NSProcessInfo processInfo].thermalState);}
- (void)memoryWarning:(NSNotification*)note{AppLogf("iOS memory warning");}

- (NSString*)failure{std::lock_guard<std::mutex> lock(_machineLock);return _failure;}
- (double)framesPerSecond{return _fps.load();}
- (uint64_t)frameCounter{return _frameCounter.load();}
- (BOOL)isPaused{return _paused.load();}
- (void)setPaused:(BOOL)paused{
    if(_paused.load()!=bool(paused))AppLogf("%s",paused?"paused":"resumed");
    _paused=paused;
    if(paused){[self flushMemoryCard];[_audioEngine pause];}
    else{_audio.clear();_frameGenerationReset=true;[_audioEngine startAndReturnError:nil];}
}
- (BOOL)frameGeneration{return _frameGeneration.load();}
- (void)setFrameGeneration:(BOOL)on{
    if(_frameGeneration.load()==bool(on))return;
    _frameGeneration=on;_frameGenerationReset=true;
    AppLogf("frame generation %s",on?"on":"off");
}
- (NSInteger)frameGenerationMultiplier{return _frameGenerationLimit.load();}
- (void)setFrameGenerationMultiplier:(NSInteger)multiplier{
    int limit=multiplier>=2&&multiplier<=4?int(multiplier):0;
    if(_frameGenerationLimit.exchange(limit)==limit)return;
    AppLogf("frame generation multiplier %s",limit?[NSString stringWithFormat:@"%dx",limit].UTF8String:"max");
}
- (NSInteger)cpuOverclock{return _cpuOverclock.load();}
- (void)setCpuOverclock:(NSInteger)percent{
    int value=int(std::clamp(percent,NSInteger(100),NSInteger(400)));
    if(_cpuOverclock.exchange(value)==value)return;
    {std::lock_guard<std::mutex> lock(_machineLock);_machine->setOverclock(value);}
    AppLogf("CPU overclock %d%%",value);
}
- (BOOL)smoothPicture{return _smoothPicture.load();}
- (void)setSmoothPicture:(BOOL)smooth{_smoothPicture=smooth;}
- (double)displayRefreshRate{return _displayHz.load();}
- (void)setDisplayRefreshRate:(double)hz{
    if(!(hz>0)||_displayHz.load()==hz)return;
    _displayHz=hz;_frameGenerationReset=true;
    AppLogf("display refreshes at %.0f Hz",hz);
}
- (NSString*)frameGenerationStatus{
    if(!_frameGeneration.load())return @"Frame generation is off.";
    if(_speed.load()!=1)return @"Frame generation pauses during fast-forward.";
    if(!_frameGenerationRunning.load())return @"Frame generation starts with the next picture.";
    int cadence=_frameGenerationCadence.load(),multiple=_frameGenerationMultiple.load(),limit=_frameGenerationLimit.load();
    int pictures=psxfg::Schedule::picturesFor(cadence*multiple,limit),between=pictures-1;
    double game=_frameGenerationPal.load()?50:60;
    NSString* rate=[NSString stringWithFormat:@"game at %.0f fps, display %@",game/cadence,
        multiple>1?[NSString stringWithFormat:@"%.0f Hz",game*multiple]:@"at the game's rate"];
    if(between<=0)return [NSString stringWithFormat:@"Frame generation is on, nothing to fill: %@. In-between pictures appear when a game runs at 30 or 20 fps, or on a 120 Hz screen.",rate];
    return [NSString stringWithFormat:@"Frame generation is active: %@, %d in-between picture%@ per game frame%@, %llu shown.",
        rate,between,between==1?@"":@"s",limit>pictures?[NSString stringWithFormat:@" (this screen cannot reach %d×)",limit]:@"",(unsigned long long)_generatedShown.load()];
}
- (double)speed{return _speed.load();}
- (void)setSpeed:(double)speed{
    if(speed<0)speed=1;
    if(_speed.load()==speed)return;
    _speed=speed;
    if(speed==1)_audio.clear();
    AppLogf("%s",speed==1?"normal speed":speed==0?"fast-forward: unlimited":[NSString stringWithFormat:@"fast-forward: %gx",speed].UTF8String);
}
- (NSInteger)multitapMask{std::lock_guard<std::mutex> lock(_machineLock);return _machine->multitapMask();}
- (void)setMultitapMask:(NSInteger)mask{std::lock_guard<std::mutex> lock(_machineLock);_machine->setMultitap(unsigned(mask)&3);}
- (BOOL)analogController{return _analog.load();}
- (void)setAnalogController:(BOOL)analog{
    _analog=analog;std::lock_guard<std::mutex> lock(_machineLock);
    // Start in analog mode, but let a game switch it off (as a DualShock with its Analog button pressed).
    for(auto& pad:_machine->pads){pad.startAnalog=analog;pad.forceAnalog=false;}
    _machine->controllersChanged();
    AppLogf("controller: %s",analog?"DualShock analog mode":"DualShock digital mode");
}

- (void)setDevice:(NSInteger)device port:(NSInteger)port{
    if(port<1||port>2)return;
    std::lock_guard<std::mutex> lock(_machineLock);
    // A multitap takes the whole port.
    int wanted=device>=0&&device<=3&&!(_machine->multitapMask()&unsigned(port))?int(device):0;
    if(_devices[port-1].load()==wanted)return;
    static const int types[4]={0,4,5,6};static const char* names[4]={"controller","PlayStation Mouse","neGcon","GunCon light gun"};
    _devices[port-1]=wanted;_mouseX=0;_mouseY=0;_mouseButtons=0;_gunShot=0;_crosshairX[port-1]=-1;
    auto& pad=_machine->pads[port-1];
    pad.controllerType=types[wanted];pad.mouseX=pad.mouseY=pad.mouseButtons=0;pad.gunX=1;pad.gunY=10;pad.gunButtons=0;
    _machine->controllersChanged();
    AppLogf("port %ld: %s",long(port),names[wanted]);
}
- (void)setLeftTrigger:(float)left right:(float)right port:(NSInteger)port{
    if(port<0||port>7)return;auto pull=[](float v){return uint32_t(std::clamp(int(lroundf(v*255)),0,255));};
    _triggers[port]=pull(left)|pull(right)<<8;
}
- (void)aimGunX:(float)x y:(float)y firing:(BOOL)firing reload:(BOOL)reload{
    if(firing){_touchAimX=x;_touchAimY=y;}
    int bits=(firing?1:0)|(reload?2:0),before=_touchGun.exchange(bits);
    // A tap can be over before the game next looks at the gun: hold it for a few fields.
    if(bits&~before)_gunShot=(reload?2:1)|(4<<8);
}
- (void)setGunA:(BOOL)a b:(BOOL)b reload:(BOOL)reload{_gunButtons=(a?4:0)|(b?8:0)|(reload?2:0);}
- (CGPoint)gunCrosshairForPort:(NSInteger)port{
    if(port<1||port>2)return CGPointMake(-1,-1);
    return CGPointMake(_crosshairX[port-1].load(),_crosshairY[port-1].load());
}
- (void)moveMouseX:(float)x y:(float)y{_mouseX+=int(lroundf(x*256));_mouseY+=int(lroundf(y*256));}
- (void)setMouseLeft:(BOOL)left right:(BOOL)right{_mouseButtons=(left?1:0)|(right?2:0);}
- (float)rumbleForPort:(NSInteger)port{return port<0||port>7||_paused.load()?0:_rumble[port].load()/255.0f;}
/** Once per field, with the machine locked: the mouse, and where each light gun points. `aim` is kept between fields. */
- (void)movePointers:(float(*)[2])aim{
    // Whole counts now; the fraction stays for the next field.
    auto take=[](std::atomic<int>& total){int whole=total.load()/256;total-=whole*256;return whole;};
    int dx=take(_mouseX),dy=take(_mouseY),buttons=_mouseButtons.load();
    int shot=_gunShot.load(),touch=_touchGun.load()|_gunButtons.load();
    if(shot>>8){touch|=shot&3;_gunShot=(shot>>8)>1?(shot&255)|(((shot>>8)-1)<<8):0;}
    bool mouseUsed=false,touchUsed=false;
    for(int i=0;i<2;i++)if(_devices[i].load()==1&&!mouseUsed){
        _machine->pads[i].moveMouse(dx,dy);_machine->pads[i].mouseButtons=buttons;mouseUsed=true;
    }
    for(int i=0;i<2;i++){
        if(_devices[i].load()!=3)continue;
        auto& pad=_machine->pads[i];float& x=aim[i][0];float& y=aim[i][1];
        // The port's player: stick to aim, Cross or R2 to fire, Circle to reload, Triangle or Start for A, Square for B.
        bool fire=(pad.pressed&(0x4000|0x200))!=0,reload=(pad.pressed&0x2000)!=0,a=(pad.pressed&(0x1000|8))!=0,b=(pad.pressed&0x8000)!=0;
        auto tilt=[](int v){float t=(v-128)/127.0f;return std::fabs(t)<0.15f?0.0f:t*0.02f;};
        float mx=tilt(pad.leftX),my=tilt(pad.leftY);
        if(!mouseUsed){mx+=dx/640.0f;my+=dy/480.0f;fire|=(buttons&1)!=0;reload|=(buttons&2)!=0;mouseUsed=true;}
        if(mx!=0||my!=0){
            x=std::clamp(x+mx,0.0f,1.0f);y=std::clamp(y+my,0.0f,1.0f);
            _crosshairX[i]=x;_crosshairY[i]=y;
        }
        if(!touchUsed){
            touchUsed=true;
            if(touch&1){x=_touchAimX.load();y=_touchAimY.load();fire=true;_crosshairX[i]=-1;}
            reload|=(touch&2)!=0;a|=(touch&4)!=0;b|=(touch&8)!=0;
        }
        if(reload){pad.gunX=1;pad.gunY=10;}else _machine->bus.gpu.beam(x,y,pad.gunX,pad.gunY);
        // A shot past the edge leaves the aim at the edge for the stick.
        x=std::clamp(x,0.0f,1.0f);y=std::clamp(y,0.0f,1.0f);
        pad.gunButtons=(fire||reload?1:0)|(a?2:0)|(b?4:0);
    }
}
/** Where player `port` is plugged in: players after the mouse move up one place. -1 when there is no port left. */
- (int)padForPlayer:(int)port{
    int players=_machine->playerCount();
    int at=_devices[0].load()==1?0:_devices[1].load()==1?((_machine->multitapMask()&1)?4:1):players;
    int pad=port<at?port:port+1;
    return pad<players?pad:-1;
}

- (void)setButtons:(NSUInteger)buttons port:(NSInteger)port{if(port>=0&&port<8)_buttons[port]=uint32_t(buttons);}
static uint32_t axis(float v){return uint32_t(std::clamp(int(lroundf((v+1.0f)*127.5f)),0,255));}
- (void)setLeftStickX:(float)x y:(float)y port:(NSInteger)port{
    if(port<0||port>7)return;uint32_t s=_sticks[port];_sticks[port]=(s&0xffff0000u)|axis(x)|(axis(y)<<8);
}
- (void)setRightStickX:(float)x y:(float)y port:(NSInteger)port{
    if(port<0||port>7)return;uint32_t s=_sticks[port];_sticks[port]=(s&0x0000ffffu)|(axis(x)<<16)|(axis(y)<<24);
}

- (void)startAudio{
    _audioEngine=[[AVAudioEngine alloc] init];
    [[AVAudioSession sharedInstance] setCategory:AVAudioSessionCategoryPlayback withOptions:AVAudioSessionCategoryOptionMixWithOthers error:nil];
    [[AVAudioSession sharedInstance] setPreferredIOBufferDuration:0.01 error:nil];
    [[AVAudioSession sharedInstance] setActive:YES error:nil];
    AVAudioFormat* format=[[AVAudioFormat alloc] initWithCommonFormat:AVAudioPCMFormatFloat32 sampleRate:Spu::SampleRate channels:2 interleaved:NO];
    AudioRing* ring=&_audio;
    AVAudioSourceNode* source=[[AVAudioSourceNode alloc] initWithFormat:format renderBlock:^OSStatus(BOOL*,const AudioTimeStamp*,AVAudioFrameCount frames,AudioBufferList* output){
        float* left=static_cast<float*>(output->mBuffers[0].mData);
        float* right=output->mNumberBuffers>1?static_cast<float*>(output->mBuffers[1].mData):left;
        ring->pop(left,right,frames);
        return noErr;
    }];
    [_audioEngine attachNode:source];
    [_audioEngine connect:source to:_audioEngine.mainMixerNode format:format];
    NSError* problem=nil;
    if([_audioEngine startAndReturnError:&problem])AppLogf("audio: %.0f Hz output, %.1f ms buffer",[AVAudioSession sharedInstance].sampleRate,[AVAudioSession sharedInstance].IOBufferDuration*1000);
    else AppLogf("ERROR audio did not start: %s",problem.localizedDescription.UTF8String);
}

- (void)start{
    if(_running)return;
    [self startAudio];
    _running=true;
    AppLogf("emulation started");
    _thread=std::thread([self]{[self emulationLoop];});
}

- (void)stop{
    if(!_running)return;
    _running=false;
    if(_thread.joinable())_thread.join();
    [_audioEngine stop];
    [self flushMemoryCard];
    dispatch_sync(_ioQueue,^{});
    AppLogf("emulation stopped after %.0f s; audio underrun %.2f s, dropped %.2f s in total",_clockSeconds,_audio.underrunFrames/44100.0,_audio.droppedFrames/44100.0);
    [AppLog endSession];
}

- (void)emulationLoop{
    using clock=std::chrono::steady_clock;
    auto next=clock::now();
    auto measured=clock::now();int fields=0;
    int slowFields=0;double slowest=0;size_t minQueued=SIZE_MAX,maxQueued=0;uint64_t underrunMark=_audio.underrunFrames,droppedMark=_audio.droppedFrames;
    auto started=clock::now();std::string lastMode;uint32_t seenButtons=0;bool seenLeftStick=false,seenRightStick=false;
    std::vector<uint32_t> picture;int width=0,height=0;
    int cardQuiet[2]={-1,-1};
    float aim[2][2]={{0.5f,0.5f},{0.5f,0.5f}};
    // Frame generation, on this thread: the schedule decides per field, CpuFrameGen makes the pictures.
    psxfg::Schedule schedule;psxfg::CpuFrameGen frameGen;bool generating=false;
    frameGen.threads=std::clamp(int([NSProcessInfo processInfo].activeProcessorCount)-2,1,4);
    std::vector<uint32_t> between[4];
    int gpuStatus=0,displayX=0,displayY=0;bool pal=false;
    while(_running){
        if(_paused){std::this_thread::sleep_for(std::chrono::milliseconds(10));next=clock::now();continue;}
        double rate;
        {
            std::lock_guard<std::mutex> lock(_machineLock);
            seenButtons|=_buttons[0];
            {uint32_t s=_sticks[0];auto off=[](uint32_t v){return v<96||v>160;};if(off(s&255)||off((s>>8)&255))seenLeftStick=true;if(off((s>>16)&255)||off(s>>24))seenRightStick=true;}
            for(int port=0;port<_machine->playerCount();port++){
                uint32_t s=_sticks[port];int place=[self padForPlayer:port];
                if(place<0)continue;
                uint32_t pulls=_triggers[port];
                _machine->playerPad(place).leftTrigger=int(pulls&255);_machine->playerPad(place).rightTrigger=int(pulls>>8);
                _machine->playerPad(place).update(int(_buttons[port]),int((s>>16)&255),int(s>>24),int(s&255),int((s>>8)&255));
            }
            [self movePointers:aim];
            auto fieldStart=clock::now();
            for(const auto& group:_cheatGroups){
                bool skip=false;unsigned repeats=0,step=0,delta=0;
                for(size_t i=0;i+1<group.size();i+=2){
                    if(skip){skip=false;continue;}
                    unsigned type=group[i]>>24,address=group[i]&0xffffff,value=group[i+1];
                    if(type==0x50){repeats=(address>>8)&255;step=address&255;delta=value;continue;}
                    if(type==0x30||type==0x80){
                        unsigned width=type==0x30?1:2,count=repeats?repeats:1;
                        for(unsigned n=0;n<count;n++){if(address<=0x200000-width)_machine->bus.patchRam(address,value,width);if(repeats){address+=step;value+=delta;}}
                        repeats=0;continue;
                    }
                    unsigned width=type>=0xe0?1:2;
                    if(address>0x200000-width){skip=true;continue;}
                    unsigned actual=_machine->bus.ram()[address];if(width==2)actual|=unsigned(_machine->bus.ram()[address+1])<<8;
                    value&=width==1?255:65535;
                    switch(type&3){case 0:skip=actual!=value;break;case 1:skip=actual==value;break;case 2:skip=actual>=value;break;default:skip=actual<=value;break;}
                }
            }
            if(!_machine->runField()&&!_failure){_failure=[NSString stringWithUTF8String:_machine->error.c_str()];AppLogf("ERROR emulation stopped: %s",_machine->error.c_str());}
            for(int port=0;port<8;port++){
                int place=port<_machine->playerCount()?[self padForPlayer:port]:-1,level=0;
                // The small motor is only on or off, and weaker than the large one at full speed.
                if(place>=0){auto& pad=_machine->playerPad(place);level=std::max(pad.largeMotor,pad.smallMotor?110:0);}
                _rumble[port]=_failure?0:level;
            }
            double spent=std::chrono::duration<double>(clock::now()-fieldStart).count();
            if(spent>1.0/_machine->fieldRate())slowFields++;
            slowest=std::max(slowest,spent);
            _machine->bus.gpu.capture(picture,width,height,0);
            gpuStatus=_machine->bus.gpu.status();displayX=_machine->bus.gpu.displayStartX();displayY=_machine->bus.gpu.displayStartY();pal=_machine->pal();
            auto& pcm=_machine->bus.spu.output;
            // Keep latency bounded: beyond ~180 ms queued, drop audio rather than fall further behind.
            if(_speed.load()==1&&_audio.buffered()<8000)_audio.push(pcm.data(),pcm.size()/2);
            pcm.clear();
            rate=_machine->fieldRate();
            // Write the card once it has been quiet for half a second, so a save in progress is written whole.
            for(int slot=0;slot<2;slot++){
                MemoryCard& card=_machine->cards[slot];int& quiet=cardQuiet[slot];
                if(card.dirty){card.dirty=false;quiet=30;if(slot==1)_sharedCardInUse=true;}
                if(quiet>0&&--quiet==0){
                    quiet=-1;AppLogf("memory card %d changed by the game, saved",slot+1);
                    NSData* data=[NSData dataWithBytes:card.data.data() length:MemoryCard::Size];NSString* path=slot==0?_savePath:_sharedCardPath;
                    dispatch_async(_ioQueue,^{[data writeToFile:path atomically:YES];});
                }
            }
        }
        // Frame generation (FrameGeneration.java's schedule): which pictures this field shows.
        int generated=0,multiple=1;bool showField=true;
        bool wanted=_frameGeneration.load()&&_speed.load()==1&&width>0&&height>0;
        if(_frameGenerationReset.exchange(false))schedule.reset();
        if(!wanted){if(generating){schedule.reset();generating=false;_frameGenerationRunning=false;}}
        else{
            if(!generating){schedule.reset();generating=true;_frameGenerationRunning=true;}
            multiple=psxfg::Schedule::displayMultiple(_displayHz.load(),pal);
            psxfg::Schedule::Plan plan=schedule.next(gpuStatus,displayX,displayY,multiple,_frameGenerationLimit.load());
            _frameGenerationCadence=schedule.cadence();_frameGenerationMultiple=multiple;_frameGenerationPal=pal;
            if(plan.capture){
                if(plan.reset)frameGen.havePrevious=false;
                frameGen.capture(picture.data(),width,height,width,plan.estimate);
            }
            if(!plan.generated.empty()&&frameGen.canInterpolate()){
                bool nearest=!_smoothPicture.load();
                for(float t:plan.generated){
                    if(generated>=4)break;
                    between[generated].resize(size_t(width)*height);
                    frameGen.interpolate(t,nearest,between[generated].data(),width);
                    generated++;
                }
                showField=plan.real;
                _generatedShown+=generated;
            }
        }
        {
            std::lock_guard<std::mutex> lock(_frameLock);
            int count=0;
            for(int i=0;i<generated;i++)_frames[count++].swap(between[i]);
            if(showField&&count<4)_frames[count++].swap(picture);
            _frameCount=count;_frameWidth=width;_frameHeight=height;
            _frameSlot=1.0/(rate*multiple);_frameTime=clock::now();
        }
        _frameCounter++;fields++;
        auto now=clock::now();
        {size_t q=_audio.buffered();minQueued=std::min(minQueued,q);maxQueued=std::max(maxQueued,q);}
        {char mode[48];snprintf(mode,sizeof mode,"%dx%d %s",width,height,rate<55?"PAL":"NTSC");if(lastMode!=mode){lastMode=mode;AppLogf("picture %s",mode);}}
        if(now-measured>=std::chrono::seconds(5)){
            double seconds=std::chrono::duration<double>(now-measured).count();_fps=fields/seconds;_clockSeconds=std::chrono::duration<double>(now-started).count();
            uint64_t under=_audio.underrunFrames-underrunMark,dropped=_audio.droppedFrames-droppedMark;underrunMark+=under;droppedMark+=dropped;
            static const char* names[16]={"Select","L3","R3","Start","Up","Right","Down","Left","L2","R2","L1","R1","Triangle","Circle","Cross","Square"};
            std::string input;for(int i=0;i<16;i++)if(seenButtons&(1u<<i)){if(!input.empty())input+=' ';input+=names[i];}
            if(seenLeftStick)input+=input.empty()?"left stick":" left-stick";if(seenRightStick)input+=input.empty()?"right stick":" right-stick";
            {
                std::lock_guard<std::mutex> guard(_machineLock);
                auto& pad=_machine->pads[0];
                AppLogf("%.1f fps (target %.2f), slow fields %d, slowest %.1f ms, audio queued %zu-%zu ms, underrun %llu ms, dropped %llu ms; input %s; pad %s",
                    fields/seconds,rate,slowFields,slowest*1000,minQueued*1000/44100,maxQueued*1000/44100,(unsigned long long)(under*1000/44100),(unsigned long long)(dropped*1000/44100),
                    input.empty()?"none":input.c_str(),pad.analogMode?"analog":"digital");
            }
            if(generating)AppLogf("frame generation: a game frame every %d field(s), %d display refresh(es) per field, %llu in-between pictures shown",
                schedule.cadence(),multiple,(unsigned long long)_generatedShown.load());
            seenButtons=0;seenLeftStick=seenRightStick=false;
            fields=0;slowFields=0;slowest=0;minQueued=SIZE_MAX;maxQueued=0;measured=now;
        }
        // Pace to the console's field rate, nudged by how much audio is queued so the two clocks never drift apart.
        double period=1.0/rate;size_t queued=_audio.buffered();double speed=_speed.load();
        if(speed!=1){
            // Fast-forward: sound is muted, so pace by the clock alone (or not at all for unlimited).
            if(speed==0){next=clock::now();continue;}
            period/=speed;
        }
        else if(queued>5000)period*=1.01;else if(queued<1500)period*=0.99;
        next+=std::chrono::duration_cast<clock::duration>(std::chrono::duration<double>(period));
        if(next<now-std::chrono::milliseconds(100))next=now;
        std::this_thread::sleep_until(next);
    }
}

/** Which picture of the latest field is due now; _frameLock held. */
- (int)dueFrame{
    if(_frameCount<=1)return 0;
    double elapsed=std::chrono::duration<double>(std::chrono::steady_clock::now()-_frameTime).count();
    return std::clamp(int(elapsed/_frameSlot),0,_frameCount-1);
}

- (uint64_t)displayToken{
    std::lock_guard<std::mutex> lock(_frameLock);
    return _frameCounter.load()*8+uint64_t([self dueFrame]);
}

- (nullable CGImageRef)copyFrameImage{
    std::lock_guard<std::mutex> lock(_frameLock);
    if(_frameCount<=0||_frameWidth<=0||_frameHeight<=0)return NULL;
    const std::vector<uint32_t>& frame=_frames[[self dueFrame]];
    if(frame.size()<size_t(_frameWidth)*size_t(_frameHeight))return NULL;
    CFDataRef bytes=CFDataCreate(NULL,reinterpret_cast<const UInt8*>(frame.data()),CFIndex(size_t(_frameWidth)*size_t(_frameHeight)*4));
    CGDataProviderRef provider=CGDataProviderCreateWithCFData(bytes);
    CGColorSpaceRef space=CGColorSpaceCreateDeviceRGB();
    CGImageRef image=CGImageCreate(size_t(_frameWidth),size_t(_frameHeight),8,32,size_t(_frameWidth)*4,space,
        CGBitmapInfo(kCGBitmapByteOrder32Little)|CGBitmapInfo(kCGImageAlphaNoneSkipFirst),provider,NULL,false,kCGRenderingIntentDefault);
    CGColorSpaceRelease(space);CGDataProviderRelease(provider);CFRelease(bytes);
    return image;
}

- (NSString*)statePath:(NSInteger)slot{return [NSString stringWithFormat:@"%@.state%ld",_statePrefix,long(slot)];}
- (BOOL)hasStateInSlot:(NSInteger)slot{return [[NSFileManager defaultManager] fileExistsAtPath:[self statePath:slot]];}

- (BOOL)saveStateToSlot:(NSInteger)slot error:(NSError**)error{
    std::vector<uint8_t> state;
    {std::lock_guard<std::mutex> lock(_machineLock);try{state=_machine->saveState();}catch(const std::exception& e){AppLogf("ERROR save state slot %ld: %s",long(slot),e.what());if(error)*error=failure([NSString stringWithUTF8String:e.what()]);return NO;}}
    NSData* data=[NSData dataWithBytes:state.data() length:state.size()];
    NSError* problem=nil;BOOL ok=[data writeToFile:[self statePath:slot] options:NSDataWritingAtomic error:&problem];
    if(ok)AppLogf("saved state slot %ld (%.1f MB)",long(slot),state.size()/1048576.0);else AppLogf("ERROR writing state slot %ld: %s",long(slot),problem.localizedDescription.UTF8String);
    if(error)*error=problem;
    return ok;
}

- (BOOL)loadStateFromSlot:(NSInteger)slot error:(NSError**)error{
    NSData* data=[NSData dataWithContentsOfFile:[self statePath:slot] options:0 error:error];
    if(!data){AppLogf("ERROR reading state slot %ld",long(slot));return NO;}
    std::lock_guard<std::mutex> lock(_machineLock);
    try{_machine->loadState(static_cast<const uint8_t*>(data.bytes),data.length);_failure=nil;_frameGenerationReset=true;AppLogf("loaded state slot %ld",long(slot));}
    catch(const std::exception& e){AppLogf("ERROR loading state slot %ld: %s",long(slot),e.what());if(error)*error=failure([NSString stringWithUTF8String:e.what()]);return NO;}
    _audio.clear();
    return YES;
}

- (NSArray<NSString*>*)discNames{
    NSMutableArray<NSString*>* names=[NSMutableArray array];
    for(NSUInteger i=0;i<_discPaths.count;i++){
        NSString* name=[[_discPaths[i] lastPathComponent] stringByDeletingPathExtension];
        NSUInteger sharing=[[_discPaths indexesOfObjectsPassingTest:^BOOL(NSString* other,NSUInteger,BOOL*){return [other isEqualToString:self->_discPaths[i]];}] count];
        [names addObject:sharing>1?[NSString stringWithFormat:@"%@ (disc %d)",name,_discIndexes[i]+1]:name];
    }
    return names;
}
- (NSInteger)currentDisc{return _currentDisc;}

- (BOOL)switchToDisc:(NSInteger)index error:(NSError**)error{
    if(index<0||index>=NSInteger(_discPaths.count))return NO;
    NSString* path=_discPaths[NSUInteger(index)];
    std::unique_ptr<SectorSource> disc;
    try{disc=openDisc(path.fileSystemRepresentation,_discIndexes[size_t(index)]);}
    catch(const std::exception& e){
        AppLogf("ERROR opening disc %ld (%s): %s",long(index+1),path.lastPathComponent.UTF8String,e.what());
        if(error)*error=failure([NSString stringWithFormat:@"Cannot open %@: %s",path.lastPathComponent,e.what()]);return NO;
    }
    AppLogf("changed to disc %ld: %s (serial %s)",long(index+1),path.lastPathComponent.UTF8String,disc->serial.empty()?"unknown":disc->serial.c_str());
    std::lock_guard<std::mutex> lock(_machineLock);
    _machine->changeDisc(std::move(disc));
    _currentDisc=index;_frameGenerationReset=true;
    return YES;
}

- (void)setCheatGroups:(NSArray<NSArray<NSNumber *> *> *)groups {
    std::lock_guard<std::mutex> lock(_machineLock);
    _cheatGroups.clear();
    for (NSArray<NSNumber *> *group in groups) {
        if (group.count % 2 || group.count > 131072) continue;
        std::vector<uint32_t> words;
        bool valid = true;
        for (NSUInteger i=0;i<group.count;i+=2) {
            uint32_t code=group[i].unsignedIntValue, value=group[i+1].unsignedIntValue;
            unsigned type=code>>24;
            if (!(type==0x30||type==0x80||type==0x50||(type>=0xd0&&type<=0xd3)||(type>=0xe0&&type<=0xe3))) {valid=false;break;}
            words.push_back(code);words.push_back(value);
        }
        if(valid) _cheatGroups.push_back(std::move(words));
    }
}
- (void)reset{std::lock_guard<std::mutex> lock(_machineLock);_machine->reset();_failure=nil;_audio.clear();_frameGenerationReset=true;AppLogf("reset");}

- (void)flushMemoryCard{
    NSData* data;NSData* shared=nil;
    {
        std::lock_guard<std::mutex> lock(_machineLock);if(!_machine)return;
        data=[NSData dataWithBytes:_machine->cards[0].data.data() length:MemoryCard::Size];
        if(_sharedCardInUse.load()||_machine->cards[1].dirty)shared=[NSData dataWithBytes:_machine->cards[1].data.data() length:MemoryCard::Size];
    }
    NSString* path=_savePath;NSString* sharedPath=_sharedCardPath;
    dispatch_async(_ioQueue,^{[data writeToFile:path atomically:YES];if(shared)[shared writeToFile:sharedPath atomically:YES];});
}
@end
