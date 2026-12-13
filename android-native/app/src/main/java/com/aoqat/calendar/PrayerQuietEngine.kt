package com.aoqat.calendar

import android.app.AlarmManager
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.os.Build
import org.json.JSONObject
import java.time.LocalDate

/** Sole owner of scheduled prayer quiet sessions. Native alarms are independent
 * of adhan playback, WebView, iqama display and Friday notification services. */
object PrayerQuietEngine {
    private fun prefs(c:Context)=c.getSharedPreferences("adhan_ringer",Context.MODE_PRIVATE)
    private fun manual(c:Context)=c.getSharedPreferences("adhan_quiet_manual",Context.MODE_PRIVATE)
    private fun audio(c:Context)=c.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private fun notifications(c:Context)=c.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
    private fun auditQuiet(c:Context, result:String, scheduledStart:Long=0L, deadline:Long=0L) {
        c.getSharedPreferences("adhan_quiet_diagnostics",Context.MODE_PRIVATE).edit()
            .putString("result",result).putLong("at",System.currentTimeMillis())
            .apply { if(scheduledStart>0L)putLong("scheduledStart",scheduledStart)
                     if(deadline>0L)putLong("end",deadline) }.commit()
    }
    fun quietStatus(c:Context):JSONObject {
        val nm=c.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val am=c.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val active=c.getSharedPreferences("adhan_ringer",Context.MODE_PRIVATE)
        val history=c.getSharedPreferences("adhan_quiet_diagnostics",Context.MODE_PRIVATE)
        val clock=c.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        return JSONObject()
            .put("permission",nm.isNotificationPolicyAccessGranted)
            .put("exactAlarm",android.os.Build.VERSION.SDK_INT<31 || clock.canScheduleExactAlarms())
            .put("ringer",am.ringerMode)
            .put("dnd",nm.currentInterruptionFilter)
            .put("appOwnsQuiet",active.getBoolean("changed",false))
            .put("activeUntil",active.getLong("end",0L))
            .put("lastResult",history.getString("result","never"))
            .put("lastAt",history.getLong("at",0L))
            .put("scheduledStart",history.getLong("scheduledStart",0L))
            .put("deadline",history.getLong("end",0L))
    }

