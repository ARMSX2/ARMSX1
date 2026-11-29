# ArmSX1 for iOS (PSX Lab engine)

A native SwiftUI app around the C++ PSX Lab engine from `../libretro/src/engine` (the same engine as the
ArmSX1 RetroArch core), with the CPU, SPU, rasterizer and IDCT shared with the Android app.

* `App/Engine/EmulatorHost.{h,mm}`: the engine on an emulation thread, audio (AVAudioEngine), the newest
  picture, controller input, memory card files and save states.
* `App/*.swift`: game library and import, game screen, touch controls, game controllers, pause menu.
* `project.yml`: XcodeGen project; `build-engine.sh` builds the engine as a static library per platform.

iOS does not allow generated code without JIT, so the CPU runs the cached interpreter.

## Building (macOS)

    brew install xcodegen cmake ninja
    sh psxlab/ios/build-engine.sh
    cd psxlab/ios && xcodegen generate && open ArmSX1.xcodeproj

GitHub Actions (`.github/workflows/ios-app.yml`) builds an unsigned `ArmSX1-unsigned.ipa` on every push to
the `ios-app` branch and launches the app in the iOS simulator. Install the IPA with AltStore, Sideloadly or
TrollStore, which sign it for your device.

## Using it

Import a PlayStation BIOS (SCPH1001.BIN, SCPH5501.BIN, SCPH5502.BIN, SCPH5500.BIN...) and games (CHD,
CUE/BIN, ISO, M3U) with the + button, or copy them into the app's `BIOS` and `Games` folders in the Files app
(On My iPhone > ArmSX1). Memory cards and save states are kept in `Saves`.
