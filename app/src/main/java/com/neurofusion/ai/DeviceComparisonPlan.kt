package com.neurofusion.ai

/** A fixed bounded workload; no automatic acceleration selection. */
internal object DeviceComparisonPlan {
    val routes:List<String> = listOf("cpu","gpu")
    const val MAX_OUTPUT=128
    fun canContinue(stopping:Boolean,closing:Boolean,thermal:Int)=!stopping && !closing && thermal<3
}
