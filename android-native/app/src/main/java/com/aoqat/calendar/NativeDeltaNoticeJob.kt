package com.aoqat.calendar

import android.app.job.JobParameters
import android.app.job.JobService
import android.os.Handler
import android.os.Looper
import java.util.concurrent.Executors

/** Scheduled by Android, even outside the activity, subject to OS restrictions. */
class NativeDeltaNoticeJob:JobService(){
    private val executor=Executors.newSingleThreadExecutor()
    private val main=Handler(Looper.getMainLooper())
    private var generation=0
    override fun onStartJob(params:JobParameters):Boolean{
        if(!NativeDeltaFeed.allowed(this))return false
        NativeDeltaNotice.clearObsolete(this)
        NativeUpdateReports.reconcile(this)
        NativeUpdateReports.flush(this)
        if(!NativeDeltaNotice.enabled(this)||NativeUpdateCheckGate.reservePeriodic(this)!=0L)return false
        val token=++generation
        executor.execute{
            val found=try{NativeDeltaFeed.compatible(this)}catch(_:Exception){null}
            main.post{
                if(token==generation){
                    if(found!=null){
                        NativeUpdateReports.record(this,found.getInt("baseBuild"),found.getInt("targetBuild"),"detected")
                        NativeDeltaNotice.post(this,found)
                    }
                    jobFinished(params,false)
                }
            }
        }
        return true
    }
    override fun onStopJob(params:JobParameters):Boolean{generation++;return true}
    override fun onDestroy(){generation++;executor.shutdownNow();super.onDestroy()}
}
