#!/usr/bin/env bash
# 编译任意探针类 → dex → 推上手机 → 以 shell uid 运行。
# 用法：bash tools/probe/run.sh <ClassName> [args...]
set -euo pipefail
cd "$(dirname "$0")/../.."

export JAVA_HOME="${JAVA_HOME:-C:\\Program Files\\Eclipse Adoptium\\jdk-17.0.21.9-hotspot}"
CLS="${1:?需要类名}"; shift || true
ADB="$PWD/sdk/platform-tools/adb.exe"
AJ="$PWD/sdk/platforms/android-36/android.jar"
OUT="tmp/probe-$CLS"

rm -rf "$OUT"; mkdir -p "$OUT/classes" "$OUT/dex"
"$JAVA_HOME/bin/javac.exe" -encoding UTF-8 --release 8 -nowarn -cp "$AJ" \
  -d "$OUT/classes" "tools/probe/$CLS.java"
./sdk/build-tools/36.0.0/d8.bat --lib "$AJ" --min-api 31 \
  --output "$OUT/dex" "$OUT/classes/$CLS.class" >/dev/null
"$ADB" push "$OUT/dex/classes.dex" "/data/local/tmp/$CLS.dex" >/dev/null

"$ADB" shell "CLASSPATH=/data/local/tmp/$CLS.dex app_process /system/bin $CLS $*" || true
