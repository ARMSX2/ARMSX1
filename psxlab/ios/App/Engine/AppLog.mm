#import "AppLog.h"
#import <UIKit/UIKit.h>
#include <execinfo.h>
#include <fcntl.h>
#include <signal.h>
#include <stdarg.h>
#include <string.h>
#include <sys/utsname.h>
#include <time.h>
#include <unistd.h>
#include <mutex>

namespace {
std::mutex lock;
int fd=-1;                      // the open session log, also used from signal handlers
NSURL* current=nil;
constexpr const char* EndMarker="=== session ended ===";

NSURL* folder(){
#if TARGET_OS_TV
    // tvOS has no Documents folder: the app keeps everything in Caches/ArmSX1 (Platform.dataFolder).
    NSURL* documents=[[[NSFileManager defaultManager] URLsForDirectory:NSCachesDirectory inDomains:NSUserDomainMask].firstObject URLByAppendingPathComponent:@"ArmSX1" isDirectory:YES];
#else
    NSURL* documents=[[NSFileManager defaultManager] URLsForDirectory:NSDocumentDirectory inDomains:NSUserDomainMask].firstObject;
#endif
    NSURL* logs=[documents URLByAppendingPathComponent:@"Logs" isDirectory:YES];
    [[NSFileManager defaultManager] createDirectoryAtURL:logs withIntermediateDirectories:YES attributes:nil error:nil];
    return logs;
}

void writeRaw(const char* text,size_t length){if(fd>=0){ssize_t ignored=::write(fd,text,length);(void)ignored;}}

void writeLine(const char* text){
    std::lock_guard<std::mutex> guard(lock);
    if(fd<0)return;
    char stamp[32];struct timespec now;clock_gettime(CLOCK_REALTIME,&now);struct tm local;localtime_r(&now.tv_sec,&local);
    size_t n=strftime(stamp,sizeof stamp,"%H:%M:%S",&local);
    snprintf(stamp+n,sizeof stamp-n,".%03ld ",now.tv_nsec/1000000);
    writeRaw(stamp,strlen(stamp));writeRaw(text,strlen(text));writeRaw("\n",1);
}

// ---- crash capture: only async-signal-safe calls (write, backtrace_symbols_fd) ----
void signalHandler(int number){
    const char* name=number==SIGSEGV?"SIGSEGV (bad memory access)":number==SIGBUS?"SIGBUS (bad memory access)":number==SIGABRT?"SIGABRT (abort)":
        number==SIGILL?"SIGILL (illegal instruction)":number==SIGFPE?"SIGFPE (arithmetic error)":number==SIGTRAP?"SIGTRAP (trap)":"fatal signal";
    const char* head="\n*** CRASH: ";writeRaw(head,strlen(head));writeRaw(name,strlen(name));const char* tail=" ***\nbacktrace:\n";writeRaw(tail,strlen(tail));
    void* frames[64];int count=backtrace(frames,64);
    if(fd>=0)backtrace_symbols_fd(frames,count,fd);
    signal(number,SIG_DFL);raise(number);
}
void exceptionHandler(NSException* exception){
    writeLine([NSString stringWithFormat:@"*** CRASH: uncaught exception %@: %@\nbacktrace:\n%@",exception.name,exception.reason,
        [exception.callStackSymbols componentsJoinedByString:@"\n"]].UTF8String);
}
}

void AppLogf(const char* format,...){
    char text[2048];va_list args;va_start(args,format);vsnprintf(text,sizeof text,format,args);va_end(args);
    writeLine(text);
}

@implementation AppLog

+ (void)installCrashHandlers{
    NSSetUncaughtExceptionHandler(&exceptionHandler);
    for(int number:{SIGSEGV,SIGBUS,SIGABRT,SIGILL,SIGFPE,SIGTRAP}){
        struct sigaction action{};action.sa_handler=signalHandler;sigemptyset(&action.sa_mask);action.sa_flags=SA_RESETHAND;
        sigaction(number,&action,nullptr);
    }
}

