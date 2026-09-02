# Camera Video Converter

Camera Video Converter is a free, offline Android app that turns difficult camera files into ordinary H.264/AAC MP4 videos that are easy to play and share from a phone. It is designed around Sony A6700 footage, but accepts unencrypted SDR H.264 and H.265 MP4/MOV files from any camera.

The app requests no broad storage access and has no internet permission, ads, analytics, accounts, subscriptions, or cloud service. It uses Android's document picker for input and saves completed videos to `Movies/Camera Video Converter`.

After analysis, FFmpeg creates a small offline JPEG thumbnail for each supported clip so footage can be identified before conversion. Thumbnails stay in the app cache and are removed with their queue entries.

Clips that already meet the complete share preset are shared directly without recompression.

## Export preset

- Up to 1920×1080 without upscaling; aspect ratio and orientation are preserved.
- H.264 AVC, 8-bit YUV 4:2:0, limited-range BT.709 SDR.
- Original frame rate through 60 fps; 100 fps becomes 50 and 120 fps becomes 60 without changing duration.
- 10 Mbps through 30 fps and 15 Mbps above 30 fps.
- AAC-LC, 48 kHz, 192 kbps stereo. For multichannel camera audio, only source channels 1 and 2 are used.
- Fast-start MP4 with the source creation time retained when the active muxing path exposes it.

HDR, Dolby Vision, encrypted media, and detected Log transfer characteristics are rejected instead of being converted with incorrect color. Untagged Log footage cannot be identified reliably and should not be sent through this SDR preset.

## Architecture

The project has three modules:

- `app`: Compose UI, Room queue, document picker, MediaStore publishing, notifications, and the foreground media-processing service.
- `transcoder`: probe/export contracts, Media3 hardware conversion, and hybrid engine coordination.
- `ffmpeg`: a Kotlin adapter over the pinned FFmpegKitNext 8.1.1 ARM64 AAR and its reproducible source-build recipe.

Media3 is tried for supported 4:2:0 clips. H.264/H.265 4:2:2 and 4:4:4 clips, plus failed platform decodes, use FFmpeg's software decoders and FFmpeg's `h264_mediacodec` encoder. No GPL H.264 encoder is bundled. If the phone has no suitable Android H.264 encoder, conversion stops with an explicit error.

## Build

Requirements:

- Current stable Android Studio with its bundled JDK.
- Android SDK Platform 36 and Build Tools 36.

Open the repository in Android Studio and let it create `local.properties`, or set `sdk.dir` yourself. The verified ARM64 FFmpegKitNext AAR is committed, so a normal build needs no native toolchain:

```sh
./gradlew :app:assembleDebug
```

To reproduce the decoder AAR, install Java 17, Android NDK `28.2.13676358`, GNU sed, and pkg-config, then run:

```sh
export JAVA_HOME=/path/to/jdk-17
export ANDROID_SDK_ROOT=/path/to/android-sdk
export ANDROID_NDK_ROOT="$ANDROID_SDK_ROOT/ndk/28.2.13676358"
./ffmpeg/scripts/build_ffmpegkit_next_android.sh
```

The script checks out FFmpegKitNext commit `1022763a9488f0995db6505d4d4142347714758d`, builds only `arm64-v8a` with FFmpeg 8.1.2 and Android MediaCodec, and leaves GPL and nonfree components disabled. The committed AAR SHA-256 is `56ac4a834c2f165afae33d860c91478412b1b277dfcc87193810dea849288938`.

## Test

```sh
./gradlew :transcoder:testDebugUnitTest :ffmpeg:testDebugUnitTest :app:assembleDebug :app:assembleDebugAndroidTest :app:lintDebug
./test-fixtures/generate_fixtures.sh
./test-fixtures/validate_output.sh input.mp4 converted.mp4
```

Instrumentation and real-device conversion tests require an Android 15+ ARM64 device. The private A6700 matrix and manual sharing checks are documented in [docs/TEST_MATRIX.md](docs/TEST_MATRIX.md). Real camera clips belong in `test-fixtures/private/`, which is gitignored.

## License and independence

Application code is licensed under Apache-2.0. FFmpegKitNext and its dynamically linked FFmpeg build are separate works distributed under LGPL-3.0-or-later; see [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md) and [ffmpeg/README.md](ffmpeg/README.md).

Camera Video Converter is an independent project and is not affiliated with or endorsed by Sony.

## Privacy

Camera Video Converter processes videos entirely on the device and collects no data. See the
[privacy policy](https://foksa.github.io/camera-video-converter/privacy/).
