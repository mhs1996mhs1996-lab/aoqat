package com.aoqat.calendar

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.widget.RemoteViews
import java.time.LocalDate

/**
 * Two adjacent capsules, matching the app's main countdown strip:
 * next adhan on the right and the active before/after iqama on the left.
 * Uses local prayer times, without changing notifications or alarm logic.
 */
class PrayerCombinedWidget:AppWidgetProvider(){
    companion object {
        fun views(c:Context,now:Long=System.currentTimeMillis()):RemoteViews {
            val day=java.time.Instant.ofEpochMilli(now).atZone(java.time.ZoneId.systemDefault()).toLocalDate()
            val next=PrayerTimes.events(c,day).firstOrNull{it.at>now}
            val events=PrayerTimes.events(c,day.minusDays(1))
            val friday=FridaySurfaceClock.current(c,events,now)
            // Countdown data is independent of the optional legacy notification.
            val active=events.lastOrNull{event->
                val duration=IqamaNativeScheduler.durations(c,event.id)
                !FridaySchedule.suppress(c,event.id,event.at) &&
                    now>=event.at && now<event.at+duration.totalMs
            }
            val base=if(friday?.title=="باقي على أذان الجمعة الأول")R.layout.prayer_combined_widget_friday else R.layout.prayer_combined_widget
            val v=RemoteViews(c.packageName,WidgetAppearance.counterLayout(c,"combined",base))
            val nextText=if(next==null) "الأذان القادم" else "أذان ${PrayerTimes.names[next.id]} بعد"
            val boundary=active?.let{it.at+IqamaNativeScheduler.durations(c,it.id).beforeMs}
            val afterIqama=boundary!=null && now>=boundary
            val iqamaText=friday?.title ?: if(afterIqama)"مضى على الإقامة" else "باقي على الإقامة"
            WidgetAppearance.decorate(c,v,R.id.widget_combined_card,mapOf(
                R.id.widget_combined_next_label to (nextText to 12f),
                R.id.widget_combined_iqama_title to (iqamaText to if(friday!=null)11f else 12f)
            ),"combined")
            v.setChronometer(R.id.widget_combined_next_counter,
                SystemClock.elapsedRealtime()+((next?.at?:now)-now),"%s",next!=null)
            v.setChronometerCountDown(R.id.widget_combined_next_counter,true)
            if(next==null)v.setTextViewText(R.id.widget_combined_next_counter,"--:--")
            val iqamaCounter=R.id.widget_combined_iqama_counter
            if(friday!=null){
                v.setChronometer(iqamaCounter,SystemClock.elapsedRealtime()+friday.threshold-now,"%s",true)
                v.setChronometerCountDown(iqamaCounter,friday.phase==LockScreenIqama.Phase.REMAINING)
            }else if(boundary==null) {
                v.setChronometerCountDown(iqamaCounter,true)
                v.setChronometer(iqamaCounter,SystemClock.elapsedRealtime(),"%s",false)
                v.setTextViewText(iqamaCounter,SurfaceDigits.format(c,SurfaceDigits.HOME,"00:00"))
            }else if(now<boundary){
                v.setChronometer(iqamaCounter,SystemClock.elapsedRealtime()+boundary-now,"%s",true)
                v.setChronometerCountDown(iqamaCounter,true)
            }else{
                v.setChronometer(iqamaCounter,SystemClock.elapsedRealtime()-(now-boundary),"%s",true)
                v.setChronometerCountDown(iqamaCounter,false)
            }
            WidgetAppearance.decorateCounter(c,v,R.id.widget_combined_next_counter,"combined",13f)
            WidgetAppearance.decorateCounter(c,v,iqamaCounter,"combined",if(friday?.title=="باقي على أذان الجمعة الأول")13f else 15f)
            v.setOnClickPendingIntent(R.id.widget_combined_root,PendingIntent.getActivity(c,60540,
                Intent(c,MainActivity::class.java),PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
            return v
        }
    }
    override fun onUpdate(c:Context,m:AppWidgetManager,ids:IntArray){PrayerWidget.update(c)}
    override fun onAppWidgetOptionsChanged(c:Context,m:AppWidgetManager,id:Int,options:android.os.Bundle){PrayerWidget.update(c)}
}
