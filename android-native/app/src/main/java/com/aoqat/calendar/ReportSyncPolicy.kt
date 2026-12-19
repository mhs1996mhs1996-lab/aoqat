package com.aoqat.calendar

/** Network traffic policy only; does not control update authorization or prayer timing. */
internal object ReportSyncPolicy {
    const val ACTIVE_INTERVAL=6L*60*60*1000
    const val IDLE_INTERVAL=24L*60*60*1000
    const val MAX_BATCH=16

    fun registrationDue(registered:Boolean,registeredBuild:Int,build:Int,registeredAt:Long,now:Long,rapid:Boolean):Boolean{
        if(!registered||registeredBuild!=build||registeredAt<=0L||now<registeredAt)return true
        return now-registeredAt >= if(rapid) ACTIVE_INTERVAL else IDLE_INTERVAL
    }

    fun batchSize(pending:Int,budget:Int,batchAvailable:Boolean):Int=
        minOf(pending,budget,if(batchAvailable) MAX_BATCH else 1).coerceAtLeast(0)

    fun receipt(raw:String,sent:Int):Int?=
        raw.trim().toIntOrNull()?.takeIf{sent in 1..MAX_BATCH&&it in 0..sent}

    fun confirmedSequences(sequence:List<Long>,accepted:Int):Set<Long>{
        require(accepted in 0..sequence.size)
        return sequence.take(accepted).toSet()
    }
}
