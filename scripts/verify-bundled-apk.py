import hashlib,sys,zipfile,os
apk=sys.argv[1]
assert os.path.getsize(apk) < 2**31, "APK must remain below 2 GiB conservative signing/install limit"
with zipfile.ZipFile(apk) as z:
    names=[n for n in z.namelist() if n.startswith("assets/models/") and n.endswith(".gguf")]
    assert names == ["assets/models/Qwen3.5-2B-Q4_0.gguf"], names
    item=z.getinfo(names[0])
    assert item.file_size==1214873856 and item.compress_type==zipfile.ZIP_STORED
    h=hashlib.sha256()
    with z.open(item) as f:
        for chunk in iter(lambda: f.read(1024*1024),b""): h.update(chunk)
    assert h.hexdigest()=="cd70221bebaee0503e0f6717e174250cd7825aa88438b3aabec9ad55731d9bb1"
print("Pinned GGUF verified in APK; device execution still unverified.")
