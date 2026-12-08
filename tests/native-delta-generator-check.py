import importlib.util, os, tempfile, zipfile
from pathlib import Path
root=Path(__file__).resolve().parent.parent
spec=importlib.util.spec_from_file_location('delta',root/'android-native/tools/make-native-delta.py')
d=importlib.util.module_from_spec(spec);spec.loader.exec_module(d)
with tempfile.TemporaryDirectory() as tmp:
    a,b=Path(tmp)/'a.apk',Path(tmp)/'b.apk'
    large=os.urandom(4*1024*1024)
    other=os.urandom(1024*1024)
    with zipfile.ZipFile(a,'w',compression=zipfile.ZIP_DEFLATED) as z:
        z.writestr('classes.dex',b'old code')
        z.writestr('assets/quran',large)
        z.writestr('assets/audio',other)
        z.writestr('delete.txt','deleted')
    with zipfile.ZipFile(b,'w',compression=zipfile.ZIP_DEFLATED) as z:
        z.writestr('added.txt','new asset')
        z.writestr('assets/audio',other)
        z.writestr('classes.dex',b'new code'*1000)
        z.writestr('assets/quran',large)
    old,new=a.read_bytes(),b.read_bytes()
    p=d.delta(a,b,old,new)
    assert d.apply(old,p,len(new))==new
    assert len(p)<len(new)//100,(len(p),len(new))
    print(f'PASS: added/deleted/changed/reordered entries, exact binary rebuild: {len(p)} bytes vs {len(new)} bytes (synthetic fixture, not production size)')
