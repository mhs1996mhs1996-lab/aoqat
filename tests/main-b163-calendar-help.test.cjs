const assert=require('node:assert/strict');
const fs=require('node:fs');
const vm=require('node:vm');
const filename=process.argv[2];
const source=fs.readFileSync(filename,'utf8');
const start='  function decorate(button){';
const end='  let queued=false;';
assert.equal(source.split(start).length,2);
const decorate=source.slice(source.indexOf(start),source.indexOf(end,source.indexOf(start)));
const run=vm.runInNewContext(decorate+'\n decorate');
function button(scope){
  const classes=new Set(), handlers=[];
  return {innerText:'تغيير التصميم',closest:s=>s.split(',').includes(scope),matches:()=>false,lastElementChild:null,
    classList:{contains:x=>classes.has(x),add:x=>classes.add(x)},addEventListener:(event,fn,capture)=>handlers.push({event,fn,capture}),classes,handlers};
}
for(const scope of ['#monthlyCalendars','#reminderInbox']){
  const b=button(scope);run(b);
  assert.equal(b.classes.size,0);
  assert.equal(b.handlers.length,0);
}
const other=button('#webSubBody');run(other);
assert.ok(other.classes.has('aoqat-help-eligible'));
assert.deepEqual(other.handlers.map(h=>h.event),['click','keydown']);
console.log('PASS: monthly calendar buttons receive neither help badges nor intercepted clicks; other settings keep help.');
