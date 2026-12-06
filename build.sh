#!/usr/bin/env bash
set -euo pipefail

sdk="${ANDROID_SDK_ROOT:-${ANDROID_HOME:-}}"
: "${sdk:?Set ANDROID_SDK_ROOT to the Android SDK}"
: "${WAKE_SIGNING_STORE:?Set WAKE_SIGNING_STORE to your PKCS12 or JKS key store}"
: "${WAKE_SIGNING_PASSWORD_FILE:?Set WAKE_SIGNING_PASSWORD_FILE to its password file}"

root="$(cd "$(dirname "$0")" && pwd)"
tools="$sdk/build-tools/35.0.0"
platform="$sdk/platforms/android-35/android.jar"
app="$root/app/src/main"
output="${1:-$root/RemoteWake.apk}"
output="$(realpath -m "$output")"
build="$(mktemp -d)"
trap 'rm -rf "$build"' EXIT
mkdir -p "$build/classes" "$build/dex" "$build/res" "$(dirname "$output")"

"$tools/aapt2" compile --dir "$app/res" -o "$build/res.zip"
"$tools/aapt2" link -I "$platform" --manifest "$app/AndroidManifest.xml" \
    --custom-package app.lanwake.companion \
    --java "$build/res" -o "$build/unsigned.apk" "$build/res.zip"
mapfile -d '' -t sources < <(find "$app/java" "$build/res" -name '*.java' -print0)

java -m jdk.compiler/com.sun.tools.javac.Main -source 8 -target 8 -encoding UTF-8 \
    -Xlint:-options -classpath "$platform" -d "$build/classes" "${sources[@]}"
java -m jdk.jartool/sun.tools.jar.Main --create --file "$build/classes.jar" \
    -C "$build/classes" .
"$tools/d8" --min-api 26 --lib "$platform" --output "$build/dex" "$build/classes.jar"
(
    cd "$build/dex"
    zip -q "$build/unsigned.apk" classes.dex
)
"$tools/zipalign" -f -p 4 "$build/unsigned.apk" "$build/aligned.apk"
"$tools/apksigner" sign --ks "$WAKE_SIGNING_STORE" \
    --ks-pass "file:$WAKE_SIGNING_PASSWORD_FILE" --v4-signing-enabled false \
    --out "$output" "$build/aligned.apk"
"$tools/apksigner" verify --verbose "$output"
