#!/usr/bin/env python3
"""Build a verified unsigned APK from a trusted no-model integration APK.
Production CLI accepts only pinned Qwen weights; tests inject a tiny fixture via function.
Run zipalign and apksigner afterward using the existing private signing key.
"""
import argparse, hashlib, pathlib, re, shutil, zipfile

ASSET="assets/models/Qwen3-4B-Instruct-2507-Q3_K_S.gguf"
BYTES=1886997600
SHA="0ce20058cc0ed6b6c9213bb383589327e458c12ffce0842fc96867042d669c75"
REQUIRED={"AndroidManifest.xml","classes.dex","lib/arm64-v8a/libgeniex.so",
           "lib/arm64-v8a/libllama.so","lib/arm64-v8a/libggml-cpu.so",
           "lib/arm64-v8a/libneuroprobe.so","assets/licenses/Qwen3-4B-Instruct-2507-APACHE-2.0",
           "assets/licenses/Qwen3-4B-Instruct-2507-NOTICE"}
SIG=re.compile(r"^META-INF/(MANIFEST\.MF|[^/]+\.(SF|RSA|DSA|EC)|SIG-[^/]+)$",re.I)
LIMIT=2**31
def checksum(f):
    h=hashlib.sha256()
    for b in iter(lambda:f.read(1024*1024),b""):h.update(b)
    return h.hexdigest()
def file_sha(p):
    with open(p,"rb") as f:return checksum(f)
def inject(base,model,out,base_sha,spec=(ASSET,BYTES,SHA),required=REQUIRED):
    asset,size,digest=spec
    base,model,out=map(pathlib.Path,(base,model,out))
    if out.exists():raise ValueError("refusing overwrite")
    if file_sha(base)!=base_sha:raise ValueError("base APK SHA mismatch")
    if model.stat().st_size!=size or file_sha(model)!=digest:raise ValueError("model SHA/size mismatch")
    if base.stat().st_size+size>=LIMIT:raise ValueError("APK exceeds conservative 2GiB limit")
    try:
        with zipfile.ZipFile(base) as src:
            names=src.namelist()
            if len(names)!=len(set(names)) or not required.issubset(names):raise ValueError("duplicate or missing runtime assets")
            if any(n.lower().endswith(".gguf") for n in names):raise ValueError("base already contains weights")
            with zipfile.ZipFile(out,"x",allowZip64=False) as dst:
                for info in src.infolist():
                    if SIG.fullmatch(info.filename):continue
                    entry=zipfile.ZipInfo(info.filename, info.date_time)
                    entry.compress_type=info.compress_type
                    entry.external_attr=info.external_attr
                    entry.create_system=info.create_system
                    with src.open(info) as inp,dst.open(entry,"w") as output:shutil.copyfileobj(inp,output,1024*1024)
                dst.write(model,asset,compress_type=zipfile.ZIP_STORED)
            with zipfile.ZipFile(out) as dst:
                expected={n for n in names if not SIG.fullmatch(n)}|{asset}
                if len(dst.namelist())!=len(expected) or set(dst.namelist())!=expected:raise ValueError("entries changed")
                for name in expected-{asset}:
                    with src.open(name) as a,dst.open(name) as b:
                        if checksum(a)!=checksum(b):raise ValueError("runtime content changed: "+name)
                item=dst.getinfo(asset)
                with dst.open(item) as f:
                    if item.compress_type!=zipfile.ZIP_STORED or item.file_size!=size or checksum(f)!=digest:
                        raise ValueError("packaged model verification failed")
        if out.stat().st_size>=LIMIT:raise ValueError("APK size limit exceeded")
    except BaseException:
        out.unlink(missing_ok=True)
        raise
if __name__=="__main__":
    p=argparse.ArgumentParser(description=__doc__)
    p.add_argument("base");p.add_argument("model");p.add_argument("output");p.add_argument("--base-sha",required=True)
    a=p.parse_args()
    inject(a.base,a.model,a.output,a.base_sha)
    print("Verified unsigned APK; run zipalign and stable-key apksigner before distribution")
