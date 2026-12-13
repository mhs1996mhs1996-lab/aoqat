package com.aoqat.calendar

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

class NativeDeltaNoticeLaterReceiver:BroadcastReceiver(){
    override fun onReceive(context:Context,intent:Intent){
        NativeDeltaNotice.defer(context,intent)
    }
}
