@echo off
chcp 65001 >nul
setlocal

rem 今日 · 阅读：32 位 Android Go 版一键构建
rem 用法：scripts\build_today_armv7.bat        仅编译，产出 14.9 MB
rem       scripts\build_today_armv7.bat r8     额外开 R8 裁剪，产出 12.3 MB
set "ROOT=%~dp0.."
cd /d "%ROOT%"

set "R8_FLAG="
set "R8_NOTE="
if /i "%~1"=="r8" (
  set "R8_FLAG=-Pr8=true"
  set "R8_NOTE= + R8 裁剪"
)

if "%ANDROID_HOME%"=="" (
  if exist "%ROOT%\..\.android-sdk\platforms\android-34" (
    set "ANDROID_HOME=%ROOT%\..\.android-sdk"
  ) else (
    echo [x] 未找到 Android SDK（platform 34）。
    echo     请设置 ANDROID_HOME，或先用 sdkmanager 安装 platforms;android-34 / build-tools;34.0.0
    exit /b 1
  )
)
set "ANDROID_SDK_ROOT=%ANDROID_HOME%"
echo SDK: %ANDROID_HOME%
echo 模式: armeabi-v7a + Android Go%R8_NOTE%

echo [1/2] 编译产物 ...
call gradlew.bat :app:assembleAppRelease -PtargetAbi=armv7 -PgoMode=true %R8_FLAG% --no-daemon
if errorlevel 1 (
  echo [x] 编译失败
  exit /b 1
)

echo [2/2] 产物：
dir /b /s "app\build\outputs\apk\app\release\*-armv7-go*.apk" 2>nul
echo.
echo 安装并设为默认桌面：
echo   adb install -r ^<上面输出的 apk 路径^>
echo   adb shell cmd package set-home-activity io.legado.pro/.ui.today.TodayActivity
echo.
echo 验证 32 位：
echo   %%ANDROID_HOME%%\build-tools\34.0.0\aapt2 dump badging ^<apk^> ^| findstr "native-code sdkVersion"
endlocal
