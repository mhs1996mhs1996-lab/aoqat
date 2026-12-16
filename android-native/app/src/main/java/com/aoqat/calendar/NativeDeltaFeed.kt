package com.aoqat.calendar

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.Context
import java.io.IOException
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.net.URL
import javax.net.ssl.HttpsURLConnection
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/** Fixed, independent owner-pilot channel. No unsigned or cross-channel updates. */
internal object NativeDeltaFeed {
    const val ACTION="com.aoqat.calendar.ownerpilot.CHECK_SIGNED_NATIVE_DELTA"
    private val worker=Executors.newSingleThreadExecutor()
    private val checking=AtomicBoolean(false)
    @Volatile private var lastCheck=0L
    fun allowed(a:Context)=BuildConfig.OWNER_PILOT_ENABLED && BuildConfig.BUILD_TYPE=="ownerPilot" && a.packageName=="com.aoqat.calendar.ownerpilot"
    internal fun path(build:Int,file:String):String {
        require(build>=160 && file in listOf("manifest.json","patch.aqd"))
        return "https://raw.githubusercontent.com/mhs1996mhs1996-lab/aoqat/owner-pilot-native/android-updates/pilot-native-delta/build-$build/$file"
    }
    private fun read(build:Int,file:String,out:OutputStream,max:Long,progress:(Long)->Unit={}):Long {
        val c=URL(path(build,file)).openConnection() as HttpsURLConnection
        c.instanceFollowRedirects=false;c.connectTimeout=10000;c.readTimeout=30000;c.useCaches=false
        try{
            if(c.responseCode!=200)throw IOException("HTTP "+c.responseCode)
            require(c.contentLengthLong<0 || c.contentLengthLong<=max)
            return c.inputStream.use{NativeDeltaCodec.copyBounded(it,out,max,progress)}
        }finally{c.disconnect()}
    }
    fun manifest(build:Int):JSONObject {
        val out=ByteArrayOutputStream()
        read(build,"manifest.json",out,16384)
        val m=JSONObject(String(out.toByteArray(),Charsets.UTF_8))
        NativeDeltaManifest.verify(m,build,System.currentTimeMillis())
        return m
    }
    fun download(build:Int,m:JSONObject,out:OutputStream,progress:(Long)->Unit={}) {
        NativeDeltaManifest.verify(m,build,System.currentTimeMillis())
        read(build,"patch.aqd",out,m.getLong("patchSize")+16400L,progress)
    }
    fun compatible(c:Context):JSONObject {
        require(allowed(c))
        val build=c.packageManager.getPackageInfo(c.packageName,0).versionCode
        val full=if(build>=NativeLatestRelease.FLOOR)try{NativeLatestRelease.offer(c,build)}catch(_:Exception){null}else null
        val delta=try{
            val m=manifest(build)
            NativeRolloutPolicy.requireAllowed(c,m)
            val apk=java.io.File(c.applicationInfo.sourceDir)
            require(c.applicationInfo.splitSourceDirs.isNullOrEmpty() && apk.length()==m.getLong("baseSize") && NativeDeltaCodec.hash(apk)==m.getString("baseSha256"))
            m
        }catch(_:Exception){null}
        return NativeLatestRelease.choose(delta,full)?:throw IOException("No compatible approved update")
    }
    fun check(a:Activity){
        if(!allowed(a))return
        NativeUpdateReports.reconcile(a)
        NativeUpdateReports.flush(a)
        NativeDeltaNotice.schedule(a)
        NativeDeltaNotice.clearObsolete(a)
        val now=android.os.SystemClock.elapsedRealtime()
        if(lastCheck!=0L && now-lastCheck<300000L)return
        if(!checking.compareAndSet(false,true))return
        lastCheck=now
        worker.execute{
            try{
                val m=compatible(a)
                NativeUpdateReports.record(a, m.getInt("baseBuild"), m.getInt("targetBuild"), "detected")
                NativeDeltaNotice.post(a,m)
                a.runOnUiThread{
                    fun offer(attempt:Int){
                        if(a.isFinishing||a.isDestroyed||m.getLong("expiresAt")<=System.currentTimeMillis())return
                        if(!a.hasWindowFocus()){
                            if(attempt<8)a.window.decorView.postDelayed({offer(attempt+1)},500)
                            return
                        }
                        val target=m.getLong("targetBuild")
                        val size=String.format(java.util.Locale.US,"%.2f",m.getLong("patchSize")/1000000.0)
                        AlertDialog.Builder(a).setTitle("يتوفر تحديث تجريبي جديد")
                            .setMessage("بناء B$target — "+(if(NativeLatestRelease.isFull(m))"تحديث تراكمي كامل" else "تحديث تفاضلي")+" بحجم $size ميگابايت تقريباً.")
                            .setNegativeButton("لاحقاً"){_,_->NativeUpdateReports.record(a,m.getInt("baseBuild"),m.getInt("targetBuild"),"deferred")}
                            .setPositiveButton("تحديث الآن"){_,_->a.startActivity(Intent(a,NativeDeltaActivity::class.java).setAction(ACTION))}
                            .show()
                    }
                    offer(0)
                }
            }catch(_:Exception){}finally{checking.set(false)}
        }
    }
}
