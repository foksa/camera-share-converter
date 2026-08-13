# FFmpegKitNext decoder pack

The fallback engine uses the official FFmpegKitNext Android wrapper rather than an application-owned libav transcoding pipeline. FFmpegKitNext runs FFmpeg/FFprobe commands in process and provides tested session, cancellation, statistics, logging, and Storage Access Framework support.

The committed `libs/ffmpeg-kit-next-8.1.1.aar` was built from:

- FFmpegKitNext tag `v8.1.1`, commit `1022763a9488f0995db6505d4d4142347714758d`.
- FFmpeg tag `n8.1.2`, commit `38b88335f99e76ed89ff3c93f877fdefce736c13`.
- cpu_features tag `v0.11.0`, commit `81d13c49649f0714dd41fb56bb246398b6584085`.
- Android NDK `28.2.13676358`, minimum API 33, ARM64 only.
- Android MediaCodec enabled; GPL and nonfree options disabled.

Committed AAR SHA-256:

`56ac4a834c2f165afae33d860c91478412b1b277dfcc87193810dea849288938`

## Rebuild

Install Java 17, GNU sed, pkg-config, Android SDK, and Android NDK `28.2.13676358`. On macOS the host dependencies can be installed with `brew install openjdk@17 gnu-sed pkgconf`.

```sh
export JAVA_HOME=/path/to/jdk-17
export ANDROID_SDK_ROOT=/path/to/android-sdk
export ANDROID_NDK_ROOT="$ANDROID_SDK_ROOT/ndk/28.2.13676358"
./ffmpeg/scripts/build_ffmpegkit_next_android.sh
```

The build script clones the pinned source release, verifies its commit, runs the upstream Android build, executes its unit tests, and replaces the committed AAR. FFmpegKitNext embeds the complete source manifest and license texts in `res/raw` inside the AAR.

The AAR contains separate dynamically loaded FFmpeg shared libraries and is LGPL-3.0-or-later because the upstream build enables FFmpeg's version-3 licensing option. It does not include libx264, libx265, libfdk-aac, or any GPL/nonfree external library.
