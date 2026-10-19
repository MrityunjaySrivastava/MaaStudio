# Run Maa Studio yourself

In File Explorer, open this project folder and double-click **Run Maa Studio.cmd**.
Leave its window open until it says **Maa Studio is running on MaaTest**.
The emulator window opens automatically; the app opens after installation succeeds.

This launcher:

- Uses the separate **Maa Studio Test - API 37** emulator (`MaaTest`).
- Starts without loading or saving Quick Boot snapshots.
- Waits for both Android boot completion and a working package manager.
- Closes the known broken Medium Phone instance if its package service is missing.
- Installs the latest existing debug APK and opens Maa Studio.
- Keeps emulator and application data. It does not wipe or uninstall the app.

The launcher installs the latest APK already built by Android Studio. After changing
source code, use **Build → Make Project**, then run the launcher again.

## Using Android Studio's green Run button

After the launcher has started the healthy emulator, select the **running MaaTest**
device in the device dropdown beside Run. It may be labelled **Maa Studio Test - API 37**.
**Do not select Medium Phone API 37.0**: that is the separate broken device.
An already-open Android Studio window can retain its old target until you change it.

The launcher also saves the healthy emulator path in this project's local IDE settings.
It does not register a new global AVD or modify the original Medium Phone's files.

## Check the work so far

1. Drag one or more MP4 files from your computer into the emulator to copy them over.
2. In Maa Studio, select **Create New Video → Choose Videos** and select those videos.
3. Continue to **Edit Clips**, trim clips, reorder them, and use **Preview timeline**.
4. **Export video** opens the export settings. Choose 720p/1080p and portrait/landscape,
   then **Export MP4**. Keep the app open until it finishes. Android 10+ saves to
   **Movies / Maa Studio**; Android 8–9 asks for a new document location. Use Preview,
   Open or Share after success. Original sound follows the trims; silent clips remain
   silent. Footage fits without stretching, with borders where aspect ratios differ.

Export is included in normal builds. The matching Media3 1.9.4 Transformer and effect
dependencies must be downloaded once. `-PmaaStudio.transformer=false` creates a
diagnostic editor-only build with export explicitly disabled.

## If the emulator is already open but unresponsive

Run this from the project folder's PowerShell terminal:

```powershell
powershell.exe -NoProfile -ExecutionPolicy Bypass -File .\scripts\Run-MaaStudio.ps1 -RestartEmulator
```

This closes only the test instance and starts it without snapshots. It does not wipe data.
If startup fails, keep the launcher message; its emulator logs are in `.android-local`.

## Why the old install error kept returning

Android Studio's selected target still pointed to the original Medium Phone AVD.
That instance had crashed in Android's `system_server`/AppOps code; its package service
was absent even though `adb` listed the device as connected. A different, healthy emulator
was running simultaneously, and both originally had the same display name.
The launcher explicitly selects the healthy AVD and checks the actual package service
before installation instead of relying on the device's connected status alone.
