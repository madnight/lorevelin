#!/usr/bin/env bash
set -euo pipefail
MODELS=${1:?usage: fetch-models.sh /path/to/temporary/model-directory}
mkdir -p "$MODELS"/{nnsplit,decima/tokenizer,sat,xlmr,intent_data}
fetch() {
  local url=$1 path=$2 digest=$3
  if [[ ! -f "$path" ]]; then curl -fLsS --retry 2 "$url" -o "$path.part"; mv "$path.part" "$path"; fi
  echo "$digest  $path" | sha256sum --check -
}
NNS=https://raw.githubusercontent.com/dell-research-harvard/nnsplit/12d648ff9d48224c42b9e62400b934f042f77160/models
D=https://huggingface.co/amyrmahdy/decima-small/resolve/480c4ea9e54f2946b947fb3ceb3c7cc7ece77522/onnx/int8
S=https://huggingface.co/segment-any-text/sat-3l-sm/resolve/137da054051ad9f1eac42025f758db4ac9f22535
T=https://huggingface.co/facebookAI/xlm-roberta-base/resolve/e73636d4f797dec63c3081bb6ed5c7b0bb3f2089
fetch "$NNS/de/model.onnx" "$MODELS/nnsplit/de.onnx" 7343badf2b14e295af702c766aba9c35e20254773ab0246ddcec71a63c8f2cfc
fetch "$NNS/en/model.onnx" "$MODELS/nnsplit/en.onnx" af3b2f98a5964501e270d6ef34caec17da6b112fe24a20d0d09b155de822d73e
fetch "$D/encoder.onnx" "$MODELS/decima/encoder.onnx" 12fb5ae2b875893adf43e91ed1901c492360cf58107ea14f5e5080519db8e09f
fetch "$D/scorer.onnx" "$MODELS/decima/scorer.onnx" b37f6a8540647a2b62a1f72ebbf358683162c8483a4839e7b0a10d45238961d1
fetch "$D/decima.json" "$MODELS/decima/decima.json" 7cf3a87b7c9bebeff3834831b23ed2ff33f1834dc67d59602b61fbfe748ee25d
fetch "$D/tokenizer/tokenizer.json" "$MODELS/decima/tokenizer/tokenizer.json" 255f5e32cb320b4dc2b31e0f203832fecafe87ca4cc87c3c41eb8ccae73f441a
fetch "$D/tokenizer/tokenizer_config.json" "$MODELS/decima/tokenizer/tokenizer_config.json" b1aa8a3f4cecb46b952811c1c55c983348b88abc9c854743fa2fa47264a3a4ad
fetch "$S/model_optimized.onnx" "$MODELS/sat/model_optimized.onnx" 8573277b4dbea9c5fb1b4cfd8c21e5aa628069ac8258d1342ba664e1b64ada6d
fetch "$S/config.json" "$MODELS/sat/config.json" d61498bc239f773126ee794446cdcad88822967e0b02ae7bd070f725c98be791
fetch "$T/tokenizer.json" "$MODELS/xlmr/tokenizer.json" a898ea75433890f6610f4e470b8ebeb0c21dce5c8dd61f892eb09eb5919d2e2c
fetch https://raw.githubusercontent.com/UniversalDependencies/UD_German-GSD/f223fbc336bcbf445ccc3a9c05d5833023cb6148/de_gsd-ud-train.conllu "$MODELS/intent_data/de.conllu" 6cb1b600029292fb7bf60531a1d6d7824544791d732c0f7abae8102a2ac337bf
fetch https://raw.githubusercontent.com/UniversalDependencies/UD_English-EWT/491be069d36e378f67c29f183699eea88308ea42/en_ewt-ud-train.conllu "$MODELS/intent_data/en.conllu" fa6b2c9fc048273ee52f9609bcdc5880df366b6b72847e01a353259ea78c2a37
