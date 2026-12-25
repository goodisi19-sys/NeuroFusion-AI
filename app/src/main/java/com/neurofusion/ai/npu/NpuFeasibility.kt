package com.neurofusion.ai.npu

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Debug
import android.os.PowerManager
import com.geniex.sdk.GenieXSdk
import com.geniex.sdk.LlmWrapper
import com.geniex.sdk.ModelManagerWrapper
import com.geniex.sdk.bean.*
import com.neurofusion.ai.BuildConfig
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.collect
import java.util.concurrent.atomic.AtomicLong

/**
 * Deliberately isolated: no auto-routing, no default UI, no network download, no generic requests.
 * QAIRT execution remains a local opt-in proof only until licensing and device validation are complete.
 */
class NpuFeasibility(private val context: Context) {
    companion object {
        const val TERMS = "QAIRT — отдельная проприетарная лицензия. Использование ограничено её условиями. Не включается автоматически. Только согласованный локальный диагностический запрос."
        const val TERMS_LINK = "https://www.qualcomm.com/developer/software/qualcomm-ai-engine-direct-sdk"
        const val NOTICES = "https://github.com/qualcomm/geniex-qairt-plugin/blob/7af06c45ad99c261d791844bcd67fb08655789b9/THIRD_PARTY_NOTICES.md"
        const val EXPECTED_RUNTIME="2.51.0.260929"
        const val MODEL_ID="local/neurofusion-qwen3-4b-proof"
        const val MODEL_URL="https://qaihub-public-assets.s3.us-west-2.amazonaws.com/qai-hub-models/models/qwen3_4b_instruct_2507/releases/v0.70.0/qwen3_4b_instruct_2507-geniex_qairt-w4a16-qualcomm_snapdragon_8_elite_for_galaxy.zip"
        fun picker()=Intent(Intent.ACTION_OPEN_DOCUMENT).setType("application/zip").addCategory(Intent.CATEGORY_OPENABLE)
    }
    data class Proof(val result: String, val requestedBackend:String, val routeEvidence:String,
                     val hardwareConfirmed:Boolean, val ttftMs:Double, val decodeTokensPerSecond:Double,
                     val tokens:Long, val peakPssKiB:Long, val thermal:Int, val modelSha256:String)
    private val thermal get()=context.getSystemService(PowerManager::class.java).currentThermalStatus
    private fun gate(userConsent:Boolean) {
        require(BuildConfig.NPU_LOCAL_PROOF) {"NPU: сборка без отдельного QAIRT runtime"}
        require(userConsent) {"Необходимо отдельное согласие пользователя с условиями"}
        require(Build.VERSION.SDK_INT>=31 && Build.SOC_MODEL.equals("SM8750",ignoreCase=true)) {"Только SM8750 для этого эксперимента"}
        require(thermal<3) {"Телефон перегрет"}
    }
    /**
     * trustedSha must be obtained independently from the reviewed official asset.
     * Hashing the selected input alone is not publisher authentication; no auto-download.
     */
    suspend fun runProof(uri:Uri, trustedSha:String, userConsent:Boolean):Proof=withContext(Dispatchers.IO) {
        gate(userConsent)
        require(Regex("[a-f0-9]{64}").matches(trustedSha)) {"Нужен проверенный SHA-256"}
        val sandbox=File(context.cacheDir,"qa-proof-"+java.util.UUID.randomUUID())
        check(sandbox.mkdir())
        var engine:LlmWrapper?=null
        var cacheTouched=false
        try {
            val archive=File(sandbox,"model.zip")
            val digest=MessageDigest.getInstance("SHA-256")
            context.contentResolver.openInputStream(uri)?.use { input ->
                FileOutputStream(archive).use { output ->
                    val b=ByteArray(1024*1024);var total=0L
                    while(true){
                        currentCoroutineContext().ensureActive()
                        val n=input.read(b);if(n<0)break;if(n==0)continue
                        require(total+n<=NpuArchive.MAX_BYTES && sandbox.usableSpace>n+1024L*1024*1024) {"Лимит размера/места"}
                        output.write(b,0,n);digest.update(b,0,n); total+=n
                    }
                    output.fd.sync()
                }
            } ?: error("ZIP недоступен")
            val actual=digest.digest().joinToString(""){ "%02x".format(it.toInt() and 255) }
            require(actual==trustedSha) {"SHA-256 не совпадает"}
            val job=currentCoroutineContext()[Job]!!
            val dir=archive.inputStream().use{NpuArchive.extract(it,File(sandbox,"data"),NpuArchive.MAX_BYTES){job.ensureActive()}}
            archive.delete()
            val modelBytes=dir.walkTopDown().filter{it.isFile}.sumOf{it.length()}
            val mi=ActivityManager.MemoryInfo()
            context.getSystemService(ActivityManager::class.java).getMemoryInfo(mi)
            require(!mi.lowMemory && modelBytes>0L && mi.availMem>modelBytes+1280L*1024*1024) {"Недостаточно свободной ОЗУ для QAIRT proof"}
            require(sandbox.usableSpace>modelBytes+1024L*1024*1024) {"Недостаточно места для кэша SDK"}
            gate(userConsent)
            GenieXSdk.getInstance().init(context.applicationContext)
            cacheTouched=true
            ModelManagerWrapper.remove(MODEL_ID)
            var imported=false
            ModelManagerWrapper.pullFlow(ModelPullInput(model_name=MODEL_ID,hub=HubSource.LOCALFS,local_path=dir.absolutePath)).collect {
                when(it) {
                    is ModelManagerWrapper.PullEvent.Error -> error("LOCALFS: ${it.code} ${it.message}")
                    is ModelManagerWrapper.PullEvent.Completed -> imported=true
                    is ModelManagerWrapper.PullEvent.Progress -> Unit
                }
            }
            check(imported) {"SDK не подтвердил импорт"}
            val paths=ModelManagerWrapper.getPaths(MODEL_ID) ?: error("Нет путей модели")
            require(paths.runtime_id=="qairt") {"Импорт не QAIRT; fallback запрещён"}
            gate(userConsent)
            val runner=LlmWrapper.builder().llmCreateInput(LlmCreateInput(
                model_path=paths.model_path, tokenizer_path=paths.tokenizer_path,
                config=ModelConfig(nCtx=0,nGpuLayers=0),runtime_id="qairt",compute_unit="npu"
            )).build().getOrThrow()
            engine=runner
            val template=runner.applyChatTemplate(arrayOf(ChatMessage("user","Сколько будет 17 + 25? Ответь одним числом.")),null,false).getOrThrow()
            val text=StringBuilder()
            var profile:ProfilingData?=null
            val peak=AtomicLong(Debug.getPss())
            coroutineScope {
                val monitor=launch {
                    while(isActive){peak.accumulateAndGet(Debug.getPss()){a,b->maxOf(a,b)};if(thermal>=3){runner.stopStream();break};delay(200)}
                }
                try {
                    runner.generateStreamFlow(prompt=template.formattedText,config=GenerationConfig(maxTokens=64)).collect { event ->
                        when(event) {
                            is LlmStreamResult.Token -> text.append(event.text)
                            is LlmStreamResult.Error -> throw event.throwable
                            is LlmStreamResult.Completed -> profile=event.profile
                        }
                    }
                } finally { monitor.cancelAndJoin() }
            }
            val p=checkNotNull(profile) {"Нет реального профиля SDK"}
            require(p.generatedTokens>0 && p.ttftMs>0 && p.decodingSpeed>0 && text.isNotBlank() && thermal<3) {"Неуспешная генерация"}
            // QNN's NPU-only plugin produced tokens. This is route evidence, not proof of actual hardware cycles.
            // Android Kotlin API does not expose HTP optrace; device/vendor profiler evidence is still mandatory.
            Proof(text.toString(),"qairt:npu","Qairt-only SDK completed with actual tokens/profile; HTP optrace pending",
                  false,p.ttftMs,p.decodingSpeed,p.generatedTokens,peak.get(),thermal,actual)
        } finally {
            withContext(NonCancellable){
                try { engine?.close() } finally {
                    try {if(cacheTouched) ModelManagerWrapper.remove(MODEL_ID)} finally {NpuArchive.remove(sandbox)}
                }
            }
        }
    }
}
