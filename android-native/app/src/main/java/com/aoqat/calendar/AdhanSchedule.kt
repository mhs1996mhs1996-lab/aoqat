package com.aoqat.calendar

import android.app.*
import android.content.*
import android.os.Build
import org.json.JSONArray
import org.json.JSONObject
import java.time.*

/** One database cache, explicit prayer identity, absolute deadlines; UI never starts scheduled audio. */
object PrayerTimes {
    val ids = listOf("fajr", "dhuhr", "asr", "maghrib", "isha")
    val names = mapOf("fajr" to "الفجر", "dhuhr" to "الظهر", "asr" to "العصر", "maghrib" to "المغرب", "isha" to "العشاء")
    fun minutes(value: String, id: String): Int? {
        val m = Regex("^(\\d{1,2}):(\\d{2})").find(value) ?: return null
        var h = m.groupValues[1].toInt(); val n = m.groupValues[2].toInt()
        if (h !in 0..23 || n !in 0..59) return null
        if (id in listOf("asr", "maghrib", "isha") && h < 12) h += 12
        if (id in listOf("fajr", "sunrise") && h == 12) h = 0
        return h * 60 + n
    }
    data class Prayer(val id: String, val at: Long, val friday: Boolean)
    fun rows(c: Context): JSONArray = PrayerTimeChoice.apply(OfflinePrayerSync.rows(c), PrayerTimeChoice.settings(c))
    fun events(c: Context, today: LocalDate = LocalDate.now()): List<Prayer> {
        val rows = rows(c); val out = mutableListOf<Prayer>()
        for (offset in 0L..7L) {
            val d = today.plusDays(offset)
            val row = (0 until rows.length()).map { rows.getJSONObject(it) }.firstOrNull { it.optInt("gregorian_month") == d.monthValue && it.optInt("gregorian_day") == d.dayOfMonth } ?: continue
            for (id in ids) {
                val n = minutes(row.optString(id), id) ?: continue
                out.add(Prayer(id, d.atStartOfDay().plusMinutes(n.toLong()).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli(), id == "dhuhr" && d.dayOfWeek == DayOfWeek.FRIDAY))
            }
        }
        return out.sortedBy { it.at }
    }
}
object AdhanSchedule {
    private fun prefs(c: Context) = c.getSharedPreferences("adhan_settings", Context.MODE_PRIVATE)
    fun settings(c: Context): JSONObject = try { JSONObject(prefs(c).getString("settings", "{}")) } catch (_: Exception) { JSONObject() }
    private fun deliveryKey(id: String, at: Long) = "delivered_$id"
    fun delivered(c: Context, p: PrayerTimes.Prayer) = prefs(c).getLong(deliveryKey(p.id,p.at),0) == p.at
    @Synchronized fun claim(c: Context, id: String, at: Long): Boolean {
        val now=System.currentTimeMillis()
        val special=id in listOf("fridayFirst","fridaySecond")
        if (FridaySchedule.suppress(c,id,at) || (if(special)!FridaySchedule.enabled(c) else !enabled(c)) || id !in PrayerTimes.ids+listOf("fridayFirst","fridaySecond") || now-at !in 0L until 120000L || (!special && at < prefs(c).getLong("enabledAt",0))) return false
        val key=deliveryKey(id,at)
        if (prefs(c).getLong(key,0)==at) return false
        val saved=prefs(c).edit().putLong(key,at).commit()
        if(saved&&!special)alarm(c,60480+PrayerTimes.ids.indexOf(id),"VERIFY_PLAY",now+8000,PrayerTimes.Prayer(id,at,false))
        return saved
    }
    fun confirmStarted(c:Context,id:String,at:Long){prefs(c).edit().putLong("started_$id",at).commit()}
    fun started(c:Context,id:String,at:Long)=prefs(c).getLong("started_$id",0)==at
    @Synchronized fun release(c: Context,id: String,at: Long) {
        if (prefs(c).getLong(deliveryKey(id,at),0)==at) prefs(c).edit().remove(deliveryKey(id,at)).commit()
    }
    @Synchronized fun retry(c: Context, id: String, at: Long) {
        release(c,id,at)
        if (!enabled(c) || id !in PrayerTimes.ids || settings(c).optJSONObject("modes")?.optString(id,"sound") in listOf("silent","vibrate") || System.currentTimeMillis()-at !in 0L until 115000L) return
        val p=prefs(c);val same=p.getLong("retryAt_$id",0)==at
        val count=if(same)p.getInt("retryCount_$id",0)else 0
        if(count>=2)return
        p.edit().putLong("retryAt_$id",at).putInt("retryCount_$id",count+1).apply()
        alarm(c,60490+PrayerTimes.ids.indexOf(id),"PLAY",System.currentTimeMillis()+2000,
            PrayerTimes.Prayer(id,at,id=="dhuhr"&&LocalDate.now().dayOfWeek==DayOfWeek.FRIDAY))
    }
    fun enabled(c: Context) = settings(c).optBoolean("enabled", false)
    private val quietWorker=java.util.concurrent.ScheduledThreadPoolExecutor(1).apply {
        removeOnCancelPolicy=true
    }
    private var quietRefresh:java.util.concurrent.ScheduledFuture<*>?=null
    private val quietSettingsLock=Any()

