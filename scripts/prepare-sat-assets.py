#!/usr/bin/env python3
"""Generate and verify the optional bundled SaT packed-4-bit-embedding model, offline at runtime."""
import hashlib
import shutil
import subprocess
import sys
import venv
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
CACHE = ROOT / '.nano-cache/kotlin/sat'
GEN = ROOT / 'native-app/build/generated'
ASSET = GEN / 'offline-assets/sat'
NOTICES = GEN / 'offline-assets/licenses'
SP_REV = '31646a467d2051eb904e0b45de3a73e91fe1c1e3'
MODEL_REV = '137da054051ad9f1eac42025f758db4ac9f22535'
TOKEN_REV = 'e73636d4f797dec63c3081bb6ed5c7b0bb3f2089'
SOURCE_SHA = '8573277b4dbea9c5fb1b4cfd8c21e5aa628069ac8258d1342ba664e1b64ada6d'
PACK_SHA = 'f24595a85bd56f56a3e3cdffa430c3aaaddaf5d37ffb1adbeec9559a2f8ff870'
TOKEN_SHA = 'cfc8146abe2a0488e9e2a0c56de7952f7c11ab059eca145a0a727afce0db2865'
SP_SHA = 'ae0a258a823b895d3c3879d2f44a14c91abe1e3e2a67273ad12b90afdce00211'


def digest(path):
    with path.open('rb') as stream:
        return hashlib.file_digest(stream, 'sha256').hexdigest()


def verified(path, sha):
    return path.is_file() and digest(path) == sha


def download(url, path, sha):
    if verified(path, sha):
        return
    temp = path.with_suffix(path.suffix + '.part')
    subprocess.run(['curl', '-fsSL', '--retry', '3', '--max-time', '600', url, '-o', str(temp)], check=True)
    if not verified(temp, sha):
        raise RuntimeError(f'SaT input checksum mismatch: {path.name}')
    temp.replace(path)


def prepare_model():
    target = CACHE / 'sat-qembed4.onnx'
    if not verified(target, PACK_SHA):
        source = CACHE / 'sat-original.onnx'
        download(f'https://huggingface.co/segment-any-text/sat-3l-sm/resolve/{MODEL_REV}/model_optimized.onnx',
                 source, SOURCE_SHA)
        env = CACHE / 'quant-venv'
        venv.EnvBuilder(with_pip=True).create(env)
        py = env / 'bin/python'
        subprocess.run([str(py), '-m', 'pip', 'install', '--disable-pip-version-check', '--no-deps',
                        'numpy==2.6.0', 'onnx==1.24.0', 'ml-dtypes==0.7.0', 'protobuf==7.37.1',
                        'typing-extensions==4.16.0'], check=True)
        temp = target.with_suffix('.part')
        subprocess.run([str(py), str(ROOT / 'scripts/quantize-sat-embedding.py'), str(source), str(temp)], check=True)
        if not verified(temp, PACK_SHA):
            raise RuntimeError('Generated SaT model did not match the benchmarked graph')
        temp.replace(target)
    shutil.copyfile(target, ASSET / 'sat-qembed4.onnx')


def prepare_tokenizer():
    model = CACHE / 'sentencepiece.bpe.model'
    download(f'https://huggingface.co/facebookAI/xlm-roberta-base/resolve/{TOKEN_REV}/sentencepiece.bpe.model',
             model, TOKEN_SHA)
    shutil.copyfile(model, ASSET / 'sentencepiece.bpe.model')
    archive = CACHE / 'sentencepiece-source.zip'
    download(f'https://codeload.github.com/google/sentencepiece/zip/{SP_REV}', archive, SP_SHA)
    source = GEN / 'sentencepiece-source'
    if not source.exists():
        with zipfile.ZipFile(archive) as package:
            package.extractall(GEN)
        (GEN / f'sentencepiece-{SP_REV}').rename(source)
    shutil.copyfile(source / 'LICENSE', NOTICES / 'sentencepiece-Apache-2.0.txt')
    for license_path in (source / 'third_party').glob('*/LICENSE'):
        shutil.copyfile(license_path, NOTICES / f'sentencepiece-{license_path.parent.name}-LICENSE.txt')
    shutil.copyfile(ROOT / 'docs/sat-NOTICE.md', NOTICES / 'SaT-NOTICE.md')


def main():
    for path in (CACHE, ASSET, NOTICES):
        path.mkdir(parents=True, exist_ok=True)
    prepare_model()
    prepare_tokenizer()


if __name__ == '__main__':
    main()
