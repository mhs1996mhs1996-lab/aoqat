import "jsr:@supabase/functions-js/edge-runtime.d.ts";
import { createClient } from "jsr:@supabase/supabase-js@2";
import webpush from "npm:web-push@3.6.7";

const headers={"Content-Type":"application/json"};
// One initial attempt plus three retries per local calendar day.
const MAX_ATTEMPTS=4;
// The dispatcher runs every five minutes. Prevent concurrent/early duplicate claims.
const MIN_ATTEMPT_GAP_MS=4*60*1000;
const client=createClient(Deno.env.get("SUPABASE_URL")!,Deno.env.get("SUPABASE_SERVICE_ROLE_KEY")!,{auth:{persistSession:false}});

function localParts(tz:string){
  const now=new Date();
  try{
    const parts=new Intl.DateTimeFormat("en-US",{timeZone:tz,year:"numeric",month:"2-digit",day:"2-digit",hour:"2-digit",minute:"2-digit",hourCycle:"h23"}).formatToParts(now);
    const m:any={};parts.forEach(p=>{if(p.type!=="literal")m[p.type]=p.value;});
    return {year:Number(m.year),month:Number(m.month),day:Number(m.day),hour:Number(m.hour),minute:Number(m.minute),date:`${m.year}-${m.month}-${m.day}`};
  }catch{
    return {year:now.getFullYear(),month:now.getMonth()+1,day:now.getDate(),hour:now.getHours(),minute:now.getMinutes(),date:now.toISOString().slice(0,10)};
  }
}
function parseIsha(v:any){const m=String(v||"").trim().match(/^(\d{1,2}):(\d{2})/);if(!m)return null;let h=Number(m[1]);const min=Number(m[2]);if(h<12)h+=12;return h*60+min;}

Deno.serve(async _req=>{
  try{
    const {data:subs,error:subsErr}=await client.from("push_subscriptions").select("id,endpoint,p256dh,auth,timezone,snooze_until,stopped_for_date,last_sent_for_date,updated_at,web_dispatch_attempt_date,web_dispatch_attempt_count,web_dispatch_attempt_at").eq("enabled",true);
    if(subsErr)throw subsErr;
    const prayerCache=new Map<string,any>();let sent=0,removed=0,retryLimited=0;
    // Load the current VAPID configuration only when the first notification is due.
    let vapidReady=false;

    for(const sub of subs||[]){
      const lp=localParts(sub.timezone||"UTC");
      if(sub.stopped_for_date===lp.date)continue;
      if(sub.last_sent_for_date===lp.date)continue;
      if(sub.snooze_until&&new Date(sub.snooze_until).getTime()>Date.now())continue;
      const attempts=sub.web_dispatch_attempt_date===lp.date?Number(sub.web_dispatch_attempt_count):0;
      if(attempts>=MAX_ATTEMPTS){retryLimited++;continue;}
      if(sub.web_dispatch_attempt_date===lp.date&&sub.web_dispatch_attempt_at&&Date.now()-new Date(sub.web_dispatch_attempt_at).getTime()<MIN_ATTEMPT_GAP_MS)continue;
      const key=`${lp.month}-${lp.day}`;
      let row=prayerCache.get(key);
      if(row===undefined){const {data}=await client.from("annual_prayer_times").select("isha").eq("gregorian_month",lp.month).eq("gregorian_day",lp.day).limit(1).maybeSingle();row=data||null;prayerCache.set(key,row);}
      if(!row)continue;
      const isha=parseIsha(row.isha);if(isha==null)continue;
      if(lp.hour*60+lp.minute<isha+35)continue;

      if(!vapidReady){
        const {data:cfg,error:cfgErr}=await client.from("push_settings").select("vapid_public_key,vapid_private_key,vapid_subject").eq("id",1).single();
        if(cfgErr)throw cfgErr;
        if(!cfg?.vapid_public_key||!cfg?.vapid_private_key)return new Response(JSON.stringify({ok:true,skipped:"vapid-not-ready"}),{headers});
        webpush.setVapidDetails(cfg.vapid_subject||"mailto:admin@aoqat.app",cfg.vapid_public_key,cfg.vapid_private_key);
        vapidReady=true;
      }

      // Persist the claim before sending. The conditional update is atomic, so two
      // overlapping workers with the same snapshot cannot claim the same attempt.
      const claimAt=new Date().toISOString();
      let claim=client.from("push_subscriptions").update({web_dispatch_attempt_date:lp.date,web_dispatch_attempt_count:attempts+1,web_dispatch_attempt_at:claimAt}).eq("id",sub.id).eq("enabled",true).eq("updated_at",sub.updated_at).eq("web_dispatch_attempt_count",sub.web_dispatch_attempt_count);
      for(const field of ["web_dispatch_attempt_date","web_dispatch_attempt_at","last_sent_for_date","stopped_for_date","snooze_until"] as const){
        claim=sub[field]==null?claim.is(field,null):claim.eq(field,sub[field]);
      }
      const {data:claimed,error:claimError}=await claim.select("id");
      if(claimError){console.error("push retry claim failed",claimError.code||"unknown");continue;}
      if(!claimed?.length)continue;

      const payload=JSON.stringify({title:"⏰ مواقيت الغد جاهزة",body:"تم تبديل التوقيت إلى اليوم التالي. انشر المواقيت.",tag:"prayer-tomorrow-publish-alarm",requireInteraction:true,data:{kind:"tomorrow-publish-alarm",url:"/"},actions:[{action:"snooze",title:"غفوة 10 دقائق"},{action:"stop",title:"إيقاف التنبيه"}]});
      try{
        await webpush.sendNotification({endpoint:sub.endpoint,keys:{p256dh:sub.p256dh,auth:sub.auth}},payload,{TTL:3600,urgency:"high"});
        const {error:sentError}=await client.from("push_subscriptions").update({last_sent_for_date:lp.date,snooze_until:null,updated_at:new Date().toISOString(),web_dispatch_attempt_date:null,web_dispatch_attempt_count:0,web_dispatch_attempt_at:null}).eq("id",sub.id).eq("web_dispatch_attempt_at",claimAt);
        if(sentError)console.error("push success state write failed",sentError.code||"unknown");
        sent++;
      }catch(err:any){
        const status=Number(err?.statusCode||err?.status||0);
        if(status===404||status===410){await client.from("push_subscriptions").delete().eq("id",sub.id);removed++;}
        else console.error("push failed",status,String(err?.message||err));
      }
    }
    return new Response(JSON.stringify({ok:true,sent,removed,checked:(subs||[]).length,retryLimited}),{headers});
  }catch(error){console.error(error);return new Response(JSON.stringify({ok:false,error:String(error?.message||error)}),{status:500,headers});}
});