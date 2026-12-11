const fs=require('fs'),assert=require('assert/strict'),vm=require('vm'),path=require('path');
const menu=fs.readFileSync(path.join(process.argv[2],'web-menu-order.js'),'utf8');
const bundle=fs.readFileSync(path.join(process.argv[2],'apk-startup-bundle.js'),'utf8');
assert(bundle.includes(menu.trim()));
assert(!menu.includes('function lockFontStateView('));
const src=menu.slice(menu.indexOf('  function lockFontSubmenuView('),menu.indexOf('  function themeView('));
const states=[['prayer','باقي على الصلاة'],['iqama_wait','باقي على الإقامة'],['iqama_elapsed','مضى على الإقامة'],['friday_first','باقي على أذان الجمعة الأول'],['sermon_wait','باقي على الخطبة'],['sermon_elapsed','مضى على الخطبة']];
for(const [key,label] of states)assert(menu.includes(JSON.stringify([key,label])));
function el(tag){return {tag,children:[],style:{},value:'',append(...n){this.children.push(...n)},replaceChildren(...n){this.children=n},setAttribute(){}}}
const stored=new Map(states.map(([key],i)=>[key,{title:12+i,clock:17+i,color:i%4}]));
let opened,back,read=[],saved=[];
const ctx={LOCK_FONT_STATES:states,lockFontMenuReturn:'lockCard',cardsAndLockThemeStyles(){},document:{createElement:el},window:{AndroidNative:{readLockScreenTextStyle(key){read.push(key);return JSON.stringify(stored.get(key))},configureLockScreenTextStyle(key,title,clock,color){saved.push(key);stored.set(key,{title,clock,color});return true},readSurfaceDigits(){return 'en'}}},cardsAndLockButton(parent,id,label,onclick){const b=el('button');Object.assign(b,{id,textContent:label,onclick});parent.append(b);return b},openSub(title,panel,parent){opened=panel;back=parent}};
vm.runInNewContext(src,ctx);
ctx.lockFontSubmenuView('lockCard');
assert.equal(back,'lockCard');const select=opened.children[0].children[0],editor=opened.children[1];
assert.equal(select.children.length,7);assert.equal(editor.hidden,true);assert.deepEqual(read,[]);
for(const [key] of states){select.value=key;select.onchange();assert.equal(editor.hidden,false);assert.equal(read.at(-1),key);assert.equal(editor.children[0].children[0].value,String(stored.get(key).title));}
select.value='prayer';select.onchange();
editor.children[0].children[0].value='22';editor.children[1].children[0].value='24';editor.children[2].children[0].value='3';
editor.children.find(n=>n.id==='aoqatLockFontSave-prayer').onclick();
assert.deepEqual(saved,['prayer']);assert.deepEqual(stored.get('prayer'),{title:22,clock:24,color:3});assert.equal(stored.get('iqama_wait').title,13);
select.value='';select.onchange();assert.equal(editor.hidden,true);
console.log('PASS: one selector, six states, independent native reads/saves, same back route and no old subpages');
