package com.aoqat.calendar

import android.content.Context
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.time.*

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34])
class B161FridaySurfacesTest {
    private val c:Context get()=RuntimeEnvironment.getApplication()
    private val day=LocalDate.of(2026,12,11)
    private val second=day.atTime(12,0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
    private val timing=FridayCycle.Timing(second,20,40)
    private fun seed(enabled:Boolean=true){
        c.getSharedPreferences("adhan_settings",Context.MODE_PRIVATE).edit().putString("settings",
            """{"friday":{"enabled":$enabled,"reminder":20,"sermon":40,"quiet":false}}""").commit()
        c.getSharedPreferences("iqama_schedule",Context.MODE_PRIVATE).edit().putBoolean("enabled",false)
            .putString("rows","""[{"gregorian_month":12,"gregorian_day":11,"location_name":"الحويجة وضواحيها","fajr":"5:16","sunrise":"6:35","dhuhr":"12:00","asr":"14:49","maghrib":"17:10","isha":"18:30"}]""").commit()
    }
    @Test fun allFridayBoundariesAndDurations(){
        val t=timing
        assertNull(FridaySurfaceClock.display(t,t.start-1))
        val first=FridaySurfaceClock.display(t,t.start)!!
        assertEquals("باقي على أذان الجمعة الأول",first.title)
        assertEquals(20*60_000L,first.remaining(t.start))
        val sermon=FridaySurfaceClock.display(t,t.first)!!
        assertEquals("باقي على الخطبة",sermon.title)
        assertEquals(15*60_000L,sermon.remaining(t.first))
        val elapsed=FridaySurfaceClock.display(t,t.second)!!
        assertEquals("مضى على الخطبة",elapsed.title)
        assertEquals(LockScreenIqama.Phase.ELAPSED,elapsed.phase)
        assertEquals(0L,elapsed.remaining(t.second))
        assertEquals(60_000L,elapsed.remaining(t.second+60_000))
        assertNull(FridaySurfaceClock.display(t,t.end))
        assertEquals(listOf(t.start,t.first,t.second,t.end),FridaySurfaceClock.boundaries(t))
    }
    @Test fun bothExistingSurfacesUseFridayAndResetWithoutIqamaEnabled(){
        seed()
        val cases=listOf(timing.start to "باقي على أذان الجمعة الأول",timing.first to "باقي على الخطبة",timing.second to "مضى على الخطبة")
        for((now,title) in cases){
            val w=PrayerCombinedWidget.views(c,now).apply(c,FrameLayout(c))
            assertEquals(title,w.findViewById<TextView>(R.id.widget_combined_iqama_title).text.toString())
            assertEquals(if(now<second)"أذان الظهر بعد" else "أذان العصر بعد",w.findViewById<TextView>(R.id.widget_combined_next_label).text.toString())
            val n=NextPrayerService.lockNotification(c,now).contentView.apply(c,FrameLayout(c))
            assertEquals(View.VISIBLE,n.findViewById<View>(R.id.lock_iqama_row).visibility)
            assertEquals(title,n.findViewById<TextView>(R.id.lock_iqama_title).text.toString())
            assertEquals(if(now<second)"باقي على صلاة الظهر" else "باقي على صلاة العصر",n.findViewById<TextView>(R.id.lock_prayer_title).text.toString())
        }
        val w=PrayerCombinedWidget.views(c,timing.end).apply(c,FrameLayout(c))
        assertEquals("باقي على الإقامة",w.findViewById<TextView>(R.id.widget_combined_iqama_title).text.toString())
        assertEquals("00:00",w.findViewById<TextView>(R.id.widget_combined_iqama_counter).text.toString())
        val n=NextPrayerService.lockNotification(c,timing.end).contentView.apply(c,FrameLayout(c))
        assertEquals(View.GONE,n.findViewById<View>(R.id.lock_iqama_row).visibility)
        assertEquals("باقي على صلاة العصر",n.findViewById<TextView>(R.id.lock_prayer_title).text.toString())
    }
    @Test fun widgetIqamaClockUsesDurationsEvenWithLegacyNotificationOff(){
        seed(false)
        val at=day.atTime(5,16).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        val durations=IqamaNativeScheduler.durations(c,"fajr")
        val before=PrayerCombinedWidget.views(c,at+60_000L).apply(c,FrameLayout(c))
        assertEquals("باقي على الإقامة",before.findViewById<TextView>(R.id.widget_combined_iqama_title).text.toString())
        val clock=before.findViewById<android.widget.Chronometer>(R.id.widget_combined_iqama_counter)
        assertTrue(clock.isCountDown)
        assertTrue(clock.base>android.os.SystemClock.elapsedRealtime())
        val after=PrayerCombinedWidget.views(c,at+durations.beforeMs+60_000L).apply(c,FrameLayout(c))
        assertEquals("مضى على الإقامة",after.findViewById<TextView>(R.id.widget_combined_iqama_title).text.toString())
        assertFalse(after.findViewById<android.widget.Chronometer>(R.id.widget_combined_iqama_counter).isCountDown)
        val end=PrayerCombinedWidget.views(c,at+durations.totalMs).apply(c,FrameLayout(c))
        assertEquals("00:00",end.findViewById<TextView>(R.id.widget_combined_iqama_counter).text.toString())
    }
    @Test fun longFridayLabelHasWiderCapsuleAndNonWrappingClock(){
        seed()
        val w=PrayerCombinedWidget.views(c,timing.start+1_000L).apply(c,FrameLayout(c))
        val a=w.findViewById<View>(R.id.widget_combined_next_pill).layoutParams as android.widget.LinearLayout.LayoutParams
        val b=w.findViewById<View>(R.id.widget_combined_iqama_pill).layoutParams as android.widget.LinearLayout.LayoutParams
        assertTrue(b.weight>a.weight)
        val clock=w.findViewById<TextView>(R.id.widget_combined_iqama_counter)
        assertEquals(1,clock.maxLines)
        assertEquals(1,w.findViewById<TextView>(R.id.widget_combined_next_counter).maxLines)
    }
    @Test fun displayWakeIncludesAllFridayBoundariesAndDisabledOption(){
        seed()
        assertEquals(timing.start,LockScreenIqama.nextRefreshAt(c,timing.start-1000))
        assertEquals(timing.first,LockScreenIqama.nextRefreshAt(c,timing.start))
        assertEquals(timing.second,LockScreenIqama.nextRefreshAt(c,timing.first))
        assertEquals(timing.end,LockScreenIqama.nextRefreshAt(c,timing.second))
        seed(false)
        assertNull(FridaySurfaceClock.current(c,PrayerTimes.events(c,day),timing.first))
        assertTrue(FridaySurfaceClock.boundaries(c,PrayerTimes.events(c,day)).isEmpty())
    }
}
