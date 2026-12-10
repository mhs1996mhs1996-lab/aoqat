package com.aoqat.calendar

import android.content.Context

/** Read-only Friday display adapter. Reuses existing FridayCycle timing.
 * Never changes audio, alarms for adhan, quiet mode, or the Friday service. */
internal object FridaySurfaceClock {
    fun display(t:FridayCycle.Timing,now:Long):LockScreenIqama.Display? {
        val f=FridayCycle.frame(t,now)?:return null
        return LockScreenIqama.Display("dhuhr",
            if(f.down)LockScreenIqama.Phase.REMAINING else LockScreenIqama.Phase.ELAPSED,
            t.start,f.base,f.boundary,f.title)
    }
    fun current(c:Context,events:List<PrayerTimes.Prayer>,now:Long):LockScreenIqama.Display? {
        if(!FridaySchedule.enabled(c))return null
        return events.asSequence().filter{it.friday}
            .mapNotNull{display(FridaySchedule.timing(c,it.at),now)}.firstOrNull()
    }
    fun boundaries(t:FridayCycle.Timing)=listOf(t.start,t.first,t.second,t.end)
    fun boundaries(c:Context,events:List<PrayerTimes.Prayer>):List<Long> =
        if(!FridaySchedule.enabled(c))emptyList() else events.filter{it.friday}
            .flatMap{boundaries(FridaySchedule.timing(c,it.at))}
}
