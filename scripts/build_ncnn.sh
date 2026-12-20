#!/usr/bin/env bash
# Copyright (C) 2026 Christian Kierdorf
# SPDX-License-Identifier: GPL-3.0-or-later
#
# Builds libfindapage_ncnn (NCNN from the external/ncnn submodule, reduced to
# the layers in native/layers.config and linked statically, plus the JNI
# bridge native/ncnn_jni.cpp):
#
#   app/src/main/jniLibs/<abi>/libfindapage_ncnn.so   for the phone
#   desktop/native/<system>/libfindapage_ncnn.{dylib,so,dll} and ncnn.stamp, for this computer
#   app/libs/ncnn.stamp   (hash of native/layers.config, checked by the app's build)
#
# All are build outputs and not committed. CPU only, no exceptions, no RTTI,
# 16 KB pages.
#
#   ABIS="arm64-v8a x86_64" scripts/build_ncnn.sh   # default: all three
#   scripts/build_ncnn.sh desktop                   # for this computer, needs JAVA_HOME
#   scripts/build_ncnn.sh windows                   # for Windows, on a Mac or Linux, needs JAVA_HOME and LLVM_MINGW
#
# Needs cmake and make, and for the phone the NDK (ANDROID_NDK_HOME, else
# the one app/build.gradle.kts would use: the newest under
# $ANDROID_HOME/ndk). About a minute per ABI; logs in <work>/<abi>.log.
#
# The phone libraries come out byte for byte the same wherever the
# repository lies, however many jobs run and however often it is built:
# the sources are compiled from a fixed directory, paths are mapped away,
# there is no build id and no timestamp. They do depend on the NDK and on
# the cmake version (3.31.6 and 4.2.3 give different bytes), so a release
# and whoever rebuilds it have to use the same two.
set -euo pipefail

export SOURCE_DATE_EPOCH=1700000000
export TZ=UTC
export LC_ALL=C

repo="$(cd "$(dirname "$0")/.." && pwd)"
ncnn_src="$repo/external/ncnn"
work="${WORK_DIR:-/tmp/findapage-ncnn}"
jobs="${JOBS:-$(getconf _NPROCESSORS_ONLN)}"

die() { echo "ERROR: $*" >&2; exit 1; }
sha256() { if command -v sha256sum >/dev/null; then sha256sum | cut -d' ' -f1; else shasum -a 256 | cut -d' ' -f1; fi; }
[ -f "$ncnn_src/CMakeLists.txt" ] || die "external/ncnn missing (git submodule update --init external/ncnn)"
cmake="${NCNN_CMAKE:-$(command -v cmake || true)}"
[ -n "$cmake" ] || die "cmake not found"
release_cmake="3.31.6"
cmake_version="$("$cmake" --version | awk '/version/{print $3; exit}')"
echo "cmake $cmake_version"
[ "$cmake_version" = "$release_cmake" ] || echo "note: releases are built with cmake $release_cmake; with $cmake_version the libraries work the same but differ byte for byte" >&2

# Compiled from a copy at a fixed place, without .git: only what the build reads.
src="$work/src"
rm -rf "$src"
mkdir -p "$src/ncnn" "$src/native"
for entry in CMakeLists.txt cmake src; do cp -R "$ncnn_src/$entry" "$src/ncnn/"; done
cp "$repo"/native/CMakeLists.txt "$repo"/native/ncnn_config.cmake "$repo"/native/layers.config "$repo"/native/ncnn_jni.cpp "$src/native/"
cp -R "$repo/native/windows" "$src/native/"

build() { # <name> <cmake arguments...>
  local name="$1"; shift
  echo "=== $name (log: $work/$name.log)"
  rm -rf "$work/$name"
  { "$cmake" -S "$src/native" -B "$work/$name" -G "Unix Makefiles" -DCMAKE_BUILD_TYPE=Release -DNCNN_SOURCE_DIR="$src/ncnn" "$@" \
      && "$cmake" --build "$work/$name" --target findapage_ncnn --parallel "$jobs"; } >"$work/$name.log" 2>&1 \
    || { tail -n 40 "$work/$name.log" >&2; die "build failed for $name"; }
}

# Stamped with the layer list it was built from: the builds check the
# stamp, so libraries older than a changed list fail the build instead of
# crashing while loading a model. Only the layer lines count, so comments
# leave the stamp as it is; the build.gradle.kts files hash the same way.
stamp() { # <file>
  mkdir -p "$(dirname "$1")"
  grep -v '^[[:space:]]*#' "$repo/native/layers.config" | sed 's/[[:space:]]*$//' | grep -v '^$' | tr '\n' ' ' | sha256 >"$1"
  echo "stamp: $(cat "$1")"
}

