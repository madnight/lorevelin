#!/usr/bin/env bash
# Run the pinned stable Kotlin analyzer. Updating the baseline is an explicit manual operation.
set -euo pipefail
cd "$(dirname "$0")/.."
version=1.23.8
sha=3afe89a11120303c73c9bdda3d8fe558dd9070a6937d27819ddc04b275381245
tool="native-app/build/detekt-tool/detekt-cli-$version-all.jar"
reports="native-app/build/reports/detekt"
mkdir -p "$(dirname "$tool")" "$reports"
if [[ ! -f "$tool" ]]; then
    tmp="$tool.part"
    trap 'rm -f "$tmp"' EXIT
    curl -fsSL --retry 3 "https://repo.maven.apache.org/maven2/io/gitlab/arturbosch/detekt/detekt-cli/$version/detekt-cli-$version-all.jar" -o "$tmp"
    echo "$sha  $tmp" | sha256sum -c -
    mv "$tmp" "$tool"
fi
echo "$sha  $tool" | sha256sum -c -
args=(--input native-app/src/main/kotlin,native-app/src/test/kotlin,native-app/src/androidTest/kotlin
  --config config/detekt/detekt.yml --build-upon-default-config --base-path "$PWD")
case "${1:-}" in
  --create-baseline)
    java -jar "$tool" "${args[@]}" --baseline config/detekt/baseline.xml --create-baseline
    ;;
  --all)
    java -jar "$tool" "${args[@]}" --report "html:$reports/all.html" --report "xml:$reports/all.xml"
    ;;
  "")
    java -jar "$tool" "${args[@]}" --baseline config/detekt/baseline.xml \
      --report "html:$reports/detekt.html" --report "xml:$reports/detekt.xml" --report "sarif:$reports/detekt.sarif"
    ;;
  *) echo "Usage: $0 [--all|--create-baseline]" >&2; exit 64 ;;
esac
