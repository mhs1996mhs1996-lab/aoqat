package com.aoqat.calendar
import org.json.JSONObject
import java.security.KeyFactory
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
internal object NativeDeltaManifest {
    val fields=listOf("package","baseBuild","targetBuild","baseSize","targetSize","baseSha256","targetSha256","patchSize","patchSha256","expiresAt")
    fun verify(m:JSONObject,build:Int,now:Long,key:String=WebUpdates.PILOT_SIGNING_PUBLIC_KEY_B64){
        require(m.keys().asSequence().toSet()==(fields+"signature").toSet())
        require(m.getString("package")=="com.aoqat.calendar.ownerpilot")
        require(m.getLong("baseBuild")==build.toLong())
        require(m.getLong("targetBuild") in (build.toLong()+1)..Int.MAX_VALUE.toLong())
        require(m.getLong("baseSize") in 1..NativeDeltaCodec.MAX_APK && m.getLong("targetSize") in 1..NativeDeltaCodec.MAX_APK)
        require(m.getLong("patchSize") in 1..NativeDeltaCodec.MAX_PATCH && m.getLong("patchSize")<m.getLong("targetSize"))
        require(m.getLong("expiresAt")>now)
        for(k in listOf("baseSha256","targetSha256","patchSha256"))require(m.getString(k).matches(Regex("[a-f0-9]{64}")))
        val payload=(listOf("AOQAT-PILOT-NATIVE-DELTA-V1")+fields.map{m.getString(it)}).joinToString("\n").toByteArray(Charsets.UTF_8)
        val pub=KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(Base64.getDecoder().decode(key)))
        val sig=Signature.getInstance("SHA256withECDSA")
        sig.initVerify(pub);sig.update(payload)
        require(sig.verify(Base64.getDecoder().decode(m.getString("signature")))){"Invalid signature"}
    }
}
