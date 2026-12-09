package com.aoqat.calendar
import android.app.AlarmManager
import android.app.NotificationManager
import android.content.Context
import android.media.AudioManager
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.LocalDate
@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34])
class B160QuietTest {
    private val c:Context get()=RuntimeEnvironment.getApplication()
    private fun allow(){
        org.robolectric.shadows.ShadowAlarmManager.setCanScheduleExactAlarms(true)
        shadowOf(c.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).setNotificationPolicyAccessGranted(true)
    }
    @Test fun legacySettingDoesNotEnableAdhanQuiet(){
        val cfg=JSONObject("""{"afterSilent":15,"atAdhanSilent":{"enabled":false},"afterIqamaSilent":{"enabled":true,"minutes":{"asr":16}}}""")
        val at=1000000L
        assertNull(AtAdhanQuiet.window(cfg,"asr",at))
        assertEquals(at+15*60000L to at+31*60000L,AfterIqamaQuiet.window(cfg,"asr",at,15,10))
    }
    @Test fun independentBackupAlarmWithoutAdhanOrNotification(){
        allow()
        val day=LocalDate.now().plusDays(1)
        c.getSharedPreferences("iqama_schedule",0).edit().putString("rows","""[{"gregorian_month":${day.monthValue},"gregorian_day":${day.dayOfMonth},"asr":"3:22"}]""").commit()
        c.getSharedPreferences("adhan_settings",0).edit().putString("settings","""{"afterIqamaSilent":{"enabled":true,"minutes":{"asr":16}}}""").commit()
        AdhanSchedule.schedule(c)
        val alarms=shadowOf(c.getSystemService(Context.ALARM_SERVICE) as AlarmManager).scheduledAlarms
        val p=alarms.first{shadowOf(it.operation).savedIntent.action=="IQAMA_QUIET"}
        val b=alarms.first{shadowOf(it.operation).savedIntent.action=="IQAMA_QUIET_BACKUP"}
        assertEquals(p.triggerAtTime+20000L,b.triggerAtTime)
        assertFalse(alarms.any{shadowOf(it.operation).savedIntent.action=="ADHAN_QUIET"})
    }
    @Test fun duplicateDoesNotUndoManualRingerChange(){
        allow()
        val am=c.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        am.ringerMode=AudioManager.RINGER_MODE_NORMAL
        val now=System.currentTimeMillis()
        assertTrue(AdhanPlaybackService.activateQuiet(c,now+120000L,now))
        am.ringerMode=AudioManager.RINGER_MODE_VIBRATE
        assertTrue(AdhanPlaybackService.activateQuiet(c,now+120000L,now))
        assertEquals(AudioManager.RINGER_MODE_VIBRATE,am.ringerMode)
    }
}
