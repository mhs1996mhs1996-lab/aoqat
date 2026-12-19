package com.aoqat.calendar

import android.app.Activity
import android.app.AlertDialog
import android.content.*
import android.os.Build
import android.util.AtomicFile
import org.json.*
import java.io.File
import java.net.URL
import javax.net.ssl.HttpsURLConnection
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/** Opt-in native update reports. Never affects prayer functionality or update authorization. */
internal object NativeUpdateReports {
    private const val endpoint="https://ytdvhiijxxaqofduorwm.supabase.co/rest/v1/rpc/"
    internal const val apiKey="sb_publishable_dQRoxdwRJDDgWLze1U4ZqA_aaVlKC-1"
    private val worker=Executors.newSingleThreadExecutor()
    private val flushing=AtomicBoolean(false)
    private var lastAttempt=0L
    @Volatile private var retryDelay=60000L
    private var consentDialog: java.lang.ref.WeakReference<AlertDialog>?=null
    private fun consentPrefs(c:Context)=c.getSharedPreferences("native_report_consent_v3",Context.MODE_PRIVATE)
    private fun choice(c:Context,value:String){consentPrefs(c).edit().putString("decision",value).apply()}
    private fun registrationStatus(c:Context):String{
        val o=synchronized(this){read(c)}?:return "متوقفة"
        if(!o.optBoolean("autoEnroll"))return "مشاركة سابقة؛ التسجيل التلقائي غير مفعّل"
        if(!o.optBoolean("registered"))return "تمت الموافقة؛ التسجيل بانتظار تأكيد الخادم"
        if(o.optInt("registeredBuild")!=current(c))return "تم تسجيل الجهاز؛ تحديث رقم البناء قيد الانتظار"
        return "تم تسجيل الجهاز لدى الخادم"
    }
    private fun accept(a:Activity){
        try{
            enable(a);choice(a,"accepted");flush(a,true)
            android.widget.Toast.makeText(a,"تم تفعيل المشاركة؛ التسجيل تلقائي عند الاتصال.",android.widget.Toast.LENGTH_SHORT).show()
        }catch(_:Exception){
            android.widget.Toast.makeText(a,"تعذر حفظ الموافقة. حاول مجدداً.",android.widget.Toast.LENGTH_SHORT).show()
        }
    }
    private const val CONSENT="بموافقتك فقط: نرسل نوع الجهاز وإصدار أندرويد ورقم البناء وحالات التحديث ورمز الخطأ بمعرّف تثبيت عشوائي، دون اسم أو موقع أو محفوظات القرآن. يتم التسجيل تلقائياً دون إرسال رمز للمالك. المشاركة اختيارية ويمكن إيقافها أو طلب حذف التقارير. تعمل الصلاة والتحديثات بدونها."
    private fun store(c:Context)=AtomicFile(File(c.noBackupFilesDir,"native-update-reports-v1.json"))
    private fun hash(s:String)=MessageDigest.getInstance("SHA-256").digest(s.toByteArray(Charsets.UTF_8)).joinToString(""){"%02x".format(it.toInt() and 255)}
    private fun secret()=ByteArray(32).also{SecureRandom().nextBytes(it)}.joinToString(""){"%02x".format(it.toInt() and 255)}
    private fun current(c:Context)=c.packageManager.getPackageInfo(c.packageName,0).versionCode
    private fun read(c:Context):JSONObject?=try{JSONObject(String(store(c).readFully(),Charsets.UTF_8))}catch(_:Exception){null}
    private fun write(c:Context,o:JSONObject){
        val f=store(c);val out=f.startWrite()
        try{out.write(o.toString().toByteArray(Charsets.UTF_8));f.finishWrite(out)}catch(e:Exception){f.failWrite(out);throw e}
    }
    @Synchronized fun enabled(c:Context)=NativeDeltaFeed.allowed(c)&&read(c)!=null
    @Synchronized private fun enable(c:Context):JSONObject{
        require(NativeDeltaFeed.allowed(c))
        return (read(c)?:JSONObject().put("id",UUID.randomUUID().toString()).put("secret",secret()).put("seq",0).put("queue",JSONArray()))
            .put("autoEnroll",true).also{write(c,it)}
    }
    @Synchronized private fun disable(c:Context){
        val old=read(c)
        choice(c,"declined");store(c).delete()
        OwnerPrivateTest.clearGroupNotice(c)
        if(old?.optBoolean("testGroup")==true){
            val body=JSONObject().put("p_id",old.getString("id")).put("p_secret",old.getString("secret")).put("p_allow",false)
            worker.execute{try{send(body,"aoqat_group_consent_set")}catch(_:Exception){}}
        }
    }
    @Synchronized internal fun groupIdentity(c:Context):JSONObject?{
        if(!NativeDeltaFeed.allowed(c))return null
        val o=read(c)?:return null
        if(!o.optBoolean("testGroup")||!o.optBoolean("registered")||o.optInt("registeredBuild")!=current(c))return null
        return JSONObject().put("p_id",o.getString("id")).put("p_secret",o.getString("secret"))
    }
    private fun testGroupSettings(a:Activity){
        if(!enabled(a))return
        val active=synchronized(this){read(a)?.optBoolean("testGroup")==true}
        AlertDialog.Builder(a).setTitle("المشاركة في اختبار التحديثات")
            .setMessage(if(active)"مفعلة. قد يختارك مالك التطبيق لاستلام تحديث موقّع مبكراً. يمكنك الإيقاف في أي وقت." else "اختياري: تسمح للمالك باختيار هذا الجهاز لاختبار تحديثات موقعة قبل التعميم. لا يثبت أي تحديث دون تأكيد Android. رفض الاختبار لا يمنع التحديثات العامة أو الصلاة.")
            .setNegativeButton("إغلاق",null)
            .setPositiveButton(if(active)"إيقاف الاختبار" else "أوافق على الاختبار"){_,_->
                val old=synchronized(this){read(a)}?:return@setPositiveButton
                if(active){
                    synchronized(this){val current=read(a);if(current?.optString("id")==old.optString("id")){current.put("testGroup",false);write(a,current)}}
                    OwnerPrivateTest.clearGroupNotice(a)
                }
                worker.execute{
                    val ok=try{
                        if(!active&&!ensureRegistration(a))false else send(JSONObject().put("p_id",old.getString("id")).put("p_secret",old.getString("secret")).put("p_allow",!active),"aoqat_group_consent_set")
                    }catch(_:Exception){false}
                    if(ok&&!active)synchronized(this){
                        val current=read(a)
                        if(current?.optString("id")==old.optString("id")){current.put("testGroup",true);write(a,current)}
                    }
                    if(ok&&!active)OwnerPrivateTest.schedule(a)
                    a.runOnUiThread{if(!a.isFinishing&&!a.isDestroyed)AlertDialog.Builder(a)
                        .setMessage(if(ok){if(active)"تم إيقاف الاختبار وإلغاء اختيار الجهاز." else "تم تسجيل الموافقة؛ يستطيع المالك اختيار هذا الجهاز."}else if(active)"أوقف الاستقبال محلياً؛ تعذر تأكيد الإلغاء من الخادم." else "تعذر تسجيل الموافقة؛ تحقق من الاتصال وأعد المحاولة.")
                        .setPositiveButton("إغلاق",null).show()}
                }
            }.show()
    }
    fun settings(a:Activity){
        if(!NativeDeltaFeed.allowed(a))return
        val active=enabled(a)
        val d=AlertDialog.Builder(a).setTitle("تقارير التحديثات الاختيارية")
            .setMessage(CONSENT+"\n\nالحالة: "+registrationStatus(a))
            .setNegativeButton("إغلاق",null)
        if(active)d.setNeutralButton("إيقاف المشاركة"){_,_->withdrawDialog(a)}.setPositiveButton("إدارة التقارير"){_,_->management(a)}
        else d.setPositiveButton("أوافق وأفعّل"){_,_->accept(a)}
        d.show()
    }
    fun maybeAsk(a:Activity){
        if(!NativeDeltaFeed.allowed(a)||a.isFinishing||a.isDestroyed||!a.hasWindowFocus())return
        val state=synchronized(this){read(a)}
        if(state?.optBoolean("autoEnroll")==true){flush(a);return}
        if(consentPrefs(a).getString("decision","")=="declined")return
        // Preserve earlier refusals. Existing manual pairing needs fresh consent
        // for automatic registration; keep the same installation ID.
        if(state==null&&a.getSharedPreferences("native_report_consent_v2",Context.MODE_PRIVATE).getBoolean("asked",false))return
        if(consentDialog?.get()?.isShowing==true)return
        val message=if(state==null)
            "هل توافق على مشاركة تقارير فنية لتحسين التطبيق؟\n\n"+CONSENT
            else "لتبسيط مشاركة التقارير، هل توافق على التسجيل التلقائي بدلاً من الربط اليدوي؟\n\n"+CONSENT
        val dialog=AlertDialog.Builder(a).setTitle("ساهم في تحسين التطبيق")
            .setMessage(message)
            .setNegativeButton("لا أوافق"){_,_->choice(a,"declined")}
            .setPositiveButton("أوافق"){_,_->accept(a)}
            .setCancelable(false).create()
        consentDialog=java.lang.ref.WeakReference(dialog)
        dialog.setOnDismissListener{consentDialog=null}
        dialog.show()
    }
    private fun management(a:Activity){
        val automatic=synchronized(this){read(a)?.optBoolean("autoEnroll")==true}
        val options=if(automatic)arrayOf("حالة التسجيل","إرسال بلاغ فني","إعادة محاولة إرسال التقارير","المشاركة في اختبار التحديثات") else arrayOf("تفعيل الربط التلقائي","إرسال بلاغ فني","إعادة محاولة إرسال التقارير")
        AlertDialog.Builder(a).setTitle("إدارة التقارير").setItems(options){_,i->when(i){
            0->if(automatic){
                AlertDialog.Builder(a).setMessage(registrationStatus(a)).setPositiveButton("إغلاق",null).show()
                flush(a,true)
            }else AlertDialog.Builder(a).setMessage(CONSENT).setNegativeButton("إلغاء",null).setPositiveButton("أوافق"){_,_->accept(a)}.show()
            1->feedback(a);2->flush(a,true);3->testGroupSettings(a)}}.setNegativeButton("إغلاق",null).show()
    }
    private fun feedback(a:Activity){
        if(!enabled(a))return
        val field=android.widget.EditText(a).apply{hint="اكتب المشكلة الفنية فقط";inputType=android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE;minLines=3;filters=arrayOf(android.text.InputFilter.LengthFilter(1000))}
        val id=UUID.randomUUID().toString()
        val dialog=AlertDialog.Builder(a).setTitle("بلاغ فني اختياري").setMessage("لا تكتب اسمك أو رقم الهاتف أو كلمات المرور. سيصل النص ورقم البناء إلى مالك التطبيق.").setView(field).setNegativeButton("إلغاء",null).setPositiveButton("إرسال",null).create()
        dialog.setOnShowListener{
            val b=dialog.getButton(AlertDialog.BUTTON_POSITIVE)
            b.setOnClickListener{
                val message=field.text.toString().trim();if(message.isEmpty()){field.error="اكتب المشكلة";return@setOnClickListener}
                val o=synchronized(this){read(a)}?:return@setOnClickListener
                val payload=JSONObject().put("p_id",o.getString("id")).put("p_secret",o.getString("secret")).put("p_feedback",id).put("p_channel","production").put("p_build",current(a)).put("p_category","other").put("p_message",message)
                field.isEnabled=false;b.isEnabled=false
                worker.execute{
                    val ok=try{enabled(a)&&ensureRegistration(a.applicationContext)&&send(payload,"aoqat_update_feedback_submit")}catch(_:Exception){false}
                    a.runOnUiThread{if(!a.isFinishing&&!a.isDestroyed&&dialog.isShowing){if(ok){dialog.dismiss();android.widget.Toast.makeText(a,"تم استلام البلاغ",android.widget.Toast.LENGTH_SHORT).show()}else{b.isEnabled=true;field.error="تعذر تأكيد الاستلام. أعد المحاولة بنفس النص بعد التأكد من الاتصال."}}}
                }
            }
        };dialog.show()
    }
    private fun withdrawDialog(a:Activity){
        val o=synchronized(this){read(a)}?:return
        AlertDialog.Builder(a).setTitle("إيقاف تقارير التحديثات").setMessage("اختر حذف التقارير السابقة من الخادم وإيقاف المشاركة، أو الإيقاف المحلي فقط. الحذف النهائي يحتاج اتصالاً بالخادم.").setNegativeButton("إلغاء",null)
            .setNeutralButton("إيقاف محلي فقط"){_,_->disable(a)}
            .setPositiveButton("حذف من الخادم"){_,_->
                worker.execute{
                    val ok=try{send(JSONObject().put("p_id",o.getString("id")).put("p_secret",o.getString("secret")),"aoqat_update_withdraw")}catch(_:Exception){false}
                    if(ok)synchronized(this){if(read(a)?.optString("id")==o.optString("id"))disable(a)}
                    a.runOnUiThread{if(!a.isFinishing&&!a.isDestroyed)AlertDialog.Builder(a).setMessage(if(ok)"تم حذف التقارير وإيقاف المشاركة." else "تعذر تأكيد الحذف. أعد المحاولة أو اختر الإيقاف المحلي فقط.").setPositiveButton("إغلاق",null).show()}
                }
            }.show()
    }
    private fun pairCode(a:Activity){
        val o=synchronized(this){read(a)}?:return
        val code="production:"+o.getString("id")+":"+hash(o.getString("secret"))
        AlertDialog.Builder(a).setTitle("رمز الربط للمالك").setMessage(code).setNegativeButton("إغلاق",null)
            .setPositiveButton("نسخ"){_,_->(a.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("AOQAT",code));flush(a,true)}.show()
    }
    private fun append(c:Context,o:JSONObject,base:Int,target:Int,state:String,error:String=""){
        if(base<160||target<=base||target>999999)return
        if(state=="detected"||state=="notified"){
            val key=if(state=="detected")"seenTargets" else "seenNotified"
            val seen=o.optJSONArray(key)?:JSONArray()
            if((0 until seen.length()).any{seen.optInt(it)==target})return
            if(seen.length()>=64)seen.remove(0)
            seen.put(target);o.put(key,seen)
        }
        val seq=o.optLong("seq")+1
        val q=o.getJSONArray("queue")
        // Keep most recent bounded events if offline for a long period.
        if(q.length()>=128)q.remove(0)
        q.put(JSONObject().put("channel","production").put("event_sequence",seq).put("base_build",base).put("target_build",target)
            .put("installed_build",current(c)).put("state",state).put("error_code",error)
            .put("device_model",("${Build.MANUFACTURER} ${Build.MODEL}").take(100)).put("android_sdk",Build.VERSION.SDK_INT))
        o.put("seq",seq);write(c,o)
    }
    fun record(c:Context,base:Int,target:Int,state:String,error:String=""){
        try{
            synchronized(this){
                if(!NativeDeltaFeed.allowed(c))return
                val o=read(c)?:return
                append(c,o,base,target,state,error)
            }
            flush(c)
        }catch(_:Exception){}
    }
    fun pending(c:Context,base:Int,target:Int,sha:String){
        try{
            synchronized(this){
                if(!NativeDeltaFeed.allowed(c))return
                val o=read(c)?:return
                if(!sha.matches(Regex("[0-9a-f]{64}")))return
                o.put("pending",JSONObject().put("base",base).put("target",target).put("sha",sha))
                append(c,o,base,target,"awaiting_install")
            }
            flush(c)
        }catch(_:Exception){}
    }
    fun reconcile(c:Context){
        if(!enabled(c)||synchronized(this){read(c)?.optJSONObject("pending")==null})return
        val ctx=c.applicationContext
        worker.execute{
            try{
                val p=synchronized(this){read(ctx)?.optJSONObject("pending")}?:return@execute
                val base=p.getInt("base");val target=p.getInt("target");val installed=current(ctx)
                if(installed<target)return@execute
                val matches=installed==target&&ctx.applicationInfo.splitSourceDirs.isNullOrEmpty()&&NativeDeltaCodec.hash(File(ctx.applicationInfo.sourceDir))==p.getString("sha")
                synchronized(this){
                    val o=read(ctx)?:return@synchronized
                    if(o.optJSONObject("pending")?.toString()!=p.toString())return@synchronized
                    o.remove("pending");append(ctx,o,base,target,if(matches)"installed" else "unknown",if(matches)"" else "UNKNOWN")
                }
            }catch(_:Exception){}finally{flush(ctx)}
        }
    }
    private fun registrationDue(o:JSONObject,build:Int,now:Long):Boolean{
        if(!o.optBoolean("autoEnroll"))return false
        val rapid=o.optBoolean("testGroup")||(o.optJSONArray("queue")?.length()?:0)>0
        return ReportSyncPolicy.registrationDue(o.optBoolean("registered"),o.optInt("registeredBuild"),build,o.optLong("registeredAt"),now,rapid)
    }
    fun flush(c:Context,force:Boolean=false){
        if(!NativeDeltaFeed.allowed(c))return
        synchronized(this){
            val state=read(c)?:return
            // No pending report and no registration due: do not even start a worker.
            if(!force&&state.getJSONArray("queue").length()==0&&!registrationDue(state,current(c),System.currentTimeMillis()))return
            val now=android.os.SystemClock.elapsedRealtime()
            if(!force&&lastAttempt!=0L&&now-lastAttempt<retryDelay)return
            if(!flushing.compareAndSet(false,true))return
            lastAttempt=now
        }
        val ctx=c.applicationContext
        worker.execute{
            var failed=false
            try{
                if(!ensureRegistration(ctx)){failed=true;return@execute}
                var budget=128
                var batchAvailable=true
                while(budget>0){
                    val o=synchronized(this){read(ctx)}?:return@execute
                    val q=o.getJSONArray("queue")
                    if(q.length()==0)return@execute
                    val count=ReportSyncPolicy.batchSize(q.length(),budget,batchAvailable)
                    val events=(0 until count).map{q.getJSONObject(it)}
                    val identity=JSONObject().put("p_id",o.getString("id")).put("p_secret",o.getString("secret"))
                    val accepted=if(count>1){
                        val receipt=sendBatch(identity.put("p_events",JSONArray(events)),count)
                        // A missing NEW route is the only fallback. Existing server/clients keep working.
                        if(receipt==null){batchAvailable=false;continue}
                        receipt
                    }else{
                        if(!send(identity.put("p_event",events[0]))){failed=true;return@execute}
                        1
                    }
                    if(accepted>0&&!acknowledge(ctx,o.getString("id"),events,accepted))return@execute
                    budget-=accepted
                    // The server confirms an ordered prefix only. Keep all unconfirmed events.
                    if(accepted<count){failed=true;return@execute}
                }
            }catch(_:Exception){failed=true}finally{
                retryDelay=if(failed)(retryDelay*2).coerceAtMost(30L*60*1000) else 60000L
                flushing.set(false)
            }
        }
    }
    private fun ensureRegistration(c:Context):Boolean{
        val o=synchronized(this){read(c)}?:return false
        if(!o.optBoolean("autoEnroll"))return true // preserve existing owner-paired consent
        val now=System.currentTimeMillis();val build=current(c)
        if(!registrationDue(o,build,now))return true
        val payload=JSONObject().put("p_id",o.getString("id")).put("p_secret",o.getString("secret"))
            .put("p_build",build).put("p_model",("${Build.MANUFACTURER} ${Build.MODEL}").take(100))
            .put("p_sdk",Build.VERSION.SDK_INT).put("p_create",!o.optBoolean("registered"))
        if(!send(payload,"aoqat_update_enroll"))return false
        synchronized(this){
            val latest=read(c)?:return false
            if(latest.getString("id")!=o.getString("id"))return false
            latest.put("registered",true).put("registeredBuild",build).put("registeredAt",now);write(c,latest)
        }
        return true
    }
    private fun acknowledge(c:Context,id:String,events:List<JSONObject>,count:Int):Boolean{
        val confirmed=ReportSyncPolicy.confirmedSequences(events.map{it.getLong("event_sequence")},count)
        synchronized(this){
            val latest=read(c)?:return false
            if(latest.getString("id")!=id)return false
            val q=latest.getJSONArray("queue")
            val retained=JSONArray()
            for(i in 0 until q.length()){
                val event=q.getJSONObject(i)
                if(event.getLong("event_sequence") !in confirmed)retained.put(event)
            }
            latest.put("queue",retained);write(c,latest)
        }
        return true
    }