if [ "${1:-}" = windows ]; then
  mingw="${LLVM_MINGW:-}"
  [ -x "$mingw/bin/x86_64-w64-mingw32-clang++" ] || die "set LLVM_MINGW to an unpacked llvm-mingw with the UCRT (github.com/mstorsjo/llvm-mingw)"
  system=win-x64
  flags="-g0 -ffile-prefix-map=$src=. -ffile-prefix-map=$work=."
  build "$system" -DCMAKE_SYSTEM_NAME=Windows -DCMAKE_SYSTEM_PROCESSOR=x86_64 \
    -DCMAKE_C_COMPILER="$mingw/bin/x86_64-w64-mingw32-clang" -DCMAKE_CXX_COMPILER="$mingw/bin/x86_64-w64-mingw32-clang++" \
    -DCMAKE_C_FLAGS="$flags" -DCMAKE_CXX_FLAGS="$flags"
  dest="$repo/desktop/native/$system"
  mkdir -p "$dest"
  "$mingw/bin/llvm-strip" --strip-all -o "$dest/findapage_ncnn.dll" "$work/$system/findapage_ncnn.dll"
  echo "$system: $(wc -c <"$dest/findapage_ncnn.dll" | tr -d ' ') bytes"
  stamp "$dest/ncnn.stamp"
  exit 0
fi

if [ "${1:-}" = desktop ]; then
  case "$(uname -m)" in arm64|aarch64) arch=arm64 ;; *) arch=x64 ;; esac
  case "$(uname -s)" in
    Darwin) system=mac-$arch; file=libfindapage_ncnn.dylib; export MACOSX_DEPLOYMENT_TARGET=12.0 ;;
    Linux) system=linux-$arch; file=libfindapage_ncnn.so ;;
    *) die "not prepared for $(uname -s) yet" ;;
  esac
  flags="-g0 -ffile-prefix-map=$src=. -ffile-prefix-map=$work=."
  build "$system" -DCMAKE_C_FLAGS="$flags" -DCMAKE_CXX_FLAGS="$flags"
  dest="$repo/desktop/native/$system"
  mkdir -p "$dest"
  cp "$work/$system/$file" "$dest/$file"
  if [ "$(uname -s)" = Darwin ]; then strip -x "$dest/$file"; codesign --force --sign - "$dest/$file"; else strip --strip-all "$dest/$file"; fi
  echo "$system: $(wc -c <"$dest/$file" | tr -d ' ') bytes"
  stamp "$dest/ncnn.stamp"
  exit 0
fi

abis="${ABIS:-arm64-v8a armeabi-v7a x86_64}"
sdk="${ANDROID_SDK_ROOT:-${ANDROID_HOME:-$HOME/Library/Android/sdk}}"
[ -d "$sdk" ] || die "Android SDK not found (set ANDROID_HOME)"
ndk="${ANDROID_NDK_HOME:-$(find "$sdk/ndk" -maxdepth 1 -mindepth 1 -type d | sort -V | tail -n1)}"
[ -d "$ndk" ] || die "NDK not found (set ANDROID_NDK_HOME)"
echo "NDK $(sed -n 's/^Pkg.Revision *= *//p' "$ndk/source.properties")"
strip="$(find "$ndk/toolchains/llvm/prebuilt" -maxdepth 3 -name llvm-strip | head -n1)"
[ -x "$strip" ] || die "llvm-strip not found in the NDK"

flags="-g0 -ffile-prefix-map=$src=. -ffile-prefix-map=$work=. -ffile-prefix-map=$ndk=ndk"
for abi in $abis; do
  build "$abi" -DCMAKE_TOOLCHAIN_FILE="$ndk/build/cmake/android.toolchain.cmake" \
    -DANDROID_ABI="$abi" -DANDROID_PLATFORM=android-35 -DANDROID_STL=c++_static \
    -DCMAKE_C_FLAGS="$flags" -DCMAKE_CXX_FLAGS="$flags"
  dest="$repo/app/src/main/jniLibs/$abi"
  mkdir -p "$dest"
  "$strip" --strip-all --remove-section=.comment --remove-section=.note.gnu.build-id \
    -o "$dest/libfindapage_ncnn.so" "$work/$abi/libfindapage_ncnn.so"
  echo "$abi: $(wc -c <"$dest/libfindapage_ncnn.so" | tr -d ' ') bytes, sha256 $(sha256 <"$dest/libfindapage_ncnn.so")"
done

stamp "$repo/app/libs/ncnn.stamp"
