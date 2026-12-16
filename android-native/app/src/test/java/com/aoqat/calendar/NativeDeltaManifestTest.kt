package com.aoqat.calendar
import org.json.JSONObject
import org.junit.Test
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.util.Base64
@RunWith(RobolectricTestRunner::class)
class NativeDeltaManifestTest {
    @Test fun verifiedManifestRejectsWrongBaseExpiryAndTamper(){
        val key=KeyPairGenerator.getInstance("EC").apply{initialize(ECGenParameterSpec("secp256r1"))}.generateKeyPair()
        val pub=Base64.getEncoder().encodeToString(key.public.encoded)
        val m=JSONObject().put("package","com.aoqat.calendar.ownerpilot").put("baseBuild",157).put("targetBuild",158)
            .put("baseSize",100000).put("targetSize",100001).put("baseSha256","a".repeat(64))
            .put("targetSha256","b".repeat(64)).put("patchSize",1000).put("patchSha256","c".repeat(64)).put("expiresAt",200000L)
        val payload=(listOf("AOQAT-PILOT-NATIVE-DELTA-V1")+NativeDeltaManifest.fields.map{m.getString(it)}).joinToString("\n").toByteArray(Charsets.UTF_8)
        val sig=Signature.getInstance("SHA256withECDSA").apply{initSign(key.private);update(payload)}.sign()
        m.put("signature",Base64.getEncoder().encodeToString(sig))
        NativeDeltaManifest.verify(m,157,100000,pub)
        fun rejects(v:JSONObject,b:Int=157,now:Long=100000){
            try{NativeDeltaManifest.verify(v,b,now,pub);fail("invalid manifest accepted")}catch(_:Exception){}
        }
        rejects(m,156);rejects(m,158);rejects(m,157,200000)
        rejects(JSONObject(m.toString()).put("targetBuild",159))
        rejects(JSONObject(m.toString()).put("patchSha256","d".repeat(64)))
        rejects(JSONObject(m.toString()).put("package","com.aoqat.calendar"))
        rejects(JSONObject(m.toString()).put("signature","AAAA"))
    }
}
