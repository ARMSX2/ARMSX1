# ArmSX1 for iOS (PSX Lab engine)

A native SwiftUI app around the C++ PSX Lab engine from `../libretro/src/engine` (the same engine as the
ArmSX1 RetroArch core), with the CPU, SPU, rasterizer and IDCT shared with the Android app.

* `App/Engine/EmulatorHost.{h,mm}`: the engine on an emulation thread, audio (AVAudioEngine), the newest
  picture, controller input, memory card files and save states.
* `App/*.swift`: game library and import, game screen, touch controls, game controllers, pause menu.
* `project.yml`: XcodeGen project; `build-engine.sh` builds the engine as a static library per platform.

iOS does not allow generated code without JIT, so the CPU runs the cached interpreter.

The same `ArmSX1` target also builds for Apple TV (tvOS 17 or later): one project and one set of sources, with
`#if os(tvOS)` where the platforms differ (`App/Platform.swift` collects the small ones).

## Building (macOS)

    brew install xcodegen cmake ninja
    sh psxlab/ios/build-engine.sh          # iPhone/iPad; `tvos` for Apple TV, `all` for both
    cd psxlab/ios && xcodegen generate && open ArmSX1.xcodeproj

In Xcode, pick an iPhone, iPad or Apple TV destination for the ArmSX1 scheme. GitHub Actions
(`.github/workflows/ios-app.yml`) builds an unsigned `ArmSX1-unsigned.ipa` and, in the same job, an unsigned
`ArmSX1-tvOS-unsigned.ipa` for Apple TV on every push to the `ios-app` branch, and launches each in its simulator.
Install the iOS IPA with AltStore, Sideloadly or TrollStore, which sign it for your device; sign the Apple TV IPA
with Sideloadly or Xcode.

## Using it

Import a PlayStation BIOS (SCPH1001.BIN, SCPH5501.BIN, SCPH5502.BIN, SCPH5500.BIN...) and games (CHD,
CUE/BIN, ISO, M3U) with the + button, or copy them into the app's `BIOS` and `Games` folders in the Files app
(On My iPhone > ArmSX1). Memory cards and save states are kept in `Saves`: slot 1 has a card for each game, slot 2 one
card that every game shares (`Shared Memory Card 2.mcd`).

Frame generation (Controls & Hotkeys › Display, the pause menu, or per game) works as on Android: the same
motion-compensated in-between pictures (`../app/src/main/cpp/frame_generation.h`, run on the CPU) and the same
schedule (`App/Engine/FrameGenSchedule.h`, a copy of `FrameGeneration.java`). It fills the gaps when a game
runs at 30 or 20 fps, and on 120 Hz ProMotion screens it adds a picture between every two fields. Motion looks
smoother at the cost of up to one game frame of delay; it is off during fast-forward. The multiplier limits
how many pictures each game frame gets (2×, 3×, 4× or Max, one for every refresh).

In the library, a controller's R1 goes to the first game of the next letter and L1 back to the start of this letter, then
to the one before, as on the A-Z bar. They do nothing there while a game, a sheet or a dialog is open, and in a game they
are the game's buttons (or hotkeys, with the hotkey button held).

CPU overclock (Controls & Hotkeys › Performance, the pause menu, or per game) runs the emulated CPU at 100% to 400% of
the console's speed, for games that slow down in busy scenes. It applies at once. The cached interpreter does the extra
work, so high values can be too much for older devices.

## Big Picture

☰ › Big Picture opens Android's full-screen controller library: the same four views (carousel, wheel right or left, row),
fourteen looks with their moving backgrounds, holiday looks and music, game logos and disc pictures, menu sounds and
settings. It stays open until Exit Big Picture in its settings, and can open with the app (Customisation › Start in Big
Picture).

| Button | In Big Picture |
| --- | --- |
| D-pad or left stick | choose a game (the other direction jumps five) |
| A | play |
| X | next view |
| Y | this game's settings |
| Start | Big Picture's settings |
| L1 / R1 | previous / next look |
| L2 / R2 | previous / next letter |

On the Siri Remote, swipe or press the ring to choose, click to play, Play/Pause opens the game's settings and Back the main
settings. On a touch screen, tap or drag the covers and tap the button hints.

* `App/BigPicture/BigPictureArt.cpp` and `BigPictureMusic.cpp` are ports of Android's `ui/bigpicture` drawing and music. The
  music is made on the device, the same sample for sample. Change both platforms together.
* Logos and disc pictures are downloaded from the LaunchBox games database as games are shown and kept in Caches; the lists
  of them, with notices, are in `App/BigPicture/Resources`.

## Mouse, light gun and neGcon

Controls & Hotkeys › Controller ports (or the pause menu, per game) sets what each port has, for games made for it:

* **PlayStation Mouse**: on an iPad, a Magic Mouse, Magic Trackpad or any Bluetooth or USB mouse. Controllers use the
  other port, and the pointer is hidden during play; Esc or a tap on the pause button opens the menu.
* **Light gun (GunCon)**: tap the picture to shoot, with a second finger or RELOAD to shoot off the screen, or aim with
  the left stick or a mouse (Cross or R2 fires, Circle reloads, Triangle is A and Square is B).
* **neGcon**: the left stick twists it; R2 and L2 are its analog I and II buttons, L1 and R1 its L and R.

iOS and tvOS have no racing wheel support of their own (Apple's GCRacingWheel is for the Mac): a wheel works if it
appears as a game controller, best with a port set to neGcon.

## Apple TV

Play with a game controller (DualShock 4, DualSense, Xbox, MFi): the Siri Remote's Back or Play/Pause button
opens the pause menu, as do the controller's Home button, L3 + R3 and the hotkeys. There are no touch controls.

tvOS has no Files app, so choose ☰ › Add Files from a Computer: while that screen is open, the Apple TV serves a
page at the address it shows (and as a QR code). Open it in a browser on the same network to upload games, a
BIOS and memory cards, and to download saves and logs. tvOS keeps app files in a cache it may clear when the
Apple TV runs short of storage, so download your saves from that page now and then.
