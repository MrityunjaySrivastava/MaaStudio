# Portrait encoded-frame investigation — 6 November 2026

**Status: no production fix accepted.** The remaining corruption is reproducible
on NVIDIA host graphics. The production renderer, encoder settings, queue,
portrait rotation and repository/output transactions are unchanged.

## Environment and scope

- No physical device was connected (`adb devices -l` initially empty; subsequent
  devices were session-started `emulator-5554` only).
- Existing MaaTest AVD; Android API 37 / Android 17 x86_64, emulator 37.2.12.0
  build 16428233. No wipe, snapshot reset, app uninstall or data clear.
- Host GLES: NVIDIA RTX 4050 Laptop GPU, driver 592.82. Software comparison:
  Google SwiftShader 4.0.0.1. Video encoder remains `c2.android.avc.encoder`.
- Destructive fixture cleanup ran only in dedicated ephemeral QA users (host 10,
  software 11; early setup user 11 was removed on shutdown). Owner stayed isolated.
- The extensive pre-existing owner milestone work was preserved. The accepted
  change here is standalone diagnostic tooling and this report, not a product fix
  or a blanket acceptance/commit of that milestone work.

## Final EGL evidence

The diagnostic tool substitutes a **local, temporary** Media3 1.9.4 AAR. Bytecode
delegation wraps the existing final shader's timestamp/swap calls and dumps memory
records on release; no shader stage, frame queue or texture callback is added.
The tool checks its hook count and has hash-checked Gradle activation/restoration.

All six matrices reused the existing timed-title, constant-title two-clip and
constant-title single-clip fixtures: three exports per fixture, 30-fps generated
sources. Every MP4 was independently decoded with rotation applied. Each matrix
contains 525 frames (58 per two-clip export, 59 per single-clip export).

| Mode | Timed | Constant | Single | All-frame MP4 passes | Instrumentation passes | Median diagnostic cost | Median swap cost |
|---|---:|---:|---:|---:|---:|---:|---:|
| No-read control | 2/3 | 1/3 | 2/3 | 5/9 | 9/9 | 0.0721 ms | 26.8103 ms |
| Synchronous readback | 3/3 | 3/3 | 3/3 | 9/9 | 9/9 | 11.4822 ms | 3.6647 ms |
| `glFlush` | 1/3 | 2/3 | 3/3 | 6/9 | 9/9 | 0.0896 ms | 11.4298 ms |
| `glFinish` | 2/3 | 3/3 | 3/3 | 8/9 | 9/9 | 2.3267 ms | 8.6491 ms |
| Asynchronous PBO capture | 3/3 | 3/3 | 3/3 | 9/9 | 9/9 | 4.8033 ms | 2.4484 ms |
| Measured 5 ms CPU sleep | 1/3 | 3/3 | 3/3 | 7/9 | 8/9 | 6.2832 ms | 3.8288 ms |

Totals: 54 decodable exports / 3,150 independently checked frames; 44/54 all-frame
passes versus 53/54 instrumentation passes. Sparse instrumentation is insufficient
to establish correct encoded output. `glFlush`, `glFinish` and sleep are rejected
as fixes. Passing readback runs are diagnostic results, not accepted corrections.
Medians compare sequential experiment batches, not randomized performance trials.

In every recorded export there was one GL thread/context, matching current draw
and target EGL surfaces, increasing submitted PTS, and successful timestamp/swap
return values. Submission/decoded frame counts match. A concrete no-read failure
is timed run 2, index 14, 483.333 ms: the decoded panel/text disappears despite
matching ownership and successful EGL calls. Constant and single-clip failures
show that active-title changes and clip transitions are not necessary.

Container inspection finds a 90 kHz clock and first muxed video PTS of zero despite
the first submitted PTS of 16.666 ms; subsequent PTS match within 6 microseconds.
This pattern also occurs in passing exports and does not explain the isolated
corrupt frames. The timestamp parser retains the edit-list bytes for inspection.

