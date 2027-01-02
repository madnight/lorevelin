#!/usr/bin/env python3
"""Stage pinned offline Nano model, phoneme data, native source and OCR data."""
import base64, concurrent.futures, gzip, hashlib, json, shutil, subprocess, tarfile, zipfile
from pathlib import Path
root = Path(__file__).resolve().parents[1]
gen = root / "native-app/build/generated"
assets = gen / "offline-assets"
assets.mkdir(parents=True,exist_ok=True)
# An incremental build following 0.0.16 must not package stale generated Mini data.
retired = assets / "nano/model/mini"
if retired.is_dir(): shutil.rmtree(retired)
cache = root / ".nano-cache/kotlin"
cache.mkdir(parents=True,exist_ok=True)
def digest(p):
    with p.open("rb") as f: return hashlib.file_digest(f,"sha256").hexdigest()
def download(url,p,expected=None,size=None):
    if p.is_file() and (expected is None or digest(p)==expected) and (size is None or p.stat().st_size==size): return
    p.parent.mkdir(parents=True,exist_ok=True)
    tmp=p.with_name(p.name+".part")
    subprocess.run(["curl","-fsSL","--retry","3","--max-time","240",url,"-o",str(tmp)],check=True)
    if expected and digest(tmp)!=expected: raise RuntimeError(f"Hash mismatch: {p.name}")
    if size and tmp.stat().st_size!=size: raise RuntimeError(f"Size mismatch: {p.name}")
    tmp.replace(p)
def stage(item):
    rel=Path(item["path"]).relative_to("nano-assets")
    if rel.parts[0]=="model" and (rel.name.endswith((".onnx",".npz")) and "g2p" not in rel.parts or rel.name in ("config.json","vocab.json") and len(rel.parts)==2):
        target=assets/"nano"/rel
    elif "espeak-ng-data" in rel.parts:
        target=assets/"espeak-ng-data"/Path(*rel.parts[2:])
    else: return
    p=cache/rel;download(item["url"],p,item["sha256"],item["bytes"])
    target.parent.mkdir(parents=True,exist_ok=True)
    if target.suffix==".gz":
        with gzip.open(p,"rb") as src,target.with_suffix("").open("wb") as out: shutil.copyfileobj(src,out)
    else: shutil.copyfile(p,target)
with concurrent.futures.ThreadPoolExecutor(max_workers=5) as pool:
    list(pool.map(stage,json.loads((root/"nano/assets-lock.json").read_text())))
revision="4870adfa25b1a32b4361592f1be8a40337c58d6c"
archive=cache/"espeak-source.zip"
download("https://codeload.github.com/espeak-ng/espeak-ng/zip/"+revision,archive,"096f0915470c3bba4f9e3ba274485e453f26dedccb5c28a33f871a84f5e064a9")
target=gen/"espeak-source"
if not target.exists():
    with zipfile.ZipFile(archive) as z: z.extractall(gen)
    (gen/("espeak-ng-"+revision)).rename(target)
for name in ("en","en-US"):
    p=assets/"espeak-ng-data/lang/gmw"/name
    p.parent.mkdir(parents=True,exist_ok=True)
    shutil.copyfile(target/"espeak-ng-data/lang/gmw"/name,p)
ocr=assets/"tessdata";ocr.mkdir(exist_ok=True)
notices=assets/"licenses";notices.mkdir(exist_ok=True)
ocr_pins={
    "eng":("mbTumm6KQPUHyzTPQaF3ObXYnx0SqqfV2nabqFVQBwD6Kl7PhGSLSzOlfFTWy0P3BjghaSKA2W9GB19Jk+ZcTg==","45b4cb346724ac1774f1c36f42f182b887bcdb28ebe63e6fff90ac41f3fcff91"),
    "deu":("3ter1p2gFAiCd5CMC+PodZ9YY2UDomkKj+ytlKeeZqOUmhLx1SDnYPf5zog0g5MBbxYveW+8omI3PUflqHfZ4Q==","306c4280d0cbed46fbff727486bd43b92730181bae80f56941a091f363bdf28b"),
}
for lang,(integrity,pinned_gz) in ocr_pins.items():
    archive=cache/(lang+"-1.0.0.tgz")
    download(f"https://registry.npmjs.org/@tesseract.js-data/{lang}/-/{lang}-1.0.0.tgz",archive)
    with archive.open("rb") as f:
        if hashlib.file_digest(f,"sha512").digest()!=base64.b64decode(integrity):
            raise RuntimeError("OCR archive integrity mismatch")
    with tarfile.open(archive,"r:gz") as package:
        member=package.extractfile(f"package/4.0.0_best_int/{lang}.traineddata.gz")
        data=member.read()
        if hashlib.sha256(data).hexdigest()!=pinned_gz:raise RuntimeError("OCR data integrity mismatch")
        (ocr/(lang+".traineddata")).write_bytes(gzip.decompress(data))
        readme=package.extractfile("package/README.md")
        if readme:(notices/f"tesseract-{lang}-data.md").write_bytes(readme.read())
for src in (root/"nano/licenses").iterdir():
    if src.is_file():shutil.copyfile(src,notices/src.name)
shutil.copyfile(root/"nano/LICENSE-NOTICE.md",notices/"Nano-LICENSE-NOTICE.md")
shutil.copyfile(root/"LICENSE",notices/"Lorevelin-MIT.txt")

# Stage the single pinned ONNX runtime, Sherpa bridge, and offline speech-recognition assets.
subprocess.run(["python3", str(root/"scripts/prepare-stt-assets.py")], check=True)

# Generate the optional, checksum-pinned sentence boundary model and matching tokenizer.
subprocess.run(["python3", str(root/"scripts/prepare-sat-assets.py")], check=True)
