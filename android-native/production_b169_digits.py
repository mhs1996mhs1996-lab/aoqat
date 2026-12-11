"""B169: separate saved digit preferences and truthful preview controls.
Native Chronometer text is owned by Android; no new service or per-second IPC.
"""
from production_b168_design import one

def menu(text):
    anchor='  function designAppearanceButton(parent,id,icon,label,onclick){'
    control='''  function surfaceDigitControl(surface,changed){
    const bridge=window.AndroidNative;
    if(typeof bridge?.readSurfaceDigits!=="function"||typeof bridge?.configureSurfaceDigits!=="function")return null;
    const root=document.createElement("section");root.className="aoqat-surface-digits";root.id="aoqat-surface-digits-"+surface;
    const heading=document.createElement("strong");heading.textContent="شكل الأرقام";
    const row=document.createElement("div");row.className="aoqat-digit-options";row.setAttribute("role","group");row.setAttribute("aria-label","شكل الأرقام");
    const preview=document.createElement("div");preview.className="aoqat-digit-preview";preview.dir="ltr";
    const note=document.createElement("p");note.className="aoqat-digit-note";
    note.textContent="الأوقات والأرقام الثابتة والمعاينة حسب اختيارك. العدّاد الحي يتبع أرقام نظام أندرويد.";
    const status=document.createElement("p");status.className="aoqat-digit-status";status.setAttribute("role","status");
    const buttons={};
    let mode=bridge.readSurfaceDigits(surface)==="ar"?"ar":"en";
    function paint(){
      preview.textContent=mode==="ar"?"٠٦:٢٣:٠٣":"06:23:03";
      for(const [key,b] of Object.entries(buttons))b.setAttribute("aria-pressed",String(key===mode));
    }
    for(const [key,title] of [["en","إنكليزي 123"],["ar","عربي ١٢٣"]]){
      const b=document.createElement("button");b.type="button";b.className="aoqat-digit-choice";b.textContent=title;buttons[key]=b;
      b.onclick=()=>{
        if(bridge.configureSurfaceDigits(surface,key)!==true){status.textContent="تعذر الحفظ";return;}
        mode=key;paint();status.textContent="تم حفظ الاختيار";changed?.();
      };
      row.append(b);
    }
    root.append(heading,row,preview,note,status);paint();
    return root;
  }
'''
    text=one(text,anchor,control+anchor)
    text=one(text,'    cardsAndLockStyleButtons(panel);\n    openSub("بطاقات الشاشة الرئيسية",panel,"settings");','''    cardsAndLockStyleButtons(panel);
    const digits=surfaceDigitControl("home",()=>panel.aoqatRefreshDigitPreview?.());
    if(digits)panel.prepend(digits);
    openSub("بطاقات الشاشة الرئيسية",panel,"settings");''')
    text=one(text,'    cardsAndLockStyleButtons(panel);\n    openSub("إشعار شاشة القفل",panel,"settings");','''    cardsAndLockStyleButtons(panel);
    const digits=surfaceDigitControl("lock");
    if(digits)panel.prepend(digits);
    openSub("إشعار شاشة القفل",panel,"settings");''')
    anchor='      "#aoqatWidgetAppearance select,#aoqatWidgetAppearance input[type=color]'
    i=text.index(anchor)
    import json
    css=[
      '.aoqat-surface-digits{box-sizing:border-box;display:grid;gap:8px;min-width:0;padding:10px;border:1px solid var(--wt-border,#c5d5c8);border-radius:12px;background:var(--wt-surface,#fffaf0);color:var(--wt-text,#284435)}',
      '.aoqat-surface-digits .aoqat-digit-options{display:grid;grid-template-columns:repeat(2,minmax(0,1fr));gap:7px}',
      '.aoqat-surface-digits button.aoqat-digit-choice{box-sizing:border-box!important;min-width:0!important;width:100%!important;min-height:48px!important;padding:7px!important;margin:0!important;border:1px solid var(--wt-border,#c5d5c8)!important;border-radius:10px!important;background:var(--wt-surface2,#f8efd9)!important;color:var(--wt-text,#284435)!important;font-size:14px!important;font-weight:700!important;line-height:1.5!important;white-space:normal!important;text-align:center!important;box-shadow:none!important}',
      '.aoqat-surface-digits button.aoqat-digit-choice[aria-pressed=true]{outline:2px solid var(--wt-accent,#29836a)!important;outline-offset:-2px!important}',
      '.aoqat-surface-digits .aoqat-digit-preview{font-size:23px;font-weight:700;text-align:center;font-variant-numeric:tabular-nums;unicode-bidi:isolate}',
      '.aoqat-surface-digits .aoqat-digit-note,.aoqat-surface-digits .aoqat-digit-status{margin:0!important;font-size:12px!important;line-height:1.6!important;color:inherit!important}',
      '.aoqat-surface-digits .aoqat-digit-status:empty{display:none}',
    ]
    return text[:i]+"".join("      "+json.dumps(r)+",\n" for r in css)+text[i:]

def preview(text):
    text=one(text,'  preview.querySelectorAll(".wa-number").forEach(el=>{','''  const arabic=window.AndroidNative?.readSurfaceDigits?.("home")==="ar";
  preview.querySelectorAll(".wa-number").forEach(el=>{
   el.textContent=el.textContent.replace(/[0-9٠-٩۰-۹]/g,ch=>{
    const c=ch.charCodeAt(0),n=c>=1776?c-1776:c>=1632?c-1632:c-48;
    return String.fromCharCode((arabic?1632:48)+n);
   });''')
    return one(text,' render();return root;',' root.aoqatRefreshDigitPreview=demo;\n render();return root;')

def apply(release,bundle):
    for name,fn in (("js/web-menu-order.js",menu),("js/widget-appearance.js",preview)):
        before=release[name].decode("utf-8")
        after=fn(before)
        bundle=one(bundle,before.strip(),after.strip())
        release[name]=after.encode("utf-8")
    return bundle
