import base64, hashlib, json, pathlib, struct, zipfile
old=pathlib.Path("old/aoqat-main-b178-unsigned.apk")
new=pathlib.Path("new/aoqat-main-b178-unsigned.apk")
a,b=old.read_bytes(),new.read_bytes()
sha=lambda x: hashlib.sha256(x).hexdigest()
for p,data in [(old,a),(new,b)]:
    assert sha(data)==p.with_name(p.name+".sha256").read_text().split()[0]
def regions(p,data):
    with zipfile.ZipFile(p) as z:
        assert z.testzip() is None
        out={}
        for i in z.infolist():
            off=i.header_offset
            assert data[off:off+4]==b"PK\x03\x04"
            n,e=struct.unpack_from("<HH",data,off+26)
            start=off+30+n+e
            assert start+i.compress_size<=len(data)
            assert i.filename not in out
            out[i.filename]=(start,i.compress_size)
        return out
ar,br=regions(old,a),regions(new,b)
ops=[]
pos=0
def literal(x):
    if x: ops.append([1,base64.b64encode(x).decode("ascii")])
for name,(start,size) in sorted(br.items(),key=lambda item:item[1][0]):
    if size<64 or name not in ar: continue
    source,n=ar[name]
    if n!=size or a[source:source+n]!=b[start:start+size]:continue
    assert start>=pos
    literal(b[pos:start]);ops.append([0,source,size]);pos=start+size
literal(b[pos:])
rebuilt=b"".join(a[o[1]:o[1]+o[2]] if o[0]==0 else base64.b64decode(o[1]) for o in ops)
assert rebuilt==b
manifest={"base":sha(a),"target":sha(b),"baseSize":len(a),"targetSize":len(b),"ops":ops}
html="""<!doctype html><html lang="ar" dir="rtl"><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"><title>AOQAT B178 — تصحيح الاختبار الخاص</title><style>body{font:17px system-ui;max-width:560px;margin:32px auto;padding:16px;background:#101b19;color:#eef5ef}button,input,a{display:block;margin:18px 0;max-width:100%}button,a{padding:14px;background:#37654d;color:white;border:0;border-radius:10px}pre{white-space:pre-wrap;overflow-wrap:anywhere}</style><h2>تجهيز APK غير الموقّع — B178</h2><p>اختر ملف B178 غير الموقّع السابق (قبل إضافة الاختبار الخاص). يعمل محلياً ولا يرسل ملفات أو مفاتيح. لا يوقّع ولا يثبّت التطبيق.</p><input id="f" type="file" accept=".apk,application/vnd.android.package-archive"><button id="go">فحص وتجهيز B178</button><p id="status"></p><div id="links"></div><script type="application/json" id="data">"""+json.dumps(manifest,separators=(",",":"))+"""</script><script>
const m=JSON.parse(document.getElementById('data').textContent);
const f=document.getElementById('f'),go=document.getElementById('go'),s=document.getElementById('status'),links=document.getElementById('links');
async function hash(blob){if(!globalThis.crypto||!crypto.subtle)throw Error('افتح الملف في متصفح يدعم SHA-256 محلياً');const h=await crypto.subtle.digest('SHA-256',await blob.arrayBuffer());return Array.from(new Uint8Array(h),b=>b.toString(16).padStart(2,'0')).join('')}
function link(blob,name){const a=document.createElement('a');a.href=URL.createObjectURL(blob);a.download=name;a.textContent='حفظ '+name;links.appendChild(a)}
go.onclick=async()=>{go.disabled=true;links.replaceChildren();try{const old=f.files[0];if(!old||old.size!==m.baseSize)throw Error('اختر APK الأصلي غير الموقّع B178');s.textContent='فحص بصمة الملف القديم…';if(await hash(old)!==m.base)throw Error('بصمة B178 لا تطابق البناء الأصلي');s.textContent='إعادة تكوين الملف…';const chunks=m.ops.map(o=>o[0]===0?old.slice(o[1],o[1]+o[2]):Uint8Array.from(atob(o[1]),c=>c.charCodeAt(0)));const out=new Blob(chunks,{type:'application/vnd.android.package-archive'});if(out.size!==m.targetSize||await hash(out)!==m.target)throw Error('فشل التحقق من B178');s.textContent='نجح التحقق من البصمة SHA-256. احفظ الملفين ثم استخدم لوحة الإدارة للتوقيع.';const name='aoqat-main-b178-unsigned.apk';link(out,name);link(new Blob([m.target+'  '+name+'\\n'],{type:'text/plain'}),name+'.sha256')}catch(e){s.textContent=e.message}finally{go.disabled=false}};
</script></html>"""
out=pathlib.Path("output");out.mkdir(exist_ok=True)
(out/"aoqat-B178-owner-inbox-repair.html").write_text(html,encoding="utf-8")
(out/"B178-target.sha256").write_text(sha(b)+"  "+new.name+"\n")
print("Base:",sha(a),"Target:",sha(b),"APK bytes:",len(b),"HTML bytes:",len(html.encode()),"Operations:",len(ops))
assert len(html.encode())<len(b)

assert len(html.encode())<24*1024*1024, 'Admin reconstruction size limit'
