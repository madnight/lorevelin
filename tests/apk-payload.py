#!/usr/bin/env python3
"""Hash the unpacked APK payload excluding only signature container metadata."""
import hashlib,json,re,sys
from zipfile import ZipFile
def manifest(path):
    with ZipFile(path) as z:
        names=z.namelist()
        if len(set(names))!=len(names):raise ValueError("Duplicate APK entries")
        return {n:hashlib.sha256(z.read(n)).hexdigest() for n in names
                if not re.fullmatch(r'META-INF/(MANIFEST\.MF|[^/]+\.(SF|RSA|DSA|EC))',n,re.IGNORECASE)}
payload=json.dumps(manifest(sys.argv[1]),sort_keys=True,separators=(',',':')).encode()
print(hashlib.sha256(payload).hexdigest())
