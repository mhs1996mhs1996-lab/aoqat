package com.aoqat.calendar

import android.content.Context
import org.json.JSONObject
import java.io.*
import java.net.URL
import java.security.KeyFactory
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import javax.net.ssl.HttpsURLConnection

/** Permanent, signed, fully approved owner-pilot release. Independent of temporary staged rollout. */
internal object NativeLatestRelease {
    const val FLOOR=183
    private const val POINTER="https://raw.githubusercontent.com/mhs1996mhs1996-lab/aoqat/owner-pilot-native/android-updates/pilot-native-delta/latest.json"
    private val fields=listOf("channel","package","targetBuild","targetSize","targetSha256","issuedAt")
    fun payload(m:JSONObject)=(listOf("AOQAT-PILOT-NATIVE-LATEST-V1")+fields.map{m.getString(it)}).joinToString("\n").toByteArray(Charsets.UTF_8)
    fun verify(m:JSONObject,base:Int,now:Long,key:String=WebUpdates.PILOT_SIGNING_PUBLIC_KEY_B64){
        require(m.keys().asSequence().toSet()==(fields+"signature").toSet())
        require(base>=FLOOR&&m.getString("channel")=="owner-pilot"&&m.getString("package")=="com.aoqat.calendar.ownerpilot")
        require(m.getLong("targetBuild") in (base.toLong()+1)..Int.MAX_VALUE.toLong())
        require(m.getLong("targetSize") in 1..NativeDeltaCodec.MAX_APK&&m.getString("targetSha256").matches(Regex("[a-f0-9]{64}")))
        require(m.getLong("issuedAt") in 1..(now+300000))
        val pub=KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(Base64.getDecoder().decode(key)))
        val sig=Signature.getInstance("SHA256withECDSA");sig.initVerify(pub);sig.update(payload(m))
        require(sig.verify(Base64.getDecoder().decode(m.getString("signature"))))
    }
    fun isFull(m:JSONObject)=m.optBoolean("fullRelease",false)
    private fun signed(m:JSONObject)=JSONObject().also{p->for(f in fields+"signature")p.put(f,m.get(f))}
    fun verifyOffer(m:JSONObject,base:Int,now:Long){
        require(isFull(m)&&m.getInt("baseBuild")==base&&m.getLong("patchSize")==m.getLong("targetSize")&&m.getLong("expiresAt")>now)
        verify(signed(m),base,now)
    }
    fun asset(build:Int):String{
        require(build>=FLOOR)
        return "https://github.com/mhs1996mhs1996-lab/aoqat/releases/download/aoqat-pilot-b$build/aoqat-pilot-b$build.apk"
    }
    private fun transfer(start:String,out:OutputStream,max:Long,redirects:Boolean,progress:(Long)->Unit={}):Long{
        var url=URL(start)
        repeat(5){
            require(url.protocol=="https"&&url.userInfo==null&&url.port==-1&&url.ref==null)
            if(it>0)require(url.host in listOf("release-assets.githubusercontent.com","objects.githubusercontent.com","github-releases.githubusercontent.com"))
            val c=url.openConnection() as HttpsURLConnection
            c.instanceFollowRedirects=false;c.connectTimeout=15000;c.readTimeout=60000;c.useCaches=false
            try{
                val code=c.responseCode
                if(code in listOf(301,302,303,307,308)&&redirects){url=URL(c.getHeaderField("Location")?:throw IOException("Redirect"));return@repeat}
                if(code!=200)throw IOException("HTTP "+code)
                require(c.contentLengthLong<0||c.contentLengthLong<=max)
                return c.inputStream.use{NativeDeltaCodec.copyBounded(it,out,max,progress)}
            }finally{c.disconnect()}
        }
        throw IOException("Too many redirects")
    }
    @Synchronized private fun remember(c:Context,m:JSONObject){
        val p=c.getSharedPreferences("pilot_native_latest_v1",Context.MODE_PRIVATE)
        val target=m.getInt("targetBuild");val hash=m.getString("targetSha256")
        val prior=p.getInt("build",0)
        require(target>=prior&&(target!=prior||hash==p.getString("hash","")))
        require(p.edit().putInt("build",target).putString("hash",hash).commit())
    }
    fun offer(c:Context,base:Int):JSONObject{
        require(NativeDeltaFeed.allowed(c)&&base>=FLOOR)
        val out=ByteArrayOutputStream();transfer(POINTER,out,16384,false)
        val now=System.currentTimeMillis()
        val m=JSONObject(String(out.toByteArray(),Charsets.UTF_8));verify(m,base,now);remember(c,m)
        // Existing notice/report UI uses these local, derived values. The pointer itself does not expire.
        return m.put("fullRelease",true).put("baseBuild",base).put("patchSize",m.getLong("targetSize")).put("expiresAt",now+86400000L)
    }
    fun recheck(c:Context,m:JSONObject){
        val base=c.packageManager.getPackageInfo(c.packageName,0).versionCode
        verifyOffer(m,base,System.currentTimeMillis())
        val current=offer(c,base)
        require((fields+"signature").all{current.getString(it)==m.getString(it)})
    }
    fun download(c:Context,m:JSONObject,out:OutputStream,progress:(Long)->Unit={}){
        recheck(c,m)
        val size=m.getLong("targetSize")
        require(transfer(asset(m.getInt("targetBuild")),out,size,true,progress)==size)
    }
    // Prefer an eligible small patch only if it is not older than the fully approved release.
    fun choose(delta:JSONObject?,full:JSONObject?):JSONObject?{
        if(delta==null)return full
        if(full==null)return delta
        val d=delta.getInt("targetBuild");val f=full.getInt("targetBuild")
        return if(d>f||(d==f&&delta.getString("targetSha256")==full.getString("targetSha256")))delta else full
    }
}
