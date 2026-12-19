package com.aoqat.calendar

import org.junit.Assert.*
import org.junit.Test

class ReportSyncPolicyTest {
    private val t=1_000_000L
    @Test fun registrationRemainsImmediateForNewDeviceNewBuildAndClockRollback(){
        assertTrue(ReportSyncPolicy.registrationDue(false,185,185,t,t,false))
        assertTrue(ReportSyncPolicy.registrationDue(true,184,185,t,t,false))
        assertTrue(ReportSyncPolicy.registrationDue(true,185,185,t,t-1,false))
        assertTrue(ReportSyncPolicy.registrationDue(true,185,185,0,t,false))
    }
    @Test fun idleHeartbeatIsDailyWhileActiveAndTestGroupRemainSixHourly(){
        assertFalse(ReportSyncPolicy.registrationDue(true,185,185,t,t+ReportSyncPolicy.ACTIVE_INTERVAL,false))
        assertFalse(ReportSyncPolicy.registrationDue(true,185,185,t,t+ReportSyncPolicy.IDLE_INTERVAL-1,false))
        assertTrue(ReportSyncPolicy.registrationDue(true,185,185,t,t+ReportSyncPolicy.IDLE_INTERVAL,false))
        assertTrue(ReportSyncPolicy.registrationDue(true,185,185,t,t+ReportSyncPolicy.ACTIVE_INTERVAL,true))
    }
    @Test fun batchIsBoundedAndLegacyFallbackSendsOne(){
        assertEquals(16,ReportSyncPolicy.batchSize(128,128,true))
        assertEquals(2,ReportSyncPolicy.batchSize(2,128,true))
        assertEquals(1,ReportSyncPolicy.batchSize(128,128,false))
        assertEquals(3,ReportSyncPolicy.batchSize(128,3,true))
        assertEquals(0,ReportSyncPolicy.batchSize(0,128,true))
    }
    @Test fun partialOrInvalidAcknowledgmentDoesNotLoseUnconfirmedReports(){
        assertEquals(2,ReportSyncPolicy.receipt("2",3))
        assertEquals(0,ReportSyncPolicy.receipt("0",3))
        assertNull(ReportSyncPolicy.receipt("4",3))
        assertNull(ReportSyncPolicy.receipt("-1",3))
        assertNull(ReportSyncPolicy.receipt("true",3))
        assertEquals(setOf(9L,10L),ReportSyncPolicy.confirmedSequences(listOf(9L,10L,11L),2))
        assertTrue(ReportSyncPolicy.confirmedSequences(listOf(9L,10L),0).isEmpty())
    }
}
