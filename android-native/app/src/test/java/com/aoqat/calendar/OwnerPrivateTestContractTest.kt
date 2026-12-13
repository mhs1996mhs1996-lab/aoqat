package com.aoqat.calendar
import org.junit.Assert.*
import org.junit.Test
class OwnerPrivateTestContractTest {
    @Test fun ticketIdRequiresCanonicalUuid(){
        assertTrue(OwnerPrivateTest.validId("00000000-0000-4000-8000-000000000001"))
        assertFalse(OwnerPrivateTest.validId("1-1-1-1-1"))
        assertFalse(OwnerPrivateTest.validId("../production-delta"))
    }
}
