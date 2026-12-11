const fs=require('fs'),assert=require('assert'),path=require('path');
const root=process.argv[2];
const load=n=>fs.readFileSync(path.join(root,n),'utf8');
const menu=load('web-menu-order.js'),bundle=load('apk-startup-bundle.js'),search=load('web-settings-search-calendar.js');
for(const src of [menu,bundle]){
  assert(src.includes('["settings","⚙️","إعدادات التصميم والشكل"]'));
  assert(!src.includes('["appearance","🎨","شكل التطبيق"]'));
  assert(!src.includes('widgets.onclick=widgetAppearanceView'));
  assert(src.includes('openSub("شكل التطبيق",p,"settings")'));
  assert(src.includes('openSub("بطاقات الشاشة الرئيسية",panel,"settings")'));
  assert(src.includes('openSub("إشعار شاشة القفل",panel,"settings")'));
  assert(src.includes('openSub("تنسيق خطوط إشعار شاشة القفل",panel,lockFontMenuReturn)'));
  assert(src.includes('lockFontSubmenuView("lockCard")'));
  assert(src.includes('b.dataset.settingSavePhone'));
  assert(src.includes('b.dataset.panel=panel'));
  assert(src.includes('["background","🎨","واجهة البرنامج","backgroundPanel"]'));
  assert(src.includes('["font","🔤","تنسيق الخط","fontPanel"]'));
  for(const id of ['aoqatAppAppearanceMenu','aoqatHomeCardsMenu','aoqatLockCardMenu','aoqatLockScreenFontFromLock'])assert(src.includes(id),id);
  assert(src.includes('openUpdateReportSettings'));
}
for(const src of [search,bundle])for(const kind of ['theme','homeCards','lock','lockFont'])assert(src.includes("designAppearance('"+kind+"')"),kind);
assert(bundle.includes(menu.trim()),'standalone and startup bundle differ');
console.log('PASS: three separate destinations, preserved old actions, nested back routes, search and bundle');
