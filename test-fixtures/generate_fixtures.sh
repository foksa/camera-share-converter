#!/usr/bin/env bash
set -euo pipefail

command -v ffmpeg >/dev/null || { echo "ffmpeg is required" >&2; exit 1; }
command -v ffprobe >/dev/null || { echo "ffprobe is required" >&2; exit 1; }

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
OUT="$SCRIPT_DIR/generated"
mkdir -p "$OUT"

video_source="testsrc2=size=1280x720:rate=24"
audio_source="sine=frequency=880:sample_rate=48000"

ffmpeg -hide_banner -loglevel error -y \
  -f lavfi -i "$video_source" -f lavfi -i "$audio_source" -t 2 \
  -c:v libx264 -pix_fmt yuv420p -profile:v high -c:a aac -b:a 192k \
  "$OUT/h264_8bit_420_hd_24_aac.mp4"

ffmpeg -hide_banner -loglevel error -y \
  -f lavfi -i "testsrc2=size=1920x1080:rate=30" -t 2 \
  -c:v libx264 -pix_fmt yuv422p10le -profile:v high422 -an \
  "$OUT/h264_10bit_422_hd_no_audio.mp4"

ffmpeg -hide_banner -loglevel error -y \
  -f lavfi -i "testsrc2=size=1280x720:rate=25" -t 2 \
  -c:v libx264 -pix_fmt yuv444p10le -profile:v high444 -an \
  "$OUT/h264_10bit_444_hd.mov"

ffmpeg -hide_banner -loglevel error -y \
  -f lavfi -i "testsrc2=size=3840x2160:rate=30" -t 1 \
  -c:v libx265 -pix_fmt yuv420p10le -tag:v hvc1 -an \
  "$OUT/hevc_10bit_420_4k.mp4"

for fps in 60 100 120; do
  ffmpeg -hide_banner -loglevel error -y \
    -f lavfi -i "testsrc2=size=1280x720:rate=$fps" -t 1 \
    -c:v libx264 -pix_fmt yuv420p -an "$OUT/h264_8bit_420_hd_${fps}fps.mp4"
done

ffmpeg -hide_banner -loglevel error -y \
  -i "$OUT/h264_8bit_420_hd_24_aac.mp4" -c copy -metadata:s:v:0 rotate=90 \
  "$OUT/h264_rotation_90.mp4"

ffmpeg -hide_banner -loglevel error -y \
  -f lavfi -i "testsrc2=size=720x576:rate=50" -t 2 \
  -vf "tinterlace=mode=interleave_top" -flags +ilme+ildct \
  -c:v libx264 -pix_fmt yuv420p -an "$OUT/h264_interlaced_25.mp4"

ffmpeg -hide_banner -loglevel error -y \
  -f lavfi -i "testsrc2=size=1280x720:rate=25" \
  -f lavfi -i "anullsrc=channel_layout=5.1:sample_rate=48000" -t 2 \
  -c:v libx264 -pix_fmt yuv420p -c:a pcm_s24le "$OUT/h264_pcm_5_1.mov"

ffmpeg -hide_banner -loglevel error -y \
  -i "$OUT/h264_8bit_420_hd_24_aac.mp4" -c copy \
  -movflags +frag_keyframe+empty_moov "$OUT/h264_fragmented.mp4"

head -c 40000 "$OUT/h264_8bit_420_hd_24_aac.mp4" > "$OUT/truncated.mp4"

echo "Synthetic fixtures written to $OUT"
