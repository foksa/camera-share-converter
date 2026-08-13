# Release checklist

- [ ] Run unit, instrumentation, lint, synthetic fixture, private A6700, and manual share tests.
- [ ] Confirm the APK/AAB contains only ARM64 FFmpeg libraries and has no `INTERNET` permission.
- [ ] Rebuild the pinned FFmpegKitNext AAR under Java 17 and confirm its upstream unit tests pass.
- [ ] Confirm the bundle reports LGPL v3, FFmpeg 8.1.2, Android MediaCodec enabled, and GPL/nonfree options disabled.
- [ ] Preserve `LICENSE`, `NOTICE`, `THIRD_PARTY_NOTICES.md`, exact FFmpegKitNext/FFmpeg source references, AAR checksum, and the in-app About notice.
- [ ] Review the no-data-collected Play Data safety declaration and publish `PRIVACY.md` at a stable public URL.
- [ ] Use a release keystore outside the repository and Play App Signing.
- [ ] Complete codec-patent and Sony trademark review before production distribution.
- [ ] Upload to Play internal testing, then closed testing; review pre-launch reports before production.
- [ ] Verify target SDK/API 36 against the Play requirement in force on the upload date.
