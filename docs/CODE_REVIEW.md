# Camera Video Converter — Architecture & Code Quality Review

**Reviewed:** 2026-08-14 · **Commit:** `343da6d` plus uncommitted working tree (thumbnail feature in flight)
**Scope:** All first-party Kotlin, Gradle configuration, licensing, tests, and docs. The vendored `.android-sdk/` (correctly gitignored, not tracked) is excluded.

---

## 1. Executive summary

This is a **small, unusually disciplined codebase**. ~3,150 lines of Kotlin across three Gradle modules, with a genuine domain layer, an engine abstraction that is actually implemented twice, no dependency-injection framework cargo cult, no god objects in the UI, and a build that pins every version through a catalog. The README is accurate — a rare thing — and the LGPL/FFmpeg supply chain is documented to a standard most commercial apps do not reach (committed SHA-256, reproducible build script, pinned upstream commit).

The problems are not architectural rot. They are **concentrated in five places**:

0. **Two release-blocking defects invisible in debug builds** — `FfmpegNativeBridge.transcode()` runs a potentially multi-gigabyte file copy on the main thread (§4.0), and `isShrinkResources` strips the FFmpeg LGPL and written-source notices out of the shipped AAB (§4.5). Plus a third that needs a device to catch: the `mediaProcessing` foreground-service type is API 35, but `minSdk` is 33 (§4.5b).
1. **Two independent probe implementations that disagree** — the platform fallback is materially weaker than the FFmpeg one, and the disagreement is silent (§4.1).
2. **Two colour/metadata classification bugs that reject or mangle valid footage** — BT.2020 SDR is told to FFmpeg as BT.709 (§4.2), and any file with `vlog` in its *filename* is refused as Log footage (§4.2b).
3. **`JobRepository` is the duplication and complexity hotspot** — two near-identical 40-line analysis blocks, and every write is a read-modify-write (§4.3, §5).
4. **No CI, no lint gate, no static analysis, and the one pure-logic routing test is stranded in `androidTest`** where it needs a physical ARM64 device to run (§8).

None of these is a "rewrite it" problem. Item 0 is a one-line fix. Items 1–3 are each a focused refactor of one file. Item 4 is a day of setup with large downstream leverage.

### Scorecard

| Dimension | Grade | Note |
|---|:---:|---|
| Module boundaries & dependency direction | **A−** | Clean, acyclic, correctly inverted via interfaces |
| Domain modelling | **B+** | Good sealed/enum discipline; some dead fields, some primitive obsession in persistence |
| Concurrency & lifecycle | **C** | Blocking I/O on Main in the hot path; two structured-concurrency escapes; inconsistent cancellation contract between the two engines |
| Correctness (media pipeline) | **C+** | Strong FFmpeg craft undermined by two classification bugs and a probe-parity gap |
| Duplication | **C+** | Three verbatim copies of one helper; two parallel probe implementations; one repeated 40-line block |
| Error handling & UX surfacing | **B** | Errors persist and display well; snackbar host is wired to nothing |
| Testing | **C** | Good tests exist, cover the right things, but are few, one is in the wrong source set, and the fixture validator misses six documented guarantees |
| Build, tooling & CI | **C−** | Excellent catalog hygiene, zero automation |
| Licensing & supply chain | **C** | Exemplary *intent* — pinned commits, verified SHA-256, reproducible script — undone in the shipped artifact by one shrinker flag (§4.5). Source tree alone would be an A. |
| Documentation | **A−** | README matches the code; docs/ is thin but honest |

---

## 2. What the system does

Sony A6700 (and other camera) footage — XAVC H.264/H.265, often 4K, 4:2:2, 10-bit, 100/120 fps — is transcoded on-device into a "share preset": **1080p H.264 8-bit 4:2:0 BT.709 SDR, AAC-LC 48 kHz stereo, faststart MP4**, saved to `Movies/Camera Video Converter/` via MediaStore. Everything is offline; the app has no internet permission.

The interesting design decision is the **hybrid engine**: Android's Media3 `Transformer` (hardware, fast, but cannot decode 4:2:2/4:4:4) is tried first, and a bundled FFmpeg build (software decode → `h264_mediacodec` hardware encode) is the fallback. No GPL encoder is bundled, so if the device has no MediaCodec H.264 encoder, conversion fails explicitly rather than silently producing nothing.

---

## 3. Architecture

### 3.1 Module graph

```
        ┌──────────────────────────────────────────┐
        │  :app                                    │
        │  Compose UI · ViewModel · Room queue      │
        │  MediaStore output · Foreground service   │
        └───────────┬──────────────────┬───────────┘
                    │                  │
                    ▼                  ▼
        ┌───────────────────┐   ┌──────────────────────┐
        │  :ffmpeg          │──▶│  :transcoder         │
        │  FFmpegKitNext    │   │  Domain contracts    │
        │  adapter + AAR    │   │  Media3 engine       │
        └───────────────────┘   │  Hybrid router       │
                                └──────────────────────┘
```

**This is the right shape.** `:transcoder` owns the contracts (`TranscodeEngine`, `NativeMediaBridge`, `MediaProbe`, `ExportSpec`) and depends on nothing project-local. `:ffmpeg` depends on `:transcoder` and implements its interfaces — dependency inversion done properly, not decoratively. `:app` composes both. The graph is acyclic and the heavy native AAR is quarantined in a leaf module, so `:transcoder` unit tests run on the JVM with no native dependency.

`HybridTranscoder` (`transcoder/…/HybridTranscoder.kt`) is 50 lines and does exactly one thing: route, fall back, delegate cancellation. It knows nothing about FFmpeg or Media3 specifically. This is the best-designed class in the repo.

### 3.2 Where the architecture leaks

**Dependency direction is right, but `:app` reaches through `:transcoder` into concrete types.** `app/build.gradle.kts` declares both `:transcoder` and `:ffmpeg` as `implementation`, yet `CameraShareApplication.kt` constructs `FfmpegNativeBridge`, `Media3TranscodeEngine`, `PlatformMediaProbe` and `HybridTranscoder` by name. The abstraction exists but the composition root bypasses it — which is fine and normal for a composition root, but it means `:app` cannot be built or tested against fakes without also building the 7.9 MB native AAR.

**User-facing English copy lives in the domain layer.** `MediaProbe.rejectionReason` (`transcoder/…/Models.kt:47-56`) returns strings like `"HLG HDR needs tone mapping, which is not available in this version."` A pure-Kotlin domain module is producing presentation copy. This is why the app has exactly one `strings.xml` entry (`app_name`) and 64 hardcoded string literals in `CameraShareApp.kt` alone: localisation is structurally blocked, not merely deferred. Returning a `RejectionReason` enum and mapping to `@StringRes` in `:app` would fix both problems at once.

**`FfmpegNativeBridge` is accreting responsibilities.** At 528 lines it now implements *three* roles: `NativeMediaBridge` (probe), `TranscodeEngine` (convert), and — as of the working-tree change — `ThumbnailGenerator`. It also contains its own JSON parsing, codec/profile lookup tables, SAF/staging I/O, storage accounting, and byte formatting. The probe-parsing half (~180 lines: `parseProbe`, `rotationDegrees`, `transferCharacteristic`, `bitDepth`, `videoCodec`, `codecLabel`, `profileLabel`, `chromaSampling`, `parseRate`) is cohesive and independent of transcoding — it wants to be `FfmpegProbeParser`, which would also make it **unit-testable without a device**, which it currently is not.

### 3.3 Presentation layer

There *is* a real `ViewModel` (`CameraShareViewModel`, `MainActivity.kt:88`), and the Compose tree is properly decomposed — `CameraShareApp` is 114 lines but delegates to `EmptyState`, `PresetCard`, `JobCard`, `JobThumbnail`, `JobActions`, `AboutDialog`. **This is not a god composable**, contrary to what the raw 473-line file count suggests.

State flows one way: Room → `Flow<List<JobEntity>>` → `map(::toDomain)` → `stateIn` → `collectAsStateWithLifecycle`. Room is the single source of truth, so state survives process death correctly. That is a genuinely good decision for a long-running background job queue and it is the reason `recoverInterruptedJobs()` can work at all.

The dependency-injection approach is a hand-rolled service locator: `AppContainer` on `Application`, reached via `(application as CameraShareApplication).container`. For an app this size, skipping Hilt is a defensible call. The cost is that `CameraShareViewModel` cannot be constructed in a test without a real `Application`, and `AppContainer` eagerly builds the FFmpeg bridge, the Room database, and both engines at process start.

---

## 4. Findings

Severity: **Critical** = ships broken output or crashes · **High** = wrong results or release risk · **Medium** = maintainability/robustness · **Low/Nit** = polish.

### 4.0 CRITICAL — `transcode()` runs blocking I/O, including a whole-file copy, on the main thread

`FfmpegNativeBridge.probe()` (`:76`) and `generateThumbnail()` (`:88`) both correctly open with `withContext(Dispatchers.IO)`. **`transcode()` (`:122`) does not.** It then performs, on whatever context the caller supplies:

- `request.outputFile.parentFile?.mkdirs()` and `.delete()` (`:133-134`)
- `prepareInput(...)` (`:136`), whose staging branch copies **the entire source file** via `source.copyTo(target)` (`:330-331`)

