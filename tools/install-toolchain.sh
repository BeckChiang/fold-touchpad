#!/usr/bin/env bash
# P0 工具链：Gradle 8.9 + Android cmdline-tools。全部落在本目录，不污染系统。
set -euo pipefail
cd "$(dirname "$0")"
mkdir -p downloads

node fetch.mjs https://services.gradle.org/distributions/gradle-8.9-bin.zip downloads/gradle-8.9-bin.zip
node fetch.mjs https://dl.google.com/android/repository/commandlinetools-win-11076708_latest.zip downloads/cmdline-tools.zip

echo "--- download done, extracting ---"

if [ ! -d gradle-8.9 ]; then
  mkdir -p gradle-8.9-tmp
  /c/Windows/System32/tar.exe -xf downloads/gradle-8.9-bin.zip -C gradle-8.9-tmp
  mv gradle-8.9-tmp/gradle-8.9 ./gradle-8.9
  rmdir gradle-8.9-tmp
fi
echo "gradle: $(./gradle-8.9/bin/gradle --version 2>&1 | head -5)"

SDK="$PWD/../sdk"
if [ ! -d "$SDK/cmdline-tools/latest" ]; then
  mkdir -p "$SDK/cmdline-tools"
  /c/Windows/System32/tar.exe -xf downloads/cmdline-tools.zip -C "$SDK/cmdline-tools"
  mv "$SDK/cmdline-tools/cmdline-tools" "$SDK/cmdline-tools/latest"
fi
echo "sdkmanager: $("$SDK/cmdline-tools/latest/bin/sdkmanager.bat" --version 2>&1 | tail -2)"
