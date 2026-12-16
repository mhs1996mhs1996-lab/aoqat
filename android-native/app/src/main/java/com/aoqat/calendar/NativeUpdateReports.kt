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
    private var consentDialog: java.lang.ref.WeakReference<AlertDialog>?=null
    private fun consentPrefs(c:Context)=c.getSharedPreferences("pilot_native_report_consent_v1",Context.MODE_PRIVATE)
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
    private fun store(c:Context)=AtomicFile(File(c.noBackupFilesDir,"pilot-native-update-reports-v1.json"))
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
        choice(c,"declined");store(c).delete()
    }
    fun settings(a:Activity){
        if(!NativeDeltaFeed.allowed(a))return
        val active=enabled(a)
        val d=AlertDialog.Builder(a).setTitle("تقارير تحديثات التجريبية الاختيارية")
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
        if(state==null&&a.getSharedPreferences("pilot_native_report_consent_previous",Context.MODE_PRIVATE).getBoolean("asked",false))return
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
        val options=if(automatic)arrayOf("حالة التسجيل","إرسال بلاغ فني","إعادة محاولة إرسال التقارير") else arrayOf("تفعيل الربط التلقائي","إرسال بلاغ فني","إعادة محاولة إرسال التقارير")
        AlertDialog.Builder(a).setTitle("إدارة التقارير").setItems(options){_,i->when(i){
            0->if(automatic){
                AlertDialog.Builder(a).setMessage(registrationStatus(a)).setPositiveButton("إغلاق",null).show()
                flush(a,true)
            }else AlertDialog.Builder(a).setMessage(CONSENT).setNegativeButton("إلغاء",null).setPositiveButton("أوافق"){_,_->accept(a)}.show()
            1->feedback(a);2->flush(a,true)}}.setNegativeButton("إغلاق",null).show()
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
                val payload=JSONObject().put("p_id",o.getString("id")).put("p_secret",o.getString("secret")).put("p_feedback",id).put("p_channel","owner-pilot").put("p_build",current(a)).put("p_category","other").put("p_message",message)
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
        val code="owner-pilot:"+o.getString("id")+":"+hash(o.getString("secret"))
        AlertDialog.Builder(a).setTitle("رمز الربط للمالك").setMessage(code).setNegativeButton("إغلاق",null)
            .setPositiveButton("نسخ"){_,_->(a.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("AOQAT",code));flush(a,true)}.show()
    }
    private fun append(c:Context,o:JSONObject,base:Int,target:Int,state:String,error:String=""){
        if(base<183||target<=base||target>999999)return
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
        q.put(JSONObject().put("channel","owner-pilot").put("event_sequence",seq).put("base_build",base).put("target_build",target)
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
        if(!enabled(c))return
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
            }catch(_:Exception){}finally{flush(ctx,true)}
        }
    }
    fun flush(c:Context,force:Boolean=false){
        if(!enabled(c))return
        synchronized(this){
            val now=android.os.SystemClock.elapsedRealtime()
            if(!force&&lastAttempt!=0L&&now-lastAttempt<60000)return
            if(!flushing.compareAndSet(false,true))return
            lastAttempt=now
        }
        val ctx=c.applicationContext
        worker.execute{
            try{
                if(!ensureRegistration(ctx))return@execute
                repeat(128){
                    val o=synchronized(this){read(ctx)}?:return@execute
                    val event=o.getJSONArray("queue").optJSONObject(0)?:return@execute
                    val payload=JSONObject().put("p_id",o.getString("id")).put("p_secret",o.getString("secret")).put("p_event",event)
                    if(!send(payload))return@execute
                    synchronized(this){
                        val latest=read(ctx)?:return@synchronized
                        if(latest.getString("id")!=o.getString("id"))return@synchronized
                        val q=latest.getJSONArray("queue")
                        if(q.optJSONObject(0)?.optLong("event_sequence")==event.getLong("event_sequence")){q.remove(0);write(ctx,latest)}
                    }
                }
            }catch(_:Exception){}finally{flushing.set(false)}
        }
    }
    private fun ensureRegistration(c:Context):Boolean{
        val o=synchronized(this){read(c)}?:return false
        if(!o.optBoolean("autoEnroll"))return true // preserve existing owner-paired consent
        val now=System.currentTimeMillis();val build=current(c)
        if(o.optBoolean("registered")&&o.optInt("registeredBuild")==build&&now-o.optLong("registeredAt") in 0L..(6L*60*60*1000))return true
        val payload=JSONObject().put("p_id",o.getString("id")).put("p_secret",o.getString("secret"))
            .put("p_build",build).put("p_model",("${Build.MANUFACTURER} ${Build.MODEL}").take(100))
            .put("p_sdk",Build.VERSION.SDK_INT).put("p_create",!o.optBoolean("registered"))
        if(!send(payload,"aoqat_pilot_native_enroll"))return false
        synchronized(this){
            val latest=read(c)?:return false
            if(latest.getString("id")!=o.getString("id"))return false
            latest.put("registered",true).put("registeredBuild",build).put("registeredAt",now);write(c,latest)
        }
        return true
    }
    private fun send(o:JSONObject,route:String="aoqat_update_submit"):Boolean{
        require(route in setOf("aoqat_update_submit","aoqat_update_feedback_submit","aoqat_update_withdraw","aoqat_pilot_native_enroll"))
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
