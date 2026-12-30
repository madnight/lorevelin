#!/usr/bin/env bash
# Rebuild the generated JS from the corresponding upstream source code.
# Requires Emscripten 4.0.19, Node, npm, git, curl, unzip, Python.
set -euo pipefail
cd "$(dirname "$0")"
: "${KITTENTTS_ESPEAK_CACHE:=$PWD/../.nano-cache/espeak-source}"
export KITTENTTS_ESPEAK_CACHE
work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT
npm ci --ignore-scripts --no-audit --no-fund --cache "$PWD/../.nano-cache/npm"
sdk_rev=720189f706e03cfcb78e19c37a89051c6243e01c
espeak_rev=4ad7176b97118af857d1140bd9a5910dd61796d6
curl -fsSL "https://codeload.github.com/KittenML/KittenTTS-react-native/zip/$sdk_rev" -o "$work/sdk.zip"
curl -fsSL "https://codeload.github.com/dewana-sl/kittentts-espeak-ng/zip/$espeak_rev" -o "$work/espeak.zip"
unzip -q "$work/sdk.zip" -d "$work"
unzip -q "$work/espeak.zip" -d "$work"
mv "$work/KittenTTS-react-native-$sdk_rev" "$work/sdk"
mv "$work/kittentts-espeak-ng-$espeak_rev" "$work/espeak"
ln -s "$PWD/node_modules" "$work/node_modules"
cp adapter.ts "$work/adapter.ts"
python3 - "$work/sdk/src/tiny/KittenTTS2Tiny.ts" <<'PY'
import sys
from pathlib import Path
p=Path(sys.argv[1]);s=p.read_text()
a="const base = options.platform ?? (await (await import('./platform')).defaultTinyPlatform(options));"
b="this.audio ??= import('../audio/AudioOutput').then(m => new m.AudioOutput(this.options.player));\n    return this.audio;"
assert a in s and b in s
p.write_text(s.replace(a,"const base = options.platform; if (!base) throw new Error('Local platform is required');").replace(b,"throw new Error('Lorevelin owns audio playback');"))
PY
node_modules/.bin/esbuild "$work/adapter.ts" --bundle --platform=browser --format=esm --target=es2020 --minify --legal-comments=inline --external:./espeak-runtime.mjs --external:./ort/ort.wasm.min.mjs --outfile=runtime/nano-runtime.mjs
(cd "$work/espeak" && node scripts/build-espeak-ng.js)
node_modules/.bin/esbuild "$work/espeak/src/index.ts" --bundle --platform=browser --format=esm --target=es2020 --minify --legal-comments=inline --outfile=runtime/espeak-runtime.mjs