    // Immediate small preferences write, independent of the audio, widget,
    // Quran, network and reminder settings. Coalesce expensive alarm work.
    fun configureQuiet(c:Context,json:String):Boolean? = synchronized(quietSettingsLock) {
        val incoming=try{JSONObject(json)}catch(_:Exception){return@synchronized null}
        val current=settings(c)
        var newlyEnabled=false
        for(key in listOf("atAdhanSilent","afterIqamaSilent")){
            val group=incoming.optJSONObject(key)?:return@synchronized null
            val minutes=group.optJSONObject("minutes")?:return@synchronized null
            val old=current.optJSONObject(key)
            val enabled=group.optBoolean("enabled")
            newlyEnabled=newlyEnabled || (enabled && old?.optBoolean("enabled")!=true)
            val clean=JSONObject()
            for(id in PrayerTimes.ids)clean.put(id,minutes.optInt(id,if(key=="atAdhanSilent")10 else 0).coerceIn(0,120))
            current.put(key,JSONObject().put("enabled",enabled).put("minutes",clean))
        }
        current.remove("afterSilent")
        prefs(c).edit().putString("settings",current.toString()).commit()
        val app=c.applicationContext
        quietRefresh?.cancel(false)
        quietRefresh=quietWorker.schedule({
            try { scheduleQuietOnly(app); reconcileQuiet(app) }
            catch(e:Exception){android.util.Log.e("IqamaQuiet","Quiet settings scheduling failed",e)}
        },180,java.util.concurrent.TimeUnit.MILLISECONDS)
        newlyEnabled
    }

    @Synchronized fun scheduleQuietOnly(c:Context) {
        val s=settings(c);val now=System.currentTimeMillis()
        val wanted=mutableSetOf<Pair<Int,String>>()
        fun queue(slot:Int,action:String,at:Long,p:PrayerTimes.Prayer){
            wanted.add(slot to action);alarm(c,slot,action,at,p)
        }
        for((i,p) in PrayerTimes.events(c).withIndex())if(i<40&&!FridaySchedule.suppress(c,p.id,p.at)){
            AtAdhanQuiet.window(s,p.id,p.at)?.let{(start,end)->
                if(end>now){queue(60700+i,"ADHAN_QUIET",maxOf(start,now+100L),p);if(maxOf(start,now)+20000L<end)queue(61000+i,"ADHAN_QUIET_BACKUP",maxOf(start,now)+20000L,p)}
            }
            AfterIqamaQuiet.window(s,p.id,p.at,IqamaNativeScheduler.durations(c,p.id).beforeMinutes)?.let{(start,end)->
                if(end>now){queue(60500+i,"IQAMA_QUIET",maxOf(start,now+100L),p);if(maxOf(start,now)+20000L<end)queue(61100+i,"IQAMA_QUIET_BACKUP",maxOf(start,now)+20000L,p)}
            }
        }
        for(i in 0..39)for((slot,action) in listOf(60700+i to "ADHAN_QUIET",60500+i to "IQAMA_QUIET",61000+i to "ADHAN_QUIET_BACKUP",61100+i to "IQAMA_QUIET_BACKUP"))
            if((slot to action) !in wanted)cancel(c,slot,action)
        if(s.optJSONObject("atAdhanSilent")?.optBoolean("enabled")==true ||
            s.optJSONObject("afterIqamaSilent")?.optBoolean("enabled")==true)
            alarm(c,60301,"REFRESH",LocalDate.now().plusDays(1).atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli())
    }

