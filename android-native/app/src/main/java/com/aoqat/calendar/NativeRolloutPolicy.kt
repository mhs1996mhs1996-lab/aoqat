package com.aoqat.calendar

import android.content.Context
import android.util.AtomicFile
import org.json.JSONObject
import java.io.File
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.URL
import javax.net.ssl.HttpsURLConnection
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import java.util.UUID

/** Signed pilot rollout control; independent of opt-in reporting. No identifiers transmitted. */
internal object NativeRolloutPolicy {
    private val fields=listOf("channel","targetBuild","targetSha256","revision","percent","issuedAt","expiresAt")
    private const val ttl=30L*86400000L
    class Blocked:IOException("Rollout unavailable or paused")
    fun payload(p:JSONObject)=(listOf("AOQAT-PILOT-NATIVE-ROLLOUT-V1")+fields.map{p.getString(it)}).joinToString("\n").toByteArray(Charsets.UTF_8)
    fun verify(p:JSONObject,target:Int,hash:String,now:Long,key:String=WebUpdates.PILOT_SIGNING_PUBLIC_KEY_B64){
        require(p.keys().asSequence().toSet()==(fields+"signature").toSet())
        require(p.getString("channel")=="owner-pilot"&&target>=167&&p.getLong("targetBuild")==target.toLong()&&p.getString("targetSha256")==hash&&hash.matches(Regex("[a-f0-9]{64}")))
        require(p.getLong("revision")>=1&&p.getInt("percent") in listOf(0,5,10,25,50,100))
        val issued=p.getLong("issuedAt");val expires=p.getLong("expiresAt")
        require(issued>0&&issued<=now+300000&&expires>now&&expires>issued&&expires-issued<=ttl)
        val pub=KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(Base64.getDecoder().decode(key)))
        val sig=Signature.getInstance("SHA256withECDSA");sig.initVerify(pub);sig.update(payload(p))
        require(sig.verify(Base64.getDecoder().decode(p.getString("signature"))))
    }
    fun bucket(id:String,target:Int):Int{
        val bytes=MessageDigest.getInstance("SHA-256").digest(("AOQAT-PILOT-ROLLOUT-V1:"+id+":"+target).toByteArray(Charsets.UTF_8))
        return ((((bytes[0].toInt() and 255) shl 8) or (bytes[1].toInt() and 255))*100)/65536
    }
    @Synchronized private fun accept(c:Context,p:JSONObject):Boolean{
        val file=AtomicFile(File(c.noBackupFilesDir,"pilot-native-rollout-v1.json"))
        val o=if(file.baseFile.exists())JSONObject(String(file.readFully(),Charsets.UTF_8)) else JSONObject().put("id",UUID.randomUUID().toString()).put("revision",0).put("target",0).put("digest","")
        val target=p.getInt("targetBuild");val revision=p.getLong("revision");val prior=o.getLong("revision")
        val digest=MessageDigest.getInstance("SHA-256").digest(payload(p)).joinToString(""){"%02x".format(it.toInt() and 255)}
        // Keep the high-water mark even after a paused or ineligible response.
        if(target<o.getInt("target")||(target==o.getInt("target")&&(revision<prior||(revision==prior&&digest!=o.getString("digest")))))return false
        o.put("target",target).put("revision",revision).put("digest",digest)
        val out=file.startWrite();try{out.write(o.toString().toByteArray(Charsets.UTF_8));file.finishWrite(out)}catch(e:Exception){file.failWrite(out);throw e}
        return bucket(o.getString("id"),target)<p.getInt("percent")
    }
    fun requireAllowed(c:Context,m:JSONObject){
        require(m.getInt("baseBuild")>=183)
        try{
            require(NativeDeltaFeed.allowed(c))
            val target=m.getInt("targetBuild");require(target>=167)
            val path="https://raw.githubusercontent.com/mhs1996mhs1996-lab/aoqat/owner-pilot-native/android-updates/pilot-native-delta/rollout/B"+target+".json"
            val conn=URL(path).openConnection() as HttpsURLConnection
            conn.instanceFollowRedirects=false;conn.connectTimeout=8000;conn.readTimeout=8000;conn.useCaches=false
            val p=try{
                require(conn.responseCode==200)
                val out=ByteArrayOutputStream();conn.inputStream.use{NativeDeltaCodec.copyBounded(it,out,16384)}
                JSONObject(String(out.toByteArray(),Charsets.UTF_8))
            }finally{conn.disconnect()}
            verify(p,target,m.getString("targetSha256"),System.currentTimeMillis())
            if(!accept(c,p))throw Blocked()
        }catch(_:Exception){throw Blocked()}
    }
}