Both capture modes sampled 16 pixels on every final encoder framebuffer before
submission: 8,400 samples per mode. All render/decoded source/title color classes
match. Codec color conversion (for example rendered red 255 versus decoded red
230) is retained as numeric evidence and distinguished from missing content.
The independent full-frame checker is unchanged. PBO capture covers all 525
frames, with no skipped capture or GL error; median mapping cost is 0.1999 ms.
Sparse samples cannot establish correctness of every rendered pixel.

Readback changes the outcome and timing. A 5 ms delay of comparable magnitude
still fails, as does GPU completion with `glFinish`; therefore neither a generic
sleep nor an added completion call is justified. The earliest *previously*
observed divergence remains correct post-overlay samples versus a bad encoded
frame. These final-framebuffer captures did not reproduce a corrupted MP4, so
they do not yet distinguish final shader output from native-buffer conversion.

## Host backend instability

The host emulator's retained logs report:

```text
Failed to import external memory object with error: 1281
Failed to import memory to ColorBufferGl
Failed to import external memory object with error: 1286
DisplaySurfaceGlContextHelper context was preempted by others
Failed to restore previous context: 12297
translator::gles2::glReadPixels ... error 0x506
translator::gles2::glPixelStorei ... error 0x501
```

During the restored full-suite retry, guest shell and normal console shutdown
stopped responding. Only the session's emulator processes were terminated after
normal shutdown failed. A non-wiping SwiftShader boot recovered the AVD and the
Owner project hash still matched. Host log lines lack usable per-frame timestamps;
these messages are evidence of backend instability, **not proof that a particular
import failure caused a particular MP4 frame**.

