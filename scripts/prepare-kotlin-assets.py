#!/usr/bin/env python3
"""Stage pinned offline Nano model, phoneme data, native source and OCR data."""
import concurrent.futures, gzip, hashlib, json, shutil, subprocess, zipfile
from pathlib import Path
root = Path(__file__).resolve().parents[1]
gen = root / "native-app/build/generated"
assets = gen / "offline-assets"
assets.mkdir(parents=True,exist_ok=True)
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
subprocess.run(["bash",str(root/"scripts/prepare-books.sh")],check=True)
ocr=assets/"tessdata";ocr.mkdir(exist_ok=True)
for lang in ("eng","deu"):
    with gzip.open(root/"assets/book-vendor/ocr/lang"/(lang+".traineddata.gz"),"rb") as src,(ocr/(lang+".traineddata")).open("wb") as out:
        shutil.copyfileobj(src,out)

notices=assets/"licenses"
notices.mkdir(exist_ok=True)
for src in (root/"nano/licenses").iterdir():
    if src.is_file():shutil.copyfile(src,notices/src.name)
shutil.copyfile(root/"nano/LICENSE-NOTICE.md",notices/"Nano-LICENSE-NOTICE.md")
shutil.copyfile(root/"LICENSE",notices/"Lorevelin-MIT.txt")
for src in (root/"assets/book-vendor/licenses").iterdir():
    if src.is_file():shutil.copyfile(src,notices/src.name)