    /** Only a not-yet-deployed endpoint may fall back. Transport failures retain the queue. */
    private fun sendBatch(o:JSONObject,count:Int):Int?{
        val c=URL(endpoint+"aoqat_update_submit_batch").openConnection() as HttpsURLConnection
        try{
            c.instanceFollowRedirects=false;c.connectTimeout=8000;c.readTimeout=8000;c.requestMethod="POST";c.doOutput=true
            c.setRequestProperty("apikey",apiKey);c.setRequestProperty("Content-Type","application/json")
            c.outputStream.use{it.write(o.toString().toByteArray(Charsets.UTF_8))}
            val status=c.responseCode
            if(status==404||status==405)return null
            if(status!=200)throw java.io.IOException("Report batch unavailable")
            val response=c.inputStream.bufferedReader().use{it.readLine()}?:""
            return ReportSyncPolicy.receipt(response,count)?:throw java.io.IOException("Invalid report acknowledgment")
        }finally{c.disconnect()}
    }
    private fun send(o:JSONObject,route:String="aoqat_update_submit"):Boolean{
        require(route in setOf("aoqat_update_submit","aoqat_update_feedback_submit","aoqat_update_withdraw","aoqat_update_enroll","aoqat_group_consent_set"))
        val c=URL(endpoint+route).openConnection() as HttpsURLConnection
        try{
            c.instanceFollowRedirects=false;c.connectTimeout=8000;c.readTimeout=8000;c.requestMethod="POST";c.doOutput=true
            c.setRequestProperty("apikey",apiKey);c.setRequestProperty("Content-Type","application/json")
            c.outputStream.use{it.write(o.toString().toByteArray(Charsets.UTF_8))}
            if(c.responseCode!=200)return false
            return c.inputStream.bufferedReader().use{it.readLine()=="true"}
        }finally{c.disconnect()}
    }
}
