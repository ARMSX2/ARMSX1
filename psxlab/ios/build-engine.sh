#!/bin/sh
# Builds the PSX Lab engine (psxlab/libretro's psxlab_engine and libchdr) as one static library per platform:
#   build/iphoneos/libpsxlab_ios.a and build/iphonesimulator/libpsxlab_ios.a
# Needs Xcode, CMake and Ninja. Run from anywhere; then `xcodegen generate` in this folder.
set -eu
here="$(cd "$(dirname "$0")" && pwd)"
engine="$here/../libretro"
assets="$here/../../android/app/src/main/assets"
mkdir -p "$here/build/cheat-catalogue"
unzip -oq "$assets/ps1-cheats.zip" -d "$here/build/cheat-catalogue"
cp "$assets/ps1-cheats-index.tsv" "$assets/ps1-cheats-LICENSE.txt" "$assets/ps1-cheats-NOTICE.txt" "$here/build/cheat-catalogue/"
for sdk in iphoneos iphonesimulator; do
  work="$here/build/cmake-$sdk"
  cmake -S "$engine" -B "$work" -G Ninja \
    -DCMAKE_SYSTEM_NAME=iOS \
    -DCMAKE_OSX_SYSROOT="$sdk" \
    -DCMAKE_OSX_ARCHITECTURES=arm64 \
    -DCMAKE_OSX_DEPLOYMENT_TARGET=16.0 \
    -DCMAKE_BUILD_TYPE=Release
  cmake --build "$work" --target psxlab_engine chdr-static
  mkdir -p "$here/build/$sdk"
  # One archive for Xcode to link: the engine and every library it depends on.
  libtool -static -o "$here/build/$sdk/libpsxlab_ios.a" $(find "$work" -name '*.a' ! -name 'libpsxlab_ios.a')
  echo "built $here/build/$sdk/libpsxlab_ios.a"
done
