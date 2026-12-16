package com.aoqat.calendar
import org.json.JSONObject
import org.junit.Test
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.security.KeyPairGenerator
import java.security.Signature
import java.util.Base64
@RunWith(RobolectricTestRunner::class)
class NativeLatestReleaseTest {
    private val keys=KeyPairGenerator.getInstance("EC").apply{initialize(256)}.generateKeyPair()
    private val pub=Base64.getEncoder().encodeToString(keys.public.encoded)
    private val now=1800000000000L
    private fun release(target:Int=1182,channel:String="owner-pilot"):JSONObject{
        val m=JSONObject().put("channel",channel).put("package","com.aoqat.calendar.ownerpilot").put("targetBuild",target)
            .put("targetSize",100000000).put("targetSha256","a".repeat(64)).put("issuedAt",now-365L*86400000L)
        val sig=Signature.getInstance("SHA256withECDSA");sig.initSign(keys.private);sig.update(NativeLatestRelease.payload(m))
        return m.put("signature",Base64.getEncoder().encodeToString(sig.sign()))
    }
    private fun rejects(block:()->Unit){try{block();fail("Expected rejection")}catch(_:Exception){}}
    @Test fun thousandSkippedBuildsAndOldApprovalStillValid(){NativeLatestRelease.verify(release(),183,now,pub)}
    @Test fun noDowngradeOrCrossChannel(){rejects{NativeLatestRelease.verify(release(183),183,now,pub)};rejects{NativeLatestRelease.verify(release(channel="production"),183,now,pub)}}
    @Test fun tamperRejected(){val m=release().put("targetSha256","b".repeat(64));rejects{NativeLatestRelease.verify(m,183,now,pub)}}
    @Test fun choosesLatestButPrefersMatchingSmallPatch(){
        val f=release(1000);val old=release(999);assertSame(f,NativeLatestRelease.choose(old,f))
        val d=release(1000);assertSame(d,NativeLatestRelease.choose(d,f))
        assertSame(f,NativeLatestRelease.choose(d.put("targetSha256","b".repeat(64)),f))
        assertSame(f,NativeLatestRelease.choose(null,f))
        assertSame(d,NativeLatestRelease.choose(d,null))
    }
    @Test fun fixedAssetPath(){assertEquals("https://github.com/mhs1996mhs1996-lab/aoqat/releases/download/aoqat-pilot-b1182/aoqat-pilot-b1182.apk",NativeLatestRelease.asset(1182))}
}
