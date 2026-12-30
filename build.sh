#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"
SDK="${ANDROID_SDK_ROOT:-${ANDROID_HOME:-}}"
: "${SDK:?Set ANDROID_SDK_ROOT to your Android SDK directory}"
BT="${ANDROID_BUILD_TOOLS:-$SDK/build-tools/35.0.0}"
PLAT="$SDK/platforms/android-35/android.jar"
python3 nano/prepare.py
bash scripts/prepare-books.sh
mkdir -p .deps dist/classes dist/dex dist/res
ECJ="${ECJ_JAR:-$PWD/.deps/ecj-3.40.0.jar}"
JSOUP="${JSOUP_JAR:-$PWD/.deps/jsoup-1.18.3.jar}"
fetch() { if [[ ! -s "$2" ]]; then curl --fail --location --retry 2 "$1" -o "$2.tmp"; mv "$2.tmp" "$2"; fi; }
fetch https://repo.maven.apache.org/maven2/org/eclipse/jdt/ecj/3.40.0/ecj-3.40.0.jar "$ECJ"
fetch https://repo.maven.apache.org/maven2/org/jsoup/jsoup/1.18.3/jsoup-1.18.3.jar "$JSOUP"
rm -rf dist/classes/* dist/dex/* dist/res/*
mapfile -t sources < <(find src -name '*.java' -type f)
java -jar "$ECJ" -source 1.8 -target 1.8 -proc:none -bootclasspath "$PLAT" -cp "$JSOUP:$PWD/.deps/ort-android.jar:$BT/core-lambda-stubs.jar" -d dist/classes "${sources[@]}"
"$BT/aapt2" compile --dir res -o dist/res
"$BT/aapt2" link -I "$PLAT" --manifest AndroidManifest.xml -A assets -o dist/resources.apk dist/res/*.flat
mapfile -t classes < <(find dist/classes -name '*.class' -type f)
"$BT/d8" --min-api 26 --lib "$PLAT" --output dist/dex "${classes[@]}" "$JSOUP" "$PWD/.deps/ort-android.jar"
python3 - <<'PY'
import zipfile
with zipfile.ZipFile('dist/resources.apk') as z, zipfile.ZipFile('dist/unsigned.apk','w') as out:
    for info in z.infolist(): out.writestr(info,z.read(info))
    for dex in sorted(__import__('pathlib').Path('dist/dex').glob('classes*.dex')):
        out.write(dex,dex.name,compress_type=zipfile.ZIP_DEFLATED)
    with zipfile.ZipFile('.deps/ort-android.aar') as ort:
        for n in ort.namelist():
            if n.startswith(('jni/arm64-v8a/','jni/x86_64/')) and n.endswith('.so'):
                # APK native libs must live under lib/<ABI>; compressed and extracted by Android.
                out.writestr('lib/'+n[4:],ort.read(n),compress_type=zipfile.ZIP_DEFLATED)
PY
"$BT/zipalign" -f -p 4 dist/unsigned.apk dist/aligned.apk
if [[ -n "${LOREVELIN_KEYSTORE:-}" ]]; then
  : "${LOREVELIN_KEYSTORE_PASSWORD:?Set LOREVELIN_KEYSTORE_PASSWORD}"
  export LOREVELIN_KEY_PASSWORD="${LOREVELIN_KEY_PASSWORD:-$LOREVELIN_KEYSTORE_PASSWORD}"
  export LOREVELIN_KEYSTORE_PASSWORD
  "$BT/apksigner" sign --ks "$LOREVELIN_KEYSTORE" --ks-key-alias "${LOREVELIN_KEY_ALIAS:-reader}" --ks-pass env:LOREVELIN_KEYSTORE_PASSWORD --key-pass env:LOREVELIN_KEY_PASSWORD --out dist/Lorevelin.apk dist/aligned.apk
else
  # Local development key. Never commit keystores; keep the same key for upgrades.
  if [[ ! -f .deps/debug.p12 ]]; then
    keytool -genkeypair -keystore .deps/debug.p12 -storetype PKCS12 -storepass android -keypass android -alias androiddebugkey -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=Android Debug"
  fi
  "$BT/apksigner" sign --ks .deps/debug.p12 --ks-key-alias androiddebugkey --ks-pass pass:android --key-pass pass:android --out dist/Lorevelin.apk dist/aligned.apk
fi
"$BT/apksigner" verify --verbose dist/Lorevelin.apk
sha256sum dist/Lorevelin.apk
