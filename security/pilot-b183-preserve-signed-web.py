#!/usr/bin/env python3
"""Preserve the last owner-signed pilot content in the migration APK.
This is a build-time reviewed historical snapshot, not a runtime expiry override."""
import hashlib, importlib.util, json, re, subprocess
from pathlib import Path
ROOT=Path(__file__).resolve().parents[1]
PIN="bc79001121d9cbaa214ae404fc936bfce0c6fe14"
FEED="android-updates/owner-pilot/build-150"
def blob(p):return subprocess.check_output(["git","show",f"{PIN}:{p}"],cwd=ROOT)
def digest(b):return hashlib.sha256(b).hexdigest()
m=json.loads(blob(FEED+"/manifest.json"))
assert m["nativeBuild"]==150 and m["sequence"]==22 and m["channel"]=="owner-pilot"
spec=importlib.util.spec_from_file_location("verify",ROOT/"security/owner-pilot-presigned-verify-stage.py")
mod=importlib.util.module_from_spec(spec);spec.loader.exec_module(mod)
canonical="\n".join(f"{p}:{m['files'][p]}" for p in sorted(m["files"]))
assert digest(canonical.encode())==m["revision"]
mod.check_signature("\n".join([mod.DOMAIN,"150","22",str(m["expiresAt"]),m["revision"],canonical]).encode(),m["signature"])
dest=ROOT/"android-native/app/src/main/assets/www"
assert dest.is_dir()
for p,h in m["files"].items():
    assert p=="index.html" or re.fullmatch(r"(js|css)/[A-Za-z0-9_./-]+\.(js|css)",p)
    assert not any(x in p for x in ("..","//","/.", "%","\\"))
    data=blob(FEED+"/files/"+p);assert digest(data)==h,p
    f=dest/p;f.parent.mkdir(parents=True,exist_ok=True);f.write_bytes(data)
print("PASS: preserved all",len(m["files"]),"owner-signed pilot snapshot files")
