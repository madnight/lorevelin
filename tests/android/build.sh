#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/../.."
SDK="${ANDROID_SDK_ROOT:-${ANDROID_HOME:-}}"
: "${SDK:?Android SDK is required}"
BT="${ANDROID_BUILD_TOOLS:-$SDK/build-tools/35.0.0}"
PLAT="$SDK/platforms/android-35/android.jar"
ECJ="${ECJ_JAR:-$PWD/.deps/ecj-3.40.0.jar}"
test -f .deps/debug.p12 # Must share the CI debug signer; never use the public release key here.
mkdir -p dist/instrumentation/classes dist/instrumentation/dex
mapfile -t sources < <(find tests/android/src -name '*.java' -type f)
java -jar "$ECJ" -source 1.8 -target 1.8 -proc:none -bootclasspath "$PLAT" -cp "$BT/core-lambda-stubs.jar" -d dist/instrumentation/classes "${sources[@]}"
mapfile -t classes < <(find dist/instrumentation/classes -name '*.class' -type f)
"$BT/d8" --min-api 26 --lib "$PLAT" --output dist/instrumentation/dex "${classes[@]}"
"$BT/aapt2" link -I "$PLAT" --manifest tests/android/AndroidManifest.xml -o dist/instrumentation/resources.apk
python3 - <<'PY'
from zipfile import ZipFile, ZIP_DEFLATED
with ZipFile('dist/instrumentation/resources.apk') as inp, ZipFile('dist/instrumentation/unsigned.apk','w') as out:
    for info in inp.infolist(): out.writestr(info,inp.read(info))
    out.write('dist/instrumentation/dex/classes.dex','classes.dex',compress_type=ZIP_DEFLATED)
PY
"$BT/zipalign" -f -p 4 dist/instrumentation/unsigned.apk dist/instrumentation/aligned.apk
"$BT/apksigner" sign --ks .deps/debug.p12 --ks-key-alias androiddebugkey --ks-pass pass:android --key-pass pass:android --out dist/Lorevelin-test.apk dist/instrumentation/aligned.apk
"$BT/apksigner" verify --verbose dist/Lorevelin-test.apk
