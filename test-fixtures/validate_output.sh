#!/usr/bin/env bash
set -euo pipefail

if [[ $# -ne 2 ]]; then
  echo "Usage: $0 SOURCE OUTPUT" >&2
  exit 2
fi
command -v ffprobe >/dev/null || { echo "ffprobe is required" >&2; exit 1; }

SOURCE="$1"
OUTPUT="$2"

video_field() {
  ffprobe -v error -select_streams v:0 -show_entries "stream=$1" -of default=nw=1:nk=1 "$OUTPUT"
}
audio_field() {
  ffprobe -v error -select_streams a:0 -show_entries "stream=$1" -of default=nw=1:nk=1 "$OUTPUT"
}

[[ "$(video_field codec_name)" == "h264" ]] || { echo "video codec is not H.264" >&2; exit 1; }
[[ "$(video_field pix_fmt)" == "yuv420p" ]] || { echo "pixel format is not 8-bit YUV 4:2:0" >&2; exit 1; }

width="$(video_field width)"
height="$(video_field height)"
(( width <= 1920 && height <= 1080 )) || { echo "output exceeds 1080p" >&2; exit 1; }

rate="$(video_field avg_frame_rate)"
awk -v r="$rate" 'BEGIN { split(r,a,"/"); if (a[2] == 0 || a[1]/a[2] > 60.01) exit 1 }' || {
  echo "output exceeds 60 fps" >&2
  exit 1
}

audio_codec="$(audio_field codec_name || true)"
if [[ -n "$audio_codec" ]]; then
  [[ "$audio_codec" == "aac" ]] || { echo "audio codec is not AAC" >&2; exit 1; }
  [[ "$(audio_field channels)" == "2" ]] || { echo "audio is not stereo" >&2; exit 1; }
  [[ "$(audio_field sample_rate)" == "48000" ]] || { echo "audio is not 48 kHz" >&2; exit 1; }
fi

source_duration="$(ffprobe -v error -show_entries format=duration -of default=nw=1:nk=1 "$SOURCE")"
output_duration="$(ffprobe -v error -show_entries format=duration -of default=nw=1:nk=1 "$OUTPUT")"
awk -v a="$source_duration" -v b="$output_duration" 'BEGIN { d=a-b; if (d<0) d=-d; if (d>0.100) exit 1 }' || {
  echo "duration differs by more than 100 ms" >&2
  exit 1
}

echo "Output matches the Camera Share preset."
