#!/usr/bin/env bash
# 按文本找控件并点击：tap.sh "<文本>" [等待秒]
# 每次现取 uiautomator dump，解析该文本节点的 bounds，点其中心。
set -u
cd "$(dirname "$0")/.." || exit 1
A="./sdk/platform-tools/adb.exe -s RFGL815FDMR"
TEXT="${1:?usage: tap.sh <text> [wait]}"
WAIT="${2:-2}"

$A shell uiautomator dump /sdcard/p0.xml >/dev/null 2>&1
B=$($A shell cat /sdcard/p0.xml | tr '>' '\n' | grep -F "text=\"$TEXT\"" | head -1 | grep -oE 'bounds="\[[0-9]+,[0-9]+\]\[[0-9]+,[0-9]+\]"')
if [ -z "$B" ]; then echo "NOT_FOUND: $TEXT"; exit 2; fi
read -r X1 Y1 X2 Y2 <<<"$(echo "$B" | grep -oE '[0-9]+' | paste -sd' ')"
CX=$(( (X1 + X2) / 2 )); CY=$(( (Y1 + Y2) / 2 ))
echo "TAP $TEXT $B -> ($CX,$CY)"
$A shell input tap "$CX" "$CY"
sleep "$WAIT"
