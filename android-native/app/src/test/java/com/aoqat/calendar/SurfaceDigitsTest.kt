package com.aoqat.calendar

import android.content.Context
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34])
class SurfaceDigitsTest {
    private val c:Context get()=RuntimeEnvironment.getApplication()
    @Test fun independentDefaultsPersistenceAndValidation(){
        assertEquals("en",SurfaceDigits.read(c,SurfaceDigits.HOME))
        assertEquals("en",SurfaceDigits.read(c,SurfaceDigits.LOCK))
        assertTrue(SurfaceDigits.save(c,SurfaceDigits.HOME,"ar"))
        assertEquals("ar",SurfaceDigits.read(c,SurfaceDigits.HOME))
        assertEquals("en",SurfaceDigits.read(c,SurfaceDigits.LOCK))
        assertTrue(SurfaceDigits.save(c,SurfaceDigits.LOCK,"ar"))
        assertTrue(SurfaceDigits.save(c,SurfaceDigits.HOME,"en"))
        assertEquals("ar",SurfaceDigits.read(c,SurfaceDigits.LOCK))
        assertFalse(SurfaceDigits.save(c,"other","ar"))
        assertFalse(SurfaceDigits.save(c,SurfaceDigits.LOCK,"other"))
        assertEquals("ar",SurfaceDigits.read(c,SurfaceDigits.LOCK))
    }
    @Test fun convertsAllNumeralsWithoutChangingTextOrTime(){
        assertEquals("06:23:03 م",SurfaceDigits.convert("٠٦:٢٣:٠٣ م","en"))
        assertEquals("٠٦:٢٣:٠٣ م",SurfaceDigits.convert("06:23:03 م","ar"))
        assertEquals("0123456789",SurfaceDigits.convert("۰۱۲۳۴۵۶۷۸۹","en"))
        assertEquals("٠١٢٣٤٥٦٧٨٩",SurfaceDigits.convert("0123456789","ar"))
        assertEquals("--:--",SurfaceDigits.convert("--:--","ar"))
    }
}
