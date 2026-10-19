[CmdletBinding()]
param([switch]$RestartEmulator)

$ErrorActionPreference = 'Stop'
$projectRoot = Split-Path -Parent $PSScriptRoot
$androidDirectory = Join-Path $projectRoot '.android-local'
$avdRoot = Join-Path $androidDirectory 'avd'
$avdDirectory = Join-Path $avdRoot 'MaaTest.avd'
$sdkDirectory = $env:ANDROID_SDK_ROOT
if (-not $sdkDirectory -or -not (Test-Path -LiteralPath (Join-Path $sdkDirectory 'platform-tools\adb.exe'))) {
    $sdkDirectory = Join-Path $env:LOCALAPPDATA 'Android\Sdk'
}
$adb = Join-Path $sdkDirectory 'platform-tools\adb.exe'
$emulator = Join-Path $sdkDirectory 'emulator\emulator.exe'
$launcherLock = $null

# Bound every adb command: a connected emulator can have a dead Android system.
# Argument values here contain paths or simple adb tokens, never shell commands.
function Invoke-Adb {
    param([string[]]$Arguments, [int]$TimeoutSeconds = 8)
    $quoted = foreach ($argument in $Arguments) {
        if ($argument.Contains('"')) { throw 'An adb argument contains an unexpected quote.' }
        '"' + ($argument -replace '(\\+)$', '$1$1') + '"'
    }
    $start = New-Object System.Diagnostics.ProcessStartInfo
    $start.FileName = $adb
    $start.Arguments = $quoted -join ' '
    $start.UseShellExecute = $false
    $start.CreateNoWindow = $true
    $start.RedirectStandardOutput = $true
    $start.RedirectStandardError = $true
    $process = New-Object System.Diagnostics.Process
    $process.StartInfo = $start
    try {
        [void]$process.Start()
        $stdout = $process.StandardOutput.ReadToEndAsync()
        $stderr = $process.StandardError.ReadToEndAsync()
        if (-not $process.WaitForExit($TimeoutSeconds * 1000)) {
            $process.Kill()
            $process.WaitForExit()
            return [pscustomobject]@{ Code = -1; Text = 'adb command timed out' }
        }
        return [pscustomobject]@{
            Code = $process.ExitCode
            Text = (($stdout.GetAwaiter().GetResult() + "`n" + $stderr.GetAwaiter().GetResult()).Trim())
        }
    } finally { $process.Dispose() }
}

function Get-Emulators {
    $devices = Invoke-Adb -Arguments @('devices')
    foreach ($line in ($devices.Text -split "`n")) {
        if ($line -match '^(emulator-\d+)\s+device\s*$') {
            $serial = $Matches[1]
            $nameResult = Invoke-Adb -Arguments @('-s', $serial, 'emu', 'avd', 'name')
            if ($nameResult.Code -eq 0) {
                [pscustomobject]@{ Serial = $serial; Name = (($nameResult.Text -split "`n")[0]).Trim() }
            }
        }
    }
}

function Test-PackageService {
    param([string]$Serial)
    $result = Invoke-Adb -Arguments @('-s', $Serial, 'shell', 'service', 'check', 'package')
    return $result.Code -eq 0 -and $result.Text -match 'Service package: found'
}

function Stop-TestEmulator {
    param([string]$Serial)
    $result = Invoke-Adb -Arguments @('-s', $Serial, 'emu', 'kill')
    if ($result.Code -ne 0) { throw "Could not stop $Serial safely: $($result.Text)" }
    # Allow the emulator to close its own data files. Never remove AVD locks or wipe data.
    for ($attempt = 0; $attempt -lt 20; $attempt++) {
        $devices = Invoke-Adb -Arguments @('devices')
        if ($devices.Text -notmatch [regex]::Escape($Serial)) { return }
        Start-Sleep -Milliseconds 500
    }
    throw "The emulator is still shutting down. Wait a moment and run this launcher again."
}

function Set-AvdSetting {
    param([string]$Configuration, [string]$Key, [string]$Value)
    $pattern = '(?m)^' + [regex]::Escape($Key) + '\s*=.*$'
    if ($Configuration -match $pattern) {
        return [regex]::Replace($Configuration, $pattern, "$Key=$Value")
    }
    return $Configuration.TrimEnd() + "`r`n$Key=$Value`r`n"
}

