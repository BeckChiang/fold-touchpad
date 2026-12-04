#!/usr/bin/env bash
# 装 Android SDK 组件到 ./sdk，全部用 Windows 路径传给 Java 侧工具（MSYS 的 /c/... 会被误解析）
set -euo pipefail
cd "$(dirname "$0")/.."
W="$(cygpath -w "$PWD")"
export ANDROID_HOME="$W\\sdk"
export ANDROID_USER_HOME="$W\\.android-home"
export JAVA_HOME="C:\\Program Files\\Eclipse Adoptium\\jdk-17.0.21.9-hotspot"
mkdir -p .android-home

SDKM="$PWD/sdk/cmdline-tools/latest/bin/sdkmanager.bat"

yes 2>/dev/null | "$SDKM" --sdk_root="$ANDROID_HOME" \
  "platform-tools" "platforms;android-36" "build-tools;36.0.0" 2>&1 | tail -15

echo "=== installed ==="
ls "$PWD/sdk"
"$PWD/sdk/platform-tools/adb.exe" version 2>&1 | head -2
