package com.aoqat.calendar

import android.content.Context
import org.json.JSONObject

/** Uses saved prayer identity and iqama durations, never WebView countdown text. */
object AfterIqamaQuiet {
    @Suppress("UNUSED_PARAMETER")
    fun window(settings: JSONObject, prayerId: String, prayerAt: Long, iqamaMinutes: Int, elapsedMinutes: Int = 10): Pair<Long, Long>? {
        val quiet=settings.optJSONObject("afterIqamaSilent") ?: return null
        // This feature has its own switch. The adhan audio master switch only
        // controls playback; it must never prevent the prayer-time quiet window.
        if (!quiet.optBoolean("enabled")) return null
        val duration=quiet.optJSONObject("minutes")?.optInt(prayerId,0)?.coerceIn(0,120) ?: 0
        if (duration==0 || prayerId !in PrayerTimes.ids || prayerAt<=0L) return null
        val start=prayerAt+iqamaMinutes.coerceIn(0,120)*60000L
        // Display duration is not the user's silent duration.
        return start to start+duration*60000L
    }
    /**
     * Independent confirmation from the notification countdown's exact zero point.
     * The ordinary IQAMA_QUIET alarm remains scheduled even when notifications are
     * turned off; both paths use the same absolute database + iqama deadline.
     * Never derive the start from the moment the application was opened.
     */
    fun onCountdownZero(c: Context, prayerAt: Long) {
        val state=c.getSharedPreferences("iqama_service_state",Context.MODE_PRIVATE)
        if(!state.getBoolean("active",false) || state.getLong("prayerAt",0L)!=prayerAt) return
        val prayerId=state.getString("prayerId","") ?: return
        if(prayerId in PrayerTimes.ids) start(c,prayerId,prayerAt)
    }

    fun start(c: Context, prayerId: String, prayerAt: Long) {
        if(FridaySchedule.suppress(c,prayerId,prayerAt))return
        val countdown=IqamaNativeScheduler.durations(c,prayerId)
        val times=window(AdhanSchedule.settings(c),prayerId,prayerAt,countdown.beforeMinutes,countdown.afterMinutes) ?: return
        val now=System.currentTimeMillis()
        if (now !in times.first until times.second) return
        PrayerQuietEngine.start(c,PrayerQuietPlan.Window(times.first,times.second))
    }

    fun onCountdownComplete(c: Context, prayerAt: Long) {
        val state=c.getSharedPreferences("iqama_service_state",Context.MODE_PRIVATE)
        // Keep this recovery independent of the foreground notification. OEMs
        // can close the service or the user can dismiss it before the boundary.
        // A stale event must never restore a newer prayer's quiet period.
        if(state.getLong("prayerAt",0L)!=prayerAt) {
            PrayerQuietEngine.recover(c)
            return
        }
        // A display-only completion must not restore sound early.
        PrayerQuietEngine.recover(c)
    }
}
