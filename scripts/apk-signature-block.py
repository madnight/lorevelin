#!/usr/bin/env python3
"""Transfer signed APK metadata, referring to the original compressed ZIP payloads.

The private key never leaves the signing computer. Android's apksigner can
rewrite ZIP alignment and metadata as well as insert signatures, so all bytes
outside the identical compressed payloads are transferred and independently
verified against the signed APK SHA-256 and certificate.
"""
import argparse
import base64
import hashlib
import io
import json
from pathlib import Path
import struct
import zipfile
import zlib


def digest(data):
    return hashlib.sha256(data).hexdigest()


def payload_offset(data, entry):
    """Find the compressed payload following a ZIP local file header."""
    offset = entry.header_offset
    if data[offset:offset+4] != b'PK\x03\x04':
        raise ValueError('Invalid ZIP local header')
    name, extra = struct.unpack_from('<HH', data, offset+26)
    return offset+30+name+extra


def entries(data):
    """Index ZIP entries, refusing duplicate names."""
    with zipfile.ZipFile(io.BytesIO(data)) as apk:
        info = apk.infolist()
    result = {entry.filename: entry for entry in info}
    if len(result) != len(info):
        raise ValueError('Duplicate ZIP entry')
    return result


def apply(unsigned, record):
    """Reconstruct the signed APK after verifying the unsigned input hash."""
    if digest(unsigned) != record['unsigned_sha256']:
        raise ValueError('Unexpected unsigned APK')
    metadata = zlib.decompress(base64.b64decode(record['metadata'], validate=True))
    pieces = []
    cursor = 0
    for meta_len, offset, length in record['copies']:
        if min(meta_len, offset, length) < 0 or offset+length > len(unsigned) or cursor+meta_len > len(metadata):
            raise ValueError('Invalid metadata or payload range')
        pieces.extend((metadata[cursor:cursor+meta_len], unsigned[offset:offset+length]))
        cursor += meta_len
    pieces.append(metadata[cursor:])
    signed = b''.join(pieces)
    if digest(signed) != record['signed_sha256']:
        raise ValueError('Signed APK checksum mismatch')
    return signed


def make(unsigned, signed):
    """Build a small, lossless reconstruction record from identical ZIP payloads."""
    old, new = entries(unsigned), entries(signed)
    if set(old) != set(new):
        raise ValueError('Signer changed the ZIP entries')
    metadata = bytearray()
    copies, cursor = [], 0
    for name, entry in sorted(new.items(), key=lambda item: item[1].header_offset):
        previous = old[name]
        start, source = payload_offset(signed, entry), payload_offset(unsigned, previous)
        size = entry.compress_size
        if start < cursor or previous.compress_size != size or signed[start:start+size] != unsigned[source:source+size]:
            raise ValueError(f'Signer changed compressed payload: {name}')
        metadata.extend(signed[cursor:start])
        copies.append([start-cursor, source, size])
        cursor = start+size
    metadata.extend(signed[cursor:])
    record = {'unsigned_sha256': digest(unsigned), 'signed_sha256': digest(signed),
              'metadata': base64.b64encode(zlib.compress(metadata, level=9)).decode('ascii'), 'copies': copies}
    if apply(unsigned, record) != signed:
        raise ValueError('Could not reconstruct the exact signed APK')
    return record


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    sub = parser.add_subparsers(dest='operation', required=True)
    create = sub.add_parser('make')
    create.add_argument('unsigned', type=Path)
    create.add_argument('signed', type=Path)
    create.add_argument('record', type=Path)
    reconstruct = sub.add_parser('apply')
    reconstruct.add_argument('unsigned', type=Path)
    reconstruct.add_argument('record', type=Path)
    reconstruct.add_argument('signed', type=Path)
    args = parser.parse_args()
    if args.operation == 'make':
        args.record.write_text(json.dumps(make(args.unsigned.read_bytes(), args.signed.read_bytes()), separators=(',', ':'))+'\n')
    else:
        args.signed.write_bytes(apply(args.unsigned.read_bytes(), json.loads(args.record.read_text())))
        with zipfile.ZipFile(args.signed) as apk:
            if apk.testzip() is not None:
                raise ValueError('APK ZIP CRC mismatch')


if __name__ == '__main__':
    main()
