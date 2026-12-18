import { readFileSync } from 'node:fs';
import { stripTypeScriptTypes } from 'node:module';
import { runInNewContext } from 'node:vm';
import assert from 'node:assert/strict';
const code=stripTypeScriptTypes(readFileSync(new URL('index.ts',import.meta.url),'utf8').replace(/^import .*;\n/gm,''));
const oldCode=stripTypeScriptTypes(readFileSync(new URL('original.ts',import.meta.url),'utf8').replace(/^import .*;\n/gm,''));
const cfg={vapid_subject:'mailto:fake@example.invalid',vapid_public_key:'fake-public',vapid_private_key:'fake-private'};
const newSub=(id='a',extra={})=>({id,enabled:true,endpoint:'https://example.invalid/'+id,p256dh:'fake',auth:'fake',timezone:'Asia/Baghdad',snooze_until:null,stopped_for_date:null,last_sent_for_date:null,updated_at:'2026-12-18T12:00:00Z',web_dispatch_attempt_date:null,web_dispatch_attempt_count:0,web_dispatch_attempt_at:null,...extra});
const newDB=(subs=[newSub()])=>({subs,reads:[],writes:[],sends:[],errors:[]});
function resetLogs(db){db.reads.length=db.writes.length=db.sends.length=db.errors.length=0}
async function execute(db,now,options={},program=code) {
  let handle; const fixed=new Date(now).valueOf();
  class FakeDate extends Date {constructor(...args){super(...(args.length?args:[fixed]))}static now(){return fixed}}
  const fakeClient={from(table){
    const filters={};let kind='select',data,returning=false,fields;
    const query={select(f){returning=kind!=='select';fields=f;return query},eq(k,v){filters[k]=v;return query},is(k,v){filters[k]=v;return query},limit(){return query},single(){return query},maybeSingle(){return query},update(v){kind='update';data=v;return query},delete(){kind='delete';return query},then(resolve,reject){
      try{
        const matching=()=>db.subs.filter(row=>Object.entries(filters).every(([k,v])=>row[k]===v));
        if(kind==='update'||kind==='delete'){
          if(table!=='push_subscriptions')throw Error('unexpected write table');
          const claim=kind==='update'&&'web_dispatch_attempt_count' in data&&data.web_dispatch_attempt_count>0;
          if(claim&&options.beforeClaim){options.beforeClaim(db); options.beforeClaim=null;}
          if(claim&&options.claimError)return Promise.resolve({data:null,error:{code:'TEST'}}).then(resolve,reject);
          const rows=matching();
          db.writes.push({kind,table,filters,data,affected:rows.length});
          if(kind==='delete')db.subs=db.subs.filter(row=>!rows.includes(row));else rows.forEach(row=>Object.assign(row,data));
          const result=returning?rows.map(row=>({id:row.id})):null;
          return Promise.resolve({data:result,error:null}).then(resolve,reject);
        }
        db.reads.push(table);
        let result;if(table==='push_settings')result={data:options.cfg===undefined?cfg:options.cfg,error:null};
        else if(table==='push_subscriptions')result={data:matching().map(row=>({...row})),error:null};
        else if(table==='annual_prayer_times')result={data:options.prayers===undefined?{isha:'6:30'}:options.prayers[filters.gregorian_month+'-'+filters.gregorian_day]??null,error:null};
        else throw Error('unexpected query table '+table);
        return Promise.resolve(result).then(resolve,reject);
      }catch(e){return Promise.reject(e).then(resolve,reject)}
    }};
    return query;
  }};
  const fakePush={setVapidDetails(){},async sendNotification(s,p,o){const id=s.endpoint.split('/').at(-1);db.sends.push({id,p:JSON.parse(p),o});const failure=options.failures?.[id];if(failure)throw {statusCode:failure,message:'simulated'};}};
  runInNewContext(program,{Deno:{env:{get:()=>''},serve(f){handle=f}},createClient:()=>fakeClient,webpush:fakePush,Date:FakeDate,Intl,Response,console:{error(...args){db.errors.push(args.map(String))}}});
  const response=await handle(new Request('https://example.invalid'));assert.equal(response.status,200);
  return JSON.parse(JSON.stringify(await response.json()));
}
const tests=[];
const test=(name,fn)=>tests.push([name,fn]);
const due='2026-12-18T16:05:00Z'; // 19:05 Baghdad: Isha 18:30 +35
const at=(n)=>new Date(new Date(due).valueOf()+n*5*60*1000).toISOString();
const today='2026-12-18';
test('before due: no attempts or changes',async()=>{const db=newDB();await execute(db,'2026-12-18T16:04:59Z');assert.equal(db.sends.length,0);assert.equal(db.writes.length,0);assert.ok(!db.reads.includes('push_settings'))});
test('exact due: original payload, same successful date, reset counted attempts',async()=>{const db=newDB(),previous=newDB();await execute(previous,due,{},oldCode);await execute(db,due);assert.equal(JSON.stringify(db.sends),JSON.stringify(previous.sends));assert.equal(db.subs[0].last_sent_for_date,today);assert.equal(db.subs[0].web_dispatch_attempt_count,0);assert.equal(db.subs[0].web_dispatch_attempt_at,null);assert.equal(db.subs[0].web_dispatch_attempt_date,null)});
test('normal success sends once per day',async()=>{const db=newDB();await execute(db,due);await execute(db,at(1));assert.equal(db.sends.length,1);assert.equal(db.subs[0].last_sent_for_date,today)});
for(const status of [400,403,503,429])test('status '+status+': one first attempt plus exactly three retries then no calendar/config reads',async()=>{const db=newDB();for(let n=0;n<4;n++)await execute(db,at(n),{failures:{a:status}});assert.equal(db.sends.length,4);assert.equal(db.subs[0].web_dispatch_attempt_count,4);assert.equal(db.subs[0].enabled,true);assert.equal(db.subs[0].last_sent_for_date,null);resetLogs(db);for(let n=4;n<10;n++){const result=await execute(db,at(n),{failures:{a:status}});assert.equal(result.retryLimited,1)}assert.equal(db.sends.length,0);assert.equal(db.writes.length,0);assert.ok(db.reads.every(t=>t==='push_subscriptions'))});
test('new local day automatically starts fresh; no send prematurely',async()=>{const db=newDB([newSub('a',{web_dispatch_attempt_date:today,web_dispatch_attempt_count:4,web_dispatch_attempt_at:at(3)})]);await execute(db,'2026-12-19T00:05:00Z');assert.equal(db.sends.length,0);await execute(db,'2026-12-19T16:05:00Z',{failures:{a:403}});assert.equal(db.sends.length,1);assert.equal(db.subs[0].web_dispatch_attempt_date,'2026-12-19');assert.equal(db.subs[0].web_dispatch_attempt_count,1)});
test('fourth attempt succeeds; clear counter and honor snooze',async()=>{const db=newDB();for(let n=0;n<3;n++)await execute(db,at(n),{failures:{a:400}});await execute(db,at(3));assert.equal(db.sends.length,4);assert.equal(db.subs[0].web_dispatch_attempt_count,0);Object.assign(db.subs[0],{last_sent_for_date:null,snooze_until:at(5),updated_at:at(3)});await execute(db,at(4));assert.equal(db.sends.length,4);await execute(db,at(5));assert.equal(db.sends.length,5);assert.equal(db.subs[0].last_sent_for_date,today)});
test('stop prevents send and preserves counters',async()=>{const db=newDB([newSub('a',{stopped_for_date:today})]);await execute(db,due);assert.equal(db.sends.length,0);assert.equal(db.writes.length,0)});
test('disabled subscription not processed',async()=>{const db=newDB([newSub('a',{enabled:false})]);await execute(db,due);assert.equal(db.sends.length,0)});
for(const status of [404,410])test('preexisting expired endpoint cleanup '+status,async()=>{const db=newDB();const res=await execute(db,due,{failures:{a:status}});assert.equal(res.removed,1);assert.equal(db.subs.length,0)});
test('one failing subscription does not affect healthy subscription',async()=>{const db=newDB([newSub('a'),newSub('b')]);for(let n=0;n<5;n++)await execute(db,at(n),{failures:{a:403}});assert.equal(db.sends.filter(s=>s.id==='a').length,4);assert.equal(db.sends.filter(s=>s.id==='b').length,1)});
test('duplicate invocation during gap cannot consume another attempt',async()=>{const db=newDB();await execute(db,due,{failures:{a:403}});await execute(db,'2026-12-18T16:06:00Z',{failures:{a:403}});await execute(db,at(1),{failures:{a:403}});assert.equal(db.sends.length,2)});
test('stale snapshot claim cannot override new claim',async()=>{const db=newDB();await execute(db,due,{beforeClaim(db){Object.assign(db.subs[0],{web_dispatch_attempt_date:today,web_dispatch_attempt_count:1,web_dispatch_attempt_at:due})}});assert.equal(db.sends.length,0);assert.equal(db.writes[0].affected,0)});
test('concurrent stop cannot be overwritten by stale snapshot',async()=>{const db=newDB();await execute(db,due,{beforeClaim(db){Object.assign(db.subs[0],{stopped_for_date:today,updated_at:due})}});assert.equal(db.sends.length,0);assert.equal(db.subs[0].stopped_for_date,today)});
test('claim write error does not send or consume',async()=>{const db=newDB();await execute(db,due,{claimError:true});assert.equal(db.sends.length,0);assert.equal(db.subs[0].web_dispatch_attempt_count,0);await execute(db,at(1));assert.equal(db.sends.length,1)});
test('missing key or timetable does not consume attempt',async()=>{const db=newDB();await execute(db,due,{cfg:{}});await execute(db,due,{prayers:{}});assert.equal(db.sends.length,0);assert.equal(db.writes.length,0)});
test('time zones use local day not UTC date',async()=>{const db=newDB([newSub('a',{timezone:'America/New_York',web_dispatch_attempt_date:today,web_dispatch_attempt_count:4,web_dispatch_attempt_at:'2026-12-19T00:00:00Z'})]);await execute(db,'2026-12-19T01:00:00Z');assert.equal(db.sends.length,0);await execute(db,'2026-12-20T00:05:00Z',{failures:{a:400}});assert.equal(db.subs[0].web_dispatch_attempt_date,'2026-12-19');assert.equal(db.subs[0].web_dispatch_attempt_count,1)});
for(const [name,fn] of tests){await fn();console.log('PASS',name)}
console.log('PASS',tests.length,'scenarios');
