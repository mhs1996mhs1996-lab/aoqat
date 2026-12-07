package com.aoqat.calendar

import android.app.job.JobParameters
import android.app.job.JobService
import java.util.concurrent.atomic.AtomicBoolean

class PilotNoticeJob:JobService(){
    private var stop:AtomicBoolean?=null
    override fun onStartJob(params:JobParameters):Boolean{
        if(!BuildConfig.OWNER_PILOT_ENABLED||!packageName.endsWith(".ownerpilot"))return false
        val signal=AtomicBoolean(false);stop=signal
        PilotCloud.job(applicationContext,{signal.get()}){if(!signal.get())jobFinished(params,false)}
        return true
    }
    override fun onStopJob(params:JobParameters):Boolean{stop?.set(true);return false}
}
