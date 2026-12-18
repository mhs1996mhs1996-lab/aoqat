import { readFileSync } from 'node:fs';
import { stripTypeScriptTypes } from 'node:module';
import { runInNewContext } from 'node:vm';
import assert from 'node:assert/strict';
const programs = Object.fromEntries(['original','index'].map(name=>[name,stripTypeScriptTypes(readFileSync(new URL(name+'.ts',import.meta.url),'utf8').replace(/^import .*;\n/gm,''))]));
const cfg={vapid_subject:'mailto:fake@example.invalid',vapid_public_key:'fake-public',vapid_private_key:'fake-private'};
const sub=(id,extra={})=>({id,endpoint:'https://example.invalid/'+id,p256dh:'fake',auth:'fake',timezone:'Asia/Baghdad',snooze_until:null,stopped_for_date:null,last_sent_for_date:null,...extra});
async function execute(program, options) {
  let handle, reads=[], effects=[], errors=[];
  const fixed=new Date(options.now??'2026-12-18T15:00:00Z').valueOf();
  class FakeDate extends Date { constructor(...args){super(...(args.length?args:[fixed]));} static now(){return fixed;} }
  const fakeClient={from(table){
    const filters={};let kind='select',data;
    const query={select(){return query},eq(k,v){filters[k]=v;return query},limit(){return query},single(){return query},maybeSingle(){return query},update(v){kind='update';data=v;return query},delete(){kind='delete';return query},then(resolve,reject){
      try {
        if(kind!=='select'){effects.push({kind,table,filters,data});return Promise.resolve({data:null,error:null}).then(resolve,reject)}
        reads.push(table);
        let result;
        if(table==='push_settings')result=options.cfgError?{error:{message:'config-error'}}:{data:options.config===undefined?cfg:options.config,error:null};
        else if(table==='push_subscriptions')result=options.subError?{error:{message:'subscription-error'}}:{data:options.subs??[sub('a')],error:null};
        else if(table==='annual_prayer_times')result={data:options.prayers===undefined?{isha:'6:30'}:options.prayers[filters.gregorian_month+'-'+filters.gregorian_day]??null,error:null};
        else throw Error('unexpected table: '+table);
        return Promise.resolve(result).then(resolve,reject);
      }catch(e){return Promise.reject(e).then(resolve,reject)}
    }};
    return query;
  }};
  const fakePush={setVapidDetails(...args){if(options.invalidConfig)throw Error('invalid VAPID');effects.push({kind:'vapid',args})},async sendNotification(s,p,o){effects.push({kind:'send',s,p:JSON.parse(p),o});const failure=options.failures?.[s.endpoint.split('/').at(-1)];if(failure)throw {statusCode:failure,message:'simulated'};}};
  runInNewContext(program,{Deno:{env:{get:()=>''},serve(f){handle=f;}},createClient:()=>fakeClient,webpush:fakePush,Date:FakeDate,Intl,Response,console:{error(...args){errors.push(args.map(String))}}});
  const response=await handle(new Request('https://example.invalid'));
  return JSON.parse(JSON.stringify({status:response.status,body:await response.json(),reads,effects,errors}));
}
const scenarios=[
 ['not due',{now:'2026-12-18T14:00:00Z'},0],
 ['just before due',{now:'2026-12-18T16:04:59Z'},0],
 ['exactly due',{now:'2026-12-18T16:05:00Z'},1],
 ['after due',{now:'2026-12-18T18:00:00Z'},1],
 ['no subscriptions',{subs:[]},0],
 ['already delivered',{subs:[sub('a',{last_sent_for_date:'2026-12-18'})]},0],
 ['stopped',{subs:[sub('a',{stopped_for_date:'2026-12-18'})]},0],
 ['snoozed',{now:'2026-12-18T18:00:00Z',subs:[sub('a',{snooze_until:'2026-12-18T18:10:00Z'})]},0],
 ['snooze expired',{now:'2026-12-18T18:10:00Z',subs:[sub('a',{snooze_until:'2026-12-18T18:10:00Z'})]},1],
 ['missing timetable',{now:'2026-12-18T18:00:00Z',prayers:{}},0],
 ['invalid timetable',{now:'2026-12-18T18:00:00Z',prayers:{'12-18':{isha:'bad'}}},0],
 ['multiple eligible',{now:'2026-12-18T18:00:00Z',subs:[sub('a'),sub('b'),sub('c',{last_sent_for_date:'2026-12-18'})]},2],
 ['different zones / dates',{now:'2026-12-18T22:00:00Z',subs:[sub('a',{timezone:'UTC'}),sub('b',{timezone:'Asia/Baghdad'}),sub('c',{timezone:'America/Los_Angeles'})]},1],
 ['invalid timezone fallback',{now:'2026-12-18T21:00:00Z',subs:[sub('a',{timezone:'Invalid/Zone'})]},1],
 ['gone 404/410 and retryable 503',{now:'2026-12-18T18:00:00Z',subs:[sub('a'),sub('b'),sub('c'),sub('d')],failures:{a:404,b:410,c:503}},4],
 ['missing key when due',{now:'2026-12-18T18:00:00Z',config:{vapid_public_key:'fake-public'}},0],
 ['config error when due',{now:'2026-12-18T18:00:00Z',cfgError:true},0],
 ['invalid config when due',{now:'2026-12-18T18:00:00Z',invalidConfig:true},0],
 ['subscription read error',{subError:true},0]
];
let saved=0;
for(const [name,options,sends] of scenarios){
 const a=await execute(programs.original,options); const b=await execute(programs.index,options);
 assert.deepEqual(b.body,a.body,name+' response');
 assert.equal(b.status,a.status,name+' status');
 const meaningful=x=>x.effects.filter(e=>e.kind!=='vapid');
 assert.deepEqual(meaningful(b),meaningful(a),name+' delivery and mutations');
 assert.equal(b.effects.filter(e=>e.kind==='send').length,sends,name+' sends');
 if(!options.cfgError && !options.invalidConfig && options.config===undefined) assert.deepEqual(b.reads.filter(t=>t!=='push_settings'),a.reads.filter(t=>t!=='push_settings'),name+' subscription and day reads');
 assert.ok(b.reads.filter(t=>t==='push_settings').length<=1,name+' config once at most');
 if(sends) assert.equal(b.reads.filter(t=>t==='push_settings').length,1,name+' fresh config');
 saved+=a.reads.length-b.reads.length;
 console.log('PASS',name,'reads',a.reads.length,'->',b.reads.length);
}
for(const [name,config] of [['idle missing key',{}],['idle missing row',null]]){
 const a=await execute(programs.original,{config});const b=await execute(programs.index,{config});
 assert.equal(a.body.skipped,'vapid-not-ready');assert.deepEqual(b.body,{ok:true,sent:0,removed:0,checked:1});
 assert.equal(b.effects.length,0);assert.ok(!b.reads.includes('push_settings'));console.log('PASS',name,'intentional idle status change; no notification');
}
console.log('PASS',scenarios.length+2,'scenarios; saved',saved,'reads in parity scenarios');
