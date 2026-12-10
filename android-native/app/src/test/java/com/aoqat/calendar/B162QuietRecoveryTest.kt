package com.aoqat.calendar
import android.app.AlarmManager
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34])
class B162QuietRecoveryTest {
    private val c:Context get()=RuntimeEnvironment.getApplication()
    private fun seed(end:Long,previous:Int){
        org.robolectric.shadows.ShadowAlarmManager.setCanScheduleExactAlarms(true)
        val nm=c.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        shadowOf(nm).setNotificationPolicyAccessGranted(true)
        (c.getSystemService(Context.AUDIO_SERVICE) as AudioManager).ringerMode=AudioManager.RINGER_MODE_SILENT
        c.getSharedPreferences("adhan_ringer",0).edit().clear().putBoolean("changed",true)
            .putInt("previous",previous).putLong("end",end).putBoolean("managedWindow",true).commit()
    }
    @Test fun independentServiceRestoresExpiredRingerWithoutActivity(){
        seed(System.currentTimeMillis()-1000,AudioManager.RINGER_MODE_NORMAL)
        val controller=Robolectric.buildService(QuietRecoveryService::class.java).create()
        val service=controller.get()
        service.onStartCommand(Intent(c,QuietRecoveryService::class.java),0,1)
        assertEquals(AudioManager.RINGER_MODE_NORMAL,(c.getSystemService(Context.AUDIO_SERVICE) as AudioManager).ringerMode)
        assertFalse(c.getSharedPreferences("adhan_ringer",0).getBoolean("changed",false))
        controller.destroy()
    }
    @Test fun watchdogDoesNotRestoreBeforeDeadlineAndRestoresVibrate(){
        seed(System.currentTimeMillis()+60_000,AudioManager.RINGER_MODE_VIBRATE)
        val controller=Robolectric.buildService(QuietRecoveryService::class.java).create()
        val service=controller.get()
        service.checkDeadline()
        val audio=c.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        assertEquals(AudioManager.RINGER_MODE_SILENT,audio.ringerMode)
        c.getSharedPreferences("adhan_ringer",0).edit().putLong("end",System.currentTimeMillis()-1).commit()
        service.checkDeadline()
        assertEquals(AudioManager.RINGER_MODE_VIBRATE,audio.ringerMode)
        controller.destroy()
    }
    @Test fun primaryAndBackupUseExactDeadlines(){
        org.robolectric.shadows.ShadowAlarmManager.setCanScheduleExactAlarms(true)
        val end=System.currentTimeMillis()+60_000
        assertTrue(AdhanSchedule.scheduleSoundRecovery(c,end,true))
        val alarms=shadowOf(c.getSystemService(Context.ALARM_SERVICE) as AlarmManager).scheduledAlarms
        assertTrue(alarms.any{shadowOf(it.operation).savedIntent.action=="RESTORE_SOUND"&&it.triggerAtTime==end})
        assertTrue(alarms.any{shadowOf(it.operation).savedIntent.action=="RESTORE_SOUND_BACKUP"&&it.triggerAtTime==end+20_000})
        AdhanSchedule.cancelSoundRecovery(c)
        assertFalse(shadowOf(c.getSystemService(Context.ALARM_SERVICE) as AlarmManager).scheduledAlarms.any{shadowOf(it.operation).savedIntent.action in listOf("RESTORE_SOUND","RESTORE_SOUND_BACKUP")})
    }
}