The caller chain is `ConversionService.kt:48` (`lifecycleScope.launch` → `Dispatchers.Main.immediate`) → `:80` → `HybridTranscoder.kt:44` → here. So for any content provider that returns a non-seekable descriptor — Google Drive, many cloud providers, some SD-card providers — the app copies a multi-gigabyte camera file **on the main thread**, producing a guaranteed ANR.

This is the single highest-severity finding in the review and the fix is one line: wrap the body in `withContext(Dispatchers.IO)`, matching the two sibling methods. That the other two methods already do it makes this look like a straightforward omission rather than a deliberate choice.

### 4.1 HIGH — The two probe implementations disagree, and the weaker one is the fallback

`MediaAnalyzer` (`transcoder/…/MediaAnalyzer.kt:9-15`) tries `FfmpegNativeBridge.probe()` first and silently falls back to `PlatformMediaProbe` on any failure:

```kotlin
if (native?.isAvailable == true) {
    runCatching { native.probe(uri) }.getOrNull()?.let { return Result.success(it) }
}
return platformProbe.probe(uri)
```

The two implementations are **not equivalent**:

| Signal | `FfmpegNativeBridge.parseProbe` | `PlatformMediaProbe` |
|---|---|---|
| Log transfer (S-Log3 etc.) | Detected via `LOG_MARKERS` metadata scan | **Never detected** — no LOG branch exists |
| Encryption | `encv`/`enca` tags + property scan | **Hardcoded `encrypted = false`** (`:51`) |
| Interlacing | `field_order` property | **Never set** — defaults to `false` |
| Creation time | Parsed from tags | **Hardcoded `null`** (`:55`) |
| Chroma 4:2:2/4:4:4 | Pixel-format string | AVC profile constants only; **HEVC 4:2:2 falls through to `YUV420`** (`:92-97`) |

**Consequence:** on a device where FFmpegKit fails to load — which the app explicitly anticipates and surfaces in `PresetCard` — S-Log3 footage probes as `TransferCharacteristic.UNKNOWN`, `rejectionReason` returns `null`, the clip is accepted, and Media3 transcodes it with no log-to-Rec.709 transform. The user gets a washed-out, flat, unusable video with no error. The README's promise that "detected Log transfer characteristics are rejected" quietly stops holding.

The same path means DRM-protected video is never rejected by the platform probe, and 10-bit HEVC 4:2:2 can be misclassified as 4:2:0 and routed to Media3, which cannot decode it (it will fail, then fall back — so this one degrades safely).

**Recommendation:** make the probe contract explicit about confidence. Add a `probeSource: ProbeSource` or `unknownSignals: Set<Signal>` field to `MediaProbe`, and have `rejectionReason` refuse to green-light HDR/Log-capable codecs when the transfer characteristic could not be positively established by a probe that is *capable* of establishing it. Failing closed on the weaker probe is the correct default for a converter whose entire value proposition is colour correctness.

### 4.2 HIGH — BT.2020 SDR is misclassified as BT.709, then converted as BT.709

`FfmpegNativeBridge.kt:508` lists BT.2020 transfer functions as SDR, and `:386` maps the whole set to BT.709:

```kotlin
val SDR_TRANSFER_NAMES = setOf(
    "bt709", "gamma22", "gamma28", "smpte170m", "smpte240m",
    "bt2020-10", "bt2020-12", "iec61966-2-1",
)
```

Anything in that set maps to `TransferCharacteristic.BT709`. Then `FfmpegCommandFactory.kt:20` builds:

```
colorspace=all=bt709:range=tv:iall=bt709:irange=tv:format=yuv420p:dither=fsb
```

`iall=bt709` **asserts the input is BT.709**. For genuine BT.2020-primaries footage this is a no-op conversion of a wide-gamut source into a narrow-gamut container without any gamut mapping — greens and reds shift visibly and saturation is wrong. The `colorspace` filter is being handed a false premise, so it cannot correct anything.

Worse, `isAlreadyCompatible()` (`Models.kt:184`) checks `transfer != HLG/PQ/DOLBY_VISION/LOG` — a BT.2020 clip passes, is marked `ALREADY_COMPATIBLE`, and is **never converted at all**, so it is handed to the share sheet still tagged BT.2020.

**Recommendation:** BT.2020 is a colour *primaries* concern, not a transfer concern, and the model currently conflates the two. Either (a) add a `ColourPrimaries` field to `MediaProbe` and drive `iall=` from it, or (b) at minimum, stop treating `bt2020-10`/`bt2020-12` as BT.709 and route them through the same rejection path as HLG until real gamut mapping exists. Option (b) is a two-line change and is consistent with the app's stated conservative philosophy.

### 4.2b HIGH — A file named `beach-vlog.mp4` is rejected as Log footage

`FfmpegNativeBridge.kt:256` flattens the **entire ffprobe properties blob** into one lowercased string:

```kotlin
val allMetadata = media.getAllProperties()?.toString().orEmpty().lowercase()
```

`:385` then substring-matches it against `LOG_MARKERS` (`:518`), which includes `"vlog"`:

```kotlin
if (LOG_MARKERS.any(allMetadata::contains)) return TransferCharacteristic.LOG
```

ffprobe's `format` object includes **`filename`**, along with every container comment and encoder tag. So any clip whose filename or metadata happens to contain `vlog` — an extremely common word for exactly this app's audience — is classified `TransferCharacteristic.LOG` and refused with *"Log footage needs a camera-specific color transform, which is not available in this version."* The user has no way to understand why, because nothing about their file is actually Log.

The same unscoped-substring pattern appears in `isEncrypted` (`:391-393`), which matches `"encryption"` against the whole stream JSON.

**Fix:** scope the match to the fields that actually carry this signal — `stream.tags.encoder`, `format.tags.com.sony.*` — rather than the serialised whole.

### 4.2c HIGH — The profile-retry loop re-runs full transcodes for failures no profile can fix

`FfmpegNativeBridge.kt:147-184` loops `high → main → baseline` on **any** non-cancel failure. But `indicatesEncoderUnavailable()` — the one signal that proves retrying is pointless — is only consulted **after** the loop exits (`:187`).

So if `h264_mediacodec` is missing, or the input is corrupt, or the disk fills mid-write, the user sits through **three complete full-length software-decode failures** before seeing an error. On a 40-minute 4K clip that is hours.

Two related defects in the same loop:
- **`lastDetail` only ever holds the *last* attempt's logs** (`:179`). The `high` failure is usually the diagnostic one; by the time `baseline` fails, `technicalDetail` describes baseline. Error reports point at the wrong attempt.
- **Progress jumps backwards silently.** Each retry restarts from 0 without emitting `TranscodeProgress(0)` (unlike `HybridTranscoder.kt:30`), so the bar goes 87% → 3% with no explanation.

### 4.2d HIGH — `-loglevel info` retains full FFmpeg logs in memory across three retries

`FfmpegCommandFactory.kt:26` uses `-loglevel info` for transcode — while the thumbnail path correctly uses `-loglevel error` (`:65`). At `info`, FFmpeg emits continuous `frame=… time=…` status lines, and FFmpegKit buffers every line per session plus a global session history. `session.getAllLogsAsString()` (`:179`) then materialises that entire buffer as a single `String` **before** `takeLast(8_000)` truncates it (`:196`).

Three retained retry sessions on a long software decode — precisely the workload this engine exists to handle — is a real OOM path. Use `-loglevel warning` and/or `FFmpegKitConfig.setSessionHistorySize`.

### 4.3 MEDIUM–HIGH — `JobRepository` duplication and read-modify-write writes

Two blocks are near-identical: `addAndAnalyze` (`JobRepository.kt:72-104`) and `retry` (`:180-207`). Both call `analyzer.analyze`, both compute the same three-way state (`FAILED` / `ALREADY_COMPATIBLE` / `QUEUED`), both apply the same `rejectionCode` decoration, both call `thumbnails.generate`, both write the same failure entity. An automated 4-line-window duplication scan across the repo flags **JobRepository.kt more than every other file combined** (lines 100–103, 118–120, 132–136, 150–151, 162–166, 174, 181–183, 194, 199–206).

Extract one `private suspend fun applyAnalysis(entity: JobEntity): JobEntity`. Both call sites collapse to two lines.

Separately, **every state mutation is a `get()` then `update()`** — `markConverting`, `updateProgress`, `markCompleted`, `markFailure`, `updateState` all follow this pattern with no `@Transaction`. Two concurrent writers (the service updating progress, the user hitting Remove) can interleave and lose a write. Targeted `@Query("UPDATE conversion_jobs SET progress = :p WHERE id = :id AND state = 'CONVERTING'")` would be one statement, atomic, and would not touch the other 28 columns.

**Correction:** an earlier draft of this review stated that `updateProgress` fires on every FFmpeg statistics callback. **That is backwards.** The FFmpeg path is the well-behaved one — `FfmpegNativeBridge.kt:159-168` dedupes on integer percent:

```kotlin
val lastPercent = AtomicInteger(-1)
…
if (lastPercent.getAndSet(percent) != percent) { onProgress(TranscodeProgress(percent, processedTimeMs)) }
```

