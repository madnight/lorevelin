#!/usr/bin/env python3
"""Check all shipped native ELF64 PT_LOAD segments for 16 KiB alignment."""
import struct,sys,zipfile,hashlib,json,subprocess,tempfile
import re
from pathlib import Path
def ort_symbol_version(library, defined):
    """Read the exact ELF symbol version (not just its unversioned API name)."""
    with tempfile.NamedTemporaryFile(suffix=".so") as tmp:
        tmp.write(library)
        tmp.flush()
        symbols = subprocess.check_output(["readelf", "--wide", "--dyn-syms", tmp.name], text=True)
    pattern = r"OrtGetApiBase@@(VERS_[\d.]+)" if defined else r"OrtGetApiBase@(VERS_[\d.]+)"
    versions = re.findall(pattern, symbols)
    assert len(versions) == 1, ("Missing or ambiguous ONNX Runtime API symbol", versions)
    return versions[0]

with zipfile.ZipFile(sys.argv[1]) as z:
    # Only the eight locked Nano language graphs and packs may be shipped.
    model_lock = json.loads((Path(__file__).parent.parent / 'nano/assets-lock.json').read_text())
    model_entries = [item for item in model_lock if item['path'].startswith('nano-assets/model/')
                     and Path(item['path']).parent == Path('nano-assets/model')
                     and Path(item['path']).suffix in ('.onnx', '.npz', '.json')]
    expected_models = {'assets/nano/' + item['path'].removeprefix('nano-assets/') for item in model_entries}
    shipped_models = {name for name in z.namelist() if name.startswith('assets/nano/model/')
                      and not name.endswith('/')}
    assert shipped_models == expected_models, ('Unexpected or missing model assets', shipped_models ^ expected_models)
    libs=[n for n in z.namelist() if n.startswith("lib/") and n.endswith(".so")]
    assert libs,"No native libraries"
    for abi in ('arm64-v8a', 'x86_64'):
        prefix = f"lib/{abi}/"
        expected = [prefix + 'libonnxruntime.so', prefix + 'libonnxruntime4j_jni.so', prefix + 'libsherpa-onnx-jni.so']
        for name in expected:
            assert libs.count(name) == 1, ("Missing or duplicate shared speech library", name)
        supplied = ort_symbol_version(z.read(expected[0]), defined=True)
        for consumer in expected[1:]:
            required = ort_symbol_version(z.read(consumer), defined=False)
            assert supplied == required, ("Incompatible versioned ONNX Runtime API", consumer, required, supplied)
    native_lock = json.loads(Path(__file__).with_name('stt-native-lock.json').read_text())
    for path, digest in native_lock.items():
        assert hashlib.sha256(z.read('lib/' + path)).hexdigest() == digest, ("Unexpected native speech library bytes", path)
    # The APK must not accidentally include a second vendored/static ORT implementation.
    assert len([n for n in libs if n.endswith('/libonnxruntime.so')]) == 2, "Unexpected duplicate ONNX Runtime"

    for name in libs:
        d=z.read(name)
        assert d[:6]==b"\x7fELF\x02\x01",name
        offset=struct.unpack_from("<Q",d,32)[0]
        size,count=struct.unpack_from("<HH",d,54)
        aligns=[struct.unpack_from("<IIQQQQQQ",d,offset+i*size)[-1] for i in range(count) if struct.unpack_from("<I",d,offset+i*size)[0]==1]
        assert aligns and min(aligns)>=16384,(name,aligns)
        assert z.getinfo(name).compress_type!=zipfile.ZIP_STORED,("Library must remain compressed or check ZIP offset separately",name)
        print(name,min(aligns))
    assert not any(n.endswith((".html",".mjs",".wasm")) and n.startswith("assets/") for n in z.namelist()),"Unexpected web runtime in native APK"
