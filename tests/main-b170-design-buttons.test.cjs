const fs=require('fs'),assert=require('assert/strict'),vm=require('vm'),path=require('path');
const menu=fs.readFileSync(path.join(process.argv[2],'web-menu-order.js'),'utf8');
const bundle=fs.readFileSync(path.join(process.argv[2],'apk-startup-bundle.js'),'utf8');
assert(bundle.includes(menu.trim()));
assert(!menu.includes('aoqat-design-arrow'));
assert(menu.includes('designAppearanceLabel(b,icon,label);wrap.appendChild(b);'));
assert(menu.includes("designAppearanceLabel(b,'📱','مشاركة التصميم')"));
assert(menu.includes('justify-content:flex-start!important'));
assert(menu.includes('padding:8px 12px 8px 57px!important'));
const src=menu.slice(menu.indexOf('  function designAppearanceLabel('),menu.indexOf('  function homeCardsEditorView('));
const element=()=>({children:[],classes:[],classList:{add(){}},setAttribute(){},replaceChildren(...nodes){this.children=nodes},append(...nodes){this.children.push(...nodes)}});
const ctx={document:{createElement:element}};
vm.runInNewContext(src,ctx);
const parent=element(),action=()=>true;
for(const [id,icon,label] of [['a','🎨','شكل التطبيق'],['b','🖼️','بطاقات الشاشة الرئيسية'],['c','🔒','إشعار شاشة القفل']]){
 ctx.designAppearanceButton(parent,id,icon,label,action);
 const b=parent.children.at(-1);
 assert.equal(b.id,id);assert.equal(b.onclick,action);assert.equal(b.children.length,2);
 assert.equal(b.children[0].className,'aoqat-design-mark');
 assert.equal(b.children[1].textContent,label);
}
console.log('PASS: same two-part RTL button layout; no arrows; existing click handlers preserved');