capping it at ~100 callbacks per job. **`Media3TranscodeEngine.kt:130-140` has no such guard** — it polls every 500 ms and emits unconditionally, so a 20-minute hardware transcode fires ~2,400 times, the vast majority with an unchanged percent. Mirroring the FFmpeg `lastPercent` guard into the Media3 poller removes ~96% of the writes, flow re-emissions, and binder traffic on the hardware path, and is a handful of lines.

The per-tick cost is higher than it looks. `ConversionService.kt:80-83` calls `startAsForeground` on every tick, and `conversionNotification` (`:167-190`) constructs **two fresh `PendingIntent`s each time** (`:168`, `:174`) — each a synchronous binder round-trip to `ActivityManagerService` — then calls `startForeground`, a third binder call. So it is 3 binder calls plus 2 DB operations per tick, on the main thread. `NotificationManager.notify(FOREGROUND_NOTIFICATION_ID, …)` is the right API for updates; `startForeground` re-runs FGS type and permission validation every time.

### 4.4 MEDIUM — Two structured-concurrency escapes

**`Media3TranscodeEngine.kt:136`** creates a brand-new `CoroutineScope` inside a `Runnable` that fires every 500 ms:

```kotlin
kotlinx.coroutines.CoroutineScope(Dispatchers.Main.immediate).launchSafely {
    onProgress(TranscodeProgress(progressHolder.progress.coerceIn(0, 99)))
}
```

This scope has no parent, is never cancelled, and is discarded immediately. Progress callbacks escape the caller's job entirely, so they can fire *after* the transcode has completed or been cancelled, writing stale progress into Room. `launchSafely` swallows every exception, so failures here are invisible. The fix is to pass the `withContext` scope down (as the FFmpeg path already does) rather than manufacturing a new one.

**`FfmpegNativeBridge.kt:243`** launches one coroutine per statistics callback:

```kotlin
progressScope.launch { onProgress(timeMs) }
```

These are at least structured (`progressScope` comes from `coroutineScope { }`), but they are unordered — several can be in flight simultaneously and complete out of order, so displayed progress can move backwards. A `Channel(CONFLATED)` consumed by a single collector would be both ordered and naturally rate-limiting.

**The two escapes compound across the engine handoff.** Media3's unparented poller can deliver a stale `onProgress(87)` *after* `HybridTranscoder.kt:30` has emitted `0` and FFmpeg has emitted `3` — so the user sees 0 → 3 → **87** → 4.

### 4.4b HIGH — The two engines have contradictory cancellation and error contracts

The `TranscodeEngine` interface (`Models.kt:164-172`) never states who owns `request.outputFile`, whether `cancel()` must resume the suspend function, or whether `onProgress` may throw. Both implementations answered differently:

| Concern | `Media3TranscodeEngine` | `FfmpegNativeBridge` |
|---|---|---|
| `cancel()` resumes the continuation? | **No** — resume happens only in `onCompleted`/`onError` (`:78-105`); `Transformer.cancel()` (`:154-156`) fires neither. It works only because `ConversionService.kt:124` *also* calls `worker?.cancel()`. | Yes, via the `canceled` flag and `ReturnCode.isCancel` (`:175`) |
| Emits `FailureCode.CANCELED`? | **Never** — which makes `HybridTranscoder.kt:28`'s `code == CANCELED` guard **dead code for the hardware path** | Yes (`:177`) |
| Deletes partial output on cancellation? | Yes (`:143-148`) | **No** — nothing deletes `request.outputFile` on the cancellation path |
| Progress-callback exception? | **Swallowed silently** by `launchSafely` (`:184`) | **Escapes as a raw throwable**, cancelling the scope and bypassing the sealed `TranscodeOutcome` API entirely |

That last row is the dangerous one. `ConversionService.kt:84` catches only `CancellationException`, so if `onProgress` throws — a Room write failure, a notification `SecurityException` — it crashes the service rather than producing a `Failure` outcome.

**Consequence of the partial-output asymmetry:** on user cancel, the FFmpeg path leaves a full-size partial MP4 in the cache. `ConversionService.kt:109`'s `temporary.delete()` does not save it — the Failure branch at `:105-106` calls suspend functions in an already-cancelled scope, so `CancellationException` propagates and `:109` is never reached. The file survives until the next app start.

**Recommendation:** write the ownership and error rules into the `TranscodeEngine` KDoc, then make both implementations conform. Note that if `cancel()` were dropped entirely in favour of plain coroutine cancellation, `HybridTranscoder.active`, `FfmpegNativeBridge.canceled`, and the `activeSession` compare-and-set guard would all disappear together.

### 4.5 CRITICAL — `isShrinkResources` strips the FFmpeg licence and source notices out of the release bundle

**This section originally claimed a ProGuard risk. That claim was wrong, and checking it uncovered something worse in the same area.**

First, the correction. `app/build.gradle.kts:27` enables minification, and I speculated that the AAR's consumer ProGuard rules might not propagate through an `implementation(files(...))` dependency. **They do.** Verified empirically against the release build already on disk:

```
app/build/outputs/mapping/release/configuration.txt:100-110
-keep class com.arthenica.ffmpegkit.FFmpegKitConfig { native <methods>;
    void log(long, int, byte[]); void statistics(...); int safOpen(int); int safClose(int); }
```
```
app/build/outputs/mapping/release/seeds.txt:301
com.arthenica.ffmpegkit.FFmpegKitConfig: int safOpen(int)
```

AGP extracts and applies `proguard.txt` from the AAR. The JNI callbacks survive R8. **There is no release-only JNI stripping.** A corollary worth acting on: `app/proguard-rules.pro`'s `native <methods>` rule is therefore redundant, and should carry a comment saying why it's kept, or someone will later "fix" the file in a way that matters.

**Now the real finding.** `isShrinkResources = true` (`app/build.gradle.kts:27`) removes the FFmpeg licence texts, because they are Android raw resources that no code references:

```
app/build/outputs/mapping/release/resources.txt:224-226
raw:license:2131296271 is not reachable.
raw:license_cpu_features:2131296272 is not reachable.
raw:source:2131296273 is not reachable.
```

Confirmed by inspecting the shipped artifact: `app-release.aab` contains **only** Media3's GLSL files under `base/res/raw/` — `license`, `license_cpu_features` and `source` are all absent. They *are* present in `app-debug.apk`. **This is release-only, and therefore invisible in the build you develop against.**

What is lost:
- The LGPLv3 §4(d) notice for FFmpeg.
- `res/raw/source.txt` — the **written offer of source**, which is the operative compliance artifact.
- Google `cpu_features`' Apache-2.0 attribution, so this is not solely an FSF concern.

**Two supporting gaps make this worse rather than academic:**

1. **The one licence file that does ship is unreachable.** `app/src/main/assets/legal/FFmpegKitNext-LGPL-3.0.txt` survives into the AAB at `base/assets/legal/…` (assets are not shrunk), but **no code ever opens it** — there is no `assets`, `AssetManager`, or `.open(` reference anywhere under `app/src/main/java` (verified). The only user-facing licence statement is a single sentence in the About dialog (`CameraShareApp.kt:423`): *"Application source is Apache-2.0. FFmpegKitNext and FFmpeg are LGPL-3.0-or-later."* Naming a licence is not conveying a copy of it.
2. **There is no GPL-3.0 text anywhere in the repository** (verified). LGPLv3 incorporates GPLv3 by reference and §4(d) requires accompanying the work with *"a copy of the GNU GPL and this license document"* — a requirement stated inside the very file the repo does ship. This gap is inherited from upstream's `res/raw/license.txt` rather than introduced here, but it is unmet either way.

**Fix:** add a `keep.xml` under `res/raw` marking the notices as retained, *or* move the texts to `assets/` and — critically — actually display them from the About dialog. Then add the GPLv3 text. This is a half-day of work that converts an unmet legal obligation into a met one.

**Assessment:** the compliance *intent* in this repo is more careful than most commercial Android apps manage — pinned upstream commits, a verified SHA-256 recorded in three places, a rebuild script that validates its own toolchain — and it is undone in the shipped artifact by a single default-on shrinker flag.

### 4.5b HIGH — `mediaProcessing` foreground-service type does not exist below API 35, but `minSdk = 33`

Verified against `.android-sdk/platforms/android-36/data/api-versions.xml`:

```
FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING    since="35"
FOREGROUND_SERVICE_MEDIA_PROCESSING         since="35"
```

`AndroidManifest.xml:33` declares `android:foregroundServiceType="mediaProcessing"` and `:6` requests the API-35 permission — while `minSdk = 33`. On Android 13 and 14 devices that type bit is unknown to the platform, and `targetSdk = 36` means Android 14 *mandates* a valid FGS type. There is no `Build.VERSION` branch and no fallback type anywhere in the service.

**Fix:** either raise `minSdk` to 35, or declare `mediaProcessing|dataSync` with the matching `FOREGROUND_SERVICE_DATA_SYNC` permission and select the type at runtime. This needs testing on a real Android 13/14 device before release — `docs/TEST_MATRIX.md` should call it out explicitly.