    private fun reconcileQuiet(c:Context){
        val now=System.currentTimeMillis();val s=settings(c)
        val windows=PrayerTimes.events(c,LocalDate.now().minusDays(1)).flatMap{p->
            if(FridaySchedule.suppress(c,p.id,p.at))emptyList()
            else listOfNotNull(AtAdhanQuiet.window(s,p.id,p.at),
                AfterIqamaQuiet.window(s,p.id,p.at,IqamaNativeScheduler.durations(c,p.id).beforeMinutes))
        }.filter{now in it.first until it.second}
        val end=windows.maxOfOrNull{it.second}
        AdhanPlaybackService.reconcileManagedQuiet(c,end)
    }
    fun configure(c: Context, json: String) {
        val s = try { JSONObject(json) } catch (_: Exception) { return }
        // Permission-dependent features must never appear enabled when Android refuses them.
        // Keep quiet-mode preferences saved even before the user grants the system permission.
        synchronized(quietSettingsLock){
            s.remove("afterSilent")
            if (s.optBoolean("enabled") && !enabled(c)) prefs(c).edit().putLong("enabledAt",System.currentTimeMillis()).apply()
            prefs(c).edit().putString("settings", s.toString()).commit()
        }
        if (!s.optBoolean("enabled") || s.optJSONObject("modes")?.optString(AdhanPlaybackService.activePrayerId)=="silent") c.stopService(Intent(c, AdhanPlaybackService::class.java))
        schedule(c)
        IqamaNativeScheduler.scheduleCached(c)
        PrayerAlarm.schedule(c)
        if (LockScreenPrayer.enabled(c) && LockScreenPrayer.notificationsAllowed(c)) LockScreenPrayer.showNow(c)
        else if (s.optBoolean("persistent")) NextPrayerService.start(c)
        else c.stopService(Intent(c, NextPrayerService::class.java))
        PrayerWidget.update(c)
        Thread { IqamaNativeScheduler.refresh(c) }.start()
    }
    fun storeRows(c: Context, value: String) {
        try { val a = JSONArray(value); if (a.length() > 0) c.getSharedPreferences("iqama_schedule", Context.MODE_PRIVATE).edit().putString("rows", OfflinePrayerSync.merge(OfflinePrayerSync.rows(c), a).toString()).commit() } catch (_: Exception) { return }
        schedule(c); IqamaNativeScheduler.scheduleCached(c); PrayerAlarm.schedule(c); PrayerWidget.update(c); CommunityReminders.refresh(c)
        if (LockScreenPrayer.enabled(c)) LockScreenPrayer.showNow(c)
    }
    fun scheduleSoundRecovery(c:Context,at:Long,exactRequired:Boolean):Boolean {
        val am=c.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val exact=Build.VERSION.SDK_INT<31||am.canScheduleExactAlarms()
        if(exactRequired&&!exact)return false
        return try{
            val pi=PendingIntent.getBroadcast(c,60403,Intent(c,AdhanReceiver::class.java).setAction("RESTORE_SOUND"),PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            if(exact){
                val show=PendingIntent.getActivity(c,60403,Intent(c,MainActivity::class.java),PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
                am.setAlarmClock(AlarmManager.AlarmClockInfo(at,show),pi)
            }
            else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP,at,pi)
            val backup=PendingIntent.getBroadcast(c,60404,Intent(c,AdhanReceiver::class.java).setAction("RESTORE_SOUND_BACKUP"),PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            if(exact)am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP,at+20000L,backup)
            else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP,at+20000L,backup)
            true
        }catch(_:Exception){false}
    }
    fun cancelSoundRecovery(c:Context){
        for((id,action) in listOf(60403 to "RESTORE_SOUND",60404 to "RESTORE_SOUND_BACKUP"))try{cancel(c,id,action)}catch(_:Exception){}
    }
    fun alarm(c: Context, id: Int, action: String, at: Long, prayer: PrayerTimes.Prayer? = null) {
        val am = c.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        if (Build.VERSION.SDK_INT >= 31 && !am.canScheduleExactAlarms()) return
        val intent = Intent(c, AdhanReceiver::class.java).setAction(action)
        prayer?.let { intent.putExtra("prayerId", it.id).putExtra("prayerAt", it.at).putExtra("friday", it.friday) }
        val pi = PendingIntent.getBroadcast(c, id, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        if (action in listOf("PLAY","VERIFY_DUE","PREWARM","IQAMA_QUIET","ADHAN_QUIET","ADHAN_QUIET_BACKUP","IQAMA_QUIET_BACKUP","RESTORE_SOUND")) {
            val show = PendingIntent.getActivity(c, id, Intent(c, MainActivity::class.java), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            am.setAlarmClock(AlarmManager.AlarmClockInfo(at, show), pi)
        } else am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
    }
    private fun cancel(c: Context, id: Int, action: String) {
        val pi = PendingIntent.getBroadcast(c, id, Intent(c, AdhanReceiver::class.java).setAction(action), PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE) ?: return
        (c.getSystemService(Context.ALARM_SERVICE) as AlarmManager).cancel(pi); pi.cancel()
    }
    @Synchronized fun schedule(c: Context) {
        FridaySchedule.schedule(c)
        PrayerNotifications.schedule(c)
        val s = settings(c); val now = System.currentTimeMillis(); val events = PrayerTimes.events(c)
        // Replace desired alarms in place; cancelling them all first leaves a delivery gap.
        val wanted=mutableSetOf<Pair<Int,String>>()
        fun queue(slot:Int,action:String,at:Long,p:PrayerTimes.Prayer){wanted.add(slot to action);alarm(c,slot,action,at,p)}
        for ((i,p) in events.withIndex()) if (i < 40 && !FridaySchedule.suppress(c,p.id,p.at)) {
            AtAdhanQuiet.window(s,p.id,p.at)?.let { (start,end) ->
                if(end>now){queue(60700+i,"ADHAN_QUIET",maxOf(start,now+100),p);if(maxOf(start,now)+20000L<end)queue(61000+i,"ADHAN_QUIET_BACKUP",maxOf(start,now)+20000L,p)}
            }
            AfterIqamaQuiet.window(s,p.id,p.at,IqamaNativeScheduler.durations(c,p.id).beforeMinutes,IqamaNativeScheduler.durations(c,p.id).afterMinutes)?.let { (start,end) ->
                if(end>now){queue(60500+i,"IQAMA_QUIET",maxOf(start,now+100),p);if(maxOf(start,now)+20000L<end)queue(61100+i,"IQAMA_QUIET_BACKUP",maxOf(start,now)+20000L,p)}
            }
            if (!s.optBoolean("enabled", false)) continue
            val mode = s.optJSONObject("modes")?.optString(p.id, "sound") ?: "sound"
            val due = now-p.at in 0L until 120000L && p.at >= prefs(c).getLong("enabledAt",0) && !delivered(c,p)
            if (mode != "silent" && (p.at > now || due)) {
                if(mode=="sound" && p.at>now)
                    // Wake before the exact database minute to avoid OEM cold-start delay.
                    queue(60800+i,"PREWARM",maxOf(p.at-45000L,now+100L),p)
                queue(60000+i,"PLAY",maxOf(p.at,now+100),p)
                // Independent second chance if an OEM defers/drops the primary
                // receiver. The same delivery claim prevents duplicate adhan.
                if(!delivered(c,p) && p.at+4000L>now)
                    queue(60600+i,"VERIFY_DUE",maxOf(p.at+4000L,now+500L),p)
            }
            val before = s.optInt("reminder", 0).coerceIn(0,60)*60000L
            if (before > 0 && p.at-before > now) queue( 60100+i, "REMINDER", p.at-before, p)
            val suhoor = s.optInt("suhoor",0).coerceIn(0,120)*60000L
            if (p.id == "fajr" && suhoor > 0 && p.at-suhoor > now) queue( 60200+i, "SUHOOR", p.at-suhoor, p)
        }
        for(i in 0..39)for((slot,action) in listOf(60000+i to "PLAY",60600+i to "VERIFY_DUE",60800+i to "PREWARM",60100+i to "REMINDER",60200+i to "SUHOOR",60500+i to "IQAMA_QUIET",60700+i to "ADHAN_QUIET",61000+i to "ADHAN_QUIET_BACKUP",61100+i to "IQAMA_QUIET_BACKUP"))if((slot to action) !in wanted)cancel(c,slot,action)
        cancel(c, 60300, "NEXT")
        events.firstOrNull { it.at > now }?.let { if (s.optBoolean("persistent") || LockScreenPrayer.enabled(c) || PrayerWidget.exists(c)) alarm(c,60300,"NEXT",it.at+1000) }
        cancel(c,60301,"REFRESH")
        if (s.optBoolean("enabled") || s.optJSONObject("afterIqamaSilent")?.optBoolean("enabled")==true || s.optJSONObject("atAdhanSilent")?.optBoolean("enabled")==true || s.optJSONObject("friday")?.optBoolean("enabled")==true || s.optBoolean("persistent") || LockScreenPrayer.enabled(c) || PrayerWidget.exists(c)) alarm(c,60301,"REFRESH",LocalDate.now().plusDays(1).atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli())
        if (LockScreenPrayer.enabled(c)) LockScreenIqamaBoundaryReceiver.schedule(c)
        reconcileQuiet(c)
    }
}
class AdhanReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, intent: Intent) {
        when(intent.action) {
            "PREWARM" -> {
                val id=intent.getStringExtra("prayerId") ?: return
                val at=intent.getLongExtra("prayerAt",0L)
                val now=System.currentTimeMillis()
                val settings=AdhanSchedule.settings(c)
                if(id in PrayerTimes.ids && AdhanSchedule.enabled(c) &&
                    (settings.optJSONObject("modes")?.optString(id,"sound") ?: "sound")=="sound" &&
                    now>=at-60000L && now<at &&
                    !AdhanSchedule.delivered(c,PrayerTimes.Prayer(id,at,false))) {
                    AdhanDispatch.acquire(c,(at-now+15000L).coerceIn(15000L,75000L))
                }
            }
            "PLAY", "VERIFY_DUE" -> {
                val id=intent.getStringExtra("prayerId") ?: return
                val at=intent.getLongExtra("prayerAt",0)
                if (AdhanSchedule.claim(c,id,at)) {
                    c.getSharedPreferences("adhan_delivery_diagnostics",Context.MODE_PRIVATE).edit()
                        .putLong("receiver_$id",System.currentTimeMillis())
                        .putLong("expected_$id",at).apply()
                    AdhanDispatch.acquire(c)
                    try { androidx.core.content.ContextCompat.startForegroundService(c, Intent(c, AdhanPlaybackService::class.java).putExtras(intent)) }
                    catch (e: Exception) { AdhanDispatch.release(); AdhanSchedule.retry(c,id,at); android.util.Log.e("AdhanReceiver","Unable to start scheduled adhan",e) }
                }
            }
            "VERIFY_PLAY" -> {
                val id=intent.getStringExtra("prayerId")?:return
                val at=intent.getLongExtra("prayerAt",0)
                if(!AdhanSchedule.started(c,id,at))AdhanSchedule.retry(c,id,at)
            }
            "REMINDER", "SUHOOR" -> if (AdhanSchedule.enabled(c) && !FridaySchedule.suppress(c,intent.getStringExtra("prayerId")?:"",intent.getLongExtra("prayerAt",0))) {
                val nm = c.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                val s=AdhanSchedule.settings(c)
                val override=s.optBoolean("overrideSilent");val screen=PhoneScreenAlerts.enabled(c)
                val channel="adhan_reminders_v1_${override}_${screen}"
                nm.createNotificationChannel(NotificationChannel(channel,"تذكيرات الصلاة والسحور",if(screen)NotificationManager.IMPORTANCE_HIGH else NotificationManager.IMPORTANCE_DEFAULT).apply{
                    if(override)setSound(android.media.RingtoneManager.getDefaultUri(android.media.RingtoneManager.TYPE_ALARM),android.media.AudioAttributes.Builder().setUsage(android.media.AudioAttributes.USAGE_ALARM).setContentType(android.media.AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
                })
                val title=if(intent.action=="SUHOOR")"تذكير بالسحور" else "اقترب وقت الصلاة"
                val prayer=PrayerTimes.names[intent.getStringExtra("prayerId")]?:""
                val n=Notification.Builder(c,channel).setSmallIcon(android.R.drawable.ic_lock_idle_alarm).setContentTitle(title).setContentText(prayer).setVisibility(Notification.VISIBILITY_PUBLIC).setAutoCancel(true).setTimeoutAfter(60000L).setContentIntent(PendingIntent.getActivity(c,0,Intent(c,MainActivity::class.java),PendingIntent.FLAG_IMMUTABLE))
                if(screen)n.setCategory(Notification.CATEGORY_ALARM).setFullScreenIntent(PendingIntent.getActivity(c,if(intent.action=="SUHOOR")60422 else 60421,Intent(c,AdhanScreenActivity::class.java).putExtra("reminderMessage","$title • $prayer"),PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT),true)
                nm.notify(if(intent.action=="SUHOOR")60402 else 60401,n.build())
                PhoneScreenAlerts.pulse(c)
            }
            "IQAMA_QUIET", "IQAMA_QUIET_BACKUP" -> AfterIqamaQuiet.start(c,intent.getStringExtra("prayerId") ?: return,intent.getLongExtra("prayerAt",0))
            "ADHAN_QUIET", "ADHAN_QUIET_BACKUP" -> AtAdhanQuiet.start(c,intent.getStringExtra("prayerId") ?: return,intent.getLongExtra("prayerAt",0))
            "RESTORE_SOUND", "RESTORE_SOUND_BACKUP" -> AdhanPlaybackService.restoreRingerIfExpired(c)
            "REFRESH" -> {
                AdhanSchedule.schedule(c)
                if(LockScreenPrayer.enabled(c) && LockScreenPrayer.notificationsAllowed(c))
                    LockScreenPrayer.showNow(c)
                val pending=goAsync()
                Thread { try { IqamaNativeScheduler.refresh(c) } finally { pending.finish() } }.start()
            }
            "NEXT" -> {
                PrayerWidget.update(c)
                if(LockScreenPrayer.enabled(c) && LockScreenPrayer.notificationsAllowed(c))
                    LockScreenPrayer.showNow(c)
                else if(NextPrayerService.wanted(c))NextPrayerService.start(c)
                AdhanSchedule.schedule(c)
            }
        }
    }
}


