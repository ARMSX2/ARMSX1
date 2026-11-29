// The app log: one text file per game session in Documents/Logs (Files app: On My iPhone > ArmSX1 > Logs),
// written from any thread, with crash capture so a session that dies still explains itself.
#import <Foundation/Foundation.h>

NS_ASSUME_NONNULL_BEGIN

@interface AppLog : NSObject
/** Opens a new log file for a game session, keeping the 20 newest. Writes the device/app header. */
+ (void)beginSession:(NSString *)name;
/** Writes the closing line; a log without it ended in a crash or a forced quit. */
+ (void)endSession;
/** One timestamped line. Thread-safe. */
+ (void)write:(NSString *)line NS_SWIFT_NAME(write(_:));
/** The current session's file, or nil outside a session. */
@property (class, nonatomic, readonly, nullable) NSURL *currentFile;
/** Every log file, newest first. */
+ (NSArray<NSURL *> *)allFiles;
/** The most recent earlier log, when it has no end line: the previous session crashed or was killed. */
+ (nullable NSURL *)unfinishedPreviousLog;
/** Installs handlers for uncaught Objective-C exceptions and fatal signals. Call once at launch. */
+ (void)installCrashHandlers;
@end

#ifdef __cplusplus
extern "C" {
#endif
/** printf-style line for C and C++ code. */
void AppLogf(const char *format, ...) __attribute__((format(printf, 1, 2)));
#ifdef __cplusplus
}
#endif

NS_ASSUME_NONNULL_END
