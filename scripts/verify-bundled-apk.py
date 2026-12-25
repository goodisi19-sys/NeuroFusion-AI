import hashlib,sys,zipfile,os
apk=sys.argv[1]
assert os.path.getsize(apk) < 2**31, "APK must remain below 2 GiB conservative signing/install limit"
with zipfile.ZipFile(apk) as z:
    names=[n for n in z.namelist() if n.startswith("assets/models/") and n.endswith(".gguf")]
    assert names == ["assets/models/Qwen3-4B-Instruct-2507-Q3_K_S.gguf"], names
    item=z.getinfo(names[0])
    assert item.file_size==1886997600 and item.compress_type==zipfile.ZIP_STORED
    h=hashlib.sha256()
    with z.open(item) as f:
        for chunk in iter(lambda: f.read(1024*1024),b""): h.update(chunk)
    assert h.hexdigest()=="0ce20058cc0ed6b6c9213bb383589327e458c12ffce0842fc96867042d669c75"
print("Pinned GGUF verified in APK; device execution still unverified.")