+ (NSArray<NSURL*>*)allFiles{
    NSArray<NSURL*>* files=[[NSFileManager defaultManager] contentsOfDirectoryAtURL:folder() includingPropertiesForKeys:@[NSURLContentModificationDateKey] options:NSDirectoryEnumerationSkipsHiddenFiles error:nil]?:@[];
    files=[files filteredArrayUsingPredicate:[NSPredicate predicateWithBlock:^BOOL(NSURL* url,NSDictionary*){return [url.pathExtension isEqualToString:@"log"];}]];
    return [files sortedArrayUsingComparator:^NSComparisonResult(NSURL* a,NSURL* b){return [b.lastPathComponent compare:a.lastPathComponent];}];
}

+ (nullable NSURL*)unfinishedPreviousLog{
    for(NSURL* url in [self allFiles]){
        if(current&&[url isEqual:current])continue;
        NSString* text=[NSString stringWithContentsOfURL:url encoding:NSUTF8StringEncoding error:nil];
        if(!text)return nil;
        NSString* tail=text.length>4096?[text substringFromIndex:text.length-4096]:text;
        return [tail containsString:@(EndMarker)]?nil:url;
    }
    return nil;
}

+ (void)beginSession:(NSString*)name{
    NSURL* previous=[self unfinishedPreviousLog];
    [self endSession];
    NSDateFormatter* format=[[NSDateFormatter alloc] init];format.dateFormat=@"yyyy-MM-dd_HH-mm-ss";
    NSString* safe=[[name componentsSeparatedByCharactersInSet:[NSCharacterSet characterSetWithCharactersInString:@"/\\:?*\"<>|"]] componentsJoinedByString:@"_"];
    NSURL* url=[folder() URLByAppendingPathComponent:[NSString stringWithFormat:@"%@_%@.log",[format stringFromDate:[NSDate date]],safe]];
    {
        std::lock_guard<std::mutex> guard(lock);
        fd=open(url.fileSystemRepresentation,O_WRONLY|O_CREAT|O_TRUNC|O_APPEND,0644);
        current=fd>=0?url:nil;
    }
    // Keep the 20 newest logs.
    NSArray<NSURL*>* files=[self allFiles];
    for(NSUInteger i=20;i<files.count;i++)[[NSFileManager defaultManager] removeItemAtURL:files[i] error:nil];
    struct utsname machine;uname(&machine);
    NSDictionary* info=[NSBundle mainBundle].infoDictionary;
    UIDevice* device=[UIDevice currentDevice];
    [self write:[NSString stringWithFormat:@"=== ArmSX1 %@ (%@) log: %@ ===",info[@"CFBundleShortVersionString"],info[@"CFBundleVersion"],name]];
    [self write:[NSString stringWithFormat:@"device %s (%@), %@ %@, %lu cores, %.1f GB RAM, low power mode %@, thermal state %ld",
        machine.machine,device.model,device.systemName,device.systemVersion,(unsigned long)[NSProcessInfo processInfo].activeProcessorCount,
        [NSProcessInfo processInfo].physicalMemory/1073741824.0,[NSProcessInfo processInfo].lowPowerModeEnabled?@"on":@"off",(long)[NSProcessInfo processInfo].thermalState]];
    [self write:@"CPU: cached interpreter (iOS and tvOS do not allow the recompiler)"];
    if(previous)[self write:[NSString stringWithFormat:@"note: the previous session (%@) did not end normally: it crashed, froze or iOS closed the app",previous.lastPathComponent]];
}

+ (void)endSession{
    std::lock_guard<std::mutex> guard(lock);
    if(fd<0)return;
    char stamp[16];time_t now=time(nullptr);struct tm local;localtime_r(&now,&local);strftime(stamp,sizeof stamp,"%H:%M:%S ",&local);
    writeRaw(stamp,strlen(stamp));writeRaw(EndMarker,strlen(EndMarker));writeRaw("\n",1);
    close(fd);fd=-1;current=nil;
}

+ (void)write:(NSString*)line{writeLine(line.UTF8String);}
+ (nullable NSURL*)currentFile{std::lock_guard<std::mutex> guard(lock);return current;}
@end
