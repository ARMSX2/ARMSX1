# ArmSX1 libretro core

PSX Lab, the PlayStation engine of the ArmSX1 Android app, as a RetroArch (libretro) core named ArmSX1.

The device model in `src/engine` is a C++ port of the Java engine in `../app/src/main/java/dev/psxlab/core`
(bus, timers, DMA, GPU commands and video timing, CD-ROM with XA/CD-DA, MDEC, controllers, memory cards).
The parts that were already native are shared with the app rather than copied:

| Shared file (`../app/src/main/cpp`) | What it is |
| --- | --- |
| `cpu_runner.h`, `cpu_core.h`, `cpu_arm64.cpp`, `cpu_gte.h`, `gte_core.h` | CPU block runner, ARM64 recompiler, GTE |
| `spu_core.h`, `spu_gaussian.h` | SPU |
| `raster_core.h` | software rasterizer |
| `mdec_transform.h` | MDEC IDCT |
| `vendor/libchdr` | CHD reader |

When the Java engine changes, port the change to `src/engine` too.

## Building

Windows (MSYS2 UCRT64 GCC):

    cmake -S psxlab/libretro -B build/libretro-win -G Ninja -DCMAKE_C_COMPILER=gcc -DCMAKE_CXX_COMPILER=g++
    cmake --build build/libretro-win

Android arm64 (RetroArch for Android, AYN Thor and other handhelds):

    cmake -S psxlab/libretro -B build/libretro-android -G Ninja \
      -DCMAKE_TOOLCHAIN_FILE=$ANDROID_HOME/ndk/<version>/build/cmake/android.toolchain.cmake \
      -DANDROID_ABI=arm64-v8a -DANDROID_PLATFORM=android-24
    cmake --build build/libretro-android
    llvm-strip armsx1_libretro.so

## Using it

* Put a PlayStation BIOS in RetroArch's system folder: `scph5501.bin`, `scph1001.bin` or `scph7001.bin` (US),
  `scph5502.bin` (Europe) or `scph5500.bin` (Japan). Names are matched without case. The disc's region picks
  the BIOS first.
* Discs: `.chd`, `.cue`/`.bin`, single-track `.bin`/`.img`/`.iso`, and `.m3u` playlists for multi-disc games
  (switch discs with RetroArch's disc control).
* Memory card 1 is RetroArch's save file (`.srm`). Save states, core options (CPU mode, overclock, TV-border
  crop, controller type) and both controller ports work.
* Copy `armsx1_libretro.info` into RetroArch's info folder to show the core's name and BIOS list.

## Testing without RetroArch

`tools/retro_runner.cpp` is a headless frontend: it loads the core, runs a game, saves a screenshot every five
seconds and the audio as WAV, and can test a save state round trip.

    g++ -O2 -std=c++17 -Ipsxlab/libretro/include psxlab/libretro/tools/retro_runner.cpp -o retro_runner
    retro_runner armsx1_libretro.dll <system dir> <game.chd> 3600 out 1800 state

## Not yet

Hardware rendering and upscaling, PGXP, widescreen, cheats, memory card 2, multitap, PBP images, fast boot,
rumble and the app's frame generation.
