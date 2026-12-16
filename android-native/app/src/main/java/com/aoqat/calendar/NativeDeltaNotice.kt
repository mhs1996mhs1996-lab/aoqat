package com.aoqat.calendar

import android.app.*
import android.app.job.*
import android.content.*
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import org.json.JSONObject
import android.graphics.Color

/** Independent production-only notification channel; no automatic download or install. */
internal object NativeDeltaNotice {
    const val CHANNEL="native_update_available_v1"
    const val DETAILS="com.aoqat.calendar.NATIVE_DELTA_DETAILS"
    const val LATER="com.aoqat.calendar.NATIVE_DELTA_LATER"
    const val ID=60531
    const val JOB=60532
    const val PERIOD=NativeUpdateCheckGate.AUTO_INTERVAL
    private const val DISMISS_DELAY=30L*60*1000
    const val DISMISSED="com.aoqat.calendar.NATIVE_DELTA_DISMISSED"
    private const val LATER_DELAY=6L*60*60*1000
    private const val MAX_REPOSTS=3
    private fun prefs(c:Context)=c.getSharedPreferences("native_update_notice_v1",Context.MODE_PRIVATE)
    private fun build(c:Context)=c.packageManager.getPackageInfo(c.packageName,0).versionCode
    fun enabled(c:Context)=NativeDeltaFeed.allowed(c)&&NotificationManagerCompat.from(c).areNotificationsEnabled()
    fun schedule(c:Context){
        if(!NativeDeltaFeed.allowed(c))return
        try{
            val scheduler=c.getSystemService(Context.JOB_SCHEDULER_SERVICE) as JobScheduler
            if(scheduler.getPendingJob(JOB)?.intervalMillis==PERIOD)return
            scheduler.schedule(JobInfo.Builder(JOB,ComponentName(c,NativeDeltaNoticeJob::class.java))
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setPeriodic(PERIOD).setPersisted(true).build())
        }catch(_:Exception){}
    }
    @Synchronized fun clearObsolete(c:Context){
        if(!NativeDeltaFeed.allowed(c))return
        val p=prefs(c)
        if(p.getInt("base",-1)!=build(c)||p.getLong("expiry",0)<=System.currentTimeMillis()){
            (c.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).cancel(ID)
            p.edit().clear().apply()
        }
    }
    @Synchronized fun defer(c:Context,i:Intent){
        if(!NativeDeltaFeed.allowed(c)||i.action !in listOf(LATER,DISMISSED))return
        val p=prefs(c)
        val base=i.getIntExtra("base",-1);val target=i.getLongExtra("target",-1)
        val expiry=i.getLongExtra("expiry",-1)
        if(base!=build(c)||p.getInt("base",-1)!=base||p.getLong("target",-1)!=target||p.getLong("expiry",-1)!=expiry||expiry<=System.currentTimeMillis())return
        val now=System.currentTimeMillis()
        val delay=if(i.action==LATER)LATER_DELAY else DISMISS_DELAY
        if(p.getInt("reposts",0)<MAX_REPOSTS && p.getLong("next",0L)==0L)
            p.edit().putLong("next",now+delay).apply()
        if(i.action==LATER){
            (c.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).cancel(ID)
            NativeUpdateReports.record(c,base,target.toInt(),"deferred")
        }
    }
    @Synchronized fun post(c:Context,m:JSONObject){
        if(!enabled(c))return
        try{
            // Recheck signed metadata and installed build before displaying.
            val base=build(c)
            if(NativeLatestRelease.isFull(m))NativeLatestRelease.verifyOffer(m,base,System.currentTimeMillis()) else NativeDeltaManifest.verify(m,base,System.currentTimeMillis())
            val target=m.getLong("targetBuild");val expiry=m.getLong("expiresAt")
            val p=prefs(c)
            val same=p.getInt("base",-1)==base&&p.getLong("target",-1)==target&&p.getString("hash","")==m.getString("targetSha256")
            val nm=c.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val reposts=if(same)p.getInt("reposts",0) else 0
            if(same){
                val next=p.getLong("next",0L)
                if(reposts>=MAX_REPOSTS||next==0L||System.currentTimeMillis()<next)return
                if(nm.activeNotifications.any{it.id==ID})return
            }
            nm.createNotificationChannel(NotificationChannel(CHANNEL,"تحديثات التطبيق",NotificationManager.IMPORTANCE_DEFAULT))
            if(nm.getNotificationChannel(CHANNEL)?.importance==NotificationManager.IMPORTANCE_NONE)return
            val flags=PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            val details=PendingIntent.getActivity(c,ID,Intent(c,NativeDeltaActivity::class.java).setAction(DETAILS),flags)
            val update=PendingIntent.getActivity(c,ID+1,Intent(c,NativeDeltaActivity::class.java).setAction(NativeDeltaFeed.ACTION),flags)
            val later=PendingIntent.getBroadcast(c,ID+2,Intent(c,NativeDeltaNoticeLaterReceiver::class.java).setAction(LATER)
                .putExtra("base",base).putExtra("target",target).putExtra("expiry",expiry),flags)
            val size=String.format(java.util.Locale.US,"%.2f",m.getLong("patchSize")/1000000.0)
            val summary="$size MB"
            val dismissed=PendingIntent.getBroadcast(c,ID+3,Intent(c,NativeDeltaNoticeLaterReceiver::class.java).setAction(DISMISSED)
                .putExtra("base",base).putExtra("target",target).putExtra("expiry",expiry),flags)
            // Use the system's integrated surface; no rectangular custom background.
            // The OS chooses contrast, card shape, and collapsed action visibility.
            val n=NotificationCompat.Builder(c,CHANNEL).setSmallIcon(R.drawable.native_delta_notice_icon)
                .setColor(Color.rgb(53,92,166))
                .setContentTitle("يتوفر تحديث جديد")
                .setContentText(summary)
                .setContentIntent(details)
                .setDeleteIntent(dismissed)
                .addAction(R.drawable.native_delta_notice_icon,"تحديث الآن",update)
                .addAction(0,"لاحقاً",later)
                .setAutoCancel(true).setOnlyAlertOnce(true).setCategory(NotificationCompat.CATEGORY_RECOMMENDATION)
                .setTimeoutAfter(expiry-System.currentTimeMillis()).build()
            nm.notify(ID,n)
            NativeUpdateReports.record(c,base,target.toInt(),"notified")
            p.edit().putInt("base",base).putLong("target",target).putLong("expiry",expiry)
                .putString("hash",m.getString("targetSha256")).putInt("reposts",if(same)reposts+1 else 0).putLong("next",0L).apply()
        }catch(_:Exception){}
    }
}