### 4.5c HIGH — `WAKE_LOCK` is explicitly stripped, so long transcodes stall with the screen off

`AndroidManifest.xml:8`:

```xml
<uses-permission android:name="android.permission.WAKE_LOCK" tools:node="remove" />
```

A foreground service exempts the app from Doze and keeps the process alive; it does **not** hold the CPU out of suspend when the screen turns off. Neither Media3 `Transformer` nor FFmpegKit acquires a partial wake lock on your behalf. For an app whose entire purpose is multi-minute — sometimes multi-hour — background transcoding, this means work stops when the user pockets their phone.

This reads as manifest hygiene (stripping a permission pulled in transitively) whose runtime cost wasn't weighed. The neighbouring `ACCESS_NETWORK_STATE` removal on `:7` is genuinely valuable — it structurally enforces the About dialog's "videos never leave your device" claim against transitive manifest merges rather than merely declining to add it. The `WAKE_LOCK` removal on the next line is the one that backfires.

### 4.5d HIGH — Service shutdown races lose the writes that record why a job ended

Four interacting defects in `ConversionService`:

1. **`stopSelf()` cancels `lifecycleScope` out from under the cancellation write.** `cancelCurrent()` (`:122-139`) calls `worker?.cancel()`, which triggers `processQueue`'s `finally` (`:113-119`) — which independently calls `stopSelf()`. `lifecycleScope` on a `LifecycleService` dies at `onDestroy`, so the `markFailure` launched at `:126-132` is cancelled at its first Room suspension point and the row stays `CONVERTING`.
2. **`CancellationException` is caught but not rethrown** (`:84-88`). Execution falls into `:104-107`, which calls the **suspend** `repository.markFailure(...)` inside an already-cancelled coroutine — Room re-throws immediately, so that write never lands either. The intended "record CANCELED here" path is effectively dead code. Terminal writes need `withContext(NonCancellable)`.
3. **`onTimeout` issues two competing writes for the same job.** `:142-152` launches `markFailure(ENGINE_ERROR, "Android's daily media-processing time limit was reached…")`, then `:153` calls `cancelCurrent()`, which launches a *second* `markFailure(CANCELED, "Conversion canceled.")`. Last writer wins, non-deterministically — so the carefully-worded timeout explanation is frequently clobbered by the generic cancel string.
4. **Bare `stopSelf()` ignores `startId`** (`:118`, `:137`). If a new `onStartCommand` arrives after a worker calls `stopSelf()` but before `onDestroy` lands, it sees `worker?.isActive != true` (`:47`) and launches a fresh worker — which the pending stop then destroys mid-job. `stopSelfResult(startId)` is the fix.

**Credit where due:** `onTimeout` is overridden at all, and with the correct API-35 two-argument overload (the one-argument form is the API-34 `shortService` timeout). Most apps miss this entirely.

Two smaller service issues: `startAsForeground("Preparing conversion…", 0, true)` at `:46` runs **unconditionally, before** the `worker?.isActive` guard, so a second start resets a mid-conversion notification to indeterminate — and because the FFmpeg path only emits on integer-percent change, it can stay stuck on "Preparing conversion…" for tens of seconds. It also fires when the queue is empty, flashing a notification that `processQueue` immediately tears down.

### 4.5e MEDIUM–HIGH — The app-start cleanup coroutine races the service

`CameraShareApplication.kt:26-31` fire-and-forgets four cleanup operations on a detached `CoroutineScope(SupervisorJob() + Dispatchers.IO)`. `Application.onCreate` also runs when the **service** starts in a fresh process — via the notification's Cancel `PendingIntent`, or a `startForegroundService` after a process kill — so these genuinely interleave:

- `recoverInterruptedJobs()` (`:28`) runs `UPDATE … SET state='INTERRUPTED' WHERE state IN ('CONVERTING','ANALYZING')`. If `markConverting` (`ConversionService.kt:66`) already ran, the **live** job is flipped to `INTERRUPTED`. Every subsequent progress tick is then silently dropped by the guard at `JobRepository.kt:114`. The UI shows "Interrupted" with a Retry button while the conversion runs to completion invisibly. `markCompleted` doesn't check state, so the final row is correct — but the entire progress UI is dead for that job.
- `cleanupTemporaryFiles()` (`MediaStoreOutput.kt:62-65`) deletes `cacheDir/conversion/*` — the live transcode target — and `cacheDir/staging/*`, where `FfmpegNativeBridge.kt:327` stages the input.
- `cleanupPendingOutputs()` (`:67-86`) deletes every `IS_PENDING=1` row under the app's `RELATIVE_PATH` with no age or ownership filter, including one `createPending` just inserted.

The window is not narrow: cleanup performs a MediaStore query, N deletes, a DB write and a directory listing, while the service does a DB read, a DB write, and the `uniqueName` collision-check **loop** (`MediaStoreOutput.kt:107-109`) before writing its first byte.

*(I initially rated this Low on the grounds that `START_NOT_STICKY` makes a fresh process with an active conversion unlikely. Two agents independently flagged it, and the `recoverInterruptedJobs` → progress-drop mechanism above is more reachable than I first credited — the plainest path is simply a user tapping Convert within a few hundred milliseconds of app launch.)*

**Fix:** gate cleanup on the service being idle, filter by age/ownership, and give the cleanup scope a cancellation story.

### 4.6 MEDIUM — Thumbnail generation blocks the analysis state transition

In the working-tree change, `JobRepository.kt:90-91`:

```kotlin
thumbnails.generate(entity.id, uri, probe)
dao.update(updated)
```

`generate` runs a full FFmpeg session — demux, seek, decode, scale, encode JPEG — *before* the row's state moves off `ANALYZING`. Worse, `ThumbnailStore` serialises every call behind a single global `Mutex` (`ThumbnailStore.kt:18`), so adding ten clips at once produces ten sequential FFmpeg invocations, during which the UI shows ten rows stuck on "Analyzing". The user cannot start converting anything until all thumbnails finish.

Swap the two lines so state lands first, and move `generate` off the critical path (fire into a supervised background scope, or let the UI request it lazily on first display). The `Mutex` is doing double duty as both a directory-write lock and a concurrency limiter; a `Semaphore(1)` around only the FFmpeg call, with the rename left unguarded per-job (each job has a distinct filename), would be more honest about intent.

### 4.7 MEDIUM — `MediaStoreOutput.publish` copies the whole file a second time

`MediaStoreOutput.kt:41-43` transcodes to a cache file, then byte-copies it into the MediaStore pending URI. For a 15 Mbps 1080p clip that is a full second write of potentially gigabytes, doubling both I/O and peak disk requirement. `ContentResolver.openFileDescriptor(pending.uri, "w")` yields a real FD that FFmpeg and Media3 can both write to directly. The `requireSpace` check (`:88`) accounts for the output but not for the simultaneous cache copy, so the "not enough storage" guard under-estimates by roughly 2×.

### 4.6b MEDIUM — App-layer data and UX issues

- **Raw obfuscated stack traces are rendered in the release UI.** `JobRepository.kt:99` and `:203` store `error.stackTraceToString()`; `CameraShareApp.kt:317-319` displays it. With `isMinifyEnabled = true`, users see three lines of `a.b.c(SourceFile)`.
- **Denying `POST_NOTIFICATIONS` degenerates into a silent permanent loop.** `MainActivity.kt:30-32` discards the result boolean: `registerForActivityResult(RequestPermission()) { startConversionService() }`. The FGS start is still *legal* — denial doesn't block starting or running a foreground service, and the start comes from a visible Activity — but the user loses the progress bar and, critically, the Cancel action (`ConversionService.kt:188`). The only remaining cancel affordance requires reopening the app. After two denials the system dialog stops appearing entirely and the callback still starts the service. There is no `shouldShowRequestPermissionRationale`, no rationale UI, and no settings deep-link anywhere in the module.
- **`device-transfer` backup rule omits the database.** `res/xml/data_extraction_rules.xml` excludes `camera_video_converter.db` from `<cloud-backup>` but excludes only `conversion/` from `<device-transfer>`. The job table therefore lands on a new device carrying dead SAF URIs and MediaStore IDs from the old one. The asymmetry looks unintentional. Separately, `android:fullBackupContent` (`AndroidManifest.xml:14`) points at `backup_rules.xml`, which uses the `<full-backup-content>` format that applies only to Android 11 and below — dead config at `minSdk 33`, and misleading enough that someone could edit the wrong file and start shipping the DB to Google Drive.
- **`ThumbnailStore.cleanupOrphans` uses a stale snapshot.** `JobRepository.kt:32-34` calls `dao.allIds()` and *then* `cleanupOrphans(...)`; the mutex is acquired only after the query returns. A job added in that gap exists in the DB but not in the snapshot, so its thumbnail can be deleted as an orphan — permanently, since there is no regeneration path anywhere (the same reason an OS cache eviction leaves a blank preview forever). Passing a lambda that re-reads the IDs *inside* the lock closes it. The filtering logic itself is correct, and the mutex does correctly prevent deletion mid-generation. Nit: `ThumbnailStore.kt:29`'s `pending.delete()` targets a path built from a freshly-minted UUID and can never exist — dead line.
- **`JobEntity` round-tripping loses data in several places.** `toDomain:63` gates the *entire* probe on one column (`codec?.let { … }`), so every other probe field is silently discarded if `codec` is null. `toDomain:55` discriminates the error object on `errorMessage` rather than `errorCode`. `withProbe:89-110` reads like "reset to analysed state" but leaves `progress`, `outputUri`, `errorCode`, `errorMessage` and `errorDetail` untouched — safe today only because both callers pre-clear them, and a landmine for the third. `enumOrDefault` (`:112-113`) allocates a fresh array per call via `enumValues<T>()`, four times per row on every flow emission.
- **State names are stringly-typed in five places.** `JobDao.kt:21`, `:24`, `:36`, `:43` hardcode state literals in SQL and there is no `@TypeConverter`. Renaming a `JobState` constant compiles cleanly, breaks the queries, and — via `toDomain:52`'s `enumOrDefault(state, JobState.FAILED)` — surfaces as *fabricated conversion failures*.
- **`rejectionReason` has two sources of truth.** It is a computed property (`Models.kt:47-56`), but `JobRepository.kt:84-85` persists a *copy* of the same sentence into `errorMessage`. Reword the model and every existing row keeps the old text forever.

