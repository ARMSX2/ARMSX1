#!/bin/sh
# Builds the PSX Lab engine (psxlab/libretro's psxlab_engine and libchdr) as one static library per platform:
#   build/<sdk>/libpsxlab_ios.a for iphoneos and iphonesimulator, and with `tvos` or `all` for appletvos and
#   appletvsimulator (the same app target, built for Apple TV).
# Usage: sh build-engine.sh [ios|tvos|all]   (default ios)
# Needs Xcode, CMake and Ninja. Run from anywhere; then `xcodegen generate` in this folder.
set -eu
here="$(cd "$(dirname "$0")" && pwd)"
engine="$here/../libretro"
assets="$here/../../android/app/src/main/assets"
case "${1:-ios}" in
  ios) sdks="iphoneos iphonesimulator" ;;
  tvos) sdks="appletvos appletvsimulator" ;;
  all) sdks="iphoneos iphonesimulator appletvos appletvsimulator" ;;
  *) echo "usage: $0 [ios|tvos|all]" >&2; exit 2 ;;
esac
mkdir -p "$here/build/cheat-catalogue"
unzip -oq "$assets/ps1-cheats.zip" -d "$here/build/cheat-catalogue"
cp "$assets/ps1-cheats-index.tsv" "$assets/ps1-cheats-LICENSE.txt" "$assets/ps1-cheats-NOTICE.txt" "$here/build/cheat-catalogue/"
for sdk in $sdks; do
  case "$sdk" in
    appletv*) system=tvOS; minimum=17.0 ;;
    *) system=iOS; minimum=16.0 ;;
  esac
  work="$here/build/cmake-$sdk"
  cmake -S "$engine" -B "$work" -G Ninja \
    -DCMAKE_SYSTEM_NAME=$system \
    -DCMAKE_OSX_SYSROOT="$sdk" \
    -DCMAKE_OSX_ARCHITECTURES=arm64 \
    -DCMAKE_OSX_DEPLOYMENT_TARGET=$minimum \
    -DCMAKE_BUILD_TYPE=Release
  cmake --build "$work" --target psxlab_engine chdr-static
  mkdir -p "$here/build/$sdk"
  # One archive for Xcode to link: the engine and every library it depends on.
  libtool -static -o "$here/build/$sdk/libpsxlab_ios.a" $(find "$work" -name '*.a' ! -name 'libpsxlab_ios.a')
  echo "built $here/build/$sdk/libpsxlab_ios.a"
done
