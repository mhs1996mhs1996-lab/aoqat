const fs=require('fs'),assert=require('assert/strict'),path=require('path');
const menu=fs.readFileSync(path.join(process.argv[2],'web-menu-order.js'),'utf8');
const bundle=fs.readFileSync(path.join(process.argv[2],'apk-startup-bundle.js'),'utf8');
assert(bundle.includes(menu.trim()));
assert(menu.includes('.main-panel.aoqat-exact-menu-ready > :not(#webSettingsHeading):not(#webExactDrawer){display:none!important;visibility:hidden!important;pointer-events:none!important}'));
assert(menu.includes('body:not(.design-menu-open) .sidebar:has(.aoqat-exact-menu-ready){visibility:hidden!important;pointer-events:none!important;transition:none!important}'));
assert(menu.includes('main.appendChild(drawer);main.classList.add("aoqat-exact-menu-ready")'));
assert(menu.includes('mainList.addEventListener("click"'));
console.log('PASS: exact drawer only, legacy controls retained but hidden, same startup source and routes');
