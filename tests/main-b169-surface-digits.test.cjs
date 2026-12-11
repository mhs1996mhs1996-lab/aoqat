const fs=require('fs'),assert=require('assert'),path=require('path');
const load=n=>fs.readFileSync(path.join(process.argv[2],n),'utf8');
const menu=load('web-menu-order.js'),bundle=load('apk-startup-bundle.js'),widget=load('widget-appearance.js');
for(const src of [menu,bundle]){
 assert(src.includes('surfaceDigitControl("home"'));
 assert(src.includes('surfaceDigitControl("lock"'));
 assert(src.includes('bridge.configureSurfaceDigits(surface,key)'));
 assert(src.includes('العدّاد الحي يتبع أرقام نظام أندرويد'));
 assert(src.includes('aria-pressed'));
}
for(const src of [widget,bundle])assert(src.includes('readSurfaceDigits?.("home")'));
assert(bundle.includes(menu.trim()));
assert(bundle.includes(widget.trim()));
console.log('PASS: separate settings, saved choice bridge and honest live clock limitation');