    private fun regular(c:Context,p:PrayerTimes.Prayer):List<PrayerQuietPlan.Window>{
        val s=AdhanSchedule.settings(c)
        if(FridaySchedule.suppress(c,p.id,p.at))return listOfNotNull(PrayerQuietPlan.friday(FridaySchedule.config(c),p.at))
        return listOfNotNull(AtAdhanQuiet.window(s,p.id,p.at),
            AfterIqamaQuiet.window(s,p.id,p.at,IqamaNativeScheduler.durations(c,p.id).beforeMinutes))
            .map{PrayerQuietPlan.Window(it.first,it.second)}
    }
    private fun windows(c:Context)=PrayerTimes.events(c,LocalDate.now().minusDays(1)).flatMap{regular(c,it)}
    fun activeWindow(c:Context,now:Long=System.currentTimeMillis())=PrayerQuietPlan.active(windows(c),now)
    fun blocksAudio(c:Context,id:String="",at:Long=0L):Boolean{
        val now=System.currentTimeMillis()
        if(activeWindow(c,now)!=null)return true
        // Deterministic gate at delivery even if the quiet alarm and audio alarm race.
        if(at>0L && id in PrayerTimes.ids && !FridaySchedule.suppress(c,id,at))
            return AtAdhanQuiet.window(AdhanSchedule.settings(c),id,at)?.let{now>=it.first}==true
        if(at>0L && id in listOf("fridayFirst","fridaySecond"))
            return PrayerQuietPlan.friday(FridaySchedule.config(c),at+if(id=="fridayFirst")900_000L else 0L)?.active(now)==true
        return false
    }
    /** Both boundaries are registered before changing the device. Old request
     * codes are explicitly cancelled, including Friday's separate owner. */
    @Synchronized fun schedule(c:Context){
        val now=System.currentTimeMillis()
        val s=AdhanSchedule.settings(c)
        val wanted=mutableSetOf<Pair<Int,String>>()
        fun queue(slot:Int,action:String,at:Long,p:PrayerTimes.Prayer){
            wanted.add(slot to action)
            AdhanSchedule.alarm(c,slot,action,at,p)
        }
        PrayerTimes.events(c).take(40).forEachIndexed{i,p->
            fun put(w:PrayerQuietPlan.Window?,slot:Int,backup:Int,endSlot:Int,action:String){
                if(w==null||w.end<=now)return
                val start=maxOf(w.start,now+100L)
                queue(slot,action,start,p)
                if(start+20_000L<w.end)queue(backup,action+"_BACKUP",start+20_000L,p)
                queue(endSlot,"QUIET_BOUNDARY",w.end,p)
            }
            if(FridaySchedule.suppress(c,p.id,p.at)){
                put(PrayerQuietPlan.friday(FridaySchedule.config(c),p.at),61200+i,61300+i,61400+i,"FRIDAY_QUIET")
            }else{
                put(AtAdhanQuiet.window(s,p.id,p.at)?.let{PrayerQuietPlan.Window(it.first,it.second)},60700+i,61000+i,61500+i,"ADHAN_QUIET")
                put(AfterIqamaQuiet.window(s,p.id,p.at,IqamaNativeScheduler.durations(c,p.id).beforeMinutes)?.let{PrayerQuietPlan.Window(it.first,it.second)},60500+i,61100+i,61600+i,"IQAMA_QUIET")
            }
        }
        for(i in 0..39)for(pair in listOf(60700+i to "ADHAN_QUIET",61000+i to "ADHAN_QUIET_BACKUP",60500+i to "IQAMA_QUIET",61100+i to "IQAMA_QUIET_BACKUP",61200+i to "FRIDAY_QUIET",61300+i to "FRIDAY_QUIET_BACKUP",61400+i to "QUIET_BOUNDARY",61500+i to "QUIET_BOUNDARY",61600+i to "QUIET_BOUNDARY"))
            if(pair !in wanted)AdhanSchedule.cancel(c,pair.first,pair.second)
        reconcile(c)
    }
    @Synchronized fun reconcile(c:Context){
        migrateFriday(c)
        val window=activeWindow(c)
        if(window==null){
            restore(c)
        }else{
            applyWindow(c,window,true)
        }
    }
    /** Compatibility for the exact old start broadcasts and independent recovery hints.
     * Never use elapsed-counter length, playback state or delivery time as a deadline. */
    fun start(c:Context,window:PrayerQuietPlan.Window){
        val now=System.currentTimeMillis()
        if(!window.active(now))return
        val combined=PrayerQuietPlan.active(listOfNotNull(window,activeWindow(c,now)),now)?:return
        applyWindow(c,combined,false)
    }
    @Synchronized fun migrateFriday(c:Context){
        val old=c.getSharedPreferences("friday_quiet",Context.MODE_PRIVATE)
        if(!old.getBoolean("active",false))return
        val p=prefs(c);val am=audio(c);val nm=notifications(c)
        val mode=old.getString("mode","silent")
        val e=p.edit().putBoolean("changed",true).putBoolean("managedWindow",true)
            .putLong("end",maxOf(p.getLong("end",0),old.getLong("end",0)))
        if(!p.getBoolean("changed",false)){
            e.putInt("previous",old.getInt("ringer",am.ringerMode))
                .putInt("previousFilter",old.getInt("filter",nm.currentInterruptionFilter))
                .putBoolean("ringerOwned",mode!="dnd")
        }
        if(mode=="dnd"||mode=="combined")e.putBoolean("dndApplied",true)
            .putInt("appliedFilter",NotificationManager.INTERRUPTION_FILTER_ALARMS)
        if(e.commit())old.edit().clear().commit()
    }
    @Synchronized fun applyWindow(c:Context,w:PrayerQuietPlan.Window,replaceDeadline:Boolean=false):Boolean{
        val now=System.currentTimeMillis()
        if(!w.active(now))return false
        val nm=notifications(c);val am=audio(c);val p=prefs(c)
        if(!nm.isNotificationPolicyAccessGranted){auditQuiet(c,"permission_missing",w.start,w.end);return false}
        val clock=c.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        if(Build.VERSION.SDK_INT>=31&&!clock.canScheduleExactAlarms()){auditQuiet(c,"exact_alarm_missing",w.start,w.end);return false}
        if(manual(c).getLong("until",0)>now)return true
        // A simultaneous audio exception must not take ownership of our quiet state.
        if(AdhanPlaybackService.running)AdhanPlaybackService.stop(c)
        if(PrayerAlarmAudio.running)c.stopService(Intent(c,PrayerAlarmService::class.java))
        PrayerAudioDnd.restore(c)
        if(PrayerAudioDnd.hasActiveException(c)){auditQuiet(c,"audio_exception_restore_pending",w.start,w.end);return false}
        val owned=p.getBoolean("changed",false)
        val ringerOwned=p.getBoolean("ringerOwned",owned)
        val filterOwned=p.getBoolean("dndApplied",false)
        val appliedFilter=p.getInt("appliedFilter",NotificationManager.INTERRUPTION_FILTER_NONE)
        val until=if(owned&&!replaceDeadline)maxOf(w.end,p.getLong("end",0))else w.end
        if(owned && p.getBoolean("verified",true) && ((ringerOwned && am.ringerMode!=AudioManager.RINGER_MODE_SILENT) ||
            (filterOwned && nm.currentInterruptionFilter!=appliedFilter))){
            if(!manual(c).edit().putLong("until",until).commit())return false
            // Restore only the other state that is still ours, not the user's new choice.
            restore(c)
            auditQuiet(c,"manual_override",w.start,until)
            return true
        }
        val needsRinger=w.mode=="silent" && am.ringerMode!=AudioManager.RINGER_MODE_SILENT
        val currentFilter=nm.currentInterruptionFilter
        val needsDnd=w.mode=="dnd" && currentFilter!=NotificationManager.INTERRUPTION_FILTER_ALARMS &&
            currentFilter!=NotificationManager.INTERRUPTION_FILTER_NONE
        if(!owned&&!needsRinger&&!needsDnd){auditQuiet(c,"already_silent",w.start,until);return true}
        if(!AdhanSchedule.scheduleSoundRecovery(c,until,true)){auditQuiet(c,"recovery_alarm_failed",w.start,until);return false}
        val e=p.edit().putBoolean("changed",true).putLong("end",until).putBoolean("managedWindow",true)
            .putBoolean("verified",false)
        if(!owned)e.putInt("previous",am.ringerMode).putInt("previousFilter",currentFilter)
            .putInt("previousRingVolume",am.getStreamVolume(AudioManager.STREAM_RING))
        e.putBoolean("ringerOwned",ringerOwned||needsRinger)
        // Commit intent before invoking the platform, including the possible
        // AudioManager-induced DND transition. Retain it if the process dies.
        if(needsDnd)e.putBoolean("dndApplied",true).putInt("appliedFilter",NotificationManager.INTERRUPTION_FILTER_ALARMS)
        else if(needsRinger&&!filterOwned)e.putBoolean("dndApplied",true).putInt("appliedFilter",NotificationManager.INTERRUPTION_FILTER_NONE)
        if(!e.commit()){auditQuiet(c,"state_write_failed",w.start,until);return false}
        try{
            if(needsRinger){
                am.ringerMode=AudioManager.RINGER_MODE_SILENT
                // Existing user DND must not be weakened. Android/OEMs may
                // couple ringer and filter; record the actual change instead
                // of undoing an otherwise successful silent transition.
                if(currentFilter!=NotificationManager.INTERRUPTION_FILTER_ALL &&
                    nm.currentInterruptionFilter!=currentFilter)nm.setInterruptionFilter(currentFilter)
            }
            if(needsDnd)nm.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_ALARMS)
        }catch(ex:Exception){android.util.Log.w("PrayerQuiet","Platform rejected quiet",ex)}
        val afterFilter=nm.currentInterruptionFilter
        val afterRinger=am.ringerMode
        val next=p.edit()
        if(afterFilter!=currentFilter)next.putBoolean("dndApplied",true).putInt("appliedFilter",afterFilter)
        else if(!filterOwned)next.putBoolean("dndApplied",false)
        if(afterRinger==AudioManager.RINGER_MODE_SILENT)next.putInt("appliedRingVolume",am.getStreamVolume(AudioManager.STREAM_RING))
        val ok=if(w.mode=="silent")afterRinger==AudioManager.RINGER_MODE_SILENT &&
            !(currentFilter!=NotificationManager.INTERRUPTION_FILTER_ALL && afterFilter==NotificationManager.INTERRUPTION_FILTER_ALL)
            else afterFilter in listOf(NotificationManager.INTERRUPTION_FILTER_ALARMS,NotificationManager.INTERRUPTION_FILTER_NONE)
        if(!next.putBoolean("verified",ok).commit()){auditQuiet(c,"state_write_failed",w.start,until);return false}
        QuietRecoveryService.ensure(c)
        auditQuiet(c,if(ok)if(owned)"active" else "applied" else "failed",w.start,until)
        return ok
    }
    @Synchronized fun restore(c:Context){
        val p=prefs(c)
        if(!p.getBoolean("changed",false))return
        val am=audio(c);val nm=notifications(c)
        val oldRinger=p.getInt("previous",AudioManager.RINGER_MODE_NORMAL)
        val oldFilter=p.getInt("previousFilter",NotificationManager.INTERRUPTION_FILTER_ALL)
        val currentFilter=nm.currentInterruptionFilter
        val filterOwned=p.getBoolean("dndApplied",false)
        val targetFilter=if(filterOwned&&currentFilter==p.getInt("appliedFilter",NotificationManager.INTERRUPTION_FILTER_NONE))oldFilter else currentFilter
        var ok=true
        val shouldRestoreRinger=p.getBoolean("ringerOwned",true)&&am.ringerMode==AudioManager.RINGER_MODE_SILENT&&oldRinger!=AudioManager.RINGER_MODE_SILENT
        // Persist restore targets so a partial OEM transition can be retried.
        if(!p.edit().putBoolean("restoring",true).commit())return
        try{
            if(shouldRestoreRinger){
                val restoreVolume=p.contains("previousRingVolume")&&p.contains("appliedRingVolume")&&
                    am.getStreamVolume(AudioManager.STREAM_RING)==p.getInt("appliedRingVolume",-1)
                am.ringerMode=oldRinger
                if(restoreVolume&&am.ringerMode==oldRinger)am.setStreamVolume(AudioManager.STREAM_RING,p.getInt("previousRingVolume",0),0)
                ok=am.ringerMode==oldRinger
            }
            if(nm.currentInterruptionFilter!=targetFilter){
                if(nm.isNotificationPolicyAccessGranted)nm.setInterruptionFilter(targetFilter)
                else ok=false
            }
            ok=ok&&nm.currentInterruptionFilter==targetFilter&&(!shouldRestoreRinger||am.ringerMode==oldRinger)
        }catch(ex:Exception){ok=false;android.util.Log.w("PrayerQuiet","Restore requires retry",ex)}
        if(ok&&p.edit().clear().commit()){
            auditQuiet(c,"restored");AdhanSchedule.cancelSoundRecovery(c);QuietRecoveryService.stop(c)
        }else{
            p.edit().putBoolean("verified",false).commit()
            auditQuiet(c,"restore_failed")
            AdhanSchedule.scheduleSoundRecovery(c,System.currentTimeMillis()+15_000L,false)
        }
    }
    fun retryUnverified(c:Context){
        val p=prefs(c)
        if(p.getBoolean("changed",false)&&!p.getBoolean("verified",true)&&p.getLong("end",0)>System.currentTimeMillis())
            activeWindow(c)?.let{applyWindow(c,it,true)}
    }
    @Synchronized fun recover(c:Context){
        migrateFriday(c)
        val p=prefs(c);val end=p.getLong("end",0L)
        if(!p.getBoolean("changed",false))return
        if(end<=System.currentTimeMillis()){
            val active=activeWindow(c)
            if(active!=null)applyWindow(c,active,true)else restore(c)
        }else{AdhanSchedule.scheduleSoundRecovery(c,end,false);QuietRecoveryService.ensure(c)}
    }
}
