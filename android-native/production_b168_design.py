"""Main APK only: reparent appearance navigation without rewriting the signed source."""
from pathlib import Path

def one(text, old, new):
    if text.count(old)!=1:
        raise RuntimeError("B168 expected exactly one: "+old[:110])
    return text.replace(old,new)

TITLE="إعدادات التصميم والشكل"

def menu(text):
    text=one(text,'["settings","⚙️","إعدادت التصميم"],["notifications","🔔","الإشعارات"],["appearance","🎨","شكل التطبيق"],','["settings","⚙️","إعدادات التصميم والشكل"],["notifications","🔔","الإشعارات"],')
    text=one(text,'["settings","⚙️","إعدادات التصميم"],','["settings","⚙️","إعدادات التصميم والشكل"],')
    text=one(text,'    ["appearance","🎨","شكل التطبيق"],\n','')
    text=one(text,'    showShortButtonHelp(wrap,DESIGN_HELP);\n    openSub("إعدادات التصميم",wrap,"main");', '''    cardsAndLockThemeStyles();
    designAppearanceButton(wrap,"aoqatAppAppearanceMenu","🎨","شكل التطبيق",themeView);
    if(window.AoqatWidgetAppearance?.createPanel){
      designAppearanceButton(wrap,"aoqatHomeCardsMenu","🖼️","بطاقات الشاشة الرئيسية",homeCardsEditorView);
      if(window.AndroidNative?.configureLockScreenPrayer)
        designAppearanceButton(wrap,"aoqatLockCardMenu","🔒","إشعار شاشة القفل",lockCardSettingsView);
    }
    showShortButtonHelp(wrap,DESIGN_HELP);
    openSub("إعدادات التصميم والشكل",wrap,"main");''')
    settings_start=text.index("  function settingsView(){")
    settings_end=text.index("  }\n",settings_start)+4
    settings=text[settings_start:settings_end]
    settings=one(settings,'b.innerHTML=icon+" <span>"+label+"</span>";wrap.appendChild(b);','designAppearanceLabel(b,icon,label);wrap.appendChild(b);')
    text=text[:settings_start]+settings+text[settings_end:]
    text=one(text,"b.textContent='📱 مشاركة التصميم';b.onclick=savePhone;wrap.appendChild(b);","designAppearanceLabel(b,'📱','مشاركة التصميم');b.onclick=savePhone;wrap.appendChild(b);")
    start=text.index("  function widgetAppearanceView(){")
    end=text.index("  function homeCardsEditorView(){",start)
    text=text[:start]+'''  function designAppearanceLabel(b,icon,label){
    b.classList.add("aoqat-design-nav");
    const mark=document.createElement("span");mark.className="aoqat-design-mark";mark.textContent=icon;mark.setAttribute("aria-hidden","true");
    const title=document.createElement("span");title.className="aoqat-design-label";title.textContent=label;
    b.replaceChildren(mark,title);
  }
  function designAppearanceButton(parent,id,icon,label,onclick){
    const b=document.createElement("button");b.type="button";b.id=id;b.className="main-action";
    designAppearanceLabel(b,icon,label);b.onclick=onclick;parent.append(b);
  }
'''+text[end:]
    text=one(text,'openSub("بطاقات الشاشة الرئيسية",panel,"cardsLock");','openSub("بطاقات الشاشة الرئيسية",panel,"settings");')
    text=one(text,'openSub("إشعار شاشة القفل",panel,"cardsLock");','openSub("إشعار شاشة القفل",panel,"settings");')
    text=one(text,'let lockFontMenuReturn="cardsLock";','let lockFontMenuReturn="lockCard";')
    text=one(text,'else if(returnMode==="cardsLock")widgetAppearanceView();','else if(returnMode==="cardsLock")settingsView();')
    text=one(text,'else if(returnMode==="appearance")themeView();','else if(returnMode==="appearance")settingsView();')
    start=text.index('const widgets=document.createElement("button");',text.index("  function themeView(){"))
    end=text.index('window.refreshWebThemeControls?.();}',start)
    text=text[:start]+'''p.id="aoqatAppAppearance";cardsAndLockThemeStyles();
    openSub("شكل التطبيق",p,"settings");'''+text[end:]
    text=one(text,'["aoqatCardsAndLockMenu","aoqatWidgetAppearance","aoqatLockCardSettings","aoqatLockFontMenu","aoqatLockFontState"]','["webSettingsTemp","aoqatAppAppearance","aoqatWidgetAppearance","aoqatLockCardSettings","aoqatLockFontMenu","aoqatLockFontState"]')
    text=one(text,'cardsAndLockBackButton(sub,true); sub.classList.add("open");','cardsAndLockBackButton(sub,sub.classList.contains("aoqat-cards-sub")); sub.classList.add("open");')
    # Keep the existing common back styling for unrelated sections exactly as B167.
    text=one(text,'cardsAndLockBackButton(sub,sub.classList.contains("aoqat-cards-sub"));','cardsAndLockBackButton(sub,true);')
    text=one(text,'drawer:id=>{mainView();document.querySelector(\'[data-drawer="\'+id+\'"]\')?.click();}', '''drawer:id=>{mainView();if(id==="appearance"){themeView();return;}document.querySelector('[data-drawer="'+id+'"]')?.click();},
    designAppearance:kind=>{mainView();if(kind==="theme")themeView();else if(kind==="homeCards")homeCardsEditorView();else if(kind==="lock")lockCardSettingsView();else if(kind==="lockFont")lockFontSubmenuView("lockCard");else settingsView();}''')
    anchor='      "#aoqatWidgetAppearance select,#aoqatWidgetAppearance input[type=color]'
    i=text.index(anchor)
    css=[
      '#webSubBody #webSettingsTemp > button.main-action.aoqat-design-nav{box-sizing:border-box!important;display:flex!important;flex-direction:row!important;align-items:center!important;justify-content:flex-start!important;gap:9px!important;width:100%!important;min-width:0!important;min-height:52px!important;height:auto!important;margin:0!important;padding:8px 12px 8px 57px!important;border-radius:12px!important;direction:rtl!important;text-align:right!important;white-space:normal!important}',
      '#webSubBody #webSettingsTemp > button.main-action.aoqat-design-nav .aoqat-design-mark{display:grid!important;place-items:center;flex:0 0 34px!important;width:34px!important;height:34px!important;margin:0!important;border:1px solid var(--wt-border,#c5d5c8);border-radius:9px;background:var(--wt-surface,#fffaf0);font-size:19px!important}',
      '#webSubBody #webSettingsTemp > button.main-action.aoqat-design-nav .aoqat-design-label{flex:1 1 0!important;min-width:0!important;margin:0!important;text-align:right!important;overflow-wrap:break-word;font-size:15px!important;line-height:1.5!important}',
      '#aoqatAppAppearance{box-sizing:border-box!important;min-width:0!important;padding:9px!important;border-radius:12px!important}',
      '#aoqatAppAppearance .wt-grid{grid-template-columns:repeat(2,minmax(0,1fr))!important;gap:8px!important}',
      '#aoqatAppAppearance .wt-card{min-width:0!important;min-height:60px!important;border-radius:10px!important;overflow-wrap:break-word!important;white-space:normal!important;font-size:12px!important;line-height:1.45!important}',
      '#aoqatAppAppearance .wt-card.is-active{outline:2px solid var(--wt-accent,#29836a)!important;outline-offset:-2px!important}',
      '#aoqatWidgetAppearance,#aoqatLockCardSettings,#aoqatLockFontMenu,#aoqatLockFontState{box-sizing:border-box!important;min-width:0!important;max-width:100%!important;gap:8px!important}',
      '#aoqatWidgetAppearance .wa-actions,#aoqatWidgetAppearance .wa-chooser,#aoqatLockCardSettings{grid-template-columns:minmax(0,1fr)!important}',
      '#aoqatWidgetAppearance button.wa-primary,#aoqatWidgetAppearance .wa-chooser button,#aoqatLockCardSettings button.main-action,#aoqatLockFontMenu button.main-action,#aoqatLockFontState button.main-action{min-width:0!important;min-height:48px!important;padding:9px 12px!important;border-radius:12px!important;overflow-wrap:break-word!important}',
      '#aoqatWidgetAppearance .wa-style-group,#aoqatWidgetAppearance .wa-preview{border-radius:12px!important;box-sizing:border-box!important;max-width:100%!important}',
      '#aoqatLockCardSettings .aoqat-lock-heading{display:block;padding:9px 12px;border:1px solid var(--wt-border,#c5d5c8);border-radius:10px;background:var(--wt-surface,#fffaf0);color:var(--wt-text,#284435)}',
    ]
    import json
    text=text[:i]+"".join("      "+json.dumps(rule)+",\n" for rule in css)+text[i:]
    return text

