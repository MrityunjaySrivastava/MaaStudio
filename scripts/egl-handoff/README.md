# Final EGL handoff diagnostics (Windows QA only)

This is an investigation tool, **not a production fix**. It substitutes a local
Media3 1.9.4 AAR during a debug build, replacing only the existing final renderer's
presentation-time and swap calls with delegates. It adds no shader stage and does
not change the encoder queue, portrait rotation, timestamps or texture callbacks.
Records stay in memory until final-shader release. Never ship a patched APK/AAR.

The current regression fixture requires Android API 29+. Use an unlocked dedicated
QA Android user, preserve Owner project hashes, and restore foreground user and
settings afterward. Installation must update matching-key packages without an
uninstall or data clear. The scripts do not provision or erase users or devices.
No media is uploaded.

`run.py` requires the existing `TitleMediaTest` fixtures and
`scripts/verify-title-exports.py` in the Maa Studio development workspace. Those
pre-existing milestone files are not bundled into this diagnostic-only change.
The standalone preparation, timestamp and evidence-analysis tools do not require
committing the owner's unrelated application work.

Run from the repository root. Python needs the existing OpenCV package. Preparation
uses the already cached ASM and Media3 artifacts; no dependency is added/downloaded.
The SDK platform path is `platforms/android-37.0/android.jar`, matching this project.

```powershell
python scripts/egl-handoff/prepare.py --sdk C:/Users/mj/AppData/Local/Android/Sdk --jdk 'C:/Program Files/Android/Android Studio/jbr'
$env:JAVA_HOME='C:/Program Files/Android/Android Studio/jbr'
$env:GRADLE_USER_HOME="$PWD/.build-home"
$env:ANDROID_USER_HOME="$PWD/.build-home/android"
.\gradlew.bat '-Pkotlin.compiler.execution.strategy=in-process' :app:assembleDebug :app:assembleDebugAndroidTest --offline --console=plain
```

Sign copies with the existing matching debug key if required, then install the
debug and test APKs as updates **only after verifying the target serial/user**.
Wait for `RUNNING_UNLOCKED`, package installation completion and instrumentation
registration before starting. Use `adb install --no-incremental --user <QA> -r -t`
if incremental install stalls. Keep startup/install failures separate from tests.

```powershell
python scripts/egl-handoff/run.py --adb C:/Users/mj/AppData/Local/Android/Sdk/platform-tools/adb.exe --serial emulator-5554 --user 10 --mode control --repeat 3 --out .android-local/egl-control-new
python scripts/egl-handoff/analyze.py .android-local/egl-control-new
```

Use a fresh output directory each time. Default fixtures are timed, constant over
two clips, and constant over one clip, with 30-fps generated sources. `--fixture
timed` selects one fixture for additional repetitions. The existing independent
checker decodes every oriented MP4 frame, retains PNGs, checks title/source order,
and records instrumentation/audio assertions separately. A failed export continues
the matrix; a missing decoded result or missing diagnostic records stops it.

Modes are separate experiments; **none is a fix**:

| Mode | Action immediately before the existing timestamp/swap calls |
|---|---|
| `control` | In-memory ownership/timing records; no pixel read or added sync |
| `read` | Sixteen synchronous RGBA pixel reads |
| `flush` | `glFlush` |
| `finish` | `glFinish` |
| `pbo` | Three-slot pixel-pack buffer ring, 16 async pixel reads; zero-timeout fence polling; skip if busy |
| `delay` | Measured 5 ms CPU sleep, with no framebuffer read |

Record thread/context/current and target surface IDs, dimensions, monotonic
nanosecond submission PTS, call results, diagnostic time and swap time. PBO records
also report GL errors and map time. Readback, mapping, queries and string recording
can change timing. Compare measured overhead and no-readback reproduction; do not
infer correction from passing diagnostic runs. These records do not expose native
buffer identity, codec fence consumption or hardware-driver internals.

```powershell
python scripts/egl-handoff/compare-pixels.py .android-local/egl-read-new
python scripts/egl-handoff/mp4-times.py .android-local/egl-read-new/timed-01/run-01/export.mp4
```

Pixel comparison is **fixture-specific**: 1920x1080 encoder raster with MP4 rotation
90, samples mapped from GL bottom origin into the oriented portrait output. It
compares source luma and title color classes rather than mistaking normal codec
color conversion for corruption. The independent all-frame checker is unchanged.
Sparse samples cannot establish that every rendered pixel is correct. Timestamp
analysis allows 6 microseconds for the 90 kHz container clock; the muxed first PTS
is zero in these fixtures even when the submitted first PTS is 16.666 ms.

Always restore before a production build:

```powershell
python scripts/egl-handoff/prepare.py --restore
git diff -- app/build.gradle.kts
python -m unittest discover -s scripts -p 'test_*.py'
```

Restoration checks both backup and active-config hashes. If somebody edited the
Gradle config during the experiment, it refuses to overwrite that work. Preserve
and reconcile those edits before restoring; never reset the repository. Rebuild
and reinstall the original production-pipeline APK afterward, retain failures,
verify Owner hashes, restore QA settings and foreground user, and normally shut
down only an emulator started for the session. Generated artifacts stay under
the ignored `.android-local/` directory.
