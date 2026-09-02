# Release checklist

## Build and verify

- [ ] Run unit, instrumentation, lint, synthetic fixture, private A6700, and manual share tests.
- [ ] Confirm the AAB contains only ARM64 FFmpeg libraries and has no `INTERNET` permission.
- [ ] Rebuild the pinned FFmpegKitNext AAR under Java 17 and confirm its upstream unit tests pass.
- [ ] Confirm the bundle reports LGPL v3, FFmpeg 8.1.2, Android MediaCodec enabled, and GPL/nonfree options disabled.
- [ ] Preserve `LICENSE`, `NOTICE`, `THIRD_PARTY_NOTICES.md`, exact FFmpegKitNext/FFmpeg source references, AAR checksum, and the in-app About notice.
- [ ] Verify target SDK/API against the Play requirement in force on the upload date. New apps and updates must target API 36 or higher from 31 August 2026.
- [ ] Sign with the release keystore described by a gitignored `keystore.properties`, and keep Play App Signing enabled. The release build fails loudly rather than falling back to the debug key.
- [ ] Confirm `versionCode` has never been uploaded before. Play rejects a reused value permanently.

## Legal

- [ ] Complete codec-patent and Sony trademark review before production distribution.

## Play Console: App content declarations

- [ ] Privacy policy URL. Live at https://foksa.github.io/camera-video-converter/privacy
- [ ] App access. All functionality is available without an account or login.
- [ ] Ads. The app contains no ads.
- [ ] Content rating questionnaire.
- [ ] Target audience and content. Choose an adult age band so the Families policy does not apply.
- [ ] News apps, government apps, financial features, health apps. All no.
- [ ] Data safety. No data collected and none shared: no internet permission, ads, analytics, or accounts.
- [ ] Advertising ID. Not used, and the permission is absent from the manifest.
- [ ] Foreground service permissions. Declare `FOREGROUND_SERVICE_MEDIA_PROCESSING` with a use-case
      description and a publicly reachable link to a video showing a conversion running in the app.
      Required since target SDK 34. This is the slowest item to prepare, so start it first. Each
      declared service type is reviewed separately, so declare only types the app actually starts.

## Rollout

- [ ] Upload to internal testing and read the pre-launch report before promoting to production.
- [ ] Organization accounts are exempt from the closed-testing requirement of 12 testers for 14 days
      that applies to personal accounts, so internal testing can be promoted straight to production.
      Verified in the Play Console for account 8109563273994094457 on 2 September 2026.