### 4.7b MEDIUM — The two engines don't produce the same file

The "export preset" is defined twice with no shared enforcement, and the differences are real:

| Setting | FFmpeg path | Media3 path |
|---|---|---|
| GOP length | 2 s (`FfmpegCommandFactory.kt:33`) | 1 s (`Media3TranscodeEngine.kt:66`) |
| Audio channels | `-ac 2` hardcoded (`:45`) | honours `spec.audioChannels` (`:162`) |
| Colour tagging | explicit `bt709` primaries/trc/matrix/range (`:35`) | not set — inherits whatever the encoder emits |
| SAR | `setsar=1` (`:22`) | not set |
| Frame rate | `fps` filter + `-fps_mode cfr` (`:34`) | `FrameDropEffect`, VFR preserved |
| Width rounding | `spec.width`, forced even by `ExportSpec.even()` | derived from `createForHeight(spec.height)` — Media3 computes its own width, with no guarantee it matches |

Which engine ran is invisible to the user, so the same input can yield measurably different output depending on a routing decision they never see. **Note:** an earlier draft of this review claimed Media3 ignores `spec.width` and could exceed 1080p — that is **incorrect**. `Presentation.createForHeight(request.spec.height)` receives the already-scaled `spec.height`, so aspect ratio is preserved and the 1920×1080 bound holds. The only width concern is even-number rounding, which is minor.

**Also unset: `Composition.HdrMode`.** `Media3TranscodeEngine.kt:150` calls `start()` without it, so the default `HDR_MODE_KEEP_HDR` applies — meaning any HDR clip that slips past the rejection gate (see §4.1) hits a device-dependent Transformer failure instead of a clean message. More interestingly, `HDR_MODE_TONE_MAP_HDR_TO_SDR_USING_OPEN_GL` is the ready-made answer to the HLG gap that `Models.kt:51` currently refuses outright — and HLG is one of the A6700's headline 10-bit modes. **This is the most valuable feature this codebase is one API call away from.**

### 4.7c MEDIUM — Assorted robustness

