# E-ink 阅读器：以 Magisk 模块形式部署为 priv-app（systemless，可随时卸载）
#
# 为什么需要：
#   只有系统应用身份（flags 含 SYSTEM）才能拿到高质量波形（waveform_mode=5）。
#   GC16 全刷对本应用仍被系统封闭，但 GL16 画质会明显优于普通安装。
#
# 用法：
#   .\tools\deploy-priv.ps1                    # 全量：构建 + 部署 + 重启
#   .\tools\deploy-priv.ps1 -SkipBuild         # 只部署现有 APK
#   .\tools\deploy-priv.ps1 -NoReboot          # 部署但不重启（下次重启生效）
#   .\tools\deploy-priv.ps1 -Uninstall         # 卸载模块，回到普通安装
#
# 注意：
#   - 更新后**必须重启**才生效（PMS 只在开机扫描 system/priv-app）
#   - 卸载/重装会清空 /data/data，请先备份：见 -Backup 参数
#   - 不要再 `adb install -r`，那会变成 data 版并丢失 SYSTEM 标志

param(
    [string]$Device = "10.0.0.103:5555",
    [string]$Adb = "$PSScriptRoot\..\..\..\.android-sdk\platform-tools\adb.exe",
    [switch]$SkipBuild,
    [switch]$NoReboot,
    [switch]$Backup,
    [switch]$Uninstall
)

$ErrorActionPreference = 'Stop'
$ModuleId = 'einkreader_priv'
$ModuleRoot = "/data/adb/modules/$ModuleId"
$ApkRel = 'app/build/outputs/apk/app/debug/EinkReader_app_0.1-armv7.apk'
$ProjectRoot = Split-Path $PSScriptRoot -Parent

function Adb-Su([string]$cmd) {
    & $Adb -s $Device shell "su -c '$cmd'"
}

function Wait-Boot {
    Write-Host '等待设备启动...' -ForegroundColor Cyan
    for ($i = 0; $i -lt 40; $i++) {
        Start-Sleep -Seconds 5
        & $Adb connect $Device 2>$null | Out-Null
        $b = (& $Adb -s $Device shell getprop sys.boot_completed 2>$null) -join ''
        if ($b -match '1') {
            Start-Sleep -Seconds 5
            Write-Host '设备已就绪' -ForegroundColor Green
            return $true
        }
    }
    Write-Warning '设备未在 200 秒内就绪'
    return $false
}

if ($Uninstall) {
    Write-Host '== 卸载 priv-app 模块 ==' -ForegroundColor Yellow
    Adb-Su "rm -rf $ModuleRoot"
    Adb-Su 'pm uninstall com.eink.yuedu'
    Write-Host '模块已删除，应用已卸载。重启后可用 adb install 装回普通版。' -ForegroundColor Green
    if (-not $NoReboot) { & $Adb -s $Device reboot; Wait-Boot | Out-Null }
    return
}

if ($Backup) {
    Write-Host '== 备份应用数据 ==' -ForegroundColor Cyan
    Adb-Su 'tar czf /sdcard/yuedu_data_backup.tgz -C /data/data com.eink.yuedu'
    Write-Host '已备份到 /sdcard/yuedu_data_backup.tgz' -ForegroundColor Green
}

if (-not $SkipBuild) {
    Write-Host '== 构建 APK ==' -ForegroundColor Cyan
    Push-Location $ProjectRoot
    try {
        & .\gradlew.bat :app:assembleAppDebug -PtargetAbi=armv7 --console=plain
        if ($LASTEXITCODE -ne 0) { throw '构建失败' }
    } finally { Pop-Location }
}

$apk = Join-Path $ProjectRoot $ApkRel
if (-not (Test-Path $apk)) { throw "APK 不存在: $apk" }
Write-Host ("APK: {0:N1} MB" -f ((Get-Item $apk).Length / 1MB)) -ForegroundColor Gray

Write-Host '== 推送到设备 ==' -ForegroundColor Cyan
& $Adb -s $Device push $apk /sdcard/EinkReader.apk 2>$null | Out-Null

Write-Host '== 写入 Magisk 模块 ==' -ForegroundColor Cyan
Adb-Su "mkdir -p $ModuleRoot/system/priv-app/EinkReader"
Adb-Su "cp /sdcard/EinkReader.apk $ModuleRoot/system/priv-app/EinkReader/EinkReader.apk"
Adb-Su "chmod 755 $ModuleRoot/system/priv-app/EinkReader"
Adb-Su "chmod 644 $ModuleRoot/system/priv-app/EinkReader/EinkReader.apk"

# module.prop 只在首次创建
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
    & $Adb -s $Device push $tmp.FullName /sdcard/module.prop 2>$null | Out-Null
    Adb-Su 'cp /sdcard/module.prop ' + "$ModuleRoot/module.prop"
    Adb-Su "chmod 644 $ModuleRoot/module.prop"
    Remove-Item $tmp -Force
    Write-Host 'module.prop 已创建' -ForegroundColor Green
}

Write-Host '== 校验 ==' -ForegroundColor Cyan
Adb-Su "ls -l $ModuleRoot/system/priv-app/EinkReader/"

if ($NoReboot) {
    Write-Host '未重启：新 APK 将在下次开机后生效' -ForegroundColor Yellow
} else {
    Write-Host '== 重启使其生效 ==' -ForegroundColor Cyan
    & $Adb -s $Device reboot
    Wait-Boot | Out-Null
    $path = (& $Adb -s $Device shell "pm path com.eink.yuedu" 2>$null) -join ''
    if ($path -match 'priv-app') {
        Write-Host "部署成功: $path" -ForegroundColor Green
    } else {
        Write-Warning "应用路径异常: $path"
        Write-Host '若应用未安装，请检查模块目录与 APK 权限（需 644）' -ForegroundColor Yellow
    }
}
