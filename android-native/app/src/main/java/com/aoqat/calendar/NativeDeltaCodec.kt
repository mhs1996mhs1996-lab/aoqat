package com.aoqat.calendar
import java.io.*
import java.security.MessageDigest
internal object NativeDeltaCodec {
    const val MAX_APK=512L*1024*1024
    const val MAX_PATCH=48L*1024*1024
    val magic="AOQADLT1".toByteArray(Charsets.US_ASCII)
    fun hash(file:File):String {
        val d=MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered().use{input->
            val b=ByteArray(65536);while(true){val n=input.read(b);if(n<0)break;d.update(b,0,n)}
        }
        return d.digest().joinToString(""){"%02x".format(it.toInt() and 255)}
    }
    fun copyBounded(input:InputStream,out:OutputStream,limit:Long):Long{
        val b=ByteArray(65536);var total=0L
        while(true){val n=input.read(b);if(n<0)break;total+=n;require(total<=limit);out.write(b,0,n)}
        return total
    }
    fun apply(base:File,patch:File,target:File,expectedSize:Long){
        require(base.length() in 1..MAX_APK && patch.length() in 1..MAX_PATCH && expectedSize in 1..MAX_APK)
        var written=0L;var ops=0
        try{
            RandomAccessFile(base,"r").use{old->
                DataInputStream(patch.inputStream().buffered()).use{p->
                    target.outputStream().buffered().use{out->
                        val buf=ByteArray(65536)
                        while(true){
                            val op=p.readUnsignedByte()
                            if(op==255){require(written==expectedSize&&p.read()==-1);break}
                            require(++ops<=1000000)
                            val offset=if(op==0)p.readLong() else 0L
                            require(op==0||op==1)
                            var len=p.readInt().toLong()
                            require(len>0&&len<=expectedSize-written)
                            if(op==0){require(offset>=0&&offset<=old.length()&&len<=old.length()-offset);old.seek(offset)}
                            written+=len
                            while(len>0){
                                val n=minOf(len,buf.size.toLong()).toInt()
                                if(op==0)old.readFully(buf,0,n) else p.readFully(buf,0,n)
                                out.write(buf,0,n);len-=n
                            }
                        }
                    }
                }
            }
        }catch(e:Exception){target.delete();throw e}
    }
}
