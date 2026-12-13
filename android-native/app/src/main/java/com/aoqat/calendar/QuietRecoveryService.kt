package com.aoqat.calendar

import android.app.*
import android.content.*
import android.os.*
import androidx.core.content.ContextCompat

/** A bounded, independent watchdog for the user's temporary quiet window.
 * The persisted absolute deadline is authoritative. AlarmManager remains the
 * recovery path after process death. No audio, network or WebView dependency. */
class QuietRecoveryService:Service(){
    companion object {
        private const val ID=60405
        private const val CHANNEL="quiet_recovery_v1"
        private const val MAX_WAKE=125L*60_000L
        @Volatile private var running=false
        fun ensure(c:Context){
            val p=c.getSharedPreferences("adhan_ringer",Context.MODE_PRIVATE)
            if(!p.getBoolean("changed",false)||p.getLong("end",0L)<=0L||running)return
            try{ContextCompat.startForegroundService(c,Intent(c,QuietRecoveryService::class.java))}
            catch(e:Exception){android.util.Log.w("QuietRecovery","Foreground start refused; exact recovery alarms remain",e)}
        }
        fun stop(c:Context){if(running)try{c.stopService(Intent(c,QuietRecoveryService::class.java))}catch(_:Exception){}}
    }
    private val handler=Handler(Looper.getMainLooper())
    private var wake:PowerManager.WakeLock?=null
    private var heldUntil=0L
    private val tick=Runnable{checkDeadline()}
    override fun onBind(intent:Intent?) : IBinder?=null
    override fun onCreate(){super.onCreate();running=true}
    override fun onStartCommand(intent:Intent?,flags:Int,startId:Int):Int{
        val manager=getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        manager.createNotificationChannel(NotificationChannel(CHANNEL,"استعادة الصوت بعد الصلاة",NotificationManager.IMPORTANCE_LOW).apply{
            setSound(null,null);enableVibration(false);setShowBadge(false)
        })
        val notification=Notification.Builder(this,CHANNEL)
            .setSmallIcon(R.drawable.aoqat_notification_hourglass)
            .setContentTitle("الصامت المؤقت للصلاة")
            .setContentText("استعادة وضع الصوت تلقائياً عند انتهاء المدة")
            .setOngoing(true).setOnlyAlertOnce(true).setShowWhen(false)
            .setVisibility(Notification.VISIBILITY_PRIVATE).build()
        try{startForeground(ID,notification)}catch(e:Exception){
            android.util.Log.w("QuietRecovery","Cannot enter foreground; recovery alarms remain",e)
            stopSelf();return START_NOT_STICKY
        }
        checkDeadline()
        return START_STICKY
    }
    internal fun checkDeadline(){
        handler.removeCallbacks(tick)
        val p=getSharedPreferences("adhan_ringer",MODE_PRIVATE)
        if(!p.getBoolean("changed",false)){stopSelf();return}
        val end=p.getLong("end",0L)
        val now=System.currentTimeMillis()
        if(end>now)PrayerQuietEngine.retryUnverified(this)
        if(end<=now){
            PrayerQuietEngine.recover(this)
            if(!p.getBoolean("changed",false)){stopSelf();return}
            // A denied or transient OEM change must leave ownership intact.
            // Retry at short intervals without extending the configured end.
        }
        if(end<=0L || now-end>120_000L){stopSelf();return}
        val remain=(end-now).coerceAtLeast(0L)
        val span=(remain+60_000L).coerceIn(60_000L,MAX_WAKE)
        val mono=SystemClock.elapsedRealtime()
        if(wake?.isHeld!=true || heldUntil<mono+minOf(span,30_000L)){
            try{
                wake?.let{if(it.isHeld)it.release()}
                wake=(getSystemService(POWER_SERVICE) as PowerManager).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK,"aoqat:quiet-recovery").apply{setReferenceCounted(false);acquire(span)}
                heldUntil=mono+span
            }catch(e:Exception){android.util.Log.w("QuietRecovery","Wake lock unavailable; alarms remain",e)}
        }
        handler.postDelayed(tick,if(remain==0L)15_000L else minOf(remain,15_000L).coerceAtLeast(1L))
    }
    override fun onDestroy(){
        handler.removeCallbacks(tick)
        wake?.let{if(it.isHeld)it.release()}
        wake=null;running=false
        stopForeground(STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }
}
