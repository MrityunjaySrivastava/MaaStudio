# Maa Studio implementation status

## Export pipeline update — 2026-10-19

Transformer/effect dependencies now resolve and the actual backend compiles. Export
is enabled by default; the editor-only fallback is an explicit
`-PmaaStudio.transformer=false` diagnostic option. Existing workflow, transaction,
storage and recovery components have been extended rather than replaced.

Supported output is H.264/AAC MP4 at 1280×720 / 1920×1080 or their portrait equivalents.
Bitrate targets are 5 / 8 Mbps respectively. The project's 24/25/30 fps target is now
preserved by the export screen; frame dropping caps faster footage without inventing
frames for slower sources. Encoder format fallback is disabled, so unsupported output
settings fail rather than silently changing resolution. Clips use ordered millisecond
trim ranges, displayed rotation and fit-with-borders scaling. HDR tone mapping depends
on the device's decoding and GL support; DRM/protected or undecodable media is unsupported.
Source sound is sequenced with silence for missing audio; mixing/title/template settings
remain rejected explicitly.

Validation now walks video sample metadata with bounded memory and cancellation checks,
checks H.264 track duration, timestamp range, actual displayed dimensions and AAC track
presence, then decodes frames near both ends. Published output is validated again and
reopened. The ViewModel assigns its job before launch so synchronous failures cannot
leave a stale job; cancellation retains the export lock until cleanup finishes.

The API 37 emulator's goldfish decoder initialized but failed while decoding into a
GL surface. Export now ranks goldfish last, using Android's software decoder where
available; physical device ordering is unchanged. Device decoder initialization fallback
is enabled. No media versions, permissions or project serialization were changed.

### Verification for this update

Using Android Studio's JBR, workspace-local Gradle/Android homes and
`-Pkotlin.compiler.execution.strategy=in-process` (the sandbox cannot write Kotlin's
usual daemon marker), these offline tasks pass:

```text
gradlew.bat :app:assembleDebug :app:testDebugUnitTest :app:assembleDebugAndroidTest --offline
```

22 unit tests pass (13 existing editing/model tests and 9 export tests), covering defaults,
invalid inputs/effects, exact order/trim snapshots, duration checks, microsecond conversion
and overflow. API 37 runtime verification includes actual single-clip rotated/non-keyframe
trim rendering and multi-clip mixed-orientation rendering, publication, cancellation cleanup,
invalid output/source rejection and export navigation. The final runner reports `OK (8 tests)`:
seven passed and the diagnostic unavailable-backend test was assumption-skipped because
the backend is present. Multi-clip verification decodes real AAC output and checks that
the source tone survives its trim and is replaced by silence in the next silent clip.
AAC priming may produce an initial negative decoded PCM timestamp; subsequent decoded
timestamps must remain ordered. Test fixtures/results are deleted after verification.
API 26–28 document publication, physical devices, 1080p,
HDR and arbitrary user media remain unverified. Exports intentionally stop when leaving
the foreground; background rendering, audio mixing and durable project storage remain
separate milestones.

This checkout has no `.git` directory, so no baseline Git diff was available.

## Historical result — 2026-10-18 (superseded by update above)

The existing selection, individual playback, millisecond trimming, reordering and
ordered timeline preview remain in place. The new Export video action opens a real
export workflow, with an immutable snapshot of the current ordered clips and trims.

**The default offline APK cannot render an MP4 yet.** Transformer and effect artifacts
are unavailable. Export MP4 is disabled with an explicit explanation. It never shows
simulated export progress or reports a fictitious completed video.

An optional Media3 Transformer backend is supplied in its own source directory. It is
selected only by `-PmaaStudio.transformer=true`. Its source has been checked against
the official 1.9.4 API, but that backend has NOT compiled or run in this environment.
This milestone is therefore an export workflow/integration implementation with an
unresolved processing dependency, not a verified end-to-end timeline export.

## Export work added

- Export screen: editable safe MP4 filename, timeline duration, portrait/landscape,
  720p/1080p, progress, cancellation, failure/success, exported-file preview, open and
  native sharing actions. Success actions require a finalized output URI.
- Activity-owned export ViewModel survives configuration changes, owns one job and
  prevents duplicate starts. Actual export cancels when the app leaves the foreground;
  a foreground service or background rendering is deliberately not included.
- Pure export plan snapshots clip order, exact start/end milliseconds, total duration,
  output dimensions and frame-rate target. It rejects invalid sources, overflow,
  invalid trims and unsupported audio/title/sequence effects rather than dropping them.
- Separate export engine interface, transactional controller and output store. The
  optional Transformer engine builds one sequential composition, requests H.264/AAC,
  fits clips without stretching, tone-maps HDR where the device supports it, and uses
  Media3 worker threads for processing. Frame dropping targets the requested rate;
  it does not invent frames for slower footage. Encoder fallback may reduce resolution.
- Source read access and current media durations are checked again before processing.
  Originals are read through content URIs and never used as output destinations.
