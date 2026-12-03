// The PSX Lab engine (psxlab/libretro/src/engine) for the iOS app: an emulation thread, audio output,
// the latest picture, controller input, memory card files and save states.
#import <Foundation/Foundation.h>
#import <CoreGraphics/CoreGraphics.h>

NS_ASSUME_NONNULL_BEGIN

/** PlayStation buttons, as bits of the pressed mask. */
typedef NS_OPTIONS(NSUInteger, PSXButton) {
    PSXButtonSelect NS_SWIFT_NAME(select) = 1 << 0,
    PSXButtonL3 NS_SWIFT_NAME(l3) = 1 << 1,
    PSXButtonR3 NS_SWIFT_NAME(r3) = 1 << 2,
    PSXButtonStart NS_SWIFT_NAME(start) = 1 << 3,
    PSXButtonUp NS_SWIFT_NAME(up) = 1 << 4,
    PSXButtonRight NS_SWIFT_NAME(right) = 1 << 5,
    PSXButtonDown NS_SWIFT_NAME(down) = 1 << 6,
    PSXButtonLeft NS_SWIFT_NAME(left) = 1 << 7,
    PSXButtonL2 NS_SWIFT_NAME(l2) = 1 << 8,
    PSXButtonR2 NS_SWIFT_NAME(r2) = 1 << 9,
    PSXButtonL1 NS_SWIFT_NAME(l1) = 1 << 10,
    PSXButtonR1 NS_SWIFT_NAME(r1) = 1 << 11,
    PSXButtonTriangle NS_SWIFT_NAME(triangle) = 1 << 12,
    PSXButtonCircle NS_SWIFT_NAME(circle) = 1 << 13,
    PSXButtonCross NS_SWIFT_NAME(cross) = 1 << 14,
    PSXButtonSquare NS_SWIFT_NAME(square) = 1 << 15,
};

@interface EmulatorHost : NSObject

/** Opens the disc and a BIOS from `biosDirectory` (the disc's region first). Returns nil with a reason on failure. */
- (nullable instancetype)initWithDisc:(NSString *)discPath
                        biosDirectory:(NSString *)biosDirectory
                        saveDirectory:(NSString *)saveDirectory
                                error:(NSError **)error NS_DESIGNATED_INITIALIZER;
- (instancetype)init NS_UNAVAILABLE;

@property (nonatomic, readonly) NSString *gameName;
@property (nonatomic, readonly) NSString *serial;
@property (nonatomic, readonly) NSString *biosName;
/** The discs of an M3U playlist (one entry for a single disc) and the one in the drive. */
@property (nonatomic, readonly) NSArray<NSString *> *discNames;
@property (nonatomic, readonly) NSInteger currentDisc;
/** Opens the tray, changes the disc and closes it again, as a disc swap on the console. */
- (BOOL)switchToDisc:(NSInteger)index error:(NSError **)error;
/** Disc images an M3U playlist lists, resolved against the playlist's folder. */
+ (NSArray<NSString *> *)discsInPlaylist:(NSString *)path NS_SWIFT_NAME(discs(inPlaylist:));
/** The disc's serial (SLUS-01369) from its SYSTEM.CNF, an M3U's first disc, or nil. Reads the disc: call off the main thread. */
+ (nullable NSString *)serialOfDisc:(NSString *)path NS_SWIFT_NAME(serialOfDisc(_:));
/** Why emulation stopped, or nil while it runs. */
@property (nonatomic, readonly, nullable) NSString *failure;
@property (nonatomic, readonly) double framesPerSecond;

- (void)start;
- (void)stop;
@property (nonatomic, getter=isPaused) BOOL paused;
/** 1 for normal speed, 2/3/4 for that many times faster, 0 for as fast as the phone can go. Sound is muted while fast. */
@property (nonatomic) double speed;

/** Controller input; touch controls and game controllers are combined by the caller. */
- (void)setButtons:(NSUInteger)buttons port:(NSInteger)port;
- (void)setLeftStickX:(float)x y:(float)y port:(NSInteger)port;   // -1...1
- (void)setRightStickX:(float)x y:(float)y port:(NSInteger)port;
@property (nonatomic) BOOL analogController;
@property (nonatomic) NSInteger multitapMask;

/** The newest picture, or NULL before the first one. Main thread. */
- (nullable CGImageRef)copyFrameImage CF_RETURNS_RETAINED;
/** Increases whenever a new picture is ready. */
@property (nonatomic, readonly) uint64_t frameCounter;

- (BOOL)saveStateToSlot:(NSInteger)slot error:(NSError **)error;
- (BOOL)loadStateFromSlot:(NSInteger)slot error:(NSError **)error;
- (BOOL)hasStateInSlot:(NSInteger)slot;
- (void)reset;
/** Replaces all active cheat groups. Each group contains alternating address/value words. */
- (void)setCheatGroups:(NSArray<NSArray<NSNumber *> *> *)groups;
/** Writes memory card 1 now (also done automatically shortly after each change and on stop). */
- (void)flushMemoryCard;

@end

NS_ASSUME_NONNULL_END
