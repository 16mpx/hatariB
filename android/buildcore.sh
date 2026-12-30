#!/bin/bash
# Builds the hatariB core for Android and puts it where the app picks it up.
# Usage: ANDROID_NDK=/path/to/ndk ./buildcore.sh [abi ...]
set -e
HERE=$(cd "$(dirname "$0")" && pwd); ROOT=$(dirname "$HERE")
SDK=${ANDROID_HOME:-$HOME/Android/Sdk}
NDK=${ANDROID_NDK:-$SDK/ndk/27.2.12479018}
case $(uname -s) in Darwin) HOST=darwin-x86_64;; *) HOST=linux-x86_64;; esac
L=$NDK/toolchains/llvm/prebuilt/$HOST/bin
API=23
[ -x "$L/clang" ] || { echo "Android NDK not found at $NDK. Set ANDROID_NDK."; exit 1; }
[ -f "$ROOT/zlib/zlib.h" ] || git -C "$ROOT" submodule update --init --depth 1 zlib

build() {
  local abi=$1 tgt
  case $abi in
    arm64-v8a) tgt=aarch64-linux-android;;
    armeabi-v7a) tgt=armv7a-linux-androideabi;;
    x86_64) tgt=x86_64-linux-android;;
    x86) tgt=i686-linux-android;;
    *) echo "Unknown ABI $abi"; return 1;;
  esac
  local S=$HERE/build-core/$abi
  rm -rf "$S"; mkdir -p "$S"
  tar -C "$ROOT" -c --exclude=./android --exclude=./build --exclude=./zlib_build --exclude=./hatari/build . | tar -x -C "$S"
  local T=(CC="$L/clang --target=$tgt$API" AR=$L/llvm-ar RANLIB=$L/llvm-ranlib)
  echo "Building $abi (log: $S/core.log)"
  cd "$S" # the makefiles rely on $PWD, so make -C does not work
  make -f makefile.zlib "${T[@]}" >"$S/zlib.log" 2>&1 || { tail -30 "$S/zlib.log"; return 1; }
  make "${T[@]}" WERROR=-Wall MULTITHREAD=-j4 SO_SUFFIX=.so \
    LDFLAGS="-shared -lm -Wl,--strip-debug -Wl,-z,max-page-size=16384 -Wl,-soname,libhatarib.so" \
    CMAKEFLAGS_EXTRA="-DCMAKE_TOOLCHAIN_FILE=$NDK/build/cmake/android.toolchain.cmake -DANDROID_ABI=$abi -DANDROID_PLATFORM=android-$API -DCMAKE_POLICY_VERSION_MINIMUM=3.5" \
    >"$S/core.log" 2>&1 || { tail -30 "$S/core.log"; return 1; }
  local OUT=$HERE/app/src/main/jniLibs/$abi
  mkdir -p "$OUT"
  "$L/llvm-strip" --strip-unneeded -o "$OUT/libhatarib.so" "$S/build/hatarib.so"
  ls -l "$OUT/libhatarib.so"
}

[ $# -gt 0 ] || set -- arm64-v8a # also: armeabi-v7a x86_64 x86
for a in "$@"; do build "$a"; done
