#!/bin/sh
set -eu
cd "$(dirname "$0")"
export ANDROID_HOME="${ANDROID_HOME:-$HOME/Library/Android/sdk}"
"${GRADLE_BIN:-gradle}" assembleDebug >&2
adb -d install build/outputs/apk/debug/notebook-probe-debug.apk >&2
trap 'adb -d uninstall local.scribe.notebookread >&2' EXIT
adb -d shell am instrument -w -r local.scribe.notebookread/.Check
