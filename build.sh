#!/bin/sh
set -eu

project_dir=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)
sdk_dir=${ANDROID_SDK_ROOT:-${ANDROID_HOME:-"$HOME/Library/Android/sdk"}}
build_tools="$sdk_dir/build-tools/${ANDROID_BUILD_TOOLS_VERSION:-36.1.0}"
work_dir=$(mktemp -d "${TMPDIR:-/tmp}/live-transcript-build.XXXXXX")
debug_key=${TRANSCRIPT_DEBUG_KEYSTORE:-"$HOME/.android/audia-debug.jks"}
trap 'rm -rf "$work_dir"' EXIT

ANDROID_HOME="$sdk_dir" "${GRADLE_BIN:-gradle}" -p "$project_dir" assembleDebug

if [ ! -f "$debug_key" ]; then
    mkdir -p "$(dirname "$debug_key")"
    umask 077
    keytool -genkeypair -keystore "$debug_key" -storepass android -keypass android \
        -alias transcript -keyalg RSA -keysize 2048 -validity 1000 \
        -dname 'CN=Local Live Transcript Test'
fi
"$build_tools/apksigner" sign --ks "$debug_key" --ks-key-alias transcript \
    --ks-pass pass:android --v4-signing-enabled false \
    --out "$work_dir/audia.apk" \
    "$project_dir/build/outputs/apk/debug/live-transcript-test-debug.apk"
"$build_tools/apksigner" verify "$work_dir/audia.apk"
cp "$work_dir/audia.apk" "$project_dir/audia.apk"