try {
    if (-not (Test-Path -LiteralPath $adb) -or -not (Test-Path -LiteralPath $emulator)) {
        throw 'Android SDK tools were not found. Set ANDROID_SDK_ROOT to your Android SDK folder and retry.'
    }
    New-Item -ItemType Directory -Force -Path $avdDirectory | Out-Null
    try {
        $launcherLock = [System.IO.File]::Open((Join-Path $androidDirectory 'launcher.lock'),
            [System.IO.FileMode]::OpenOrCreate, [System.IO.FileAccess]::ReadWrite, [System.IO.FileShare]::None)
    } catch {
        throw 'Another Maa Studio launcher is already running. Wait for that window to finish.'
    }

    $env:ANDROID_EMULATOR_HOME = $androidDirectory
    $env:ANDROID_USER_HOME = $androidDirectory
    $env:ANDROID_AVD_HOME = $avdRoot
    $env:ANDROID_SDK_ROOT = $sdkDirectory

    $configPath = Join-Path $avdDirectory 'config.ini'
    if (Test-Path -LiteralPath $configPath) {
        $configuration = [System.IO.File]::ReadAllText($configPath)
    } else {
        $imageDirectory = Join-Path $sdkDirectory 'system-images\android-37.0\google_apis_playstore\x86_64'
        if (-not (Test-Path -LiteralPath $imageDirectory)) {
            throw 'The installed API 37.0 emulator image is missing. Install it in Android Studio SDK Manager.'
        }
        $configuration = @'
AvdId=MaaTest
avd.ini.encoding=UTF-8
abi.type=x86_64
image.sysdir.1=system-images\android-37.0\google_apis_playstore\x86_64\
target=android-37.0
tag.id=google_apis_playstore
tag.display=Google Play
PlayStore.enabled=true
hw.cpu.arch=x86_64
hw.cpu.ncore=4
hw.ramSize=2048
hw.lcd.width=1080
hw.lcd.height=2400
hw.lcd.density=420
hw.keyboard=yes
hw.gpu.enabled=yes
disk.dataPartition.size=6G
showDeviceFrame=yes
'@
    }
    $configuration = Set-AvdSetting $configuration 'avd.ini.displayname' 'Maa Studio Test - API 37'
    $configuration = Set-AvdSetting $configuration 'fastboot.forceColdBoot' 'yes'
    $configuration = Set-AvdSetting $configuration 'fastboot.forceFastBoot' 'no'
    $configuration = Set-AvdSetting $configuration 'fastboot.forceChosenSnapshotBoot' 'no'
    $configuration = Set-AvdSetting $configuration 'hw.gpu.mode' 'swiftshader'

    # Save a project-local target hint. A running IDE may keep its old selection in
    # memory, so the launcher itself always chooses MaaTest explicitly through adb.
    $workspace = Join-Path $projectRoot '.idea\workspace.xml'
    if (Test-Path -LiteralPath $workspace) {
        $xml = New-Object System.Xml.XmlDocument
        $xml.PreserveWhitespace = $true
        $xml.Load($workspace)
        $target = $xml.SelectSingleNode('/project/component[@name="ExecutionTargetManager"]')
        if ($null -ne $target) {
            $target.SetAttribute('SELECTED_TARGET', "device_and_snapshot_combo_box_target[LocalEmulator::path=$avdDirectory]")
            $xml.Save($workspace)
        }
    }

    $targetSerial = $null
    foreach ($device in @(Get-Emulators)) {
        if ($device.Name -eq 'Medium_Phone_API_37.0' -and -not (Test-PackageService $device.Serial)) {
            Write-Host "Closing broken Medium Phone instance $($device.Serial); its data is kept."
            Stop-TestEmulator $device.Serial
        }
        if ($device.Name -eq 'MaaTest') {
            if ($RestartEmulator -or -not (Test-PackageService $device.Serial)) {
                Write-Host 'Restarting the Maa Studio emulator without snapshots...'
                Stop-TestEmulator $device.Serial
            } else { $targetSerial = $device.Serial }
        }
    }
    # Write after shutdown: an exiting emulator can rewrite its cached config.ini.
    [System.IO.File]::WriteAllText($configPath, $configuration)
    [System.IO.File]::WriteAllText((Join-Path $avdRoot 'MaaTest.ini'),
        "avd.ini.encoding=UTF-8`r`npath=$avdDirectory`r`ntarget=android-37.0`r`n")
    if (-not $targetSerial) {
        Write-Host 'Starting Maa Studio Test - API 37. No data will be wiped.'
        Start-Process -FilePath $emulator -ArgumentList @('-avd', 'MaaTest', '-no-snapshot', '-gpu', 'swiftshader') `
            -WindowStyle Normal -RedirectStandardOutput (Join-Path $androidDirectory 'launcher-emulator.log') `
            -RedirectStandardError (Join-Path $androidDirectory 'launcher-emulator-error.log') | Out-Null
    }

    $deadline = [DateTime]::UtcNow.AddMinutes(6)
    $nextNotice = [DateTime]::MinValue
    $ready = $false
    while ([DateTime]::UtcNow -lt $deadline) {
        if (-not $targetSerial) {
            $device = @(Get-Emulators) | Where-Object { $_.Name -eq 'MaaTest' } | Select-Object -First 1
            if ($device) { $targetSerial = $device.Serial }
        }
        if ($targetSerial) {
            $boot = Invoke-Adb -Arguments @('-s', $targetSerial, 'shell', 'getprop', 'sys.boot_completed')
            if ($boot.Code -eq 0 -and $boot.Text.Trim() -eq '1' -and (Test-PackageService $targetSerial)) {
                $framework = Invoke-Adb -Arguments @('-s', $targetSerial, 'shell', 'cmd', 'package', 'path', 'android')
                if ($framework.Code -eq 0 -and $framework.Text -match 'package:') { $ready = $true; break }
            }
        }
        if ([DateTime]::UtcNow -ge $nextNotice) {
            Write-Host 'Waiting for Android and its package manager to finish booting...'
            $nextNotice = [DateTime]::UtcNow.AddSeconds(15)
        }
        Start-Sleep -Seconds 2
    }
    if (-not $ready) {
        throw 'Android did not become ready. Run this launcher again with -RestartEmulator. Logs are in .android-local.'
    }

    $apkCandidates = @(
        (Join-Path $projectRoot 'app\build\intermediates\apk\debug\app-debug.apk'),
        (Join-Path $projectRoot 'app\build\outputs\apk\debug\app-debug.apk')
    )
    $apk = $apkCandidates | Where-Object { Test-Path -LiteralPath $_ } | ForEach-Object { Get-Item -LiteralPath $_ } |
        Sort-Object LastWriteTime -Descending | Select-Object -First 1
    if (-not $apk) {
        throw 'Build the app in Android Studio first (Build > Make Project), then run this launcher again.'
    }
    Write-Host "Installing the latest built APK on MaaTest ($targetSerial)..."
    $install = Invoke-Adb -Arguments @('-s', $targetSerial, 'install', '-r', '-t', $apk.FullName) -TimeoutSeconds 120
    if ($install.Code -ne 0 -or $install.Text -notmatch 'Success') {
        throw "Installation failed; existing app data was not removed.`n$($install.Text)"
    }
    [void](Invoke-Adb -Arguments @('-s', $targetSerial, 'shell', 'input', 'keyevent', 'KEYCODE_WAKEUP'))
    [void](Invoke-Adb -Arguments @('-s', $targetSerial, 'shell', 'wm', 'dismiss-keyguard'))
    $launch = Invoke-Adb -Arguments @('-s', $targetSerial, 'shell', 'am', 'start', '-W', '-n', 'com.maastudio.app/.MainActivity') -TimeoutSeconds 30
    if ($launch.Code -ne 0 -or $launch.Text -notmatch 'Status: ok') {
        throw "Maa Studio did not open.`n$($launch.Text)"
    }
    # Updating an already open debug APK can briefly replace its process after am
    # returns. Wait for the replacement instead of reporting a false launch failure.
    $appStarted = $false
    for ($attempt = 0; $attempt -lt 12; $attempt++) {
        $appProcess = Invoke-Adb -Arguments @('-s', $targetSerial, 'shell', 'pidof', 'com.maastudio.app')
        if ($appProcess.Code -eq 0 -and $appProcess.Text -match '^\d+') { $appStarted = $true; break }
        Start-Sleep -Milliseconds 500
    }
    if (-not $appStarted) { throw "The app did not finish starting. Check Logcat. $($appProcess.Text)" }
    Write-Host ''
    Write-Host "Maa Studio is running on MaaTest ($targetSerial)." -ForegroundColor Green
    Write-Host 'Use this window/emulator to check the app. Create New Video opens the video picker.'
    Write-Host 'For Android Studio Run: select the RUNNING MaaTest device, not Medium Phone API 37.0.'
    Write-Host 'This launcher installs your latest built debug APK; it does not rebuild source changes.'
} catch {
    Write-Host $_.Exception.Message -ForegroundColor Red
    exit 1
} finally {
    if ($null -ne $launcherLock) { $launcherLock.Dispose() }
}
