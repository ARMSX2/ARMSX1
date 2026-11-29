#import "EmulatorHost.h"
#import <AVFoundation/AVFoundation.h>
#include "engine/machine.h"
#include <algorithm>
#include <atomic>
#include <chrono>
#include <memory>
#include <mutex>
#include <thread>
#include <vector>

using namespace psxlab;

namespace {
/** Single-producer single-consumer stereo PCM ring between the emulation thread and the audio render thread. */
class AudioRing {
    static constexpr size_t Frames=16384;
    std::vector<int16_t> data=std::vector<int16_t>(Frames*2);
    std::atomic<size_t> head{0},tail{0};
public:
    size_t buffered()const{return tail.load(std::memory_order_acquire)-head.load(std::memory_order_acquire);}
    void push(const int16_t* pcm,size_t frames){
        size_t t=tail.load(std::memory_order_relaxed),h=head.load(std::memory_order_acquire);
        frames=std::min(frames,Frames-(t-h));
        for(size_t i=0;i<frames;i++){size_t at=((t+i)%Frames)*2;data[at]=pcm[i*2];data[at+1]=pcm[i*2+1];}
        tail.store(t+frames,std::memory_order_release);
    }
    size_t pop(float* left,float* right,size_t frames){
        size_t h=head.load(std::memory_order_relaxed),t=tail.load(std::memory_order_acquire);
        size_t n=std::min(frames,t-h);
        for(size_t i=0;i<n;i++){size_t at=((h+i)%Frames)*2;left[i]=data[at]/32768.0f;right[i]=data[at+1]/32768.0f;}
        for(size_t i=n;i<frames;i++)left[i]=right[i]=0;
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
    std::mutex _machineLock;
    std::thread _thread;
    std::atomic<bool> _running,_paused;
    std::atomic<uint32_t> _buttons[2];
    std::atomic<uint32_t> _sticks[2];   // lx | ly<<8 | rx<<16 | ry<<24
    std::atomic<bool> _analog;
    AudioRing _audio;
    AVAudioEngine* _audioEngine;
    std::mutex _frameLock;
    std::vector<uint32_t> _frame;
    int _frameWidth,_frameHeight;
    std::atomic<uint64_t> _frameCounter;
    std::atomic<double> _fps;
    NSString* _savePath;
    NSString* _statePrefix;
    NSString* _failure;
    dispatch_queue_t _ioQueue;
}

- (nullable instancetype)initWithDisc:(NSString*)discPath biosDirectory:(NSString*)biosDirectory saveDirectory:(NSString*)saveDirectory error:(NSError**)error{
    if(!(self=[super init]))return nil;
    std::unique_ptr<SectorSource> disc;
    try{disc=openDisc(discPath.fileSystemRepresentation);}
    catch(const std::exception& e){if(error)*error=failure([NSString stringWithFormat:@"Cannot open the disc: %s",e.what()]);return nil;}
    NSString* biosName=nil;
    auto bios=findBios(biosDirectory,disc->region,&biosName);
    if(bios.empty()){if(error)*error=failure(@"No PlayStation BIOS found. Import a BIOS (for example SCPH1001.BIN or SCPH5501.BIN) first.");return nil;}
    MachineOptions options;
    options.recompile=false;  // iOS does not allow generated code without JIT; the cached interpreter is used.
    try{_machine=std::make_unique<Machine>(bios,options);}
    catch(const std::exception& e){if(error)*error=failure([NSString stringWithUTF8String:e.what()]);return nil;}
    _biosName=biosName;
    _gameName=[[discPath lastPathComponent] stringByDeletingPathExtension];
    _serial=disc->serial.empty()?_gameName:[NSString stringWithUTF8String:disc->serial.c_str()];
    _machine->insertDisc(std::move(disc));
    for(auto& b:_buttons)b=0;
    for(auto& s:_sticks)s=0x80808080u;
    _analog=false;_running=false;_paused=false;_frameCounter=0;_fps=0;_frameWidth=_frameHeight=0;
    _ioQueue=dispatch_queue_create("armsx1.io",DISPATCH_QUEUE_SERIAL);
    [[NSFileManager defaultManager] createDirectoryAtPath:saveDirectory withIntermediateDirectories:YES attributes:nil error:nil];
    // One memory card per game, named after the file so discs of a game can share it through an M3U.
    _savePath=[saveDirectory stringByAppendingPathComponent:[_gameName stringByAppendingPathExtension:@"mcd"]];
    _statePrefix=[saveDirectory stringByAppendingPathComponent:_gameName];
    NSData* card=[NSData dataWithContentsOfFile:_savePath];
    if(card.length==MemoryCard::Size)memcpy(_machine->cards[0].data.data(),card.bytes,MemoryCard::Size);
    return self;
}

- (void)dealloc{[self stop];}

- (NSString*)failure{std::lock_guard<std::mutex> lock(_machineLock);return _failure;}
- (double)framesPerSecond{return _fps.load();}
- (uint64_t)frameCounter{return _frameCounter.load();}
- (BOOL)isPaused{return _paused.load();}
- (void)setPaused:(BOOL)paused{
    _paused=paused;
    if(paused){[self flushMemoryCard];[_audioEngine pause];}
    else{_audio.clear();[_audioEngine startAndReturnError:nil];}
}
- (BOOL)analogController{return _analog.load();}
- (void)setAnalogController:(BOOL)analog{
    _analog=analog;std::lock_guard<std::mutex> lock(_machineLock);
    for(auto& pad:_machine->pads){pad.startAnalog=analog;pad.forceAnalog=analog;}
}

- (void)setButtons:(NSUInteger)buttons port:(NSInteger)port{if(port>=0&&port<2)_buttons[port]=uint32_t(buttons);}
static uint32_t axis(float v){return uint32_t(std::clamp(int(lroundf((v+1.0f)*127.5f)),0,255));}
- (void)setLeftStickX:(float)x y:(float)y port:(NSInteger)port{
    if(port<0||port>1)return;uint32_t s=_sticks[port];_sticks[port]=(s&0xffff0000u)|axis(x)|(axis(y)<<8);
}
- (void)setRightStickX:(float)x y:(float)y port:(NSInteger)port{
    if(port<0||port>1)return;uint32_t s=_sticks[port];_sticks[port]=(s&0x0000ffffu)|(axis(x)<<16)|(axis(y)<<24);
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
    [_audioEngine startAndReturnError:nil];
}

- (void)start{
    if(_running)return;
    [self startAudio];
    _running=true;
    _thread=std::thread([self]{[self emulationLoop];});
}

- (void)stop{
    if(!_running)return;
    _running=false;
    if(_thread.joinable())_thread.join();
    [_audioEngine stop];
    [self flushMemoryCard];
    dispatch_sync(_ioQueue,^{});
}

- (void)emulationLoop{
    using clock=std::chrono::steady_clock;
    auto next=clock::now();
    auto measured=clock::now();int fields=0;
    std::vector<uint32_t> picture;int width=0,height=0;
    int cardQuiet=-1;
    while(_running){
        if(_paused){std::this_thread::sleep_for(std::chrono::milliseconds(10));next=clock::now();continue;}
        double rate;
        {
            std::lock_guard<std::mutex> lock(_machineLock);
            for(int port=0;port<2;port++){
                uint32_t s=_sticks[port];
                _machine->pads[port].update(int(_buttons[port]),int((s>>16)&255),int(s>>24),int(s&255),int((s>>8)&255));
            }
            if(!_machine->runField()&&!_failure)_failure=[NSString stringWithUTF8String:_machine->error.c_str()];
            _machine->bus.gpu.capture(picture,width,height,0);
            auto& pcm=_machine->bus.spu.output;
            // Keep latency bounded: beyond ~180 ms queued, drop audio rather than fall further behind.
            if(_audio.buffered()<8000)_audio.push(pcm.data(),pcm.size()/2);
            pcm.clear();
            rate=_machine->fieldRate();
            // Write the card once it has been quiet for half a second, so a save in progress is written whole.
            if(_machine->cards[0].dirty){_machine->cards[0].dirty=false;cardQuiet=30;}
            if(cardQuiet>0&&--cardQuiet==0){cardQuiet=-1;NSData* data=[NSData dataWithBytes:_machine->cards[0].data.data() length:MemoryCard::Size];NSString* path=_savePath;dispatch_async(_ioQueue,^{[data writeToFile:path atomically:YES];});}
        }
        {
            std::lock_guard<std::mutex> lock(_frameLock);
            _frame.swap(picture);_frameWidth=width;_frameHeight=height;
        }
        _frameCounter++;fields++;
        auto now=clock::now();
        if(now-measured>=std::chrono::seconds(1)){_fps=fields/std::chrono::duration<double>(now-measured).count();fields=0;measured=now;}
        // Pace to the console's field rate, nudged by how much audio is queued so the two clocks never drift apart.
        double period=1.0/rate;size_t queued=_audio.buffered();
        if(queued>5000)period*=1.01;else if(queued<1500)period*=0.99;
        next+=std::chrono::duration_cast<clock::duration>(std::chrono::duration<double>(period));
        if(next<now-std::chrono::milliseconds(100))next=now;
        std::this_thread::sleep_until(next);
    }
}

- (nullable CGImageRef)copyFrameImage{
    std::lock_guard<std::mutex> lock(_frameLock);
    if(_frame.empty()||_frameWidth<=0||_frameHeight<=0)return NULL;
    CFDataRef bytes=CFDataCreate(NULL,reinterpret_cast<const UInt8*>(_frame.data()),CFIndex(_frame.size()*4));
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
    {std::lock_guard<std::mutex> lock(_machineLock);try{state=_machine->saveState();}catch(const std::exception& e){if(error)*error=failure([NSString stringWithUTF8String:e.what()]);return NO;}}
    NSData* data=[NSData dataWithBytes:state.data() length:state.size()];
    return [data writeToFile:[self statePath:slot] options:NSDataWritingAtomic error:error];
}

- (BOOL)loadStateFromSlot:(NSInteger)slot error:(NSError**)error{
    NSData* data=[NSData dataWithContentsOfFile:[self statePath:slot] options:0 error:error];
    if(!data)return NO;
    std::lock_guard<std::mutex> lock(_machineLock);
    try{_machine->loadState(static_cast<const uint8_t*>(data.bytes),data.length);_failure=nil;}
    catch(const std::exception& e){if(error)*error=failure([NSString stringWithUTF8String:e.what()]);return NO;}
    _audio.clear();
    return YES;
}

- (void)reset{std::lock_guard<std::mutex> lock(_machineLock);_machine->reset();_failure=nil;_audio.clear();}

- (void)flushMemoryCard{
    NSData* data;
    {std::lock_guard<std::mutex> lock(_machineLock);if(!_machine)return;data=[NSData dataWithBytes:_machine->cards[0].data.data() length:MemoryCard::Size];}
    NSString* path=_savePath;
    dispatch_async(_ioQueue,^{[data writeToFile:path atomically:YES];});
}
@end
