#!/usr/bin/env bash
# 今日 · 阅读：32 位 Android Go 版一键构建
# 用法：scripts/build_today_armv7.sh        仅编译，产出 14.9 MB
#       scripts/build_today_armv7.sh r8     额外开 R8 裁剪，产出 12.3 MB
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT"

R8_FLAG=""
R8_NOTE=""
if [ "${1:-}" = "r8" ]; then
  R8_FLAG="-Pr8=true"
  R8_NOTE=" + R8 裁剪"
fi

if [ -z "${ANDROID_HOME:-}" ]; then
  if [ -d "$ROOT/../.android-sdk/platforms/android-34" ]; then
    export ANDROID_HOME="$ROOT/../.android-sdk"
  else
    echo "[x] 未找到 Android SDK（platform 34）。请设置 ANDROID_HOME" >&2
    exit 1
  fi
fi
export ANDROID_SDK_ROOT="$ANDROID_HOME"
echo "SDK: $ANDROID_HOME"
echo "模式: armeabi-v7a + Android Go$R8_NOTE"

echo "[1/2] 编译产物 ..."
# shellcheck disable=SC2086
./gradlew :app:assembleAppRelease -PtargetAbi=armv7 -PgoMode=true $R8_FLAG --no-daemon

echo "[2/2] 产物："
find app/build/outputs/apk/app/release -name "*-armv7-go*.apk" -print
cat <<'EOF'

安装并设为默认桌面：
  adb install -r <apk>
  adb shell cmd package set-home-activity com.eink.yuedu/io.legado.app.ui.today.TodayActivity

验证 32 位：
  $ANDROID_HOME/build-tools/34.0.0/aapt2 dump badging <apk> | grep -E "native-code|sdkVersion"
EOF
