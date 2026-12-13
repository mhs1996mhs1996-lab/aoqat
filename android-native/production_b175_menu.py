"""B175 main APK: prevent the retired menu from painting during transitions.
Do not change the signed source, existing menu glyphs, routes or settings panels.
"""
def one(text,old,new):
    if text.count(old)!=1: raise RuntimeError("B175 menu anchor: "+old[:90])
    return text.replace(old,new)

def apply(release,bundle):
    name="js/web-menu-order.js"
    before=release[name].decode("utf-8")
    after=one(before,'    const s=document.createElement("style");s.id="webDrawerExactStyles";s.textContent=`',
        '''    const s=document.createElement("style");s.id="webDrawerExactStyles";s.textContent=`
      /* The exact drawer is the sole visual settings menu in the main APK.
         Keep legacy source controls mounted for their original handlers, but never paint them.
         Hide the sidebar immediately on close rather than exposing a legacy animation frame. */
      .sidebar .main-panel.aoqat-exact-menu-ready > :not(#webSettingsHeading):not(#webExactDrawer){display:none!important;visibility:hidden!important;pointer-events:none!important}
      body:not(.design-menu-open) .sidebar:has(.aoqat-exact-menu-ready){visibility:hidden!important;pointer-events:none!important;transition:none!important}
      body.design-menu-open .sidebar:has(.aoqat-exact-menu-ready){visibility:visible!important;transition:none!important}
      .sidebar .main-panel.aoqat-exact-menu-ready #webExactDrawer{isolation:isolate}''')
    after=one(after,'    drawer.append(mainList,sub);main.appendChild(drawer);',
        '    drawer.append(mainList,sub);main.appendChild(drawer);main.classList.add("aoqat-exact-menu-ready");')
    release[name]=after.encode("utf-8")
    return one(bundle,before.strip(),after.strip())
