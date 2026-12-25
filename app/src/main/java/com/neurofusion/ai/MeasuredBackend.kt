package com.neurofusion.ai

import org.json.JSONObject
import org.json.JSONTokener
import org.json.JSONArray
import kotlin.math.ceil

/** Comparison is session-level, not a per-query reloading heuristic. */
internal object MeasuredBackend {
    const val RUNTIME="geniex-0.10.0/llama-19cce6919992fdffd92e0ac152caaf1e2b8f254e/opencl-proof-v1"
    const val LEGACY_VERSION="0.3-hybrid-test"
    data class Evidence(val cpuLoad:Long,val gpuLoad:Long,val cpuWall:Long,val gpuWall:Long,val cpuPrefill:Long,val gpuPrefill:Long){
        val breakEven:Int get()=if(cpuWall<=gpuWall) Int.MAX_VALUE else
            ceil(maxOf(0L,gpuLoad-cpuLoad).toDouble()/(cpuWall-gpuWall)).toInt()
        fun suitable():Boolean=cpuLoad>0 && gpuLoad>0 && gpuLoad<=90000 && cpuWall>0 && gpuWall>0 &&
            cpuPrefill>0 && gpuPrefill>0 && gpuPrefill<cpuPrefill && gpuWall.toDouble()/cpuWall<=0.8 && breakEven<=8
        fun json()=JSONObject().put("cpuLoad",cpuLoad).put("gpuLoad",gpuLoad).put("cpuWall",cpuWall).put("gpuWall",gpuWall)
            .put("cpuPrefill",cpuPrefill).put("gpuPrefill",gpuPrefill).toString()
    }
    fun decode(raw:String?):Evidence?=runCatching{
        val j=JSONObject(requireNotNull(raw))
        Evidence(j.getLong("cpuLoad"),j.getLong("gpuLoad"),j.getLong("cpuWall"),j.getLong("gpuWall"),j.getLong("cpuPrefill"),j.getLong("gpuPrefill"))
    }.getOrNull()?.takeIf{it.suitable()}
    fun select(auto:Boolean,evidence:Evidence?,blocked:Boolean,thermal:Int,ramOk:Boolean):String=
        if(auto && !blocked && thermal<3 && ramOk && evidence?.suitable()==true)"gpu" else "cpu"
    private fun equal(a:Any?,b:Any?):Boolean {
        if(a is JSONObject && b is JSONObject){
            val ka=a.keys().asSequence().toSet();val kb=b.keys().asSequence().toSet()
            return ka==kb && ka.all { equal(a.get(it),b.get(it)) }
        }
        if(a is JSONArray && b is JSONArray)return a.length()==b.length() && (0 until a.length()).all{equal(a.get(it),b.get(it))}
        return a==b
    }
    private fun parseOne(text:String):Any {
        val token=JSONTokener(text);val value=token.nextValue()
        require(token.nextClean()=='\u0000')
        return value
    }
    private fun correct(row:JSONObject,expected:String):Boolean=runCatching{
        !row.optBoolean("answer_truncated",true) && equal(parseOne(expected),parseOne(row.getString("answer")))
    }.getOrDefault(false)
    /** Accept latest completed same comparison; old 0.3 local private journal may migrate once. */
    fun fromReport(report:String?,sha:String,bytes:Long,context:Int,deviceKey:String,onlyId:String?=null,allowLegacy:Boolean=false):Evidence?=runCatching{
        val rows=JSONObject(requireNotNull(report)).getJSONArray("rows")
        val expected=TestReport.cases.first{it.id=="ru01"}.expected!!
        val pairs=linkedMapOf<String,MutableList<JSONObject>>()
        for(i in 0 until rows.length()){
            val row=rows.getJSONObject(i)
            val id=row.optString("comparison_id")
            if(id.isBlank() || (onlyId!=null && id!=onlyId) || row.optString("type")!="llm_local_test" ||
                row.optString("model_sha256")!=sha || row.optLong("model_bytes")!=bytes || row.optInt("context")!=context ||
                row.optString("case_id")!="ru01" || row.optInt("max_tokens")!=128 ||
                row.optString("runtime")!="GenieX llama_cpp" || row.optString("sampler")!="SDK default (not explicitly overridden)")continue
            val exact=row.optString("runtime_build")==RUNTIME && row.optString("backend_device_key")==deviceKey
            val legacy=allowLegacy && !row.has("runtime_build") && row.optString("app_version")==LEGACY_VERSION
            if(!exact && !legacy)continue
            pairs.getOrPut(id){mutableListOf()}.add(row)
        }
        val pair=pairs.values.lastOrNull()?:return null
        if(pair.size!=2)return null
        val cpu=pair.singleOrNull{it.optString("requested_backend")=="cpu"}?:return null
        val gpu=pair.singleOrNull{it.optString("requested_backend")=="gpu"}?:return null
        if(cpu.optString("actual_backend")!="cpu_requested" || gpu.optString("actual_backend")!="gpu_compute_proven")return null
        val deltas=gpu.getJSONArray("gpu_deltas")
        if(deltas.length()!=3 || (0..2).any{deltas.getLong(it)<=0})return null
        if(listOf(cpu,gpu).any{it.optString("status")!="completed" || it.optInt("thermal_max_sampled",6)>=3 ||
            it.optString("stop_reason") !in listOf("eos","stop_sequence") || !correct(it,expected)})return null
        Evidence(cpu.getLong("backend_load_ms"),gpu.getLong("backend_load_ms"),cpu.getLong("wall_ms"),gpu.getLong("wall_ms"),
            cpu.getLong("prefill_ms"),gpu.getLong("prefill_ms")).takeIf{it.suitable()}
    }.getOrNull()
}
