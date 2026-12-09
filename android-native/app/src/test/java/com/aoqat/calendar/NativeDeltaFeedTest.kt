package com.aoqat.calendar
import org.junit.Assert.*
import org.junit.Test
class NativeDeltaFeedTest {
    @Test fun fixedProductionBuildPath(){
        assertEquals("https://raw.githubusercontent.com/mhs1996mhs1996-lab/aoqat/production-delta/android-updates/native-delta/build-160/manifest.json",NativeDeltaFeed.path(160,"manifest.json"))
        assertTrue(NativeDeltaFeed.path(161,"patch.aqd").endsWith("/build-161/patch.aqd"))
        try{NativeDeltaFeed.path(160,"../x");fail("Path traversal")}catch(_:IllegalArgumentException){}
        try{NativeDeltaFeed.path(159,"patch.aqd");fail("Unsupported base")}catch(_:IllegalArgumentException){}
    }
}