- Android 10+: pending MediaStore video under Movies / Maa Studio; pending status is
  cleared only after copying and verifying the output. Android 8–9: native Create
  Document destination, with retained read/write access for interruption recovery.
- MP4 container/duration checks and actual frame decoding near both ends before success.
  Finalized output is reopened; a non-empty file alone is insufficient. Duration
  tolerance is 250 ms–1 second, depending on timeline length.
- Cancellable streaming output copy, private temporary render files, partial-output
  deletion and a small recovery journal for interrupted exports. Missing permissions,
  missing sources, low/full storage and processing errors leave timeline edits intact.
- Background music, rendered titles/templates, transitions and AI were not added.

## Dependency investigation

The existing Media3 version remains **1.9.4**; tooling and other dependencies are unchanged.
The version catalog now has optional transformer/effect aliases. Default builds do not
resolve them. No alternate processing library or broad storage permission was introduced.

Both normal and workspace-local Gradle caches lack these artifacts. Google Maven is
already configured correctly. A direct network check failed:

```text
curl: (7) Failed to connect to dl.google.com:443 over proxy 127.0.0.1
```

The enabled-engine Gradle check actually ran:

```text
-PmaaStudio.transformer=true :app:checkDebugAarMetadata --offline
Could not resolve androidx.media3:media3-transformer:1.9.4.
No cached version ... available for offline mode.
Could not resolve androidx.media3:media3-effect:1.9.4.
No cached version ... available for offline mode.
```

