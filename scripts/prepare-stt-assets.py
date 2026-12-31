#!/usr/bin/env python3
"""Prepare checksum-pinned local STT assets and exactly one official ONNX Runtime."""
import hashlib
import json
import shutil
import subprocess
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
GENERATED = ROOT / "native-app/build/generated"
CACHE = ROOT / ".nano-cache/kotlin/stt"
CACHE.mkdir(parents=True, exist_ok=True)
MODEL_DIR = GENERATED / "offline-assets/stt"
LIB_DIR = GENERATED / "stt-libs"
NATIVE_DIR = GENERATED / "stt-native-libs"
for path in (MODEL_DIR, LIB_DIR, NATIVE_DIR):
    path.mkdir(parents=True, exist_ok=True)


def digest(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def pinned(name, url, sha, size):
    """Reuse a verified cache entry; an incomplete or mismatched download cannot be staged."""
    path = CACHE / name
    if path.is_file() and path.stat().st_size == size and digest(path) == sha:
        return path
    temporary = path.with_suffix(path.suffix + ".part")
    try:
        subprocess.run(["curl", "-fsSL", "--retry", "3", "--max-time", "300", url, "-o", str(temporary)], check=True)
        if temporary.stat().st_size != size or digest(temporary) != sha:
            raise RuntimeError(f"STT asset verification failed: {name}")
        temporary.replace(path)
        return path
    finally:
        temporary.unlink(missing_ok=True)


SHERPA = pinned("sherpa-onnx-1.13.4.aar",
    "https://github.com/k2-fsa/sherpa-onnx/releases/download/v1.13.4/sherpa-onnx-1.13.4.aar",
    "03f9c4df965f21c71269365a7951a7f23b5696fddd093fa318c80d65550ab780", 48847529)
ORT = pinned("onnxruntime-android-1.27.0.aar",
    "https://repo.maven.apache.org/maven2/com/microsoft/onnxruntime/onnxruntime-android/1.27.0/onnxruntime-android-1.27.0.aar",
    "077dec5e2d821234c7dc0aba584bec8f999854b546c754cab93a90741c56fbeb", 44532227)
shutil.copyfile(ORT, LIB_DIR / ORT.name)
# Both JNI bridges require the exact ELF symbol version VERS_1.27.0.
# Keep this pair synchronized; a newer runtime does not retain that versioned symbol.
# Intentionally omit its bundled libonnxruntime.so and unused C/C++ API libraries.
with zipfile.ZipFile(SHERPA) as archive:
    with archive.open("classes.jar") as src, (LIB_DIR / "sherpa-onnx-1.13.4.jar").open("wb") as dst:
        shutil.copyfileobj(src, dst)
    for abi in ("arm64-v8a", "x86_64"):
        out = NATIVE_DIR / abi / "libsherpa-onnx-jni.so"
        out.parent.mkdir(parents=True, exist_ok=True)
        with archive.open(f"jni/{abi}/{out.name}") as src, out.open("wb") as dst:
            shutil.copyfileobj(src, dst)

base = "https://huggingface.co/csukuangfj/sherpa-onnx-whisper-tiny/resolve/65176e2deb88badc814a94058666cadccc29b61c/"
models = {
    "tiny-encoder.int8.onnx": ("d24fb083ae3b1041fc24e97971d60e280c9342201fbb67b0ab428a8b4a51a434", 12937772),
    "tiny-decoder.int8.onnx": ("d2fece8dd42771f1df975c6c0445770d0c292bf7547c2cae04a6c0cc57540925", 89855401),
    "tiny-tokens.txt": ("b34b360dbb493e781e479794586d661700670d65564001f23024971d1f2fa126", 816730),
}
for name, (sha, size) in models.items():
    shutil.copyfile(pinned(name, base + name, sha, size), MODEL_DIR / name)
vad = pinned("silero_vad.onnx", "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/silero_vad.onnx",
    "9e2449e1087496d8d4caba907f23e0bd3f78d91fa552479bb9c23ac09cbb1fd6", 643854)
shutil.copyfile(vad, MODEL_DIR / vad.name)
models[vad.name] = ("9e2449e1087496d8d4caba907f23e0bd3f78d91fa552479bb9c23ac09cbb1fd6", 643854)
(MODEL_DIR / "manifest.json").write_text(json.dumps({
    name: {"sha256": sha, "size": size} for name, (sha, size) in models.items()
}), encoding="utf-8")
notices = GENERATED / "offline-assets/licenses"
notices.mkdir(parents=True, exist_ok=True)
for name in ("sherpa-onnx-LICENSE", "whisper-LICENSE", "silero-vad-LICENSE", "STT-NOTICE.md"):
    shutil.copyfile(ROOT / "docs/third-party" / name, notices / name)
