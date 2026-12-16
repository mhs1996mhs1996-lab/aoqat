package com.aoqat.calendar
import org.junit.Assert.*
import org.junit.Test
class NativeUpdateCheckGateTest {
    @Test fun intervalsAndClockChanges(){
        val n=100000000L
        assertEquals(1800000L,NativeUpdateCheckGate.MANUAL_INTERVAL)
        assertEquals(21600000L,NativeUpdateCheckGate.AUTO_INTERVAL)
        assertEquals(0L,NativeUpdateCheckGate.remaining(0,n,1800000))
        assertEquals(1800000L,NativeUpdateCheckGate.remaining(n,n,1800000))
        assertEquals(1L,NativeUpdateCheckGate.remaining(n,n+1799999,1800000))
        assertEquals(0L,NativeUpdateCheckGate.remaining(n,n+1800000,1800000))
        assertEquals(0L,NativeUpdateCheckGate.remaining(n,n-1,1800000))
        assertEquals(0L,NativeUpdateCheckGate.remaining(n,n+21600000,21600000))
    }
    @Test fun diagnosticCodesAreDistinct(){
        val codes=listOf("U09A","U09B","U09C","U09D","U09E")
        assertEquals(5,codes.map{NativeDeltaProgress.error(it)}.toSet().size)
    }
}
