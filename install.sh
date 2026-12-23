#!/bin/sh
set -eu
project_dir=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)

# Target the development phone even when the Pixel 7a is also connected.
devices=$(adb devices)
serial=
for id in $(printf '%s\n' "$devices" | awk '$2 == "device" {print $1}'); do
    if [ -n "${ANDROID_SERIAL:-}" ] && [ "$ANDROID_SERIAL" != "$id" ]; then
        continue
    fi
    model=$(adb -s "$id" shell getprop ro.product.model | tr -d '\r')
    [ "$model" = "Pixel 10 Pro" ] || continue
    if [ -n "$serial" ]; then
        echo "Multiple Pixel 10 Pro connections. Set ANDROID_SERIAL to the intended device." >&2
        exit 1
    fi
    serial=$id
done
if [ -z "$serial" ]; then
    echo "No authorized Pixel 10 Pro found. Check USB debugging and adb devices." >&2
    exit 1
fi
adb -s "$serial" install -r "$project_dir/audia.apk"
adb -s "$serial" shell am start -W -n local.scribe.livetranscript/.TranscriptActivity
