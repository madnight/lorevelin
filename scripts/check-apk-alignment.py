#!/usr/bin/env python3
"""Check all shipped native ELF64 PT_LOAD segments for 16 KiB alignment."""
import struct,sys,zipfile
with zipfile.ZipFile(sys.argv[1]) as z:
    libs=[n for n in z.namelist() if n.startswith("lib/") and n.endswith(".so")]
    assert libs,"No native libraries"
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
