package com.aoqat.calendar

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.net.URL
import javax.net.ssl.HttpsURLConnection
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/** Fixed, independent production channel. No unsigned or cross-channel updates. */
internal object NativeDeltaFeed {
    const val ACTION="com.aoqat.calendar.CHECK_SIGNED_NATIVE_DELTA"
    private val worker=Executors.newSingleThreadExecutor()
    private val checking=AtomicBoolean(false)
    @Volatile private var lastCheck=0L
    @Volatile private var offered=0L
    fun allowed(a:Activity)=!BuildConfig.OWNER_PILOT_ENABLED && BuildConfig.BUILD_TYPE=="release" && a.packageName=="com.aoqat.calendar"
    internal fun path(build:Int,file:String):String {
        require(build>=160 && file in listOf("manifest.json","patch.aqd"))
        return "https://raw.githubusercontent.com/mhs1996mhs1996-lab/aoqat/production-delta/android-updates/native-delta/build-$build/$file"
    }
    private fun read(build:Int,file:String,out:OutputStream,max:Long):Long {
        val c=URL(path(build,file)).openConnection() as HttpsURLConnection
        c.instanceFollowRedirects=false;c.connectTimeout=10000;c.readTimeout=15000;c.useCaches=false
        try{
            require(c.responseCode==200)
            require(c.contentLengthLong<0 || c.contentLengthLong<=max)
            return c.inputStream.use{NativeDeltaCodec.copyBounded(it,out,max)}
        }finally{c.disconnect()}
    }
    fun manifest(build:Int):JSONObject {
        val out=ByteArrayOutputStream()
        read(build,"manifest.json",out,16384)
        val m=JSONObject(String(out.toByteArray(),Charsets.UTF_8))
        NativeDeltaManifest.verify(m,build,System.currentTimeMillis())
        return m
    }
    fun download(build:Int,m:JSONObject,out:OutputStream) {
        NativeDeltaManifest.verify(m,build,System.currentTimeMillis())
        read(build,"patch.aqd",out,m.getLong("patchSize")+16400L)
    }
    fun check(a:Activity){
        if(!allowed(a))return
        val build=a.packageManager.getPackageInfo(a.packageName,0).versionCode
        val now=android.os.SystemClock.elapsedRealtime()
        if(lastCheck!=0L && now-lastCheck<300000L)return
        if(!checking.compareAndSet(false,true))return
        lastCheck=now
        worker.execute{
            try{
                val m=manifest(build)
                val apk=java.io.File(a.applicationInfo.sourceDir)
                require(a.applicationInfo.splitSourceDirs.isNullOrEmpty() && apk.length()==m.getLong("baseSize") && NativeDeltaCodec.hash(apk)==m.getString("baseSha256"))
                val target=m.getLong("targetBuild")
                a.runOnUiThread{
                    if(!a.isFinishing&&!a.isDestroyed&&a.hasWindowFocus()&&offered!=target){
                        offered=target
                        val size=String.format(java.util.Locale.US,"%.2f",m.getLong("patchSize")/1000000.0)
                        AlertDialog.Builder(a).setTitle("يتوفر تحديث جديد")
                            .setMessage("بناء B$target — تحديث تفاضلي بحجم $size ميگابايت تقريباً.")
                            .setNegativeButton("لاحقاً",null)
                            .setPositiveButton("تحديث الآن"){_,_->a.startActivity(Intent(a,NativeDeltaActivity::class.java).setAction(ACTION))}
                            .show()
                    }
                }
            }catch(_:Exception){}finally{checking.set(false)}
        }
    }
}