def search(text):
    text=text.replace("'إعدادات التصميم'","'إعدادات التصميم والشكل'")
    return one(text,"  add('appearance','الثيمات وألوان الأزرار','شكل التطبيق','ثيم لون الوان خلفية فاتح داكن ليلي تدرج ثابت الخطوط',()=>nav().drawer('appearance'));",'''  add('appearance','شكل التطبيق — الثيمات وألوان الأزرار','إعدادات التصميم والشكل','ثيم لون الوان خلفية فاتح داكن ليلي تدرج ثابت الخطوط',()=>nav().designAppearance('theme'));
  if(window.AoqatWidgetAppearance?.createPanel){
    add('home-cards','بطاقات الشاشة الرئيسية','إعدادات التصميم والشكل','بطاقة ويدجت عداد الصلاة الإقامة تنسيق الخط الوان',()=>nav().designAppearance('homeCards'));
    if(window.AndroidNative?.configureLockScreenPrayer){
      add('lock-screen','إشعار شاشة القفل','إعدادات التصميم والشكل','اشعار قفل عداد صلاة إقامة تشغيل ايقاف',()=>nav().designAppearance('lock'));
      add('lock-font','تنسيق خطوط إشعار شاشة القفل','إعدادات التصميم والشكل › إشعار شاشة القفل','حجم لون خط عداد الجمعة الخطبة',()=>nav().designAppearance('lockFont'));
    }
  }''')

def help_text(text):
    text=text.replace("إعدادات التصميم","إعدادات التصميم والشكل")
    text=one(text,"title:'شكل التطبيق',hint:'الأيقونة 10',steps:[","title:'شكل التطبيق وبطاقات الشاشة',hint:'إعدادات التصميم والشكل',steps:[")
    return one(text,"'الأيقونة 10 «شكل التطبيق» للألوان والثيمات.'","'افتح «إعدادات التصميم والشكل» ثم «شكل التطبيق» للألوان والثيمات، أو «بطاقات الشاشة الرئيسية» و«إشعار شاشة القفل» لإعداداتهما المستقلة.'")

def apply(release,bundle):
    for name,transform in (("js/web-menu-order.js",menu),("js/web-settings-search-calendar.js",search),("js/help-support.js",help_text)):
        before=release[name].decode("utf-8")
        after=transform(before)
        bundle=one(bundle,before.strip(),after.strip())
        release[name]=after.encode("utf-8")
    return bundle