Reference APIs:
[Media3 export workflow](https://developer.android.com/media/media3/transformer/getting-started),
[1.9.4 sequence API](https://github.com/androidx/media/blob/1.9.4/libraries/transformer/src/main/java/androidx/media3/transformer/EditedMediaItemSequence.java),
[1.9.4 presentation API](https://github.com/androidx/media/blob/1.9.4/libraries/effect/src/main/java/androidx/media3/effect/Presentation.java).

## Verification

The default variant completed all of these tasks successfully:

```text
:app:assembleDebug
:app:testDebugUnitTest
:app:assembleDebugAndroidTest
```

**19 unit tests passed**, with zero failures: the existing 13 plus six export tests for
trim/order mapping, dimensions, safe filenames, invalid input, unsupported effects and
output-duration validation.

Runtime tests ran on API 37 emulator `emulator-5554`: the final runner reported
`OK (7 tests)` with **six passed and one assumption-skipped**. Passed checks:

- App context smoke test.
- Real native-encoded MP4 verification, MediaStore publication and reopening.
- Cancellation after successful source preflight removes a partial render and preserves
  the source video and trim metadata (uses a deliberately cancelling test engine).
- Invalid MP4 rejection and inaccessible-source preflight stop before rendering.
- Timeline → export → timeline navigation preserves trim settings.
- Unavailable processing engine is explained and the export action cannot be activated.

The actual two-clip Transformer composition test was assumption-skipped. These tests
use generated gray video frames as fixtures, never represented as event footage.
Native MP4 publication is verified; timeline encoding and real source-audio behavior
remain unverified.

The initial Compose/Espresso test attempt failed before UI assertions because cached
Espresso 3.5.1 calls an InputManager method removed in API 37. The UI tests now use public
Android accessibility actions with ActivityScenario, with no test dependency upgrade.
The emulator's installed app had a different debug signature. Runtime APK copies were
signed using the existing Android Studio debug key and installed as updates; the main
app was not uninstalled and its data was not cleared.

## Important files

- `ExportPlan.kt`: validated immutable media-processing input and filename sanitation.
- `MediaExportEngine.kt`: processing interface and typed failures.
- `TimelineExporter.kt`: source preflight, render transaction, cancellation and errors.
- `ExportOutputStore.kt`: verification, MediaStore/Document output and recovery cleanup.
- `ExportViewModel.kt`: retained job/status ownership and duplicate-start prevention.
- `ExportScreen.kt`: export controls, preview and native open/share integration.
- `src/transformer/.../ExportEngineFactory.kt`: optional, currently uncompiled backend.
- `src/noTransformer/.../ExportEngineFactory.kt`: explicit unavailable-engine build.
- `ClipEditor.kt`, `MainActivity.kt`: workflow entry, retained controller and lifecycle.
- `ExportPlanTest.kt`, `ExportMediaTest.kt`, `ExportWorkflowTest.kt`: verification.
- `app/build.gradle.kts`, `gradle/libs.versions.toml`: optional matching modules/source set.

## Build reproduction

In this restricted session the original Gradle/Android configuration directories are
read-only. Builds use the copied workspace dependency cache, installed Gradle and JBR:

```powershell
$env:JAVA_HOME = 'C:\Program Files\Android\Android Studio\jbr'
$env:ANDROID_USER_HOME = "$PWD\.android-local"
& 'C:\Users\mj\.gradle\wrapper\dists\gradle-9.6.0-bin\42k10rwplmzkhuboz9kdazi7s\gradle-9.6.0\bin\gradle.bat' `
  -g "$PWD\.build-home" '-Pkotlin.compiler.execution.strategy=in-process' `
  :app:assembleDebug :app:testDebugUnitTest :app:assembleDebugAndroidTest --offline
```

In ordinary Android Studio use its bundled JBR and the existing wrapper. Once Google
Maven is reachable, enable the actual backend and compile it before device verification:

```powershell
.\gradlew.bat '-PmaaStudio.transformer=true' :app:assembleDebug :app:testDebugUnitTest :app:assembleDebugAndroidTest
.\gradlew.bat '-PmaaStudio.transformer=true' :app:connectedDebugAndroidTest
```

The enabled-engine composition test creates two source clips with different orientations,
trims 200–800 ms and 500–1500 ms, checks approximately 1600 ms of output and samples dark
then light frames to confirm order. It has not run here because the engine is unavailable.
The unit tests alone do not establish real video composition or audio synchronization.

## Next emulator workflow

1. With the default APK: Create New Video → Choose Videos → Continue → Edit Clips →
   Export video. Verify the filename/duration controls and clear unavailable explanation.
   Return to editing and confirm trims/order remain unchanged.
2. After enabling and successfully compiling Transformer: choose two local MP4 files at
   least 10 seconds long. Trim A to 1–4 seconds and B to 2–6 seconds; move B before A.
3. Export video → select landscape or portrait and 720p → enter a filename → Export MP4.
   Keep Maa Studio foregrounded. Expect approximately seven seconds with B preceding A.
4. Preview the saved video; check both clip boundaries and source audio. Open it using
   another Android player, then open Share video. Check Movies / Maa Studio in Files.
5. Retry with 1080p, mixed orientations and clips with/without sound. Test cancellation
   during processing/saving, revoked media access, low storage, rotation and backgrounding.
6. On API 26–28 also test the Create Document provider, cancellation and interruption
   cleanup. That platform path has not been exercised here.

## Remaining limitations

- No verified multi-clip rendering, codec coverage, source-audio preservation or A/V sync
  until the Transformer-enabled build can resolve, compile and run.
- Success-screen preview/open/share, actual Transformer progress/cancel and background/
  rotation during a real render are not runtime-verified. Large media near 1 GB is untested.
- Publication/cancellation fixtures test the output infrastructure, not a substitute
  media-processing engine. No exported project video is claimed.
- Durable project management/autosave and rendered audio/title/template effects remain
  subsequent milestones. Existing project serialization is metadata support only.

## Installation incident and direct app check — 2026-10-18

The original Medium Phone API 37.0 instance lost its package service after a fatal
`system_server` crash in AppOps (`Invalid @IntRange(from = -1): -40247`). Its
`sys.boot_completed=1` flag remained set, so that flag alone did not indicate a healthy
Android system. Guest reboot did not complete. The instance was stopped without wiping
its data, and the existing workspace-local MaaTest emulator was booted without snapshots.
Both boot completion and `service check package` were verified before installation.

The exact Android Studio APK from `app/build/intermediates/apk/debug/app-debug.apk`
installed successfully using `adb install -r -t` (`-t` is required for this test-only
Android Studio APK). `am start -W` reported `Status: ok`, cold launch in 2253 ms.
The home screen was visually inspected. Create New Video opened Select Videos, Choose
Videos opened `com.google.android.photopicker`, and cancelling returned to the live app.
The emulator crash buffer was empty after these checks. The app was left running in
the MaaTest emulator. This verifies installation, startup and picker navigation, not
real-footage editing or timeline export. The original emulator's underlying OS crash
has not been repaired by changing application code.

## Repeatable self-service launch fix — 2026-10-18

The error returned because Android Studio's in-memory/project target still selected
`Medium_Phone_API_37.0`, not the healthy MaaTest instance. The healthy AVD also inherited
the same display name, making this confusing. Added `Run Maa Studio.cmd` and
`scripts/Run-MaaStudio.ps1`, with instructions in `RUNNING_THE_APP.md`.

The launcher uses the distinct display name **Maa Studio Test - API 37**, explicitly
identifies MaaTest via the emulator console, and starts it with `-no-snapshot` and
software graphics. It verifies boot completion, package-service existence and an actual
package-manager query before installation. It only stops the known broken Medium Phone
when its package service is absent; no AVD data is wiped and the main app is not uninstalled.
It installs the most recent existing debug APK with `-r -t`, then opens MainActivity and
waits for its process. Individual adb calls and startup waits have time limits, and a
file lock prevents duplicate launcher starts. It also saves the workspace-local AVD as
the IDE target hint; an already-open IDE may still require selecting the running MaaTest
device once in the toolbar. The original global AVD files are not modified.

Observed checks: PowerShell parsing passed; existing-device reuse/install/launch passed;
`-RestartEmulator` cold startup, readiness checks, install and launch passed; the actual
`.cmd` wrapper passed with exit code 0. A brief package-update process-replacement race
found during wrapper testing was fixed with a bounded process-start wait. Subsequent
package-service and foreground-activity checks succeeded, with no crash-buffer entries.
These are launcher/runtime checks; no Android app source changed in this fix.
