package com.aoqat.calendar
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.security.KeyPairGenerator
import java.security.Signature
import java.util.Base64
@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
@org.robolectric.annotation.Config(sdk=[34])
class NativeRolloutPolicyTest {
    @Test fun signedPolicyIsBoundToTargetAndTime(){
        val pair=KeyPairGenerator.getInstance("EC").apply{initialize(256)}.generateKeyPair()
        val key=Base64.getEncoder().encodeToString(pair.public.encoded)
        val now=1700000000000L
        val hash="a".repeat(64)
        val p=JSONObject().put("channel","production").put("targetBuild",167).put("targetSha256",hash).put("revision",1).put("percent",10).put("issuedAt",now).put("expiresAt",now+86400000)
        val s=Signature.getInstance("SHA256withECDSA");s.initSign(pair.private);s.update(NativeRolloutPolicy.payload(p));p.put("signature",Base64.getEncoder().encodeToString(s.sign()))
        NativeRolloutPolicy.verify(p,167,hash,now,key)
        assertTrue(runCatching{NativeRolloutPolicy.verify(p,168,hash,now,key)}.isFailure)
        assertTrue(runCatching{NativeRolloutPolicy.verify(p,167,"b".repeat(64),now,key)}.isFailure)
        assertTrue(runCatching{NativeRolloutPolicy.verify(p,167,hash,now+86400000,key)}.isFailure)
        p.put("percent",100)
        assertTrue(runCatching{NativeRolloutPolicy.verify(p,167,hash,now,key)}.isFailure)
    }
    @Test fun cohortStableAndBounded(){
        val a=(1..1000).map{NativeRolloutPolicy.bucket("id-"+it,167)}
        assertTrue(a.all{it in 0..99});assertEquals(a,(1..1000).map{NativeRolloutPolicy.bucket("id-"+it,167)})
        assertTrue(a.count{it<10} in 60..140)
    }
}
