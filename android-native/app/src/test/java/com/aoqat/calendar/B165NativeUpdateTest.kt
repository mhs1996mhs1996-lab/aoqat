package com.aoqat.calendar
import org.junit.Test
import org.junit.Assert.*
import java.io.*
import java.nio.file.Files
class B165NativeUpdateTest {
    @Test fun progressIsBoundedAndUsesActualBytes(){
        assertEquals(45,NativeDeltaProgress.percent(0,100,45,85))
        assertEquals(65,NativeDeltaProgress.percent(50,100,45,85))
        assertEquals(85,NativeDeltaProgress.percent(1000,100,45,85))
        assertEquals(45,NativeDeltaProgress.percent(-1,100,45,85))
        assertTrue(NativeDeltaProgress.requiredSpace(2441289,108313529)>108313529)
        assertEquals(10,(1..10).map{NativeDeltaProgress.error("U%02d".format(it))}.toSet().size)
    }
    @Test fun reconstructReportsWrittenBytesAndRetainsHash(){
        val dir=Files.createTempDirectory("b165-progress").toFile()
        try{
            val base=File(dir,"base").apply{writeBytes(ByteArray(900000){(it%251).toByte()})}
            val patch=File(dir,"patch")
            DataOutputStream(patch.outputStream()).use{p->p.writeByte(0);p.writeLong(0);p.writeInt(900000);p.writeByte(255)}
            val out=File(dir,"out");val seen=mutableListOf<Long>()
            NativeDeltaCodec.apply(base,patch,out,900000){seen.add(it)}
            assertEquals(900000L,seen.last());assertTrue(seen.zipWithNext().all{it.first<it.second})
            assertEquals(NativeDeltaCodec.hash(base),NativeDeltaCodec.hash(out))
            val read=mutableListOf<Long>();NativeDeltaCodec.hash(out){read.add(it)}
            assertEquals(900000L,read.last())
        }finally{dir.deleteRecursively()}
    }
}