The controlled follow-up used host GLES with emulator Vulkan disabled for one
launch (`-gpu host -feature -Vulkan`). Android documents this launch flag in its
[emulator troubleshooting guidance](https://developer.android.com/studio/run/emulator-troubleshooting).
The log confirms `Feature 'Vulkan' ... overridden to 'disabled'`, and SurfaceFlinger
still reports NVIDIA GLES 3.1 / driver 592.82. The unchanged production APK passes
only **7/9** all-frame exports: timed 2/3, constant 2/3, single 3/3; 9/9 pass
instrumentation, 525 frames decoded. Timed run 3 loses its title at 383.333 ms;
constant run 2 has the wrong source at 450 ms. No corresponding import/context
errors are logged during this matrix. The configuration is **rejected as a fix**;
disabling guest Vulkan does not establish or eliminate the internal native-buffer
interop mechanism. The earlier host error messages cannot be treated as the
proven cause of the corruption.

## Reproduction and retained evidence

The committed workflow is [scripts/egl-handoff/README.md](scripts/egl-handoff/README.md).
Exact diagnostic matrix commands follow this pattern, with mode and a fresh output
directory changed per row above:

```powershell
python scripts/egl-handoff/prepare.py --sdk C:/Users/mj/AppData/Local/Android/Sdk --jdk 'C:/Program Files/Android/Android Studio/jbr'
python scripts/egl-handoff/run.py --adb C:/Users/mj/AppData/Local/Android/Sdk/platform-tools/adb.exe --serial emulator-5554 --user 10 --mode delay --repeat 3 --out .android-local/handoff-delay
python scripts/egl-handoff/analyze.py .android-local/handoff-delay
python scripts/egl-handoff/prepare.py --restore
```

The first five batches used the retained equivalent `.android-local/run-handoff-matrix.py`;
the delay batch used the committed CLI. Compiled class payloads from the committed
preparation tool are byte-identical to the final experimental AAR's class payloads.
The reusable tool's real preparation/restoration round trip passed; the original
Gradle file is restored byte-for-byte and has no diff. Production backend SHA256:
`1e3854a0f483522b01a1a0a6c51efa588e3e71e473b583951998482a2cb6dd6c`.

Evidence stays locally under `.android-local/handoff-*`: MP4s, SHA256s, all decoded
PNGs, raw instrumentation/logcat, per-frame EGL/sample records, timing summaries,
experimental AARs, original/diagnostic APKs, and host emulator logs. None is committed or
uploaded. The earlier missing-instrumentation setup attempt and startup process
crash reported zero completed tests and are excluded from the 54-export matrix.

Restored debug/test build and forced unit execution:

```powershell
$env:JAVA_HOME='C:/Program Files/Android/Android Studio/jbr'
$env:GRADLE_USER_HOME="$PWD/.build-home"
$env:ANDROID_USER_HOME="$PWD/.build-home/android"
.\gradlew.bat '-Pkotlin.compiler.execution.strategy=in-process' :app:assembleDebug :app:assembleDebugAndroidTest :app:testDebugUnitTest --rerun --offline --console=plain
python -m unittest discover -s scripts -p 'test_*.py'
```

Build: PASS, 29 s. Kotlin unit XML: 64 tests, zero failures/errors/skips. Host tests:
5 passed, including byte-exact restoration, concurrent owner-edit protection and
refusal to nest a diagnostic artifact. System-temp access was denied in the
sandbox; the host tests passed when rerun with approved access. The restored APK
contains no `HandoffDiagnostic` DEX class; SHA256:
`8fe665459e09efd4f3b2bdef1e7fe4cd1d175edbe5ed0c944cdcfa1ab6201010`.

Restored full host instrumentation: 29 discovered, 23 passed, 5 UI failures,
1 intentional unavailable-backend skip, 202.837 s. The visible system ANR dialog
blocked UI interaction; it was captured and dismissed via **Wait**. Retry: 21
passes and 1 skip completed, then the system/host-backend hang at test 23; no full
success or further completed tests are claimed. Raw attempts remain separate.

Fresh production SwiftShader matrix: 9/9 exports and 525/525 decoded frames pass;
9/9 instrumentation passes. This uses the restored, uninstrumented production
pipeline. Full instrumentation: 29 discovered, 28 passed, zero failed, one
intentional skip, 164.302 s (`handoff-software-full-suite.txt`). Both full-suite
title exports were retained and independently checked again: 36/36 decoded frames
pass (portrait and landscape). Owner hash matches before/after; QA timeout restored
to 60000, global stay-on value remains its original 7, foreground Owner 0 confirmed,
QA user stopped and software emulator shut down normally. After the final
host/Vulkan-disabled matrix, the Owner hash matches again, QA timeout is restored
to 60000, global stay-on remains 7, Owner 0 foreground is confirmed, QA user 10 is
stopped and that emulator is shut down normally. No persistent AVD setting changed.

Across the six diagnostic matrices and two production matrices: 72 exports,
4,200 independently decoded frames. The two full-suite export rechecks add 36
frames. These totals include failures and do not imply acceptance of the defect.

## Exact next work

The precise root cause remains unresolved. Correct post-overlay samples versus
bad encoded content are established from the prior checkpoint; final EGL
ownership/PTS/call-success checks show no demonstrated application-level violation.
Readback-sensitive behavior and backend instability narrow the investigation but
do not identify the earliest corrupt native buffer. No production change is
supported by this evidence; no new features were started.

Next isolate the handoff with a standalone EGL input-surface →
`c2.android.avc.encoder` frame-ID probe, independently decoding every frame, then
trace native buffer identities and acquire/release fences through host ColorBuffer
readback/conversion. Compare the existing title matrix on an authorized physical
API 29+ device when available. Do not repeat a sleep/flush/finish/queue/rotation
candidate already rejected, and do not treat a single readback pass as correction.

## Git and release constraints

Remote: `https://github.com/MrityunjaySrivastava/MaaStudio.git`; branch:
`development/portrait-title-reliability`. Authenticated API login:
`MrityunjaySrivastava`. The owner explicitly confirmed the configured verified
identity `Mrityunjay Srivastava <mrityunjaysrivastava1326@gmail.com>` after the
credential's email endpoint returned HTTP 404. No co-author trailer is added.
Only new diagnostic tooling/report files are eligible for this commit; pre-existing
application work and milestone documents remain preserved in the worktree.

Physical/vendor codec evidence, API 26–28 storage coverage, release runtime,
long/pressure exports, human audio listening and owner production signing remain
unverified. Phase A/new features stay deferred while encoded-frame corruption is
unresolved. Do not ship a readback, sleep, flush or finish experiment as a fix.
