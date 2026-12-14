package com.aoqat.calendar

import android.app.*
import android.app.job.*
import android.content.*
import android.os.Bundle
import android.util.AtomicFile
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import org.json.JSONObject
import org.json.JSONTokener
import java.io.*
import java.net.URL
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.UUID
import javax.net.ssl.HttpsURLConnection

/** A separate, explicit owner-only inbox. Never uses production rollout or report identity. */
internal object OwnerPrivateTest {
    private const val ROOT="https://ytdvhiijxxaqofduorwm.supabase.co/rest/v1/rpc/"
    private const val JOB=60539
    private const val NOTICE=60540
    private const val GROUP_NOTICE=60541
    private const val CHANNEL="owner_private_test_v1"
    private const val MAX=8388608
    private const val CHUNK=524288
    private const val TERM=30L*86400000L
    private fun file(c:Context)=AtomicFile(File(c.noBackupFilesDir,"owner-private-test-v1.json"))
    private fun hex(a:ByteArray)=a.joinToString(""){"%02x".format(it.toInt() and 255)}
    private fun sha(a:ByteArray)=hex(MessageDigest.getInstance("SHA-256").digest(a))
    private fun prefs(c:Context)=c.getSharedPreferences("owner_private_test_notice_v1",Context.MODE_PRIVATE)
    private fun build(c:Context)=c.packageManager.getPackageInfo(c.packageName,0).versionCode
    internal fun validId(id:String)=try{UUID.fromString(id).toString()==id}catch(_:Exception){false}
    @Synchronized private fun secret(c:Context):String? {
        if(!NativeDeltaFeed.allowed(c))return null
        return try {
            val j=JSONObject(String(file(c).readFully(),Charsets.UTF_8))
            val now=System.currentTimeMillis();val t=j.getLong("created")
            j.getString("secret").takeIf{it.matches(Regex("[0-9a-f]{64}"))&&t<=now&&now-t<TERM}
        }catch(_:Exception){null}
    }
    @Synchronized fun pair(c:Context):String {
        require(NativeDeltaFeed.allowed(c))
        val value=hex(ByteArray(32).also{SecureRandom().nextBytes(it)})
        val f=file(c);val out=f.startWrite()
        try{out.write(JSONObject().put("secret",value).put("created",System.currentTimeMillis()).toString().toByteArray(Charsets.UTF_8));f.finishWrite(out)}
        catch(e:Exception){f.failWrite(out);throw e}
        prefs(c).edit().clear().apply()
        c.getSystemService(NotificationManager::class.java).cancel(NOTICE)
        schedule(c)
        return sha(value.toByteArray(Charsets.UTF_8))
    }
    @Synchronized fun disable(c:Context){
        file(c).delete();prefs(c).edit().clear().apply()
        c.getSystemService(JobScheduler::class.java).cancel(JOB)
        c.getSystemService(NotificationManager::class.java).cancel(NOTICE)
    }
    fun schedule(c:Context){
        if(!paired(c))return
        try{
            val s=c.getSystemService(JobScheduler::class.java)
            if(s.getPendingJob(JOB)==null)s.schedule(JobInfo.Builder(JOB,ComponentName(c,OwnerPrivateTestJob::class.java))
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY).setPeriodic(15L*60*1000).setPersisted(true).build())
        }catch(_:Exception){}
    }
    private fun rpc(route:String,body:JSONObject,limit:Long):Any?{
        require(route in listOf("aoqat_owner_test_peek","aoqat_owner_test_chunk","aoqat_group_peek","aoqat_group_chunk","aoqat_group_notified"))
        val c=URL(ROOT+route).openConnection() as HttpsURLConnection
        try{
            c.instanceFollowRedirects=false;c.connectTimeout=10000;c.readTimeout=15000;c.requestMethod="POST";c.doOutput=true
            c.setRequestProperty("apikey",NativeUpdateReports.apiKey);c.setRequestProperty("Content-Type","application/json")
            c.outputStream.use{it.write(body.toString().toByteArray(Charsets.UTF_8))}
            if(c.responseCode!=200)throw IOException("Private inbox unavailable")
            val bytes=ByteArrayOutputStream()
            c.inputStream.use{NativeDeltaCodec.copyBounded(it,bytes,limit)}
            return JSONTokener(bytes.toString("UTF-8")).nextValue()
        }finally{c.disconnect()}
    }
    data class Ticket(val id:String,val manifest:JSONObject,val size:Long,val hash:String,val expiry:Long,val group:Boolean=false)
    private fun credentials(c:Context,group:Boolean):JSONObject?=if(group)NativeUpdateReports.groupIdentity(c) else secret(c)?.let{JSONObject().put("p_secret",it)}
    private fun ticketFor(c:Context,group:Boolean,wanted:String?=null):Ticket?{
        val key=credentials(c,group)?:return null
        val value=rpc(if(group)"aoqat_group_peek" else "aoqat_owner_test_peek",key,32768)
        if(value==null||value==JSONObject.NULL)return null
        val j=value as? JSONObject?:throw IOException("Metadata")
        val id=j.getString("ticket");if(!validId(id)||(wanted!=null&&id!=wanted))return null
        val now=System.currentTimeMillis();val expiry=j.getLong("expires_at")
        require(expiry>now&&expiry<=now+86400000L+300000L)
        val m=j.getJSONObject("manifest")
        NativeDeltaManifest.verify(m,build(c),now)
        val size=j.getLong("size");val hash=j.getString("sha256")
        require(size in 13L..MAX.toLong()&&hash.matches(Regex("[0-9a-f]{64}"))&&expiry<=m.getLong("expiresAt"))
        val current=File(c.applicationInfo.sourceDir)
        require(c.applicationInfo.splitSourceDirs.isNullOrEmpty()&&current.length()==m.getLong("baseSize"))
        require(NativeDeltaCodec.hash(current)==m.getString("baseSha256"))
        return Ticket(id,m,size,hash,expiry,group)
    }
    fun ticket(c:Context,wanted:String?=null):Ticket?{
        val group=try{ticketFor(c,true,wanted)}catch(_:Exception){null}
        return group?:ticketFor(c,false,wanted)
    }
    fun download(c:Context,t:Ticket,dest:File){
        val key=credentials(c,t.group)?:error("Not paired")
        try{
            dest.outputStream().use{out->
                var offset=0
                while(offset<t.size){
                    require(System.currentTimeMillis()<t.expiry&&credentials(c,t.group)?.toString()==key.toString())
                    val body=JSONObject(key.toString()).put("p_ticket",t.id).put("p_offset",offset)
                    val v=rpc(if(t.group)"aoqat_group_chunk" else "aoqat_owner_test_chunk",body,760000)
                    val bytes=android.util.Base64.decode(v as? String?:error("Private chunk unavailable"),android.util.Base64.DEFAULT)
                    require(bytes.size.toLong()==minOf(CHUNK.toLong(),t.size-offset))
                    out.write(bytes);offset+=bytes.size
                }
            }
            require(dest.length()==t.size&&NativeDeltaCodec.hash(dest)==t.hash)
        }catch(e:Exception){dest.delete();throw e}
    }
    fun check(c:Context,active:()->Boolean){
        if(!NotificationManagerCompat.from(c).areNotificationsEnabled())return
        for(group in listOf(false,true)){
            val key=credentials(c,group)?:continue
            val t=try{ticketFor(c,group)}catch(_:Exception){continue}
            val notification=if(group)GROUP_NOTICE else NOTICE
            val pref=if(group)"seen_group" else "seen"
            var posted=false
            synchronized(this){
                if(!active()||credentials(c,group)?.toString()!=key.toString())return
                val nm=c.getSystemService(NotificationManager::class.java)
                if(t==null){nm.cancel(notification);return@synchronized}
                if(prefs(c).getString(pref,"")==t.id)return@synchronized
                nm.createNotificationChannel(NotificationChannel(CHANNEL,"اختبار التحديثات الخاص",NotificationManager.IMPORTANCE_DEFAULT))
                if(nm.getNotificationChannel(CHANNEL).importance==NotificationManager.IMPORTANCE_NONE)return@synchronized
                val open=PendingIntent.getActivity(c,notification,Intent(c,OwnerPrivateDeltaActivity::class.java).putExtra("owner_test_ticket",t.id),PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
                nm.notify(notification,NotificationCompat.Builder(c,CHANNEL).setSmallIcon(android.R.drawable.stat_sys_download_done)
                    .setContentTitle(if(group)"تحديث مجموعة الاختبار" else "تحديث اختبار المالك الخاص")
                    .setContentText("B"+t.manifest.getInt("targetBuild")+" · اختبار اختياري")
                    .setContentIntent(open).setAutoCancel(true).setVisibility(NotificationCompat.VISIBILITY_PRIVATE).build())
                prefs(c).edit().putString(pref,t.id).apply();posted=true
            }
            if(posted&&group&&t!=null){
                try{rpc("aoqat_group_notified",JSONObject(key.toString()).put("p_ticket",t.id),4096)}catch(_:Exception){}
                NativeUpdateReports.record(c,t.manifest.getInt("baseBuild"),t.manifest.getInt("targetBuild"),"notified")
            }
        }
    }
    fun clearGroupNotice(c:Context){
        prefs(c).edit().remove("seen_group").apply()
        c.getSystemService(NotificationManager::class.java).cancel(GROUP_NOTICE)
    }
    fun paired(c:Context)=secret(c)!=null||NativeUpdateReports.groupIdentity(c)!=null

}
class OwnerPrivateTestJob:JobService(){
    @Volatile private var generation=0
    override fun onStartJob(p:JobParameters):Boolean{
        if(!OwnerPrivateTest.paired(this))return false
        val token=++generation
        Thread({try{OwnerPrivateTest.check(this){token==generation}}finally{if(token==generation)jobFinished(p,false)}},"AOQAT-private-inbox").start()
        return true
    }
    override fun onStopJob(p:JobParameters):Boolean{generation++;return OwnerPrivateTest.paired(this)}
    override fun onDestroy(){generation++;super.onDestroy()}
}
/** Caller identity is assigned by Android; the owner must explicitly confirm on this phone. */
class OwnerPrivateTestPairActivity:Activity(){
    override fun onCreate(b:Bundle?){
        super.onCreate(b)
        window.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
        if(callingPackage!="iq.hawija.aoqatadmin"||!NativeDeltaFeed.allowed(this)){finish();return}
        AlertDialog.Builder(this).setTitle("ربط هاتف اختبار المالك")
            .setMessage("يسمح لهذا الهاتف وحده باستقبال حزم اختبار موقّعة من حساب المالك لمدة 30 يوماً. لا تُرسل بياناتك الشخصية ولا تتغير قناة التحديث العامة.")
            .setNegativeButton("إلغاء"){_,_->finish()}
            .setNeutralButton("إيقاف الاختبار"){_,_->OwnerPrivateTest.disable(this);finish()}
            .setPositiveButton("ربط"){_,_->try{
                val proof=OwnerPrivateTest.pair(this)
                setResult(RESULT_OK,Intent().putExtra("owner_test_proof",proof));finish()
            }catch(_:Exception){finish()}}
            .setOnCancelListener{finish()}.show()
    }
}
/** Not exported: only the app's private notification can open this network path. */
class OwnerPrivateDeltaActivity:NativeDeltaActivity()
