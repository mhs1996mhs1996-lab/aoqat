package com.aoqat.calendar

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import org.json.JSONObject
import org.json.JSONArray
import java.io.File
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.KeyStore
import java.util.concurrent.Executors
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Pilot-only explicit consent. No account email, hardware ID, location, prayer
 * settings, or other personal data sent. No remote control of prayer logic. */
internal object PilotCloud {
    private const val ROOT="https://ytdvhiijxxaqofduorwm.supabase.co"
    private const val PUBLIC_KEY="sb_publishable_dQRoxdwRJDDgWLze1U4ZqA_aaVlKC-1"
    private const val ALIAS="aoqat_pilot_pair_v2"
    private val worker=Executors.newSingleThreadExecutor()
    private fun requirePilot(c:Context) {
        require(BuildConfig.OWNER_PILOT_ENABLED && c.packageName.endsWith(".ownerpilot"))
    }
    private fun stateFile(c:Context)=File(c.noBackupFilesDir,"pilot-cloud-pair-v2")
    private fun key():SecretKey{
        val ks=KeyStore.getInstance("AndroidKeyStore").apply{load(null)}
        (ks.getKey(ALIAS,null) as? SecretKey)?.let{return it}
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES,"AndroidKeyStore").apply{
            init(KeyGenParameterSpec.Builder(ALIAS,KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
        }.generateKey()
    }
    private fun load(c:Context):JSONObject?{
        requirePilot(c);val f=stateFile(c);if(!f.exists())return null
        val bytes=f.readBytes();require(bytes.size in 29..32768)
        val cipher=Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE,key(),GCMParameterSpec(128,bytes.copyOfRange(0,12)))
        return JSONObject(String(cipher.doFinal(bytes.copyOfRange(12,bytes.size)),Charsets.UTF_8))
    }
    private fun save(c:Context,s:JSONObject){
        requirePilot(c);val cipher=Cipher.getInstance("AES/GCM/NoPadding");cipher.init(Cipher.ENCRYPT_MODE,key())
        require(cipher.iv.size==12)
        val f=android.util.AtomicFile(stateFile(c));val out=f.startWrite()
        try{out.write(cipher.iv+cipher.doFinal(s.toString().toByteArray(Charsets.UTF_8)));f.finishWrite(out)}
        catch(e:Exception){f.failWrite(out);throw e}
    }
    private fun request(path:String,method:String="GET",jwt:String?=null,body:JSONObject?=null,prefer:String?=null):String{
        require(path=="/rest/v1/rpc/aoqat_pilot_submit"||
            path.startsWith("/rest/v1/aoqat_pilot_preview_feed?"))
        val c=URL(ROOT+path).openConnection() as HttpURLConnection
        try{
            c.instanceFollowRedirects=false;c.connectTimeout=8000;c.readTimeout=10000;c.requestMethod=method
            c.setRequestProperty("apikey",PUBLIC_KEY)
            if(jwt!=null)c.setRequestProperty("Authorization","Bearer "+jwt)
            if(prefer!=null)c.setRequestProperty("Prefer",prefer)
            if(body!=null){c.doOutput=true;c.setRequestProperty("Content-Type","application/json");c.outputStream.use{it.write(body.toString().toByteArray(Charsets.UTF_8))}}
            val code=c.responseCode;require(code in 200..299){"Cloud HTTP "+code}
            if(code==204)return ""
            return c.inputStream.use{input->ByteArrayOutputStream().use{out->
                val buf=ByteArray(8192);while(true){val n=input.read(buf);if(n<0)break;require(out.size()+n<=1024*1024);out.write(buf,0,n)}
                out.toString("UTF-8")
            }}
        }finally{c.disconnect()}
    }
    private fun hex(bytes:ByteArray)=bytes.joinToString(""){ "%02x".format(it.toInt() and 255) }
    private fun pairing(s:JSONObject):String=s.getString("id")+":"+hex(java.security.MessageDigest.getInstance("SHA-256").digest(s.getString("secret").toByteArray(Charsets.UTF_8)))
    private fun submit(s:JSONObject,action:String,extra:JSONObject=JSONObject()):Boolean{
        extra.put("p_device",s.getString("id")).put("p_secret",s.getString("secret")).put("p_action",action)
        return request("/rest/v1/rpc/aoqat_pilot_submit","POST",body=extra).trim()=="true"
    }
    private fun task(c:Context,callback:(String)->Unit,work:(Context)->String){
        val app=c.applicationContext
        worker.execute{val result=try{requirePilot(app);work(app)}catch(_:Exception){"تعذر الاتصال أو التسجيل. تحقق من إعدادات الخدمة واعتماد الجهاز. لم تتغير بيانات الصلاة."};callback(result)}
    }
    fun register(c:Context,cb:(String)->Unit)=task(c,cb){app->
        var s=load(app)
        if(s==null){
            val bytes=ByteArray(32);java.security.SecureRandom().nextBytes(bytes)
            s=JSONObject().put("id",java.util.UUID.randomUUID().toString()).put("secret",hex(bytes)).put("enabled",true)
            save(app,s)
        }else{s.put("enabled",true);save(app,s)}
        "رمز الربط: "+pairing(s)+"\nاضغط نسخ رمز الربط، ثم اعتمده في لوحة الإدارة B50 وأرسل التقرير."
    }
    fun status(c:Context,cb:(String)->Unit)=task(c,cb){app->
        val s=load(app);if(s==null)"المشاركة متوقفة. لا يوجد معرّف سحابي." else "المشاركة: "+(if(s.optBoolean("enabled"))"مفعّلة" else "متوقفة")+"\nرمز الربط: "+pairing(s)
    }
    private fun report(c:Context,s:JSONObject):String{
        if(!s.optBoolean("enabled"))return "المشاركة متوقفة."

        val build=c.packageManager.getPackageInfo(c.packageName,0).versionCode
        val p=c.getSharedPreferences("web_updates_v3_owner_pilot",Context.MODE_PRIVATE)
        val active=p.getString("active",null);val trial=p.getString("trial",null)
        val seq=if(active!=null&&active.matches(Regex("[a-f0-9]{64}"))&&p.getInt("build",-1)==build&&trial==null)try{
            val m=JSONObject(File(c.filesDir,"web-updates-v3-owner-pilot/"+active+"/verified-manifest.json").readText())
            require(m.getInt("nativeBuild")==build&&m.getString("channel")=="owner-pilot")
            m.getLong("sequence").coerceAtLeast(0)
        }catch(_:Exception){0L}else 0L
        val state=when{p.getString("pending",null)!=null||trial!=null->"pending";p.getString("blocked",null)!=null->"failed";seq>0->"applied";else->"none"}
        val body=JSONObject().put("p_build",build).put("p_seq",seq).put("p_status",state)
        if(!submit(s,"report",body))return "الجهاز غير معتمد بعد. انسخ رمز الربط واعتمده من لوحة الإدارة."
        s.put("lastSent",System.currentTimeMillis());save(c,s)
        return "✓ تم إرسال تقرير التجريبية B"+build+" · OTA "+seq+" · "+when(state){"applied"->"مستلم";"failed"->"فشل";"pending"->"قيد الانتظار";else->"لا تحديث"}
    }
    fun send(c:Context,cb:(String)->Unit)=task(c,cb){app->val s=load(app);if(s==null)"سجّل المشاركة أولاً." else report(app,s)}
    fun maybeSend(c:Context){
        if(!BuildConfig.OWNER_PILOT_ENABLED||!c.packageName.endsWith(".ownerpilot"))return
        val app=c.applicationContext
        worker.execute{
            try{
                val p=prefs(app)
                if(System.currentTimeMillis()-p.getLong("last_attempt",0)>120000L){
                    p.edit().putLong("last_attempt",System.currentTimeMillis()).apply()
                    val s=load(app)
                    if(s!=null&&s.optBoolean("enabled")&&System.currentTimeMillis()-s.optLong("lastSent")>=86400000L)report(app,s)
                    if(p.getBoolean("notices",false))pollNotices(app)
                }
            }catch(_:Exception){}
        }
        schedule(app)
    }
    fun copyCode(c:Context,cb:(String)->Unit)=task(c,cb){app->
        val s=load(app)
        if(s==null||!s.optBoolean("enabled"))"فعّل المشاركة أولاً." else{
            val code=pairing(s)
            android.os.Handler(android.os.Looper.getMainLooper()).post{
                app.getSystemService(android.content.ClipboardManager::class.java).setPrimaryClip(android.content.ClipData.newPlainText("رمز ربط التجريبية",code))
            }
            "تم نسخ رمز الربط. الصقه في زر اعتماد جهاز تجريبي بلوحة الإدارة B50."
        }
    }
    fun stop(c:Context,cb:(String)->Unit)=task(c,cb){app->
        val s=load(app)
        if(s==null)"المشاركة متوقفة." else{
            s.put("enabled",false);save(app,s)
            try{val removed=submit(s,"remove");if(removed){android.util.AtomicFile(stateFile(app)).delete();"تم إيقاف المشاركة وحذف التقرير والربط السحابي."}else{"تم إيقاف المشاركة محلياً؛ لم يؤكد الخادم وجود ربط مطابق لحذفه."}
            }catch(_:Exception){"تم إيقاف الإرسال محلياً. تعذر حذف التقرير السحابي؛ أعد المحاولة عند الاتصال."}
        }
    }
    private fun prefs(c:Context)=c.getSharedPreferences("pilot_notice_optin_v2",Context.MODE_PRIVATE)
    private const val CHANNEL="aoqat_pilot_cloud_messages_v2"
    private const val JOB=15092
    private fun manager(c:Context)=c.getSystemService(android.app.NotificationManager::class.java)
    private fun permitted(c:Context)=manager(c).areNotificationsEnabled()&&(android.os.Build.VERSION.SDK_INT<33||c.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)==android.content.pm.PackageManager.PERMISSION_GRANTED)
    fun schedule(c:Context){
        if(!BuildConfig.OWNER_PILOT_ENABLED||!c.packageName.endsWith(".ownerpilot"))return
        val scheduler=c.getSystemService(android.app.job.JobScheduler::class.java)
        if(!prefs(c).getBoolean("notices",false)){scheduler.cancel(JOB);return}
        if(scheduler.getPendingJob(JOB)==null)try{
            scheduler.schedule(android.app.job.JobInfo.Builder(JOB,android.content.ComponentName(c,PilotNoticeJob::class.java))
                .setRequiredNetworkType(android.app.job.JobInfo.NETWORK_TYPE_ANY).setPeriodic(15L*60*1000).setPersisted(true).build())
        }catch(_:Exception){}
    }
    fun enableNotices(c:Context,cb:(String)->Unit)=task(c,cb){app->
        if(!permitted(app))"فعّل إذن الإشعارات للتجريبية أولاً." else{
            val p=prefs(app)
            if(!p.getBoolean("notices",false))p.edit().putBoolean("notices",true).putLong("since",System.currentTimeMillis()).apply()
            schedule(app)
            "تم تفعيل إشعارات التجريبية الجديدة. الفحص عند فتح التطبيق ودورياً حسب أندرويد؛ ليس إرسالاً فورياً مضموناً."
        }
    }
    fun disableNotices(c:Context,cb:(String)->Unit)=task(c,cb){app->
        prefs(app).edit().putBoolean("notices",false).apply();schedule(app);"تم إيقاف إشعارات السحابة التجريبية."
    }
    private fun date(s:String)=try{java.time.OffsetDateTime.parse(s).atZoneSameInstant(java.time.ZoneId.of("Asia/Baghdad")).format(java.time.format.DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm"))}catch(_:Exception){s}
    private fun kind(k:String)=when(k){"announcement"->"إعلان";"notification"->"تنبيه";"prayer"->"مواقيت";"hijri"->"تاريخ هجري";else->"محتوى"}
    private fun label(k:String)=when(k){"title"->"العنوان";"body"->"النص";"date"->"التاريخ";"fajr"->"الفجر";"sunrise"->"الشروق";"dhuhr"->"الظهر";"asr"->"العصر";"maghrib"->"المغرب";"isha"->"العشاء";"year"->"السنة";"month"->"الشهر";"start_date"->"بداية الشهر";"source"->"المصدر";else->k}
    private fun feed():JSONArray=JSONArray(request("/rest/v1/aoqat_pilot_preview_feed?select=draft_id,kind,payload,published_at&order=published_at.desc&limit=50"))
    fun preview(c:Context,cb:(String)->Unit)=task(c,cb){_->
        val rows=feed()
        if(rows.length()==0)"لا يوجد محتوى معتمد للتجريبية." else buildString{
            append("محتوى التجريبية — لا تغيير للأذان أو المواقيت\n")
            for(i in 0 until rows.length()){
                val r=rows.getJSONObject(i);val p=r.getJSONObject("payload")
                append("\n").append(kind(r.getString("kind"))).append(" · ").append(date(r.getString("published_at"))).append("\n")
                for(k in listOf("title","body","date","fajr","sunrise","dhuhr","asr","maghrib","isha","year","month","start_date","source"))
                    if(p.has(k))append(label(k)).append(": ").append(p.optString(k)).append("\n")
            }
        }
    }
    private fun pollNotices(c:Context,stopped:()->Boolean={false}):String{
        requirePilot(c);val p=prefs(c)
        if(!p.getBoolean("notices",false))return "إشعارات التجريبية متوقفة."
        if(!permitted(c))return "إذن الإشعارات غير متاح."
        val nm=manager(c);nm.createNotificationChannel(android.app.NotificationChannel(CHANNEL,"إعلانات التجريبية",android.app.NotificationManager.IMPORTANCE_DEFAULT))
        if(nm.getNotificationChannel(CHANNEL).importance==android.app.NotificationManager.IMPORTANCE_NONE)return "قناة الإعلانات متوقفة."
        val rows=feed();val since=maxOf(p.getLong("since",System.currentTimeMillis()),System.currentTimeMillis()-7L*86400000L)
        val seen=HashSet(p.getStringSet("seen",emptySet())?:emptySet())
        val pending=HashSet(p.getStringSet("pending_ack",emptySet())?:emptySet())
        var count=0
        for(i in rows.length()-1 downTo 0){
            if(stopped()||!p.getBoolean("notices",false))break
            val row=rows.getJSONObject(i);val k=row.getString("kind")
            if(k!="announcement"&&k!="notification")continue
            val id=java.util.UUID.fromString(row.getString("draft_id")).toString()
            val time=java.time.OffsetDateTime.parse(row.getString("published_at")).toInstant().toEpochMilli()
            if(time<since||id in seen)continue
            val body=row.getJSONObject("payload");val title=body.optString("title").trim();val message=body.optString("body").trim()
            if(title.isEmpty()||message.isEmpty()||title.length>120||message.length>1500)continue
            val open=android.app.PendingIntent.getActivity(c,id.hashCode(),android.content.Intent(c,OwnerPilotActivity::class.java),android.app.PendingIntent.FLAG_UPDATE_CURRENT or android.app.PendingIntent.FLAG_IMMUTABLE)
            val notification=android.app.Notification.Builder(c,CHANNEL).setSmallIcon(android.R.drawable.ic_dialog_info)
                .setContentTitle(title).setContentText(message).setStyle(android.app.Notification.BigTextStyle().bigText(message))
                .setContentIntent(open).setAutoCancel(true).setOnlyAlertOnce(true).build()
            nm.notify("pilot-cloud:"+id,15093,notification)
            seen.add(id);count++
            if(load(c)?.optBoolean("enabled")==true)pending.add(id)
            p.edit().putStringSet("seen",HashSet(seen)).putStringSet("pending_ack",HashSet(pending)).commit()
        }
        // Retain all IDs for the current opt-in window; do not mark receipt as read.
        val s=load(c)
        if(s!=null&&s.optBoolean("enabled")){
            for(id in pending.toList().take(50)){
                if(stopped())break
                try{if(submit(s,"posted",JSONObject().put("p_notice",id)))pending.remove(id)}catch(_:Exception){break}
            }
        }else pending.clear()
        p.edit().putStringSet("pending_ack",pending).apply()
        return "تم فحص الإعلانات الجديدة. إشعارات أُنشئت: "+count
    }
    fun checkNotices(c:Context,cb:(String)->Unit)=task(c,cb){app->pollNotices(app)}
    fun job(c:Context,stopped:()->Boolean,done:()->Unit){
        worker.execute{try{requirePilot(c);if(!stopped())pollNotices(c,stopped)}catch(_:Exception){}finally{done()}}
    }
}
