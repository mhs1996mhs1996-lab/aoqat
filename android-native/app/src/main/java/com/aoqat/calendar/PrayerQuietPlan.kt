package com.aoqat.calendar

import org.json.JSONObject

/** Absolute intervals. Display and playback state are not inputs. */
object PrayerQuietPlan {
    data class Window(val start:Long,val end:Long,val mode:String="silent") {
        fun active(now:Long)=now>=start && now<end
    }
    fun friday(config:JSONObject,at:Long):Window? {
        if(!config.optBoolean("enabled") || !config.optBoolean("quiet",true) || at<=0)return null
        val t=FridayCycle.Timing(at,config.optInt("reminder",15),config.optInt("sermon",35))
        val start=when(config.optString("quietTiming")){
            "first"->t.first
            "dhuhr"->t.second
            "custom"->t.first-config.optInt("quietBefore",15).coerceIn(0,180)*60_000L
            else->t.first-15*60_000L
        }
        // Old installations retain their original deadline until a separate duration is selected.
        val minutes=config.optInt("quietMinutes",0)
        val end=if(minutes>0)start+minutes.coerceIn(1,360)*60_000L else t.end
        return Window(start,end,if(config.optString("quietMode")=="dnd")"dnd" else "silent")
    }
    fun active(windows:List<Window>,now:Long):Window? {
        val current=windows.filter{it.active(now)}
        if(current.isEmpty())return null
        return Window(current.minOf{it.start},current.maxOf{it.end},
            if(current.any{it.mode=="silent"})"silent" else "dnd")
    }
}
