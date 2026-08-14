# Test matrix

## Automated synthetic coverage

`test-fixtures/generate_fixtures.sh` creates short clips covering H.264 and HEVC, 8/10-bit, 4:2:0/4:2:2/4:4:4, HD/4K, 24–120 fps, rotation, interlacing, AAC/PCM/multichannel/no-audio, MOV, fragmented MP4, and truncation. Run each supported fixture through both forced routes on an ARM64 Android 13+ test device:

1. Media3 hardware route for 4:2:0 inputs.
2. FFmpeg software-decode fallback for all inputs, including 4:2:2 and 4:4:4.

Validate every success with `test-fixtures/validate_output.sh`, then play it through Android's platform decoder.

## Queue and lifecycle coverage

- Multiple selections retain FIFO conversion order.
- Cancel deletes the pending MediaStore row and temporary output.
- Retry starts a clean conversion, including analysis interrupted by process death.
- Screen-off/background conversion retains foreground notification progress.
- Force-stop/process death marks the active item Interrupted on the next launch and deletes stale pending rows.
- Non-seekable provider input is staged only when size and free-space checks pass; an unknown-size pipe fails clearly.
- Insufficient storage fails before staging/conversion.
- Repeated source names become `_share_1080p.mp4`, `_share_1080p_2.mp4`, and so on.
- Denying notification permission still allows the foreground task under Android's system behavior and leaves in-app progress visible.
- Android 15+ media-processing timeout stops safely and leaves no partial output.
- Android 13 and 14 use the `dataSync` foreground-service fallback; Android 15+ uses `mediaProcessing`.
- Verify the foreground service starts and cancellation is recorded on one API 33 or 34 device before release.

## Private A6700 clips

Keep user-recorded 5–10 second files under `test-fixtures/private/`:

- XAVC S: 8-bit and 10-bit 4:2:0/4:2:2.
- XAVC S-I: 10-bit 4:2:2 with LPCM and multichannel variants.
- XAVC HS: HEVC 10-bit 4:2:0/4:2:2.
- 24/25/30/50/60/100/120 fps.
- Landscape and portrait metadata.
- S-Cinetone SDR.
- S-Log and HLG samples, which must be rejected with the expected explanation.

## Manual release gate

- Samsung Galaxy S25 Ultra on the current production firmware.
- Playback in Samsung Gallery and Google Photos.
- Share sheet delivery to at least one messaging app and one social app.
- Cancel, retry, screen-off, low-storage, process interruption, and notification denial.
- Review Play pre-launch reports on phone and tablet profiles.
