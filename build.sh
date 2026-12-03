#!/usr/bin/env bash
set -euo pipefail

project="$(cd -- "$(dirname -- "$0")" && pwd)"
sdk="${LIGHT_SDK_DIR:-$project/.build/light-sdk}"
revision=0f39e9dd07b31adf1b330a957eaea43791e7ade4

if ! git -C "$sdk" cat-file -e "$revision^{commit}" 2>/dev/null; then
    mkdir -p -- "$sdk"
    git init --quiet "$sdk"
    git -C "$sdk" fetch --depth 1 https://github.com/lightphone/light-sdk.git "$revision"
fi

scratch="$(mktemp -d)"
trap 'rm -rf -- "$scratch"' EXIT
git -C "$sdk" archive "$revision" | tar -xf - -C "$scratch"
rm -rf -- "$scratch/tool/src"
cp -R -- "$project/tool/src" "$scratch/tool/src"
cp -- "$project/tool/lighttool.toml" "$scratch/tool/"
bash "$project/prepare-ocr-assets.sh" "$scratch/tool/src/main/assets/ocr"

# Add only the OCR runtime to the local SDK build. The public builder uses
# Light's own native dependency allowlist.
printf '\ncom.microsoft.onnxruntime:onnxruntime-android\n' >> \
    "$scratch/plugin/src/main/resources/com/thelightphone/plugin/allowed-dependencies.txt"
cat >> "$scratch/tool/build.gradle.kts" <<'EOF'

dependencies {
    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.32.0")
}
EOF
(
    cd "$scratch"
    ./gradlew --build-cache -DlightSdk.toolOnly=true :tool:assembleDebug :tool:testDebugUnitTest :tool:lintDebug "$@"
)
mkdir -p -- "$project/build"
cp -- "$scratch/tool/build/outputs/apk/debug/tool-debug.apk" "$project/build/light-magnifier.apk"
printf 'APK: %s\n' "$project/build/light-magnifier.apk"
