"""Scoped main-only Friday settings; signed pilot snapshot stays immutable."""
import json
PATCHES=json.loads("{\"js/adhan-core.js\":[[\"if(raw?.quietTiming==='custom')d.quietTiming='custom';return d;\",\"if(['custom','first','dhuhr'].includes(raw?.quietTiming))d.quietTiming=raw.quietTiming;const q=Number(raw?.quietMinutes);d.quietMinutes=Number.isFinite(q)&&q>0?Math.max(1,Math.min(360,Math.floor(q))):0;return d;\"],[\"return {first:at-15*60000,second:at,start:at-(15+f.reminder)*60000,end:at+f.sermon*60000,quietStart:at-(15+(f.quietTiming==='custom'?f.quietBefore:15))*60000};\",\"const quietStart=f.quietTiming==='dhuhr'?at:f.quietTiming==='first'?at-15*60000:at-(15+(f.quietTiming==='custom'?f.quietBefore:15))*60000;return {first:at-15*60000,second:at,start:at-(15+f.reminder)*60000,end:at+f.sermon*60000,quietStart,quietEnd:f.quietMinutes>0?quietStart+f.quietMinutes*60000:at+f.sermon*60000};\"],[\"+now<t.end?{prayerId:'friday',start:t.quietStart,end:t.end}\",\"+now<t.quietEnd?{prayerId:'friday',start:t.quietStart,end:t.quietEnd}\"]],\"js/adhan-settings.js\":[[\"<option value=\\\"custom\\\" ${f.quietTiming==='custom'?'selected':''}>وقت مخصص قبل الأذان الأول</option>\",\"<option value=\\\"first\\\" ${f.quietTiming==='first'?'selected':''}>عند الأذان الأول</option><option value=\\\"dhuhr\\\" ${f.quietTiming==='dhuhr'?'selected':''}>حسب وقت الظهر الاعتيادي</option><option value=\\\"custom\\\" ${f.quietTiming==='custom'?'selected':''}>وقت مخصص قبل الأذان الأول</option>\"],[\"</fieldset><p class=\\\"ad-note\\\">ينتهي الصامت بانتهاء مدة الخطبة ويُستعاد وضع الهاتف السابق.\",\"<label>مدة الصامت (دقيقة)<input type=\\\"number\\\" data-friday=\\\"quietMinutes\\\" min=\\\"1\\\" max=\\\"360\\\" step=\\\"1\\\" value=\\\"${f.quietMinutes||f.sermon+(f.quietTiming==='dhuhr'?0:f.quietTiming==='first'?15:15+(f.quietTiming==='custom'?f.quietBefore:15))}\\\"></label></fieldset><p class=\\\"ad-note\\\">تنتهي مدة الصامت بشكل مستقل عن عداد الخطبة ويُستعاد وضع الهاتف السابق.\"],[\"إذا اجتمع الصامت وعدم الإزعاج يلزم تفعيل الخيارين معاً.\",\"إذا اجتمع الصامت وعدم الإزعاج يلزم تفعيل الخيارين معاً. الصامت المجدول للصلاة له الأولوية ويمنع الصوت خلال مدته.\"]]}")
def apply(release,bundle):
    for name,pairs in PATCHES.items():
        before=release[name].decode("utf-8")
        after=before
        for old,new in pairs:
            assert after.count(old)==1, (name,old)
            after=after.replace(old,new)
        release[name]=after.encode("utf-8")
        assert bundle.count(before.strip())==1, name
        bundle=bundle.replace(before.strip(),after.strip())
    return bundle
