# Third-party notices

## FFmpegKitNext 8.1.1 and FFmpeg 8.1.2

Camera Video Converter distributes a locally built FFmpegKitNext 8.1.1 Android AAR containing dynamically linked FFmpeg 8.1.2 shared libraries. The bundle is licensed under the GNU Lesser General Public License, version 3.0 or later.

- FFmpegKitNext source: https://github.com/arthenica/ffmpeg-kit-next/tree/1022763a9488f0995db6505d4d4142347714758d
- FFmpeg source used by the build: https://github.com/arthenica/FFmpeg/tree/38b88335f99e76ed89ff3c93f877fdefce736c13
- FFmpeg upstream release: https://ffmpeg.org/releases/ffmpeg-8.1.2.tar.xz
- Build and relinking instructions: `ffmpeg/scripts/build_ffmpegkit_next_android.sh`
- Committed AAR SHA-256: `56ac4a834c2f165afae33d860c91478412b1b277dfcc87193810dea849288938`
- License: https://www.gnu.org/licenses/lgpl-3.0.html
- FFmpeg compliance guidance: https://ffmpeg.org/legal.html

FFmpegKitNext is built with its default `--enable-version3` configuration and Android MediaCodec support. GPL and nonfree options are disabled. No GPL/nonfree external encoder, including libx264, libx265, or libfdk-aac, is included.

## cpu_features 0.11.0

FFmpegKitNext includes Google's `cpu_features` library under the Apache License 2.0.

- Source: https://github.com/arthenica/cpu_features/tree/81d13c49649f0714dd41fb56bb246398b6584085

The release bundle retains the AAR's LGPL, corresponding-source, and cpu_features notices in `res/raw`, includes the GNU GPLv3 text required by LGPLv3, and exposes all of them from the in-app About dialog. AndroidX, Kotlin, and other Maven dependencies retain their respective licenses; Gradle dependency metadata is the authoritative version record for those components.
