package com.neurofusion.ai
import org.json.JSONObject
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test
class MeasuredBackendTest {
    private val sha="0ce20058cc0ed6b6c9213bb383589327e458c12ffce0842fc96867042d669c75"
    private val bytes=1886997600L
    private val key="local-device-runtime-model-context"
    private fun row(route:String,legacy:Boolean=false)=JSONObject().apply{
        val gpu=route=="gpu"
        put("type","llm_local_test");put("comparison_id","pair-1");put("model_sha256",sha);put("model_bytes",bytes);put("context",1024)
        put("case_id","ru01");put("max_tokens",128);put("runtime","GenieX llama_cpp");put("sampler","SDK default (not explicitly overridden)")
        if(legacy)put("app_version",MeasuredBackend.LEGACY_VERSION) else {put("runtime_build",MeasuredBackend.RUNTIME);put("backend_device_key",key)}
        put("requested_backend",route);put("actual_backend",if(gpu)"gpu_compute_proven" else "cpu_requested")
        put("gpu_deltas",JSONArray(if(gpu)listOf(27313,612,34) else listOf(0,0,0)))
        put("status","completed");put("thermal_max_sampled",2);put("stop_reason","eos")
        put("answer_truncated",false);put("answer",TestReport.cases.first{it.id=="ru01"}.expected)
        put("backend_load_ms",if(gpu)40265 else 3477);put("wall_ms",if(gpu)4762 else 12104);put("prefill_ms",if(gpu)885 else 8602)
    }
    private fun report(cpu:JSONObject=row("cpu"),gpu:JSONObject=row("gpu"))=JSONObject().put("rows",JSONArray(listOf(cpu,gpu))).toString()
    private fun read(raw:String)=MeasuredBackend.fromReport(raw,sha,bytes,1024,key)
    @Test fun physicalPairAmortized(){
        val e=read(report())!!
        assertEquals(6,e.breakEven);assertEquals("gpu",MeasuredBackend.select(true,e,false,2,true))
        assertEquals("cpu",MeasuredBackend.select(false,e,false,2,true))
        assertEquals("cpu",MeasuredBackend.select(true,e,true,2,true))
        assertEquals("cpu",MeasuredBackend.select(true,e,false,3,true))
        assertEquals("cpu",MeasuredBackend.select(true,e,false,2,false))
        assertEquals(e,MeasuredBackend.decode(e.json()))
    }
    @Test fun unknownAndMismatchedDoNotRoute(){
        assertEquals("cpu",MeasuredBackend.select(true,null,false,0,true))
        assertNull(MeasuredBackend.fromReport(report(),sha,bytes,2048,key))
        assertNull(MeasuredBackend.fromReport(report(),sha,bytes,1024,"other"))
        assertNull(read(report(gpu=row("gpu").put("runtime_build","unknown"))))
    }
    @Test fun proofQualityThermalFailureRejects(){
        assertNull(read(report(gpu=row("gpu").put("gpu_deltas",JSONArray(listOf(27313,0,34))))))
        assertNull(read(report(gpu=row("gpu").put("answer","{}"))))
        assertNull(read(report(gpu=row("gpu").put("thermal_max_sampled",3))))
        assertNull(read(report(gpu=row("gpu").put("status","cancelled"))))
        assertNull(read(report(gpu=row("gpu").put("wall_ms",11500))))
        assertNull(read(report(gpu=row("gpu").put("backend_load_ms",120000))))
        assertNull(read(report(gpu=row("gpu").put("answer_truncated",true))))
    }
    @Test fun legacyOneTimeExplicit(){
        val input=report(row("cpu",true),row("gpu",true))
        assertNull(read(input))
        assertNotNull(MeasuredBackend.fromReport(input,sha,bytes,1024,key,allowLegacy=true))
    }
}