- **`HybridTranscoder` falls back after failures software cannot fix.** `HybridTranscoder.kt:27-31` retries on every code except `CANCELED`, so `INSUFFICIENT_STORAGE`, `IO`, `INPUT_NOT_SEEKABLE` and `ENCODER_UNAVAILABLE` each trigger a second, far slower, identically-doomed attempt. Whitelist `DECODER_UNAVAILABLE`/`ENGINE_ERROR` instead.
- **`EXPECTED_FFMPEG_VERSION` is an exact string match** (`:499`, checked at `:65`). Bumping the AAR without editing that constant turns every 4:2:2 conversion into *"the decoder pack could not be loaded on this device"* with no build-time signal. Related: `isAvailable` is a `lazy` first touched from `canHandle()` on the main thread (`HybridTranscoder.kt:13`), so the native `loadLibrary` happens on Main.
- **`-map_metadata 0` + `use_metadata_tags` forwards GPS coordinates into the output** (`FfmpegCommandFactory.kt:48`). For an app whose entire purpose is producing files to *share*, location metadata surviving into the shared copy deserves an explicit decision. The Media3 path does not do this — another divergence, and arguably the safer default.
- **`HybridTranscoder.active` is never cleared** (`:10`, set at `:24`/`:43`), and `FfmpegNativeBridge.canceled` is sticky — set at `:203`, cleared only at the *start* of the next transcode (`:132`). A `cancel()` arriving after job N finishes but before job N+1 begins can kill job N+1.
- **App/FFmpeg cache-sweep coupling.** `MediaStoreOutput.kt:64` deletes `cacheDir/staging` by hardcoded string — a directory owned by `FfmpegNativeBridge.kt:327`. Renaming it in `:ffmpeg` silently breaks the sweep with no compile error. `:ffmpeg` should expose its own cleanup entry point. (An agent flagged this as a live delete-under-a-running-job race; I think that's unlikely in practice — `START_NOT_STICKY` plus a foreground service means a fresh process with an active conversion is a narrow case — but the cross-module string coupling is a genuine defect regardless.)

### 4.8 LOW — Dead code and dead configuration

- `ExportSpec.videoMimeType` and `ExportSpec.audioMimeType` (`Models.kt:67-68`) are **never read anywhere in the repo** (verified by grep). Both engines hardcode H.264/AAC — `Media3TranscodeEngine.kt:108-109` and `FfmpegCommandFactory.kt:30,44`. Dead fields that imply a configurability that does not exist.
- `SnackbarHostState` is created and hosted (`CameraShareApp.kt:94,100`) but `showSnackbar` is never called. The snackbar infrastructure is inert; all errors surface only inside job cards.
- The document picker requests `arrayOf("video/mp4", "video/quicktime", "video/*")` — the third entry subsumes the first two, and the same array is written out twice (`CameraShareApp.kt:126` and `:164`).
- `JobState.INTERRUPTED` exists and is written by `recoverInterruptedJobs()`, but nothing in the UI distinguishes it from `FAILED`.
- `MediaProbe.sourceBitrate` (`Models.kt:41`) is probed, persisted (`JobEntity.kt:107`), and **never read** by any decision or any UI element.
- **Dead `when` branch:** `Models.kt:77-79` — `frameRate > 110.0 -> frameRate / 2.0` and `frameRate > 60.0 -> frameRate / 2.0` have identical bodies, so the first is fully subsumed by the second. `ExportSpecTest.kt:36-40` passes either way.

### 4.8b LOW — Small correctness wrinkles

- **`even()` truncates rather than rounds** (`Models.kt:91`, `value and 1.inv()`). A 2160×3840 portrait source computes 607.5 → 607 → **606**, giving 606×1080 (0.5611) against a source ratio of 0.5625 — then `setsar=1` (`FfmpegCommandFactory.kt:22`) bakes the slight stretch in. `ExportSpecTest.kt:29` asserts `606`, locking the behaviour in. Rounding to nearest even would be one character.
- **File-descriptor leak in `prepareInput`** (`FfmpegNativeBridge.kt:305-306`): `direct.statSize` and `querySize(uri)` are both evaluated *before* `direct.close()`. A provider that throws from either leaks the `ParcelFileDescriptor`. Needs `use {}`.
- **Audio is mapped but unconfigured when the probe misses it.** `FfmpegCommandFactory.kt:28` always emits `-map 0:a:0?`, but `-c:a`/`-af`/`-b:a` are conditional on `probe.audioCodec != null` (`:37`). If the probe missed an audio track, it is still encoded — with FFmpeg defaults, bypassing the documented AAC-LC / 48 kHz / 192 kbps preset entirely.
- **`runCatching` around suspend calls swallows `CancellationException`.** `MediaAnalyzer.kt:12` — cancelling analysis silently falls through to a *second* probe (`:14`) instead of aborting. Same pattern in `Media3TranscodeEngine.kt:184`.
- **`-metadata:s:v:0 rotate=0`** (`FfmpegCommandFactory.kt:48`) is the deprecated mechanism (`-display_rotation` is current) and defends against nothing: `-map_metadata 0` copies format-level metadata only, so no input `rotate` tag reaches the output stream. Harmless but confusing.
- **`rotationDegrees` carries three sign conventions in one field.** ffprobe reports `side_data.rotation` as the negation of the `rotate` tag convention, so a 90°-rotated clip yields `90` via `FfmpegNativeBridge.kt:357` and `270` via `:360-364` — both passed through the same `normalizeRotation` (`:368`). Harmless *today*, because the value is only consumed by `displayWidth`/`displayHeight` (`Models.kt:44-45`) where `% 180` makes them equivalent, and `-autorotate` does the real work. The first person to drive a UI badge or a `transpose` filter from this field gets it 180° wrong.
- **`MediaExtractor`'s `KEY_ROTATION` is not a documented contract** (`PlatformMediaProbe.kt:45`). AOSP's MPEG4Extractor populates `"rotation-degrees"`, but the documented route is `MediaMetadataRetriever`. Where absent it silently becomes 0 and portrait clips compute as landscape. *Suspected, not verified* — needs an instrumented test to settle.

### 4.9 LOW — Manifest and platform choices

- `android:screenOrientation="userPortrait"` (`AndroidManifest.xml:23`) — on API 36 large screens, orientation restrictions are ignored by the platform anyway, and it degrades tablet/foldable use. A video app is a natural landscape candidate.
- `android:allowBackup="true"` with a Room database of `content://` URIs. After a device-transfer restore, every persisted URI permission is gone, so the queue restores as a list of rows that cannot be read. `backup_rules.xml` should exclude the database, or backup should be off.
- `abiFilters += "arm64-v8a"` only. This is a deliberate and reasonable call (the AAR only ships arm64), but it excludes all x86_64 devices — including **every Android emulator on Intel and on Apple Silicon**, which is why `HybridTranscoderRouteTest` needs physical hardware. Worth stating explicitly in `docs/TEST_MATRIX.md`.

### 4.9b Input handling security — well contained, one hardening gap

Worth stating explicitly because it is the obvious place for an app like this to be unsafe, and it isn't:

- **No shell is involved anywhere.** Commands are built as `Array<String>` (`FfmpegCommandFactory.kt:15`, `:49`) and passed to `FFmpegKit.executeWithArgumentsAsync`. There is no quoting or escaping surface to get wrong.
- **No user-controlled data reaches a filter graph.** Every interpolation into `-vf`/`-af` is numeric (`spec.width/height/frameRate/audioSampleRate`), and `profile` comes from the closed `H264_PROFILES` list (`:503`).
- **Argument-injection via filename is impossible.** Input is either a `saf:…` handle or a `cacheDir` absolute path (`:300-302`, `:328`); output is `cacheDir/conversion/$jobId.mp4` where `jobId` is a `UUID` (`MediaStoreOutput.kt:57-59`). **The user's chosen filename never becomes an argv element.**

**Gap:** there is no `-f` constraint on the *input* and no `-protocol_whitelist`. The demuxer is auto-probed, so a file that is actually an HLS playlist or a concat script could make FFmpeg follow references outside the intended file. Real-world severity is low — the app holds no `INTERNET` permission, and concat refuses absolute paths without `-safe 0` — but `-f mov,mp4,m4a` plus `-protocol_whitelist file,saf` on the input costs nothing and closes it.

### 4.10 NIT

- `JobRepository.kt:25` and `:264` use fully-qualified `dev.foksa.cameravideoconverter.transcoder.ConversionJob` / `MediaProbe` inline instead of importing.
- `CameraShareApp.kt:171` uses fully-qualified `androidx.compose.foundation.layout.PaddingValues`.
- `Media3TranscodeEngine.kt:136` uses fully-qualified `kotlinx.coroutines.CoroutineScope`.
- `FfmpegNativeBridge.kt:210` uses fully-qualified `kotlinx.coroutines.coroutineScope`.
- `ConversionService.kt:192` types a parameter as `android.net.Uri` inline.
- `FfmpegCommandFactory` is `internal object` — correct. Most `:transcoder` types are public by default; `PlatformMediaProbe`'s private helpers are fine, but `ExportSpec.even()` being private inside a companion is the only visibility hygiene in the module worth copying elsewhere.

---

## 5. Duplication catalogue

| What | Where | Verdict |
|---|---|---|
| `formatBytes(Long): String` — byte-for-byte identical | `MediaStoreOutput.kt:123`, `CameraShareApp.kt:460`, `FfmpegNativeBridge.kt:476` | **Three copies across three modules.** Belongs in `:transcoder` as a shared formatter, or in `:app` with the domain returning raw `Long`. |
| Analysis → state-mapping block | `JobRepository.kt:72-104` vs `:180-207` | ~35 lines, near-identical. Extract one function. |
| Probe implementation | `FfmpegNativeBridge.parseProbe` + helpers (~180 lines) vs `PlatformMediaProbe.kt` (127 lines) | **Semantic duplication with divergent behaviour** — see §4.1. Two teams-of-one implementing the same contract differently. |
| H.264/HEVC profile-ID → label tables | `FfmpegNativeBridge.kt:420-435` vs `PlatformMediaProbe.kt:99-120` | Same knowledge, two encodings (FFmpeg profile ints vs `MediaCodecInfo` constants). Consolidate into one `ProfileLabels` object in `:transcoder`. |
| Deinterlace + scale filter construction | `FfmpegCommandFactory.build:17-23` vs `buildThumbnail:58-62` | Mild and acceptable — the shared part is one `bwdif` line. Not worth abstracting. |
| Storage-check + `SeekableInputException` pattern | `FfmpegNativeBridge.prepareInput` vs `MediaStoreOutput.requireSpace` | Two independent free-space accounting schemes with different reserve constants (32 MB vs 32 MB, on different volumes). Unify into one `StorageBudget` concept. |

---

## 6. Libraries and dependencies

The version catalog (`gradle/libs.versions.toml`) is **clean**: every version is pinned and referenced, Compose goes through the BOM, no floating `+` ranges, no duplicated coordinates. Third-party surface area is deliberately tiny.

| Library | Version | Assessment |
|---|---|---|
| AGP / Kotlin / KSP | 9.3.0 / 2.3.21 / 2.3.9 | Current, mutually consistent |
| Compose BOM | 2026.06.00 | Current |
| Media3 | 1.10.1 | Current; `Transformer` API still `@UnstableApi` — pinned exactly, which is the right mitigation |
| Room | 2.8.4 | Current; KSP (not KAPT) — correct |
| Coroutines | 1.10.2 | Current |
| FFmpegKitNext | 8.1.1 (vendored AAR) | See §7 |
| `smart-exception-java` | 0.2.1 | Transitive requirement of FFmpegKit; correctly declared explicitly rather than relied on |

**Observations:**

- `:transcoder` exposes `MediaProbe`, `ExportSpec`, `ConversionJob` etc. in the public signatures that `:app` consumes, but `:app` declares it as `implementation`. This works only because `:app` also declares it directly. If `:ffmpeg` were ever consumed without `:transcoder`, its public API would be uncompilable. `:ffmpeg` should declare `api(project(":transcoder"))`.
- **`androidx-annotation` — confirmed unused.** Declared at `libs.versions.toml:20` with a pinned version at `:8`, referenced by no module's `dependencies {}` block, and with zero `import androidx.annotation` anywhere in `app/src`, `transcoder/src` or `ffmpeg/src`. Pure dead catalog weight.
- **`androidx-espresso-core` — confirmed unused.** Declared at `app/build.gradle.kts:74`; no `Espresso` token anywhere under `app/src/androidTest/`. Both tests are Compose/JUnit only. Removable.
- **`androidx-junit` — keep it**, despite appearing marginal: `HybridTranscoderRouteTest.kt:4` imports `AndroidJUnit4`, and it supplies `androidx.test:runner` transitively for the `testInstrumentationRunner` at `app/build.gradle.kts:17`.
- **`smart-exception` — keep, and add a comment saying why.** It is declared manually at `ffmpeg/build.gradle.kts:23` *because* the AAR is a `files(...)` dependency with no POM to resolve it transitively, and `FFmpegKitConfig.class` genuinely references `com/arthenica/smartexception/java/Exceptions`. It looks unused and is not — a well-meaning cleanup would produce a `NoClassDefFoundError` on a failure path only.
- **No `androidx.work`.** The queue is driven by a foreground `LifecycleService` started from the Activity. That is a legitimate choice for user-initiated media processing (and `WorkManager` is a poor fit for hour-long foreground work), but it means the queue only advances while the app has been opened at least once since boot, and a job killed by the system is recovered as `INTERRUPTED` rather than retried.

---

## 7. Licensing and supply chain

**This is the strongest part of the repo and should not be weakened.**

The bundled `ffmpeg/libs/ffmpeg-kit-next-8.1.1.aar` (7.9 MB, containing `libavcodec/avfilter/avformat/avutil/swresample/swscale/ffmpegkit` for `arm64-v8a`) is LGPL-3.0-or-later. The compliance posture is:

- ✅ **Checksum published and verified.** README states `56ac4a83…88938`; recomputed `shasum -a 256` on the committed artifact **matches exactly**.
- ✅ **Reproducible build recipe committed** (`ffmpeg/scripts/build_ffmpegkit_next_android.sh`), pinning upstream commit `1022763a…4758d`, FFmpeg 8.1.2, arm64 only, **GPL and nonfree components explicitly disabled** — which is what keeps the app's Apache-2.0 licensing coherent.
- ✅ **Dynamic linking preserved** — the `.so` files are loaded at runtime, satisfying LGPL §4's relinking requirement without needing to ship object files.
- ✅ **Notices present**: `THIRD_PARTY_NOTICES.md`, `NOTICE`, and the full LGPL-3.0 text in `app/src/main/assets/legal/`. The AAR itself also carries `res/raw/license.txt` and `res/raw/source.txt`.
- ✅ **App code is Apache-2.0** and structurally separate (own module, own package).

**…and then the release build throws most of it away.** See §4.5: `isShrinkResources` strips `license`, `license_cpu_features` and `source` from the AAB; the one licence file that does ship is never displayed; and no GPLv3 text exists in the repo. **The compliance posture above describes the source tree, not the artifact.** That gap is the single most consequential finding in this review from a legal standpoint, and it is the reason the licensing grade in §1 is not the A the source tree alone would earn.

**Residual risks:**

1. **FFmpegKit was retired upstream in 2025.** There will be no security patches to FFmpeg 8.1.2 through this channel. For a codebase that parses untrusted media containers, that is a real and growing liability — libavformat demuxers are a historically productive source of memory-corruption CVEs, and this app's entire input surface is arbitrary user-supplied video files. There is no mitigation in the current design (no seccomp, no isolated process, no `android:isolatedProcess` service for the native work). **Recommend:** track FFmpeg security advisories manually and plan for a periodic rebuild from the pinned script against a newer FFmpeg tag; the script makes this tractable, which is precisely why it is valuable.
2. **A 7.9 MB binary in git.** Justified here (no maven coordinate exists post-retirement), and the checksum + build script give it real provenance. But every rebuild adds another 8 MB to history permanently. Consider Git LFS before the second or third rebuild.
3. **`implementation(files(...))` for an AAR** — see §4.5. This consumption mechanism is the weak link, not the artifact itself.

---

## 8. Testing

**What exists (and is good):**

- `ExportSpecTest.kt` (105 lines, 8 tests) — genuinely well-chosen cases: 4K→1080p, no-upscale, portrait evenness, 100/120 fps halving including the `119.88 → 59.94` NTSC fraction, the exact bitrate boundary at 30.01 fps, and the `isAlreadyCompatible` negative cases. This is the highest-value logic in the app and it is properly covered.
- `FfmpegCommandFactoryTest.kt` (122 lines, incl. the new thumbnail test) — asserts on argument pairs rather than string equality, so it is refactor-tolerant. Correct approach.
- `HybridTranscoderRouteTest.kt` — covers the two routing decisions that matter (force-native for 4:2:2, fall back on hardware failure) using hand-written fakes. Good test.

**What is missing or misplaced:**

| Gap | Impact |
|---|---|
| `HybridTranscoderRouteTest` lives in `app/src/androidTest/` | It tests pure Kotlin with fakes and needs a device **only because it constructs a `Uri`**. Move it to `transcoder/src/test/` with a stubbed URI (or Robolectric) and it runs in CI in milliseconds. Right now the single most important routing logic is untested on every commit. |
| `README` test command omits `:ffmpeg:testDebugUnitTest` | The documented command is `./gradlew :transcoder:testDebugUnitTest :app:assembleDebug …`. **The `:ffmpeg` unit tests — including the new thumbnail test — are not in it.** They will silently rot. |
| No test for `FfmpegNativeBridge.parseProbe` | ~180 lines of JSON/heuristic parsing — the code most likely to be wrong on real A6700 files — has zero coverage, because it is entangled with the native session lifecycle. Extracting `FfmpegProbeParser` (§3.2) makes it testable against captured `ffprobe` JSON fixtures. This is the single highest-leverage testing change available. |
| No test for `JobRepository` state machine | 8 `JobState` values, ~6 transition methods, retry-vs-reanalyse branching. Room supports in-memory databases; this is straightforwardly testable. |
| No test for `PlatformMediaProbe` / probe parity | The divergence in §4.1 would be caught immediately by a parity test running both probes over the same fixture set. |
| `MainActivityTest.kt` is 19 lines | Effectively a smoke test. |
| `test-fixtures/*.sh` are not wired to anything | Nothing invokes them; they depend on a host `ffmpeg` and are documented as manual. |

**The fixture scripts deserve a closer look, because they cover less than they appear to.** `generate_fixtures.sh` produces 12 clips whose coverage maps genuinely well onto the app's routing rules (8-bit 4:2:0+AAC, 10-bit 4:2:2 no-audio, 10-bit 4:4:4 MOV, HEVC 10-bit 4K, 60/100/120 fps, rotation, interlaced, 5.1 PCM MOV, fragmented MP4, truncated). But `validate_output.sh` checks only codec, pixel format, a 1920×1080 bounding box, ≤60.01 fps, AAC/stereo/48 kHz, and duration within 100 ms — leaving **six documented preset guarantees unverified**:

| README claim | Checked? |
|---|---|
| 10 Mbps ≤30 fps / 15 Mbps >30 fps | **No bitrate assertion at all** |
| Limited-range BT.709 SDR | Not checked — `color_range`/`color_primaries`/`color_transfer` never probed |
| Fast-start MP4 (moov at front) | Not checked |
| AAC-**LC** specifically, 192 kbps | Only `codec_name == aac`; profile and bitrate unchecked |
| 100→50 and 120→60 fps | Only `≤60.01` — a 120 fps clip mangled to 24 fps passes identically |
| No upscaling, aspect/orientation preserved | Bounding-box only — a squashed or letterboxed 1920×1080 passes |

Three further issues: `validate_output.sh:23-25` compares **raw** stream width/height against 1920/1080 while ignoring rotation metadata, so a correctly-produced portrait output (which `TEST_MATRIX.md:33` requires testing) may fail spuriously; `generate_fixtures.sh:41` uses the deprecated `-metadata:s:v:0 rotate=90` form that recent FFmpeg ignores, so the rotation fixture may carry no rotation at all *(suspected — needs an `ffprobe` check on a generated file)*; and the script generates **no HDR/HLG/S-Log/Dolby Vision/encrypted fixtures at all**, even though rejecting those media is a core correctness claim in both `README.md:18` and `TEST_MATRIX.md:35`. All rejection-path testing is therefore deferred to private clips no contributor has — meaning the rejection logic, which §4.1 and §4.2b show is where the real bugs are, is untestable by anyone but you. HLG and PQ fixtures via `-color_trc` are a few lines.

---

## 9. Build, tooling, and repo hygiene

**Good:**
- Version catalog, configuration cache enabled, parallel builds, `RepositoriesMode.FAIL_ON_PROJECT_REPOS`, `nonTransitiveRClass`, Java 17 consistently across all three modules.
- Room schema export is configured (`room.schemaLocation`) and `schemas/…/1.json` is committed — the prerequisite for ever writing a migration.
- `.android-sdk/` is **gitignored and not tracked** (verified) — it is a local convenience, not a repo bloat problem.
- `.gitignore` correctly excludes `*.jks`/`*.keystore` and the private fixture directory.

**Absent:**
- **No CI whatsoever** — no `.github/workflows`. Nothing runs the unit tests, `lintDebug`, or `assembleRelease` on push. Given that §4.5 is a release-only failure mode, an automated release build is the highest-value single addition.
- **No static analysis** — no ktlint, no detekt, no `lintOptions` configuration, no `abortOnError`. The fully-qualified-name nits in §4.10 are exactly what a formatter would eliminate for free.
- **No dependency-update or vulnerability scanning** — notable given §7's retired-upstream risk.
- **No signing configuration and no `versionCode` strategy** — `versionCode = 1`, `versionName = "0.1.0"`, no release signing block. Fine pre-launch; blocking for the Play submission that `docs/RELEASE_CHECKLIST.md` anticipates.
- **No build flavors** and no `debug` build-type customisation (no `applicationIdSuffix`), so debug and release cannot be installed side by side.
- **No Room migration path.** Schema v1 with no `Migration` objects and no `fallbackToDestructiveMigration()`. The **next** schema change crashes every existing install on upgrade with `IllegalStateException: Room cannot verify the data integrity`. Not yet a bug — but the working-tree thumbnail feature is exactly the kind of change that eventually adds a column. Decide now: destructive migration is entirely defensible for a transient job queue, but it must be a written decision, not an omission.

**Documentation accuracy — five specific defects:**

- **`THIRD_PARTY_NOTICES.md:23` is false for the shipped build.** It states the AAR "also contains the applicable LGPL, source, and cpu_features license notices in `res/raw`." True of the AAR; **not true of the AAB built from it** (§4.5). This is precisely the sentence a compliance reviewer would rely on.
- **`docs/RELEASE_CHECKLIST.md:7` is violated by the build it governs.** It requires preserving `LICENSE`, `NOTICE`, `THIRD_PARTY_NOTICES.md` "and the in-app About notice." Nothing enforces it and the release build silently fails it.
- **`docs/STORE_LISTING.md:11` describes behaviour the README never documents:** "Compatible videos are shared directly without recompression." `JobState.ALREADY_COMPATIBLE` exists, but the README's export-preset section never mentions a passthrough path. Either the listing overstates a feature or the README under-documents one — settle it before it becomes public copy.
- **`PRIVACY.md` is stale against the in-flight thumbnail work.** `:7` enumerates local storage ("queue metadata … in the app's private database") with no mention of the cached JPEG thumbnails that the *uncommitted* `README.md:7` addition documents. Technically low-risk (`cacheDir` is backup-excluded by default), but the privacy policy is the one document that has to be exhaustive.
- **`README.md:43` vs `gradle/gradle-daemon-jvm.properties`** — the README says "install Java 17" while the daemon pins a newer toolchain. Not actually contradictory (17 is for the *AAR* rebuild, enforced in `build_ffmpegkit_next_android.sh`), but it reads as one. One clarifying clause fixes it.

**Verified accurate:** `NOTICE`'s dynamic-linking claim (9 separate `.so` files in the bundle); `PRIVACY.md:7`'s no-network claim (no `INTERNET` permission, and `ACCESS_NETWORK_STATE` explicitly `tools:node="remove"`d); `RELEASE_CHECKLIST.md:4`'s ARM64-only assertion.

Otherwise, **documentation** is better than typical. The README's export-preset section matches `ExportSpec.forProbe` and `FfmpegCommandFactory.build` line for line, including the 10/15 Mbps split and the 100→50 / 120→60 rule. `docs/RELEASE_CHECKLIST.md` (12 lines) and `docs/STORE_LISTING.md` (13 lines) are thin but not fraudulent — they are checklists, not prose. `docs/TEST_MATRIX.md` (43 lines) is the most substantive and correctly documents that real-camera validation is manual.

The README is currently **modified but uncommitted** (it documents the in-flight thumbnail feature). The thumbnail work spans 10 modified files plus one untracked `ThumbnailStore.kt` — a coherent, reviewable change set that should be committed rather than left resident in the working tree.

---

## 10. Prioritised remediation plan

### Do first — one-line and near-one-line fixes with outsized impact

1. **Wrap `FfmpegNativeBridge.transcode()` in `withContext(Dispatchers.IO)`** (§4.0). *One line; removes a guaranteed ANR.*
2. **Restore the LGPL notices to the release artifact and display them** (§4.5) — `keep.xml`, or move to assets and wire up the About dialog; add the GPLv3 text. *~half a day; converts an unmet legal obligation into a met one. Blocking for any public release.*
3. **Resolve the `mediaProcessing` FGS type against `minSdk 33`** (§4.5b) — raise `minSdk` to 35, or add a `dataSync` fallback. *Blocking; the app may not start its service on Android 13/14 at all.*
4. **Scope the `LOG_MARKERS` match to real metadata fields instead of the whole JSON blob** (§4.2b). *~1 hour; users are currently told their footage is unsupported because of its filename.*
5. **Stop treating BT.2020 as BT.709** (§4.2). Remove `bt2020-10`/`bt2020-12` from `SDR_TRANSFER_NAMES` and route them to the existing rejection path. *~1 hour.*
6. **Decide the `WAKE_LOCK` question** (§4.5c). Either take the permission and hold a partial wake lock during conversion, or document that the screen must stay on. *Currently the app silently stalls when pocketed.*
7. **Break the retry loop early on `ENCODER_UNAVAILABLE`, and drop `-loglevel` to `warning`** (§4.2c, §4.2d). *~1 hour.*
8. **Wrap terminal job-state writes in `withContext(NonCancellable)` and use `stopSelfResult(startId)`** (§4.5d). *~2 hours; makes cancellation and timeout actually record what happened.*
9. **Fail closed when the fallback probe cannot establish transfer characteristics** (§4.1). *~half a day.*

### Do next — structure and leverage

7. **Write down the `TranscodeEngine` contract** — output-file ownership, whether `cancel()` must resume, whether `onProgress` may throw — then make both engines conform (§4.4b). This is the root cause of four separate findings.
8. **Extract `FfmpegProbeParser` from `FfmpegNativeBridge`** (§3.2) and back it with captured `ffprobe` JSON fixtures from real A6700 clips. Unlocks testing for the riskiest code in the app.
9. **Move `HybridTranscoderRouteTest` to `transcoder/src/test/`** and add `:ffmpeg:testDebugUnitTest` to the README command (§8). *~1 hour.*
10. **Add a minimal GitHub Actions workflow**: `./gradlew :transcoder:test :ffmpeg:test :app:lintDebug :app:assembleRelease`. *~2 hours; makes items 3 and 9 permanent.*
11. **Deduplicate `JobRepository`** (§4.3) and convert progress writes to a targeted `@Query` UPDATE.
12. **Decide and record the Room migration policy** (§9).

### Do when convenient — quality

13. Fix the two structured-concurrency escapes (§4.4).
14. Move thumbnail generation off the analysis critical path (§4.6).
15. Consolidate the three `formatBytes` copies and the two profile-label tables (§5).
16. Replace domain-layer English copy with an enum + `strings.xml`, unblocking localisation (§3.2).
17. Write directly to the MediaStore FD instead of copying (§4.7).
18. Decide explicitly whether GPS metadata should survive into shared output (§4.7c).
19. Add `-f mov,mp4,m4a` and `-protocol_whitelist file,saf` on the input (§4.9b).
20. Add ktlint or detekt; delete the dead `ExportSpec` mime fields, `sourceBitrate`, the inert snackbar, the redundant picker MIME types, and the subsumed `when` branch (§4.8).

### The one feature worth considering

**Set `Composition.HdrMode` to `HDR_MODE_TONE_MAP_HDR_TO_SDR_USING_OPEN_GL` on the Media3 path** (§4.7b). HLG is one of the A6700's headline 10-bit modes and the app currently refuses it outright (`Models.kt:51`). Media3 has shipped tone mapping for this exact case. This is the largest capability gain available for the smallest change in the codebase — and it would let the README stop apologising for the limitation.

---

## 11. Closing assessment

Judged as what it is — a focused, single-purpose, privacy-respecting utility built by one developer — this is **above-average Android code**. The module boundaries are real, the engine abstraction earns its keep, the domain model is thoughtfully constructed, the licensing work is genuinely exemplary, and the documentation is honest about the app's limits rather than overselling them.

The specific things holding it back are narrow and fixable: a missing dispatcher on one method, a shrinker flag that discards legal notices, an FGS type that predates the declared `minSdk`, two metadata-classification bugs, a probe-parity gap that undermines a documented guarantee, an under-specified engine interface that let two implementations drift apart, one file carrying most of the duplication, and an absence of automation that lets release-only failure modes hide. **Nothing here requires re-architecting.** Items 1–9 above are roughly three days of work and address every finding that could hang the app, block a store release, or put a wrong video in a user's hands.

A pattern worth naming: **the three most serious findings in this review are all invisible in a debug build on a modern test device.** Resource shrinking only runs on release. The FGS type only fails on Android 13/14. The main-thread copy only fires on non-seekable providers. That is the strongest possible argument for the CI workflow in item 10 — not because the code is careless, but because it is careful in ways that a single manual test path cannot confirm.

The FFmpeg command construction in particular is written by someone who knows the tool — `bwdif` before `scale`, `lanczos+accurate_rnd+full_chroma_int`, `setsar=1`, `-bf 0`, `-tag:v avc1`, `+faststart`, and a `decimal()` helper that preserves 59.94 rather than rounding it to 60. `PreparedInput` (`FfmpegNativeBridge.kt:481-494`) — a sealed `Closeable` that makes SAF-unregistration and staged-file cleanup impossible to forget — is the best-designed thing in the repository. The gap between that level of craft and the missing `withContext(Dispatchers.IO)` two hundred lines earlier is the clearest argument in this document for adding CI and a second pair of eyes on the concurrency boundaries.

---

## Appendix — method

Findings were produced by direct reading of every first-party source file, cross-checked by three parallel analysis agents scoped to `:transcoder`+`:ffmpeg`, `:app`, and build/licensing respectively. Every claim was verified against the code, the SDK's `api-versions.xml`, or the release artifacts on disk before inclusion.

**Claims rejected on verification** — recorded so they are not re-raised:

- *"Media3 ignores `spec.width` and can export 2578×1080, exceeding the 1080p preset."* **False.** `Presentation.createForHeight` receives `spec.height` (already scaled), so aspect ratio and the 1920×1080 bound both hold. Only even-number width rounding differs (§4.7b).
- *"`takePersistableUriPermission` throws on every invocation, because `OpenMultipleDocuments.createIntent` never sets `FLAG_GRANT_PERSISTABLE_URI_PERMISSION`."* **False, and it looks at the wrong intent.** That flag is set by DocumentsUI on the **result** intent it returns, not by the caller's request intent — which is exactly why `takePersistableUriPermission` after `ACTION_OPEN_DOCUMENT` is the documented, canonical Android pattern. The persistable grant works. *What survives from this finding:* `JobRepository.kt:237-244` wraps the call in a bare `runCatching {}` with **no logging at all**, so if it ever does fail — an unusual provider, a non-DocumentsUI picker — nothing surfaces and cross-process-death retry silently degrades. Add logging; keep the mechanism.

**Corrections to earlier drafts of this document:**

- §4.5 originally speculated that the AAR's consumer ProGuard rules might not propagate through an `implementation(files(...))` dependency, creating a release-only JNI-stripping risk. **That was wrong** — verified against `configuration.txt:100-110` and `seeds.txt:301`. Checking it is what surfaced the resource-shrinking problem that replaced it, which is a more serious issue in the same area.
- §4.3 originally stated that `updateProgress` fires on every FFmpeg statistics callback. **Backwards** — the FFmpeg path dedupes on integer percent (`FfmpegNativeBridge.kt:159-168`); the Media3 poller is the one with no guard.
- §4.5e (app-start cleanup race) was initially rated Low. Two agents independently flagged it and supplied a more reachable mechanism than I had credited; it is now Medium–High.
