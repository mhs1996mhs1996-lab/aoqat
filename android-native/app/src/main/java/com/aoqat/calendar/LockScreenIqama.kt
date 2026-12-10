package com.aoqat.calendar

import android.content.Context
import java.time.LocalDate

/**
 * Only reads the existing native iqama preferences and offline prayer events.
 * All boundaries are shared with IqamaNativeScheduler and the original service.
 * Only silent lock-screen display boundaries are scheduled, not adhan alarms.
 */
object LockScreenIqama {
    enum class Phase { REMAINING, ELAPSED }
    data class Display(val prayerId:String, val phase:Phase, val startAt:Long, val threshold:Long, val endAt:Long, val fridayTitle:String?=null) {
        fun remaining(now:Long):Long=if(phase==Phase.REMAINING)(threshold-now).coerceAtLeast(0L)
            else (now-threshold).coerceAtLeast(0L)
        val title:String get()=fridayTitle ?: if(phase==Phase.REMAINING)"باقي على الإقامة" else "مضى على الإقامة"
    }
    // Half-open intervals avoid a second competing clock at the zero boundary.
    fun phase(prayerId:String, prayerAt:Long, beforeMs:Long, totalMs:Long, now:Long):Display? {
        if(prayerAt<=0L || prayerId !in PrayerTimes.ids || beforeMs<0L || totalMs<=beforeMs ||
            now<prayerAt || now>=prayerAt+totalMs)return null
        val zero=prayerAt+beforeMs
        return Display(prayerId,if(now<zero)Phase.REMAINING else Phase.ELAPSED,
            prayerAt,zero,prayerAt+totalMs)
    }

    private fun localDay(now:Long)=java.time.Instant.ofEpochMilli(now).atZone(java.time.ZoneId.systemDefault()).toLocalDate()

    // Clock boundaries are sourced from the saved offline prayer schedule.
    fun nextWakeAt(now:Long,active:Display?,upcoming:List<Long>):Long? {
        val phaseEnd=active?.let { if(it.phase==Phase.REMAINING)it.threshold else it.endAt }
        return phaseEnd?.takeIf{it>now} ?: upcoming.firstOrNull{it>now}
    }
    fun nextRefreshAt(context:Context,now:Long=System.currentTimeMillis()):Long? {
        val events=PrayerTimes.events(context,localDay(now).minusDays(1))
        val active=current(context,now)
        val future=events.filter{it.at>now}.map{it.at}
        val friday=FridaySurfaceClock.boundaries(context,events)
        return (future+friday+listOfNotNull(active?.let {
            if(it.phase==Phase.REMAINING)it.threshold else it.endAt
        })).filter{it>now}.minOrNull()
    }
    fun current(context:Context,now:Long=System.currentTimeMillis()):Display? {
        // Lock-screen countdown uses saved durations even when the separate
        // foreground iqama notification is turned off.
        val events=PrayerTimes.events(context,localDay(now).minusDays(1))
        FridaySurfaceClock.current(context,events,now)?.let{return it}
        return events
            .lastOrNull { prayer ->
                val durations=IqamaNativeScheduler.durations(context,prayer.id)
                !FridaySchedule.suppress(context,prayer.id,prayer.at) &&
                    phase(prayer.id,prayer.at,durations.beforeMs,durations.totalMs,now)!=null
            }?.let{p->
                val d=IqamaNativeScheduler.durations(context,p.id)
                phase(p.id,p.at,d.beforeMs,d.totalMs,now)
            }
    }
}
