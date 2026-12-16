package com.aoqat.calendar

import android.content.Context

/** Persist independent manual and automatic budgets across process restarts. */
internal object NativeUpdateCheckGate {
    const val MANUAL_INTERVAL=30L*60*1000
    const val AUTO_INTERVAL=6L*60*60*1000
    internal fun remaining(last:Long,now:Long,interval:Long):Long =
        if(last<=0L||now<last)0L else (interval-(now-last)).coerceAtLeast(0L)
    @Synchronized private fun reserve(c:Context,key:String,interval:Long):Long{
        val p=c.getSharedPreferences("native_update_check_gate_v1",Context.MODE_PRIVATE)
        val now=System.currentTimeMillis()
        val wait=remaining(p.getLong(key,0L),now,interval)
        if(wait>0)return wait
        if(!p.edit().putLong(key,now).commit())return interval
        return 0L
    }
    @Synchronized fun reserveManual(c:Context):Long{
        val wait=reserve(c,"manual",MANUAL_INTERVAL)
        if(wait==0L)c.getSharedPreferences("native_update_check_gate_v1",Context.MODE_PRIVATE)
            .edit().putLong("auto",System.currentTimeMillis()).commit()
        return wait
    }
    fun reserveAuto(c:Context)=reserve(c,"auto",AUTO_INTERVAL)
    // Android's six-hour job has its own periodic budget. Skip only a very
    // recent foreground/manual check, rather than skipping an entire period.
    fun reservePeriodic(c:Context)=reserve(c,"auto",MANUAL_INTERVAL)
}
