#!/usr/bin/env bash
# Build the native Kotlin preview (side-by-side package, never replace a user-signed release).
set -euo pipefail
cd "$(dirname "$0")"
python3 scripts/prepare-kotlin-assets.py
bash scripts/build-kotlin-espeak.sh
./gradlew --no-daemon :native-app:testDebugUnitTest :native-app:assembleDebug
mkdir -p dist
cp native-app/build/outputs/apk/debug/native-app-debug.apk dist/Lorevelin-preview.apk
python3 scripts/check-apk-alignment.py dist/Lorevelin-preview.apk
echo "Preview: dist/Lorevelin-preview.apk"
