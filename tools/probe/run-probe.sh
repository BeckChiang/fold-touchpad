#!/usr/bin/env bash
# 编译 InjectProbe → dex → 推上手机 → 以 shell uid 运行。
# 用法：bash tools/probe/run-probe.sh [x] [y] [stopAfterStep]
set -euo pipefail
cd "$(dirname "$0")/../.."

export JAVA_HOME="${JAVA_HOME:-C:\\Program Files\\Eclipse Adoptium\\jdk-17.0.21.9-hotspot}"
X="${1:-1128}"; Y="${2:-836}"; STOP="${3:-99}"
ADB="$PWD/sdk/platform-tools/adb.exe"
AJ="$PWD/sdk/platforms/android-36/android.jar"

rm -rf tmp/probe tmp/dex
mkdir -p tmp/probe tmp/dex
"$JAVA_HOME/bin/javac.exe" -encoding UTF-8 --release 8 -nowarn -cp "$AJ" \
  -d tmp/probe tools/probe/InjectProbe.java
./sdk/build-tools/36.0.0/d8.bat --lib "$AJ" --min-api 31 --output tmp/dex tmp/probe/InjectProbe.class >/dev/null
"$ADB" push tmp/dex/classes.dex /data/local/tmp/probe.dex >/dev/null

"$ADB" shell "CLASSPATH=/data/local/tmp/probe.dex app_process /system/bin InjectProbe $X $Y $STOP" || true
