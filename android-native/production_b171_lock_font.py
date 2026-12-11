"""B171 main-only single-page lock notification typography editor.
The six native state keys, stored styles and original native bridge are unchanged.
"""
from production_b168_design import one

def apply(release,bundle):
    name="js/web-menu-order.js"
    before=release[name].decode("utf-8")
    text=before
    start=text.index("  function lockFontSubmenuView(")
    end=text.index("  function themeView(",start)
    text=text[:start]+'''  function lockFontSubmenuView(backTo=lockFontMenuReturn){
    lockFontMenuReturn=backTo;
    cardsAndLockThemeStyles();
    const panel=document.createElement("section");panel.id="aoqatLockFontMenu";panel.className="web-settings-list aoqat-lock-font-picker";panel.dir="rtl";
    const field=document.createElement("label");field.className="aoqat-lock-font-field";field.textContent="اختر العنصر";
    const select=document.createElement("select");select.id="aoqatLockFontSelect";select.setAttribute("aria-label","اختر العنصر");
    const placeholder=document.createElement("option");placeholder.value="";placeholder.textContent="اختر العنصر";select.append(placeholder);
    LOCK_FONT_STATES.forEach(([key,label])=>{const o=document.createElement("option");o.value=key;o.textContent=label;select.append(o);});
    select.value="";field.append(select);panel.append(field);
    const editor=document.createElement("section");editor.id="aoqatLockFontEditor";editor.hidden=true;panel.append(editor);
    const drafts=new Map();
    let current="",controls=null;
    const bridge=window.AndroidNative;
    const supported=typeof bridge?.readLockScreenTextStyle==="function"&&typeof bridge?.configureLockScreenTextStyle==="function";
    function remember(){
      if(current&&controls)drafts.set(current,{title:controls.title.value,clock:controls.clock.value,color:controls.color.value});
    }
    function loadState(key){
      remember();current=key;controls=null;editor.replaceChildren();editor.hidden=!key;
      const entry=LOCK_FONT_STATES.find(([id])=>id===key);
      if(!entry){editor.hidden=true;return;}
      if(!supported){
        cardsAndLockButton(editor,"aoqatLaunchLockFontEditor","فتح محرر الخط الأصلي",()=>bridge?.openLockScreenTextStyle?.());
        return;
      }
      try{
        const saved=drafts.get(key)||JSON.parse(bridge.readLockScreenTextStyle(key)||"{}");
        const row=(name,value,type,id)=>{
          const label=document.createElement("label");label.className="aoqat-lock-font-field";label.textContent=name;
          const input=document.createElement(type==="select"?"select":"input");input.id=id;
          if(type==="select")for(const [v,t] of [["0","أبيض"],["1","عاجي"],["2","كحلي"],["3","أسود"]]){const o=document.createElement("option");o.value=v;o.textContent=t;input.append(o);}
          else{input.type="number";input.min="12";input.max="24";input.step="1";input.inputMode="numeric";}
          input.value=String(value);label.append(input);editor.append(label);return input;
        };
        const title=row("حجم خط العبارة",saved.title??16,"number","aoqatLockFontTitleSize");
        const clock=row("حجم خط الأرقام",saved.clock??17,"number","aoqatLockFontClockSize");
        const color=row("لون الخط",saved.color??0,"select","aoqatLockFontColor");
        controls={title,clock,color};
        const preview=document.createElement("div");preview.className="aoqat-lock-font-preview";preview.setAttribute("aria-label","معاينة الخط");
        const sampleLabel=document.createElement("span");sampleLabel.textContent=entry[1];
        const sampleClock=document.createElement("strong");sampleClock.dir="ltr";
        sampleClock.textContent=bridge.readSurfaceDigits?.("lock")==="ar"?"٠٦:٢٣:٠٣":"06:23:03";
        preview.append(sampleLabel,sampleClock);editor.append(preview);
        const size=(value,fallback)=>Math.min(24,Math.max(12,Math.round(Number(value)||fallback)));
        function paint(){
          const colors=["#ffffff","#fff3d5","#173747","#000000"];
          const selected=Number(color.value);
          preview.style.background=selected<2?"#24434d":"#edf4f2";
          preview.style.color=colors[selected]||colors[0];
          sampleLabel.style.fontSize=size(title.value,16)+"px";
          sampleClock.style.fontSize=size(clock.value,17)+"px";
        }
        title.oninput=paint;clock.oninput=paint;color.onchange=paint;paint();
        const status=document.createElement("p");status.className="aoqat-lock-font-status";status.setAttribute("role","status");
        cardsAndLockButton(editor,"aoqatLockFontSave-"+key,"حفظ التنسيق",()=>{
          const t=size(title.value,16),n=size(clock.value,17),v=Number(color.value);
          try{
            if(bridge.configureLockScreenTextStyle(key,t,n,v)===true){
              title.value=String(t);clock.value=String(n);drafts.delete(key);paint();
              status.textContent="تم الحفظ";
            }else status.textContent="تعذّر الحفظ";
          }catch(_){status.textContent="تعذّر الحفظ";}
        });
        editor.append(status);
      }catch(_){editor.textContent="تعذّر تحميل خيارات العنصر.";}
    }
    select.onchange=()=>loadState(select.value);
    openSub("تنسيق خطوط إشعار شاشة القفل",panel,lockFontMenuReturn);
  }
'''+text[end:]
    text=one(text,'else if(returnMode==="lockFontMenu")lockFontSubmenuView();','else if(returnMode==="lockFontMenu")lockFontSubmenuView();')
    anchor='      "#aoqatWidgetAppearance select,#aoqatWidgetAppearance input[type=color]'
    i=text.index(anchor)
    import json
    css=[
      '#aoqatLockFontMenu.aoqat-lock-font-picker{display:grid;gap:10px;min-width:0;direction:rtl;padding:0}',
      '#aoqatLockFontMenu .aoqat-lock-font-field{display:grid;gap:6px;padding:10px 12px;margin:0!important;border:1px solid var(--wt-border,#c5d5c8);border-radius:11px;background:var(--wt-surface,#fffaf0);color:var(--wt-text,#284435);font-size:15px;font-weight:700;text-align:right;min-width:0}',
      '#aoqatLockFontMenu .aoqat-lock-font-field select,#aoqatLockFontMenu .aoqat-lock-font-field input{box-sizing:border-box!important;width:100%!important;min-width:0!important;min-height:44px!important;margin:0!important;padding:8px 10px!important;border:1px solid var(--wt-border,#c5d5c8)!important;border-radius:8px!important;background:var(--wt-surface2,#f8efd9)!important;color:var(--wt-text,#284435)!important;font:inherit!important;text-align:right!important}',
      '#aoqatLockFontEditor{display:grid;gap:9px;min-width:0}',
      '#aoqatLockFontEditor[hidden]{display:none!important}',
      '#aoqatLockFontMenu .aoqat-lock-font-preview{display:flex;flex-wrap:wrap;align-items:center;justify-content:center;gap:9px;min-height:58px;border-radius:11px;padding:10px;text-align:center;overflow-wrap:anywhere}',
      '#aoqatLockFontMenu .aoqat-lock-font-preview strong{white-space:nowrap;font-variant-numeric:tabular-nums}',
      '#aoqatLockFontMenu .aoqat-lock-font-status{margin:0;font-size:12px;text-align:center}',
      '#aoqatLockFontMenu .aoqat-lock-font-status:empty{display:none}',
    ]
    text=text[:i]+"".join("      "+json.dumps(rule)+",\n" for rule in css)+text[i:]
    bundle=one(bundle,before.strip(),text.strip())
    release[name]=text.encode("utf-8")
    return bundle
