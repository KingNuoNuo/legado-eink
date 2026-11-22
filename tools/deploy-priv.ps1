# Deploy EinkReader as a privileged app via Magisk systemless module.
#
# Why: only with system app identity (flags contains SYSTEM) can the device
# grant the high quality eink waveform (waveform_mode=5). GC16 full refresh
# is still filtered by the system for this app.
#
# Usage:
#   .\tools\deploy-priv.ps1                 # build + deploy + reboot
#   .\tools\deploy-priv.ps1 -SkipBuild      # deploy existing APK
#   .\tools\deploy-priv.ps1 -NoReboot       # deploy, apply on next boot
#   .\tools\deploy-priv.ps1 -Backup         # backup /data/data first
#   .\tools\deploy-priv.ps1 -DebugBuild     # use debug APK instead of R8 release
#   .\tools\deploy-priv.ps1 -Uninstall      # remove module, back to normal install
#
# Notes:
#   - A reboot is REQUIRED after update (PMS scans system/priv-app only at boot)
#   - Do NOT use "adb install -r": it becomes a data app and loses SYSTEM flag
#   - Uninstall/reinstall wipes /data/data; use -Backup first

param(
    [string]$Device = "10.0.0.103:5555",
    [string]$Adb = "$PSScriptRoot\..\..\.android-sdk\platform-tools\adb.exe",
    [switch]$SkipBuild,
    [switch]$NoReboot,
    [switch]$Backup,
    [switch]$Uninstall,
    [switch]$DebugBuild
)

# adb writes normal progress to stderr; 'Stop' would abort the script on it.
$ErrorActionPreference = 'Continue'
$ModuleId = 'einkreader_priv'
$ModuleRoot = "/data/adb/modules/$ModuleId"
$ApkRel = if ($DebugBuild) {
    'app/build/outputs/apk/app/debug/EinkReader_app_0.1-armv7.apk'
} else {
    'app/build/outputs/apk/app/release/EinkReader_app_0.1-armv7-r8.apk'
}
$ProjectRoot = Split-Path $PSScriptRoot -Parent

function Adb-Su([string]$cmd) {
    & $Adb -s $Device shell "su -c '$cmd'"
}

function Wait-Boot {
    Write-Host 'Waiting for device boot...' -ForegroundColor Cyan
    for ($i = 0; $i -lt 40; $i++) {
        Start-Sleep -Seconds 5
        & $Adb connect $Device 2>&1 | Out-Null
        $b = (& $Adb -s $Device shell getprop sys.boot_completed 2>&1) -join ''
        if ($b -match '1') {
            Start-Sleep -Seconds 5
            Write-Host 'Device ready' -ForegroundColor Green
            return $true
        }
    }
    Write-Warning 'Device not ready within 200s'
    return $false
}

if ($Uninstall) {
    Write-Host '== Removing priv-app module ==' -ForegroundColor Yellow
    Adb-Su "rm -rf $ModuleRoot"
    Adb-Su 'pm uninstall com.eink.yuedu'
    Write-Host 'Module removed, app uninstalled. Reboot then adb install the normal build.' -ForegroundColor Green
    if (-not $NoReboot) { & $Adb -s $Device reboot; Wait-Boot | Out-Null }
    return
}

if ($Backup) {
    Write-Host '== Backing up app data ==' -ForegroundColor Cyan
    Adb-Su 'tar czf /sdcard/yuedu_data_backup.tgz -C /data/data com.eink.yuedu'
    Write-Host 'Saved to /sdcard/yuedu_data_backup.tgz' -ForegroundColor Green
}

if (-not $SkipBuild) {
    Write-Host '== Building APK ==' -ForegroundColor Cyan
    Push-Location $ProjectRoot
    try {
        if ($DebugBuild) {
            & .\gradlew.bat :app:assembleAppDebug -PtargetAbi=armv7 --console=plain
        } else {
            & .\gradlew.bat :app:assembleAppRelease -PtargetAbi=armv7 --console=plain
        }
        if ($LASTEXITCODE -ne 0) { throw 'Build failed' }
    } finally { Pop-Location }
}

$apk = Join-Path $ProjectRoot $ApkRel
if (-not (Test-Path $apk)) { throw "APK not found: $apk" }
Write-Host ("APK: {0:N1} MB" -f ((Get-Item $apk).Length / 1MB)) -ForegroundColor Gray

Write-Host '== Pushing to device ==' -ForegroundColor Cyan
& $Adb -s $Device push $apk /sdcard/EinkReader.apk 2>&1 | Out-Null

Write-Host '== Writing Magisk module ==' -ForegroundColor Cyan
Adb-Su "mkdir -p $ModuleRoot/system/priv-app/EinkReader"
Adb-Su "cp /sdcard/EinkReader.apk $ModuleRoot/system/priv-app/EinkReader/EinkReader.apk"
Adb-Su "chmod 755 $ModuleRoot/system/priv-app/EinkReader"
Adb-Su "chmod 644 $ModuleRoot/system/priv-app/EinkReader/EinkReader.apk"

$exists = (Adb-Su "test -f $ModuleRoot/module.prop && echo yes") -join ''
if ($exists -notmatch 'yes') {
    $prop = @(
        "id=$ModuleId"
        'name=EinkReader Privileged'
        'version=1.0'
        'versionCode=1'
        'author=local'
        'description=Install EinkReader as privileged app for high quality eink waveform'
    ) -join "`n"
    $tmp = New-TemporaryFile
    Set-Content -LiteralPath $tmp -Value $prop -Encoding UTF8
    & $Adb -s $Device push $tmp.FullName /sdcard/module.prop 2>&1 | Out-Null
    Adb-Su "cp /sdcard/module.prop $ModuleRoot/module.prop"
    Adb-Su "chmod 644 $ModuleRoot/module.prop"
    Remove-Item $tmp -Force
    Write-Host 'module.prop created' -ForegroundColor Green
}

Write-Host '== Verify ==' -ForegroundColor Cyan
Adb-Su "ls -l $ModuleRoot/system/priv-app/EinkReader/"

if ($NoReboot) {
    Write-Host 'No reboot: new APK applies on next boot' -ForegroundColor Yellow
} else {
    Write-Host '== Rebooting to apply ==' -ForegroundColor Cyan
    & $Adb -s $Device reboot
    Wait-Boot | Out-Null
    $path = (& $Adb -s $Device shell "pm path com.eink.yuedu" 2>&1) -join ''
    if ($path -match 'priv-app') {
        Write-Host "OK: $path" -ForegroundColor Green
    } else {
        Write-Warning "Unexpected app path: $path"
        Write-Host 'If not installed, check module dir and APK permission (must be 644)' -ForegroundColor Yellow
    }
}
