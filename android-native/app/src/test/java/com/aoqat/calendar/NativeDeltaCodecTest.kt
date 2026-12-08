package com.aoqat.calendar
import org.junit.Test
import org.junit.Assert.*
import java.io.*
import java.nio.file.Files
class NativeDeltaCodecTest {
    @Test fun reconstructAndRejectMalformed(){
        val dir=Files.createTempDirectory("delta-test").toFile()
        try {
            val base=File(dir,"base").apply{writeBytes("1234567890".toByteArray())}
            val patch=File(dir,"patch")
            val out=File(dir,"out")
            DataOutputStream(patch.outputStream()).use{p->
                p.writeByte(0);p.writeLong(4);p.writeInt(3)
                p.writeByte(1);p.writeInt(2);p.writeBytes("AB")
                p.writeByte(0);p.writeLong(0);p.writeInt(3);p.writeByte(255)
            }
            NativeDeltaCodec.apply(base,patch,out,8)
            assertEquals("567AB123",out.readText())
            val original=patch.readBytes()
            for(bad in listOf(original.copyOf(original.size-1),original+byteArrayOf(1),byteArrayOf(0,0,0,0,0,0,0,0,9,0,0,0,3,255.toByte()))){
                patch.writeBytes(bad)
                try{NativeDeltaCodec.apply(base,patch,out,8);fail("bad patch accepted")}catch(_:Exception){assertFalse(out.exists())}
            }
        }finally{dir.deleteRecursively()}
    }
}
