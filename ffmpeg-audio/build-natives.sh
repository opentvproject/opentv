#!/bin/bash
#
# This file is part of OpenTV.
# Copyright (C) 2026 The OpenTV Contributors
# Licensed under the GNU General Public License v3.0 or later.
#
# Rebuilds ffmpeg-audio/jniLibs/*/libffmpegJNI.so from source: FFmpeg's audio decoders plus
# Media3's JNI glue, for the four Android ABIs. The binaries are checked in so an ordinary build
# needs no NDK; run this to reproduce them or to change the decoder list.
#
#   ffmpeg-audio/build-natives.sh <path to Android NDK r26b> [work dir]
#
# FFmpeg is built LGPL (no --enable-gpl, no nonfree parts), audio decoders only.
set -euo pipefail

NDK="${1:?usage: build-natives.sh <ndk path> [work dir]}"
WORK="${2:-$(mktemp -d)}"
HERE="$(cd "$(dirname "$0")" && pwd)"

MEDIA3_TAG="1.11.0"                                     # must match media3 in gradle/libs.versions.toml
FFMPEG_BRANCH="release/6.0"
FFMPEG_COMMIT="573f2b81ebd97da81def2ba762e81b0328547004"
ANDROID_API=23                                          # app minSdk
DECODERS=(aac mp3 ac3 eac3 dca mlp truehd vorbis opus flac alac pcm_mulaw pcm_alaw)

case "$(uname -s)" in
  Darwin) HOST=darwin-x86_64 ;;   # the NDK ships one universal macOS toolchain under this name
  Linux)  HOST=linux-x86_64 ;;
  *) echo "unsupported host" >&2; exit 1 ;;
esac

cd "$WORK"
[ -d media3 ] || git clone --depth 1 --branch "$MEDIA3_TAG" https://github.com/androidx/media.git media3
if [ ! -d ffmpeg ]; then
  git clone --branch "$FFMPEG_BRANCH" https://github.com/FFmpeg/FFmpeg.git ffmpeg
  git -C ffmpeg checkout -q "$FFMPEG_COMMIT"
fi

MODULE="$WORK/media3/libraries/decoder_ffmpeg/src/main"
ln -sfn "$WORK/ffmpeg" "$MODULE/jni/ffmpeg"
(cd "$MODULE/jni" && ./build_ffmpeg.sh "$MODULE" "$NDK" "$HOST" "$ANDROID_API" "${DECODERS[@]}")

CMAKE="${CMAKE:-cmake}"
for ABI in armeabi-v7a arm64-v8a x86 x86_64; do
  OUT="$WORK/jni-build/$ABI"
  # New 64-bit phones have memory pages of 16 KB instead of 4, and only load a library that is laid
  # out for them. NDK r27 has a switch for that; up to r26 the linker has to be told.
  case "$ABI" in arm64-v8a|x86_64) PAGES="-Wl,-z,max-page-size=16384" ;; *) PAGES="" ;; esac
  "$CMAKE" -S "$MODULE/jni" -B "$OUT" \
    -DCMAKE_TOOLCHAIN_FILE="$NDK/build/cmake/android.toolchain.cmake" \
    -DANDROID_ABI="$ABI" -DANDROID_PLATFORM="android-$ANDROID_API" \
    -DCMAKE_BUILD_TYPE=Release -DCMAKE_SHARED_LINKER_FLAGS="$PAGES"
  "$CMAKE" --build "$OUT" --target ffmpegJNI -j "$(sysctl -n hw.ncpu 2>/dev/null || nproc)"
  mkdir -p "$HERE/jniLibs/$ABI"
  "$NDK/toolchains/llvm/prebuilt/$HOST/bin/llvm-strip" --strip-unneeded \
    -o "$HERE/jniLibs/$ABI/libffmpegJNI.so" "$OUT/libffmpegJNI.so"
done
ls -l "$HERE"/jniLibs/*/libffmpegJNI.so
