#!/usr/bin/env bash
set -euo pipefail

FFMPEG_KIT_TAG="v8.1.1"
FFMPEG_KIT_COMMIT="1022763a9488f0995db6505d4d4142347714758d"
FFMPEG_VERSION="8.1.2"
ANDROID_NDK_VERSION="28.2.13676358"
ANDROID_API="33"

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
MODULE_DIR="$(cd "$SCRIPT_DIR/.." && pwd)"
SOURCE_DIR="$MODULE_DIR/.vendor/ffmpeg-kit-next"
OUTPUT_AAR="$MODULE_DIR/libs/ffmpeg-kit-next-8.1.1.aar"
UPSTREAM_AAR="$SOURCE_DIR/android/ffmpeg-kit-next-android-lib/build/outputs/aar/ffmpeg-kit-next-release.aar"

: "${ANDROID_SDK_ROOT:?ANDROID_SDK_ROOT must point to the Android SDK.}"
: "${ANDROID_NDK_ROOT:?ANDROID_NDK_ROOT must point to Android NDK $ANDROID_NDK_VERSION.}"
: "${JAVA_HOME:?JAVA_HOME must point to a Java 17 JDK.}"

detected_ndk="$(sed -n 's/^Pkg.Revision[[:space:]]*=[[:space:]]*//p' "$ANDROID_NDK_ROOT/source.properties")"
if [[ "$detected_ndk" != "$ANDROID_NDK_VERSION" ]]; then
  echo "Expected Android NDK $ANDROID_NDK_VERSION, found $detected_ndk." >&2
  exit 1
fi

java_version="$("$JAVA_HOME/bin/java" -version 2>&1 | head -1)"
if [[ "$java_version" != *'17.'* ]]; then
  echo "FFmpegKitNext's tested Android build requires Java 17; found $java_version." >&2
  exit 1
fi

if ! command -v gsed >/dev/null 2>&1; then
  echo "GNU sed is required (on macOS: brew install gnu-sed)." >&2
  exit 1
fi
if ! command -v pkg-config >/dev/null 2>&1; then
  echo "pkg-config is required (on macOS: brew install pkgconf)." >&2
  exit 1
fi

mkdir -p "$(dirname "$SOURCE_DIR")" "$(dirname "$OUTPUT_AAR")"
if [[ ! -d "$SOURCE_DIR/.git" ]]; then
  git clone --branch "$FFMPEG_KIT_TAG" --depth 1 \
    https://github.com/arthenica/ffmpeg-kit-next.git "$SOURCE_DIR"
fi

actual_commit="$(git -C "$SOURCE_DIR" rev-parse HEAD)"
if [[ "$actual_commit" != "$FFMPEG_KIT_COMMIT" ]]; then
  echo "FFmpegKitNext source mismatch: expected $FFMPEG_KIT_COMMIT, found $actual_commit." >&2
  exit 1
fi

build_ndk="$ANDROID_NDK_ROOT"
temporary_root=""
cleanup() {
  if [[ -n "$temporary_root" && -d "$temporary_root" ]]; then
    rm -rf "$temporary_root"
  fi
}
trap cleanup EXIT

# ndk-build rejects paths containing spaces. Copy-on-write keeps this cheap on APFS.
if [[ "$build_ndk" == *' '* ]]; then
  temporary_root="$(mktemp -d "${TMPDIR:-/tmp}/camera-share-ffmpegkit.XXXXXX")"
  if ! cp -cR "$build_ndk" "$temporary_root/ndk" 2>/dev/null; then
    cp -R "$build_ndk" "$temporary_root/ndk"
  fi
  build_ndk="$temporary_root/ndk"
fi

jobs="${FFMPEG_KIT_BUILD_JOBS:-$(sysctl -n hw.logicalcpu 2>/dev/null || echo 4)}"
(
  cd "$SOURCE_DIR"
  ANDROID_SDK_ROOT="$ANDROID_SDK_ROOT" \
  ANDROID_NDK_ROOT="$build_ndk" \
  JAVA_HOME="$JAVA_HOME" \
  SED="$(command -v gsed)" \
    ./scripts/start-android.sh \
      --disable-arm-v7a \
      --disable-arm-v7a-neon \
      --disable-x86 \
      --disable-x86-64 \
      --enable-android-media-codec \
      --api-level="$ANDROID_API" \
      --jobs="$jobs"
)

cp "$UPSTREAM_AAR" "$OUTPUT_AAR"
actual_sha="$(shasum -a 256 "$OUTPUT_AAR" | awk '{print $1}')"
echo "Built FFmpegKitNext $FFMPEG_KIT_TAG ($FFMPEG_KIT_COMMIT), FFmpeg $FFMPEG_VERSION."
echo "AAR: $OUTPUT_AAR"
echo "SHA-256: $actual_sha"
