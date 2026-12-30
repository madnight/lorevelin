#!/usr/bin/env python3
"""Stage checksum-locked multilingual assets for an entirely offline APK."""
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path
import hashlib, json, shutil, subprocess, os
root=Path(__file__).resolve().parents[1]
src=root/'nano'; dest=root/'assets/nano'; dest.mkdir(parents=True,exist_ok=True)
def digest(p):
    h=hashlib.sha256()
    with p.open('rb') as f:
        for b in iter(lambda:f.read(1024*1024),b''):h.update(b)
    return h.hexdigest()
def valid(p,e):return p.is_file() and p.stat().st_size==e['bytes'] and digest(p)==e['sha256']
lock=json.loads((src/'assets-lock.json').read_text())
def stage(e):
    rel=Path(e['path']).relative_to('nano-assets')
    if '..' in rel.parts:raise ValueError(rel)
    p=dest/rel;p.parent.mkdir(parents=True,exist_ok=True)
    if not valid(p,e):
        tmp=p.with_suffix(p.suffix+'.tmp')
        subprocess.run(['curl','-fsSL','--retry','3','--max-time','180',e['url'],'-o',str(tmp)],check=True)
        if not valid(tmp,e):tmp.unlink(missing_ok=True);raise RuntimeError('Nano asset checksum mismatch: '+str(rel))
        tmp.replace(p)
    return str(rel)
with ThreadPoolExecutor(max_workers=5) as pool:list(pool.map(stage,lock))
index={}
for e in lock:
    p=str(Path(e['path']).relative_to('nano-assets'))
    key=p.replace('model/','kitten-tts-2-nano/',1) if p.startswith('model/') else p.replace('text/','kitten-tts-2-text-v2/',1)
    gzip=p.endswith('.gz')
    index[key[:-3] if gzip else key]={'path':p,'gzip':gzip}
(dest/'asset-index.json').write_text(json.dumps(index,indent=2)+'\n')
for f in (src/'runtime').iterdir():shutil.copyfile(f,dest/f.name)
for f in (src/'licenses').iterdir():shutil.copyfile(f,dest/f.name)
shutil.copyfile(src/'LICENSE-NOTICE.md',dest/'LICENSE-NOTICE.md')
ort=dest/'ort';ort.mkdir(exist_ok=True)
ortlock=json.loads((src/'ort-lock.json').read_text())
if any(not valid(ort/e['path'],e) for e in ortlock):
    subprocess.run(['npm','ci','--ignore-scripts','--no-audit','--no-fund','--cache',str(root/'.nano-cache/npm')],cwd=src,check=True)
    for e in ortlock:
        f=src/'node_modules/onnxruntime-web/dist'/e['path']
        if not valid(f,e):raise RuntimeError('ONNX Runtime asset checksum mismatch: '+e['path'])
        shutil.copyfile(f,ort/e['path'])
print('Nano offline assets staged:',sum(e['bytes'] for e in lock)+sum(e['bytes'] for e in ortlock),'bytes')
if os.environ.get("NANO_BROWSER_ONLY")=="1":raise SystemExit(0)
# Native Android ONNX Runtime provides optimized CPU inference; browser regression
# retains the local WASM engine. Keep only the two modern 64-bit Android ABIs.
native=json.loads((src/'native-ort-lock.json').read_text())
deps=root/'.deps';deps.mkdir(exist_ok=True)
aar=deps/'ort-android.aar'
if not aar.is_file() or digest(aar)!=native['sha256']:
    tmp=aar.with_suffix('.tmp')
    subprocess.run(['curl','-fsSL','--retry','3','--max-time','180',native['url'],'-o',str(tmp)],check=True)
    if digest(tmp)!=native['sha256']:tmp.unlink(missing_ok=True);raise RuntimeError('Native ORT checksum mismatch')
    tmp.replace(aar)
from zipfile import ZipFile
with ZipFile(aar) as z:
    (deps/'ort-android.jar').write_bytes(z.read('classes.jar'))
