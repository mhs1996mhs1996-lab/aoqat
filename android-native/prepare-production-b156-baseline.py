#!/usr/bin/env python3
import base64, hashlib, json, re, subprocess, sys, tempfile
from pathlib import Path
root=Path(__file__).resolve().parent
src=root/'production-b155-ota2-baseline'
m=json.loads((src/'manifest.json').read_text())
assert m['nativeBuild']==155 and m['sequence']==2 and 'channel' not in m
assert set(m['files'])=={'index.html','css/adhan-modal.css'}
sha=lambda b:hashlib.sha256(b).hexdigest()
canonical='\n'.join(f'{k}:{v}' for k,v in sorted(m['files'].items()))
assert sha(canonical.encode())==m['revision']
payload='\n'.join(['AOQAT-WEB-UPDATE-SIGNATURE-V1',str(m['nativeBuild']),str(m['sequence']),str(m['expiresAt']),m['revision'],canonical]).encode()
source=(root/'app/src/main/java/com/aoqat/calendar/WebUpdates.kt').read_text()
der=base64.b64decode(re.search(r'const val SIGNING_PUBLIC_KEY_B64\s*=\s*"([^"]+)"',source).group(1),validate=True)
assert sha(der)=='8f6f63bd3074209fa3b375adc455ecc5eeed96abca9e4a52144b49ddd8d7737d'
with tempfile.TemporaryDirectory() as tmp:
    tmp=Path(tmp)
    (tmp/'key.pem').write_bytes(subprocess.check_output(['openssl','pkey','-pubin','-inform','DER','-outform','PEM'],input=der))
    (tmp/'sig').write_bytes(base64.b64decode(m['signature'],validate=True))
    subprocess.run(['openssl','dgst','-sha256','-verify',str(tmp/'key.pem'),'-signature',str(tmp/'sig')],input=payload,check=True)
target=Path(sys.argv[1])
for name,digest in m['files'].items():
    data=(src/'files'/name).read_bytes()
    assert sha(data)==digest,name
    (target/name).write_bytes(data)
print('PASS: exact signed production OTA2 assets preserved')
