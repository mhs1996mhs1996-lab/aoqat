#!/usr/bin/env python3
"""Build a signed, exact-base binary patch between already signed APKs.
Owner runs locally. No private key, APK, or patch is uploaded automatically."""
import argparse, base64, hashlib, json, os, re, struct, subprocess, tempfile, time, zipfile
from pathlib import Path
MAX_APK=512*1024*1024
MAX_PATCH=48*1024*1024
FIELDS="package baseBuild targetBuild baseSize targetSize baseSha256 targetSha256 patchSize patchSha256 expiresAt".split()
PIN="8f6f63bd3074209fa3b375adc455ecc5eeed96abca9e4a52144b49ddd8d7737d"
PKG="com.aoqat.calendar"
def sha(data): return hashlib.sha256(data).hexdigest()
def regions(path,data):
    with zipfile.ZipFile(path) as z:
        result={}
        for e in z.infolist():
            o=e.header_offset
            assert data[o:o+4]==b'PK\x03\x04'
            n,x=struct.unpack_from('<HH',data,o+26)
            start=o+30+n+x
            end=start+e.compress_size
            assert end<=len(data) and e.filename not in result
            result[e.filename]=(start,end)
        return result
def delta(base,target,old,new):
    a,b=regions(base,old),regions(target,new)
    ranges=[]
    # Copy identical compressed ZIP members regardless of changed offsets.
    for name,(start,end) in b.items():
        if name in a:
            left,right=a[name]
            if end>start and end-start==right-left and memoryview(new)[start:end]==memoryview(old)[left:right]:
                ranges.append((start,end,left))
    ranges.sort()
    out=bytearray()
    def literal(start,end):
        if end>start:
            out.extend(struct.pack('>BI',1,end-start));out.extend(new[start:end])
    pos=0
    for start,end,left in ranges:
        assert start>=pos
        literal(pos,start)
        out.extend(struct.pack('>BQI',0,left,end-start));pos=end
    literal(pos,len(new));out.append(255)
    return bytes(out)
def apply(old,patch,size):
    out=bytearray();i=0
    while i<len(patch):
        op=patch[i];i+=1
        if op==255:
            assert i==len(patch) and len(out)==size
            return bytes(out)
        if op==0:
            offset,n=struct.unpack_from('>QI',patch,i);i+=12
            assert n>0 and offset+n<=len(old)
            out.extend(old[offset:offset+n])
        elif op==1:
            n,=struct.unpack_from('>I',patch,i);i+=4
            assert n>0 and i+n<=len(patch)
            out.extend(patch[i:i+n]);i+=n
        else: raise ValueError('invalid op')
        assert len(out)<=size
    raise ValueError('missing end')
def identity(path,apksigner,aapt):
    v=subprocess.check_output([apksigner,'verify','--verbose','--print-certs',str(path)],text=True)
    certs=re.findall(r'Signer #\d+ certificate SHA-256 digest: ([a-fA-F0-9:]+)',v)
    assert certs,'APK must be signed'
    b=subprocess.check_output([aapt,'dump','badging',str(path)],text=True)
    match=re.search(r"^package: name='([^']+)' versionCode='(\d+)'",b,re.M)
    assert match and match[1]==PKG,'Only main APK allowed'
    return sorted(certs),int(match[2])
def main():
    p=argparse.ArgumentParser(description=__doc__)
    p.add_argument('base',type=Path);p.add_argument('target',type=Path)
    p.add_argument('--key',type=Path,required=True,help='Encrypted production OTA PEM, local only; OpenSSL prompts for passphrase')
    p.add_argument('--out',type=Path,required=True);p.add_argument('--apksigner',default='apksigner');p.add_argument('--aapt',default='aapt')
    p.add_argument('--days',type=int,default=30);a=p.parse_args()
    assert 1<=a.days<=90
    assert all(0<f.stat().st_size<=MAX_APK for f in [a.base,a.target])
    ca,ba=identity(a.base,a.apksigner,a.aapt);cb,bb=identity(a.target,a.apksigner,a.aapt)
    assert ca==cb and ba>=156 and bb>ba,'APK signer or build mismatch'
    old,new=a.base.read_bytes(),a.target.read_bytes()
    patch=delta(a.base,a.target,old,new)
    assert len(patch)<len(new) and len(patch)<=MAX_PATCH,'Use full APK fallback'
    assert apply(old,patch,len(new))==new
    m=dict(zip(FIELDS,[PKG,ba,bb,len(old),len(new),sha(old),sha(new),len(patch),sha(patch),int(time.time()*1000)+a.days*86400000]))
    payload='\n'.join(['AOQAT-NATIVE-DELTA-V1']+[str(m[k]) for k in FIELDS]).encode()
    # Keep passphrase out of argv, logs and repository. The key stays local.
    with tempfile.TemporaryDirectory() as td:
        pub=Path(td)/'pub.der'
        subprocess.run(['openssl','pkey','-in',str(a.key),'-pubout','-outform','DER','-out',str(pub)],check=True)
        assert sha(pub.read_bytes())==PIN,'Incorrect production OTA key'
        body=Path(td)/'payload';body.write_bytes(payload)
        sig=subprocess.check_output(['openssl','dgst','-sha256','-sign',str(a.key),str(body)])
        pem=Path(td)/'pub.pem';pem.write_bytes(subprocess.check_output(['openssl','pkey','-pubin','-inform','DER','-in',str(pub),'-outform','PEM']))
        sf=Path(td)/'sig';sf.write_bytes(sig)
        subprocess.run(['openssl','dgst','-sha256','-verify',str(pem),'-signature',str(sf),str(body)],check=True)
    m['signature']=base64.b64encode(sig).decode()
    manifest=json.dumps(m,separators=(',',':')).encode()
    a.out.mkdir(parents=True,exist_ok=True)
    (a.out/'manifest.json').write_bytes(manifest)
    (a.out/'patch.aqd').write_bytes(b'AOQADLT1'+struct.pack('>I',len(manifest))+manifest+patch)
    print(f'Verified B{ba} -> B{bb}: {len(patch):,} bytes vs {len(new):,} bytes. Review before publishing.')
if __name__=='__main__':main()
