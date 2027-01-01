#!/usr/bin/env bash
# Materialize the exact signed APK and source archives from a successful original CI run.
set -euo pipefail
tag="${1:?release tag required}"
destination="${2:?destination required}"
[[ "$tag" =~ ^v[0-9]+\.[0-9]+\.[0-9]+$ ]]
record="releases/$tag-signature.json"
source_sha=$(jq -er '.source' "$record")
run=$(jq -er '.ci_run' "$record")
expected_cert=$(jq -er '.certificate_sha256' "$record")
version_code=$(jq -er '.version_code' "$record")
[[ "$source_sha" =~ ^[0-9a-f]{40}$ && "$run" =~ ^[0-9]+$ && "$version_code" =~ ^[0-9]+$ ]]
[[ "$expected_cert" == b6f9728119c2b95711fe9d63ee8cdeeb21e7cdcdab93120a78995720cbe4970c ]]
gh run view "$run" --json headSha,conclusion --jq '[.headSha,.conclusion] | @tsv' | grep -Fx "$(printf '%s\tsuccess' "$source_sha")"
mkdir -p "$destination"
temporary=$(mktemp -d)
trap 'rm -rf "$temporary"' EXIT
gh run download "$run" --name "lorevelin-production-$source_sha" --dir "$temporary"
(cd "$temporary" && sha256sum -c SHA256SUMS)
apk="$destination/Lorevelin-${tag#v}.apk"
python3 scripts/apk-signature-block.py apply "$temporary/Lorevelin-unsigned.apk" "$record" "$apk"
BT="$ANDROID_SDK_ROOT/build-tools/35.0.0"
"$BT/apksigner" verify --verbose --print-certs "$apk" | tee "$destination/signature.txt"
grep -Fx "Signer #1 certificate SHA-256 digest: $expected_cert" "$destination/signature.txt"
"$BT/aapt" dump badging "$apk" > "$temporary/badging.txt"
grep -F "package: name='org.beuke.localreader' versionCode='$version_code' versionName='${tag#v}'" "$temporary/badging.txt"
if grep -q '^application-debuggable' "$temporary/badging.txt"; then
  echo 'Production APK must not be debuggable' >&2
  exit 1
fi
grep -Fx "native-code: 'arm64-v8a' 'x86_64'" "$temporary/badging.txt"
"$BT/zipalign" -c -P 16 4 "$apk"
python3 scripts/check-apk-alignment.py "$apk"
cp "$temporary/"*.tar.gz "$destination/"
(cd "$destination" && sha256sum *.apk *.tar.gz signature.txt > SHA256SUMS)
