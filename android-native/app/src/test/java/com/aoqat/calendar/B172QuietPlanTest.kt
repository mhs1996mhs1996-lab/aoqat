package com.aoqat.calendar
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
@RunWith(RobolectricTestRunner::class)
class B172QuietPlanTest{
    @Test fun fridayStartAndDurationAreIndependentOfSermon(){
        val at=100_000_000L
        val f=JSONObject().put("enabled",true).put("quiet",true).put("quietMinutes",16).put("sermon",35)
        for((kind,offset) in listOf("default" to 30L,"first" to 15L,"dhuhr" to 0L)){
            f.put("quietTiming",kind)
            val w=PrayerQuietPlan.friday(f,at)!!
            assertEquals(at-offset*60_000,w.start)
            assertEquals(w.start+16*60_000,w.end)
            f.put("sermon",55)
            assertEquals(w,PrayerQuietPlan.friday(f,at))
        }
    }
    @Test fun unionDoesNotRestoreAtOverlappingBoundary(){
        val a=PrayerQuietPlan.Window(100L,200L)
        val b=PrayerQuietPlan.Window(180L,300L)
        assertEquals(300L,PrayerQuietPlan.active(listOf(a,b),200L)!!.end)
        assertNull(PrayerQuietPlan.active(listOf(a,b),300L))
        assertNull(PrayerQuietPlan.active(listOf(a,PrayerQuietPlan.Window(210L,300L)),205L))
    }
    @Test fun existingFridaySettingKeepsOldEnd(){
        val at=100_000_000L
        val f=JSONObject().put("enabled",true).put("quiet",true).put("sermon",35)
        assertEquals(at+35*60_000,PrayerQuietPlan.friday(f,at)!!.end)
    }
}
