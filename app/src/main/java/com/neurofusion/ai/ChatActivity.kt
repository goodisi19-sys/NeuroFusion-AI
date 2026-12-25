package com.neurofusion.ai
import android.app.Activity
import android.app.ActivityManager
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Debug
import android.os.PowerManager
import android.os.SystemClock
import android.widget.*
import android.view.View
import com.geniex.sdk.GenieXSdk
import com.geniex.sdk.LlmWrapper
import com.geniex.sdk.bean.ChatMessage
import com.geniex.sdk.bean.GenerationConfig
import com.geniex.sdk.bean.SamplerConfig
import com.geniex.sdk.bean.LlmCreateInput
import com.geniex.sdk.bean.LlmStreamResult
import com.geniex.sdk.bean.ModelConfig
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.collect
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.resume
import com.neurofusion.ai.experience.ExperienceStore
import com.neurofusion.ai.experience.MemoryPrompt
import com.neurofusion.ai.experience.MemoryActivity
import com.neurofusion.ai.routing.AdaptiveRouter
import com.neurofusion.ai.routing.AdaptiveGrammar
import com.neurofusion.ai.routing.OpenRouterAssist
import com.neurofusion.ai.cloud.CloudKeyVault
import com.neurofusion.ai.cloud.FreeModelCapabilities
import com.neurofusion.ai.cloud.ZeroCostPolicy
import com.neurofusion.ai.cloud.OpenRouterClient
import com.neurofusion.ai.cloud.AndroidCloudClient

class ChatActivity : Activity() {
    private external fun gpuCounters(): LongArray
    private var selectedRoute="cpu"
    private var loadedEvidenceKey:String?=null
    private var autoRecoveryLoading=false
    private val backendPrefs get()=getSharedPreferences("measuredBackend",MODE_PRIVATE)
    private var modelRoute="cpu"
    private lateinit var backendPicker: Spinner
    private var latestProof=""
    private val testReport by lazy { TestReport(filesDir) }
    private var loadedModelFile:File?=null
    private var loadedContext=LocalPolicy.CONTEXT
    private var testHashing=false
    private var autoBench=false
    private var benchLoading=false
    private var benchRestoring=false
    private var comparisonId:String?=null
    private var comparisonLoadMs:Long?=null
    private lateinit var modePicker: Spinner
    private var selectedMode=AdaptiveRouter.Mode.LOCAL_ONLY
    private var hybridCancel:AdaptiveRouter.Cancel?=null
    private var cloudMetadataApproved=false
    private var hybridDialog:android.app.AlertDialog?=null
    init { System.loadLibrary("neuroprobe") }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var active: Job? = null
    private var stopJob: Job? = null
    private var model: LlmWrapper? = null
    private var generation = false
    private var interactivePreparing=false
    private var stopping = false
    private var closing = false
    private var preparingBundle = false
    private val bundledRegistry = BundledModels.registry
    private fun bundledPrimary() = bundledRegistry.first { it.role == ModelRole.MAIN }
    private fun hasBundleAsset() = assets.list("models")?.contains(bundledPrimary().asset.substringAfterLast('/')) == true
    private val legacyBundleAvailable by lazy { LegacyModelSource.available(this,bundledPrimary()) }
    private fun hasBundle() = hasBundleAsset() || File(filesDir,bundledPrimary().fileName).isFile || legacyBundleAvailable
    private val modelPrefs get() = getSharedPreferences("localModelSelection", MODE_PRIVATE)
    private fun useImported() = modelFile.isFile && (!hasBundle() || modelPrefs.getBoolean("imported",false))
    private fun selectedModelFile() = if (useImported()) modelFile else File(filesDir,bundledPrimary().fileName)
    private val history = ArrayList<ChatMessage>()
    private var lastLocalCompletion:ChatCompletionBudget.Completion?=null
    private var pendingContinuation:ChatCompletionBudget.Pending?=null
    private var pendingMemoryAssisted=false
    private lateinit var importButton: Button
    private lateinit var recoverButton: Button
    private lateinit var loadButton: Button
    private lateinit var unloadButton: Button
    private lateinit var removeButton: Button
    private lateinit var sendButton: Button
    private lateinit var stopButton: Button
    private lateinit var output: ChatTranscript
    private lateinit var status: TextView
    private lateinit var prompt: EditText
    private lateinit var scroll: ScrollView
    private val modelFile: File get() = File(filesDir, "local-model.gguf")
    private val thermal: Int get() = getSystemService(PowerManager::class.java).currentThermalStatus
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val ui = NeuroUi(this)
        val root = ui.screen()
        val header = ui.row()
        val brand = LinearLayout(this).also { it.orientation = LinearLayout.VERTICAL }
        brand.addView(ui.title("NeuroFusion AI").apply{textSize=20f})
        header.addView(brand, LinearLayout.LayoutParams(0,-2,1f))
        val menuButton = ui.secondary("Меню").also {
            it.contentDescription = "Дополнительные действия"
            header.addView(it, LinearLayout.LayoutParams(-2,-2))
        }
        root.addView(header)
        ui.space(root,3)
        var settingsDialog:android.app.AlertDialog?=null
        val panel = ui.card()
        panel.addView(ui.caption("МОДЕЛЬ  /  CPU · GPU"))
        status = ui.body(if(hasBundle()) "Встроенная Qwen3 4B · подготовка" else if(modelFile.isFile) "Локальная модель · подготовка" else "Модель отсутствует · Меню → Модель и режим ответа → Восстановить из APK").also {
            it.accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            it.maxLines = 1
            it.textSize=12f
            it.ellipsize = android.text.TextUtils.TruncateAt.END
            root.addView(it)
            it.setOnClickListener { android.app.AlertDialog.Builder(this).setTitle("Состояние").setMessage(status.text).setPositiveButton("ОК",null).show() }
        }
        selectedRoute=if(backendPrefs.getBoolean("auto",false))"auto" else "cpu"
        backendPicker = Spinner(this).also { picker ->
            picker.contentDescription = "Вычислительный режим модели"
            picker.minimumHeight = ui.dp(48)
            picker.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_item, listOf("CPU: эталон", "GPU OpenCL", "Авто · по замерам")).also {
                it.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
            }
            picker.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onNothingSelected(parent: AdapterView<*>?) {}
                override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                    selectedRoute = when(position){1->"gpu";2->"auto";else->"cpu"}
                    backendPrefs.edit().putBoolean("auto",selectedRoute=="auto").apply()
                }
            }
            picker.setSelection(if(selectedRoute=="auto")2 else 0)
            panel.addView(picker)
        }
        panel.addView(ui.caption("NPU / HTP: не включён в эту сборку"))
        fun button(text: String, container: LinearLayout, primary: Boolean = false, action: () -> Unit): Button =
            (if(primary) ui.primary(text) else ui.secondary(text)).also {
                container.addView(it, LinearLayout.LayoutParams(0,-2,1f).apply {
                    marginEnd = ui.dp(3); marginStart = ui.dp(3)
                })
                it.setOnClickListener { if(container.parent==panel) settingsDialog?.dismiss();action() }
            }
        fun row(container: LinearLayout) = ui.row().also { container.addView(it) }
        val first = row(panel)
        importButton = button("Импорт GGUF",first){ pick() }
        loadButton = button("Загрузить",first,true){ launchOperation { load() } }
        val second = row(panel)
        unloadButton = button("Выгрузить",second){ launchOperation { closeModel(); status.text = "Модель выгружена" } }
        removeButton = button("Удалить",second){
            android.app.AlertDialog.Builder(this).setMessage("Удалить только локальную копию модели из NeuroFusion?").setNegativeButton("Нет",null).setPositiveButton("Удалить"){ _,_ -> launchOperation { closeModel(); withContext(Dispatchers.IO){check(!modelFile.exists() || modelFile.delete())};modelPrefs.edit().putBoolean("imported",false).apply();status.text="Копия удалена" } }.show()
        }.also { it.contentDescription = "Удалить локальную копию GGUF" }
        val recoveryRow = row(panel)
        recoverButton = button("Восстановить из APK",recoveryRow){ pickLegacyApk() }
        if(hasBundle()) {
            val bundleRow = row(panel)
            button("Встроенная Qwen3 4B",bundleRow){ launchOperation {
                modelPrefs.edit().putBoolean("imported",false).apply(); load()
            } }
        }

        menuButton.setOnClickListener {
            PopupMenu(this, menuButton).apply {
                menu.add(0,11,0,"Модель и режим ответа")
                menu.add(0,1,1,"Диагностика устройства")
                menu.add(0,2,1,"Лицензии движка")
                menu.add(0,3,2,"Отчёт теста CPU / GPU")
                menu.add(0,4,3,"Облако (вручную)")
                menu.add(0,5,4,"Тестирование: проверочный промт")
                menu.add(0,8,5,"Быстрый локальный тест (4 задачи)")
                menu.add(0,9,6,"Сравнить CPU / GPU автоматически")
                menu.add(0,6,6,"Отправить журнал тестов")
                menu.add(0,7,7,"Удалить журнал тестов")
                menu.add(0,10,8,"Личная память (локально)")
                menu.add(0,12,8,"Авто CPU / GPU · по замерам")
                menu.add(0,14,4,"Агент · GitHub (чтение)")
                menu.add(0,13,9,"Продолжить ответ локально").isEnabled=active==null && model!=null && (pendingContinuation?.canContinue()==true)
                setOnMenuItemClickListener { item ->
                    when(item.itemId){
                        1 -> { if(active == null) startActivity(Intent(this@ChatActivity, MainActivity::class.java)) else Toast.makeText(this@ChatActivity,"Сначала завершите операцию",Toast.LENGTH_SHORT).show(); true }
                        2 -> { val msg = listOf("GenieX-LICENSE","Qwen3-4B-Instruct-2507-NOTICE","Qwen3-4B-Instruct-2507-APACHE-2.0").joinToString("\n\n"){name -> assets.open("licenses/"+name).bufferedReader().use{it.readText()}}; android.app.AlertDialog.Builder(this@ChatActivity).setTitle("Лицензии").setMessage(msg).setPositiveButton("ОК",null).show(); true }
                        3 -> { if(latestProof.isNotBlank()) startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT,latestProof),"Отчёт")); else Toast.makeText(this@ChatActivity,"Нет выполненного теста",Toast.LENGTH_SHORT).show(); true }
                        4 -> { if(active == null) startActivity(Intent(this@ChatActivity, com.neurofusion.ai.cloud.CloudActivity::class.java)) else Toast.makeText(this@ChatActivity,"Сначала завершите операцию",Toast.LENGTH_SHORT).show(); true }
                        5 -> { chooseTest(); true }
                        6 -> { if(active==null) shareTests(); true }
                        7 -> { if(active==null) android.app.AlertDialog.Builder(this@ChatActivity).setMessage("Удалить сохранённые результаты тестов?").setNegativeButton("Нет",null).setPositiveButton("Удалить"){_,_->testReport.clear()}.show(); true }
                        8 -> { if(active==null && model!=null && thermal<3) android.app.AlertDialog.Builder(this@ChatActivity).setMessage("Выполнить 4 встроенных локальных теста? История диалога не используется, в отчёт войдут только тестовые запросы, ответы и измерения.").setNegativeButton("Отмена",null).setPositiveButton("Начать"){_,_->runTests(TestReport.cases)}.show();true }
                        9 -> { chooseComparison(); true }
                        12 -> { chooseMeasuredBackend(); true }
                        13 -> { continueLocalAnswer(); true }
                        14 -> { if(active==null) startActivity(Intent(this@ChatActivity,com.neurofusion.ai.harness.GitHubReadActivity::class.java)) else Toast.makeText(this@ChatActivity,"Сначала завершите операцию",Toast.LENGTH_SHORT).show();true }
                        11 -> {
                            val settingsScroll=ScrollView(this@ChatActivity).apply{addView(panel)}
                            settingsDialog=android.app.AlertDialog.Builder(this@ChatActivity).setTitle("Настройки модели и режима")
                                .setView(settingsScroll).setPositiveButton("Готово",null).create().also { dlg ->
                                    dlg.setOnDismissListener { settingsScroll.removeView(panel); settingsDialog=null }
                                    dlg.show()
                                };true
                        }
                        10 -> { if(active==null) startActivity(Intent(this@ChatActivity,MemoryActivity::class.java)) else Toast.makeText(this@ChatActivity,"Сначала завершите операцию",Toast.LENGTH_SHORT).show();true }
                        else -> false
                    }
                }
                show()
            }
        }
        ui.space(root,3)
        val conversation = LinearLayout(this).apply {orientation=LinearLayout.VERTICAL}
        output = ChatTranscript(this,ui)
        scroll = ScrollView(this).also { it.isFillViewport = true; it.addView(output); conversation.addView(it, LinearLayout.LayoutParams(-1,0,1f)) }
        root.addView(conversation, LinearLayout.LayoutParams(-1,0,1f))
        ui.space(root,4)
        modePicker = Spinner(this).also { picker ->
            picker.contentDescription = "Режим ответа"
            picker.minimumHeight = ui.dp(48)
            picker.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_item, listOf("Локально · офлайн", "Авто · с подтверждением", "Облачная помощь · с подтверждением")).also {
                it.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
            }
            picker.onItemSelectedListener = object:AdapterView.OnItemSelectedListener {
                override fun onNothingSelected(parent:AdapterView<*>?) {}
                override fun onItemSelected(parent:AdapterView<*>?,view:View?,position:Int,id:Long) {
                    selectedMode = when(position) {
                        1 -> AdaptiveRouter.Mode.AUTO
                        2 -> AdaptiveRouter.Mode.CLOUD_ASSIST
                        else -> AdaptiveRouter.Mode.LOCAL_ONLY
                    }
                }
            }
            panel.addView(ui.caption("РЕЖИМ ОТВЕТА"));panel.addView(picker)
        }
        val composerRow=ui.row().apply { gravity=android.view.Gravity.BOTTOM }
        root.addView(composerRow)
        prompt = ui.composer().also { it.hint="Ваш запрос…";it.maxLines=3;it.filters=arrayOf(android.text.InputFilter.LengthFilter(1600)); composerRow.addView(it,LinearLayout.LayoutParams(0,-2,1f)) }
        val actions=LinearLayout(this).apply {orientation=LinearLayout.VERTICAL;composerRow.addView(this,LinearLayout.LayoutParams(ui.dp(94),-2).also{it.marginStart=ui.dp(4)})}
        sendButton=ui.primary("Отправить").also { actions.addView(it,LinearLayout.LayoutParams(-1,-2));it.setOnClickListener{ val text=prompt.text.toString().trim(); if(LocalPolicy.canGenerate(model!=null,active!=null,text.length,thermal)){ prompt.text.clear();pendingContinuation=null;lastLocalCompletion=null;pendingMemoryAssisted=false;val mode=selectedMode;launchOperation(true){ if(prepareAutoForTurn() && !stopping && !closing){ if(mode==AdaptiveRouter.Mode.LOCAL_ONLY) generate(text,allowMemory=true) else adaptiveTurn(text,mode) } else if(!closing)prompt.setText(text) } } else status.text="Нужна модель, непустой запрос и допустимая температура" } }
        stopButton=ui.secondary("Стоп").also{actions.addView(it,LinearLayout.LayoutParams(-1,-2));it.setOnClickListener{requestStop()}}
        setContentView(root)
        root.requestApplyInsets()
        refresh()
        if (hasBundle() || modelFile.isFile) launchOperation { load() }
    }
    private fun shareTests(){
        val report=try{testReport.export()}catch(_:Exception){null}
        if(report==null) Toast.makeText(this,"Нет журнала тестов",Toast.LENGTH_SHORT).show()
        else startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT,report),"Журнал тестов"))
    }
    private fun chooseTest(){
        if(active!=null || model==null || thermal>=3){
            Toast.makeText(this,"Сначала загрузите модель и завершите другие операции",Toast.LENGTH_SHORT).show();return
        }
        val cases=TestReport.cases
        android.app.AlertDialog.Builder(this).setTitle("Тестирование • промт и ответ сохранятся на устройстве")
            .setItems((cases.map{it.id+": "+it.prompt.take(58)}+"Свой проверочный промт").toTypedArray()){_,i->
                if(i<cases.size) runTest(cases[i])
                else {
                    val edit=EditText(this).apply{hint="Проверочный промт, без личных данных";filters=arrayOf(android.text.InputFilter.LengthFilter(1600))}
                    android.app.AlertDialog.Builder(this).setTitle("Только локальный тест; текст войдёт в журнал").setView(edit)
                        .setNegativeButton("Отмена",null).setPositiveButton("Тест"){_,_->val text=edit.text.toString().trim();if(text.isNotEmpty())runTest(TestReport.Case("custom",text,null))}.show()
                }
            }.setNegativeButton("Отмена",null).show()
    }
    private fun runTest(case:TestReport.Case)=runTests(listOf(case))
    private fun runTests(cases:List<TestReport.Case>){
        if(cases.isEmpty() || !LocalPolicy.canGenerate(model!=null,active!=null,cases.first().prompt.length,thermal))return
        launchOperation(true){
            val loaded=checkNotNull(loadedModelFile){"Файл загруженной модели неизвестен"}
            status.text="Тест: проверка SHA-256 фактически загруженной модели"
            testHashing=true
            val identity=try{runInterruptible(Dispatchers.IO){testReport.identity(loaded)}}finally{testHashing=false}
            for(case in cases){
                if(stopping || thermal>=3)break
                generate(case.prompt,case,identity)
            }
        }
    }
    private fun evidenceKey(identity:TestReport.Identity,context:Int):String {
        val fields=listOf(android.os.Build.MANUFACTURER,android.os.Build.MODEL,android.os.Build.DEVICE,android.os.Build.FINGERPRINT,
            android.os.Build.VERSION.SDK_INT.toString(),MeasuredBackend.RUNTIME,identity.sha256,identity.bytes.toString(),context.toString())
        return java.security.MessageDigest.getInstance("SHA-256").digest(fields.joinToString("|").toByteArray(Charsets.UTF_8))
            .joinToString(""){ "%02x".format(it.toInt() and 255) }
    }
    private fun evidence(identity:TestReport.Identity,context:Int,key:String):MeasuredBackend.Evidence? {
        val prefs=backendPrefs
        if(prefs.getBoolean("blocked:$key",false))return null
        MeasuredBackend.decode(prefs.getString("evidence:$key",null))?.let{return it}
        if(prefs.getBoolean("checked:$key",false))return null
        val read=runCatching{testReport.export()}.getOrNull()
        val result=MeasuredBackend.fromReport(read,identity.sha256,identity.bytes,context,key,allowLegacy=true)
        prefs.edit().putBoolean("checked:$key",true).apply()
        if(result!=null)prefs.edit().putString("evidence:$key",result.json()).apply()
        return result
    }
    private fun chooseMeasuredBackend(){
        if(active!=null || thermal>=3){
            Toast.makeText(this,"Сначала завершите операцию и дождитесь охлаждения",Toast.LENGTH_SHORT).show();return
        }
        android.app.AlertDialog.Builder(this).setTitle("Авто CPU / GPU")
            .setMessage("При подтверждённых локальных замерах приложение выберет GPU для длинного сеанса. Первая загрузка GPU может занять десятки секунд; затем модель останется загруженной. Без доказательства ускорения — CPU. Переход не выполняется во время генерации.")
            .setNegativeButton("Отмена",null)
            .setNeutralButton("Со следующего запуска"){_,_->selectedRoute="auto";backendPrefs.edit().putBoolean("auto",true).apply();backendPicker.setSelection(2);status.text="Авто включено для следующей загрузки; текущая модель не изменена"}
            .setPositiveButton("Применить сейчас"){_,_->
                if(active!=null)return@setPositiveButton
                val savedHistory=history.toList()
                val savedText=output.snapshot()
                val existing=loadedModelFile
                val ctx=loadedContext
                selectedRoute="auto";backendPrefs.edit().putBoolean("auto",true).apply();backendPicker.setSelection(2)
                launchOperation {
                    try {
                        if(model!=null && modelRoute=="gpu" && loadedEvidenceKey?.let{MeasuredBackend.select(true,MeasuredBackend.decode(backendPrefs.getString("evidence:$it",null)),backendPrefs.getBoolean("blocked:$it",false),thermal,true)=="gpu"}==true) {status.text="GPU уже загружен; переключение не требуется";return@launchOperation}
                        load(existing,"auto",if(existing!=null)ctx else null)
                    } finally {
                        output.restore(savedText)
                        history.clear();if(model!=null)history.addAll(savedHistory)
                    }
                }
            }.show()
    }
    private fun chooseComparison(){
        val loaded=loadedModelFile
        if(active!=null || model==null || loaded==null || thermal>=3){
            Toast.makeText(this,"Загрузите модель, завершите операции и дождитесь охлаждения",Toast.LENGTH_SHORT).show();return
        }
        android.app.AlertDialog.Builder(this).setTitle("Одинаковая модель: CPU / GPU")
            .setMessage("Два последовательных коротких локальных теста, без облака. Модель будет выгружена между режимами. Отчёт сохранится в журнале, затем восстановится CPU. При перегреве или недостатке памяти тест остановится.")
            .setNegativeButton("Отмена",null).setPositiveButton("Начать"){_,_->runComparison()}.show()
    }
    private fun runComparison(){
        val loaded=loadedModelFile?:return
        if(active!=null || model==null || thermal>=3)return
        val case=TestReport.cases.first { it.id=="ru01" }
        val savedContext=loadedContext
        val savedAuto=selectedRoute=="auto"
        val savedHistory=history.toList()
        val savedTranscript=output.snapshot()
        launchOperation(true){
            autoBench=true
            comparisonId=java.util.UUID.randomUUID().toString()
            var identity:TestReport.Identity?=null
            var restored=false
            var changed=false
            try {
                status.text="Сравнение: SHA-256 фактически загруженной модели"
                testHashing=true
                val measured=try{runInterruptible(Dispatchers.IO){testReport.identity(loaded)}}finally{testHashing=false}
                identity=measured
                for(route in DeviceComparisonPlan.routes){
                    if(!DeviceComparisonPlan.canContinue(stopping,closing,thermal))break
                    changed=true
                    benchLoading=true
                    val t=SystemClock.elapsedRealtime()
                    try {
                        load(loaded,route,savedContext)
                        comparisonLoadMs=SystemClock.elapsedRealtime()-t
                    } catch(e:CancellationException){throw e}
                    catch(e:Throwable){
                        saveComparisonStage(measured,route,"load_failed",e.javaClass.simpleName)
                        break
                    } finally {benchLoading=false}
                    if(stopping || closing || thermal>=3){saveComparisonStage(measured,route,"skipped",null);break}
                    try{generate(case.prompt,case,measured)}
                    catch(e:CancellationException){throw e}
                    catch(e:Throwable){break} // generate logged failure in finally
                }
            } finally {
                withContext(NonCancellable){
                    if(changed && !closing){
                        benchRestoring=true;benchLoading=true
                        try{
                            selectedRoute=if(savedAuto)"auto" else "cpu";backendPicker.setSelection(if(savedAuto)2 else 0)
                            if(model!=null && modelRoute=="cpu" && loadedModelFile==loaded && loadedContext==savedContext)restored=true
                            else {
                                closeModel()
                                if(thermal<3){load(loaded,"cpu",savedContext);restored=true}
                            }
                        } catch(_:Throwable){restored=false}
                        finally{benchLoading=false;benchRestoring=false}
                        output.restore(savedTranscript)
                        history.clear();if(restored)history.addAll(savedHistory)
                        status.text=if(restored)"Сравнение завершено или остановлено. CPU восстановлен; отправьте журнал." else "Сравнение завершено или остановлено. CPU не загружен: остудите устройство, затем нажмите «Загрузить»."
                    }
                    if(!closing)identity?.let{
                        val key=evidenceKey(it,savedContext)
                        val found=MeasuredBackend.fromReport(runCatching{testReport.export()}.getOrNull(),it.sha256,it.bytes,savedContext,key,onlyId=comparisonId)
                        if(found!=null)backendPrefs.edit().putString("evidence:$key",found.json()).putBoolean("blocked:$key",false).putBoolean("checked:$key",true).apply()
                        saveComparisonStage(it,"cpu",if(changed && restored)"cpu_restored" else if(changed)"cpu_restore_needed" else "unchanged",null)
                    }
                    comparisonId=null;comparisonLoadMs=null;autoBench=false;benchLoading=false;benchRestoring=false
                }
            }
        }
    }
    private suspend fun saveComparisonStage(identity:TestReport.Identity,route:String,result:String,error:String?){
        val row=org.json.JSONObject().apply{
            put("type","llm_comparison_stage");put("comparison_id",comparisonId);put("timestamp_epoch_ms",System.currentTimeMillis())
            put("model_sha256",identity.sha256);put("model_bytes",identity.bytes);put("requested_backend",route)
            put("status",result);put("error_type",error?:org.json.JSONObject.NULL);put("available_ram_bytes",memoryAvailable());put("thermal",thermal)
        }
        try{withContext(Dispatchers.IO){testReport.record(row)}}catch(_:Exception){if(!closing)status.text="Не удалось сохранить этап сравнения"}
    }
    private fun memoryAvailable():Long {
        val mi=ActivityManager.MemoryInfo();getSystemService(ActivityManager::class.java).getMemoryInfo(mi);return mi.availMem
    }
    private fun refresh() {
        val idle = active == null
        backendPicker.isEnabled=idle && model==null
        modePicker.isEnabled=idle
        importButton.isEnabled=idle
        recoverButton.isEnabled=idle
        loadButton.isEnabled=idle && (modelFile.exists() || hasBundle()) && model==null
        unloadButton.isEnabled=idle && model!=null
        removeButton.isEnabled=idle && modelFile.exists()
        sendButton.isEnabled=idle && model!=null
        val canStop=!idle && (generation || preparingBundle)
        sendButton.visibility=if(canStop) View.GONE else View.VISIBLE
        stopButton.visibility=if(canStop) View.VISIBLE else View.GONE
        stopButton.isEnabled=canStop && !stopping
    }
    private fun launchOperation(isGeneration:Boolean=false, block:suspend ()->Unit){
        if(active!=null || closing) return
        generation=isGeneration; stopping=false
        active=scope.launch(start=CoroutineStart.LAZY){
            try { block() }
            catch(e:CancellationException){ throw e }
            catch(e:Throwable){ if(!closing)status.text="Ошибка: "+(e.message?:e.javaClass.simpleName) }
            finally{ generation=false;stopping=false;interactivePreparing=false;active=null;if(!closing)refresh() }
        }
        refresh()
        active?.start()
    }
    @Suppress("DEPRECATION")
    private fun pick(){
        startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).setType("*/*").addCategory(Intent.CATEGORY_OPENABLE),42)
    }
    @Suppress("DEPRECATION")
    private fun pickLegacyApk(){
        startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).setType("*/*").addCategory(Intent.CATEGORY_OPENABLE),43)
    }
    @Deprecated("Activity API used for compatibility")
    override fun onActivityResult(requestCode:Int,resultCode:Int,data:Intent?){
        super.onActivityResult(requestCode,resultCode,data)
        if(requestCode==42 && resultCode==RESULT_OK) data?.data?.let{u->launchOperation { importFile(u) }}
        if(requestCode==43 && resultCode==RESULT_OK) data?.data?.let{u->launchOperation { load(migrationUri=u) }}
    }
    private suspend fun importFile(uri: Uri){
        testReport.invalidate()
        status.text="Импорт: копирование в закрытое хранилище"
        closeModel()
        withContext(Dispatchers.IO){
            val temp=File.createTempFile("gguf-", ".partial",filesDir)
            try {
                contentResolver.openInputStream(uri)?.use { input ->
                    val magic=ByteArray(4)
                    var got=0
                    while(got<4){val n=input.read(magic,got,4-got);if(n<0)break;if(n>0)got+=n}
                    require(got==4 && LocalPolicy.validMagic(magic)){"Файл не является GGUF"}
                    FileOutputStream(temp).use { out ->
                        out.write(magic)
                        val buffer=ByteArray(1024*1024);var total=4L
                        while(true){
                            currentCoroutineContext().ensureActive()
                            val n=input.read(buffer);if(n<0)break;if(n==0)continue
                            require(total+n<=LocalPolicy.MAX_BYTES && LocalPolicy.canCopy(n.toLong(),filesDir.usableSpace)){"Недостаточно места или файл больше 8 ГБ"}
                            out.write(buffer,0,n);total+=n
                        }
                        require(total>24){"GGUF неполный"}
                        out.fd.sync()
                    }
                } ?: error("Файл недоступен")
                check(temp.renameTo(modelFile)){"Не удалось сохранить модель"}
            } finally { temp.delete() }
        }
        modelPrefs.edit().putBoolean("imported",true).apply()
        status.text="GGUF импортирован. Нажмите «Загрузить»."
    }
    private fun requireAvailableRam(modelBytes:Long){
        val mi=ActivityManager.MemoryInfo();getSystemService(ActivityManager::class.java).getMemoryInfo(mi)
        val needed=(modelBytes+LocalPolicy.RAM_HEADROOM+1048575)/1048576
        require(!mi.lowMemory && LocalPolicy.canLoad(modelBytes,mi.availMem)){
            "Недостаточно свободной ОЗУ: ${mi.availMem/1048576} МБ, требуется около $needed МБ. Закройте ненужные приложения вручную и нажмите «Загрузить» снова."
        }
    }
    private suspend fun load(exactFile:File?=null,exactRoute:String?=null,exactContext:Int?=null,migrationUri:Uri?=null){
        val desired=exactRoute?:selectedRoute
        status.text="Загрузка: "+desired
        require(thermal<3){"Телефон перегрет"}
        closeModel()
        val chosen = exactFile?:if(migrationUri!=null) File(filesDir,bundledPrimary().fileName) else selectedModelFile()
        val descriptor=if(migrationUri!=null || (exactFile==null && !useImported() && hasBundle())) bundledPrimary() else null
        val requestedContext=exactContext ?: descriptor?.context ?: LocalPolicy.CONTEXT
        if(descriptor!=null) requireAvailableRam(descriptor.bytes)
        if (descriptor!=null) {
            preparingBundle=true; refresh()
            try {
                status.text="Подготовка встроенной модели…"
                withContext(Dispatchers.IO) {
                    val ctx=currentCoroutineContext()
                    var last=-1
                    BundledModels.install(descriptor,chosen,{
                        when {
                            migrationUri!=null -> LegacyModelSource.openApkAsset(checkNotNull(contentResolver.openInputStream(migrationUri)){"Файл APK недоступен."},descriptor,{ctx.ensureActive(); check(thermal<3){"Телефон перегрет."}})
                            hasBundleAsset() -> assets.open(descriptor.asset)
                            legacyBundleAvailable -> try { LegacyModelSource.openInstalled(this@ChatActivity,descriptor) } catch(e:Exception) {
                                throw IllegalStateException("Не удалось открыть модель старого приложения. Выберите «Восстановить из APK».",e)
                            }
                            else -> error("Модель отсутствует или повреждена. Выберите «Восстановить из APK» либо установите полный APK с моделью.")
                        }
                    },
                        { filesDir.usableSpace },
                        { ctx.ensureActive(); check(thermal<3){"Телефон перегрет. Повторите загрузку после охлаждения."} },
                        { copied ->
                            val percent=(copied*100/descriptor.bytes).toInt()
                            if(percent != last) {
                                last=percent
                                runOnUiThread { if(!closing && preparingBundle) status.text="Подготовка встроенной модели: $percent%" }
                            }
                        })
                }
            } finally { preparingBundle=false; refresh() }
            if(migrationUri!=null) modelPrefs.edit().putBoolean("imported",false).apply()
        }
        require(chosen.isFile){"Модель отсутствует. Установите полную версию APK или импортируйте GGUF."}
        requireAvailableRam(chosen.length())
        val identity=if(descriptor!=null)TestReport.Identity(descriptor.sha256,descriptor.bytes) else if(desired=="auto")runInterruptible(Dispatchers.IO){testReport.identity(chosen)} else null
        val key=identity?.let{evidenceKey(it,requestedContext)}
        val measured=if(desired=="auto" && identity!=null && key!=null)evidence(identity,requestedContext,key) else null
        var request=if(desired=="auto")MeasuredBackend.select(true,measured,key?.let{backendPrefs.getBoolean("blocked:$it",false)}?:false,thermal,true) else desired
        if(desired=="auto" && request=="gpu")status.text="Авто: подготовка GPU, по замерам ~"+(measured!!.gpuLoad/1000)+" с; затем без повторной загрузки"
        else status.text="Загрузка: "+request
        var candidate:LlmWrapper?=null
        suspend fun create(route:String){
            withContext(Dispatchers.IO){
                android.system.Os.setenv("GGML_SCHED_DEBUG","0",true)
                GenieXSdk.getInstance().init(applicationContext)
                requireAvailableRam(chosen.length())
                val threads=Runtime.getRuntime().availableProcessors().coerceIn(1,6)
                candidate=LlmWrapper.builder().llmCreateInput(LlmCreateInput(
                    model_path=chosen.absolutePath,config=ModelConfig(nCtx=requestedContext,nThreads=threads,nThreadsBatch=threads,nBatch=512,nUBatch=128,nGpuLayers=if(route=="gpu") -1 else 0),
                    runtime_id="llama_cpp",compute_unit=LocalPolicy.route(route))).build().getOrThrow()
            }
        }
        try{
            try{create(request)}catch(e:CancellationException){throw e}
            catch(e:Throwable){
                if(desired!="auto" || request!="gpu" || thermal>=3)throw e
                candidate?.let{withContext(NonCancellable+Dispatchers.IO){it.close()}};candidate=null
                key?.let{backendPrefs.edit().putBoolean("blocked:$it",true).apply()}
                requireAvailableRam(chosen.length())
                request="cpu";status.text="GPU не загрузился — CPU; авто GPU заблокирован до нового замера"
                create("cpu")
            }
            model=checkNotNull(candidate);candidate=null;modelRoute=request;loadedModelFile=chosen;loadedContext=requestedContext;loadedEvidenceKey=key
            history.clear();status.text=(if(desired=="auto")"Авто · " else "")+modelRoute+" • модель загружена • контекст $loadedContext"; output.clear()
        } finally {candidate?.let{ withContext(NonCancellable+Dispatchers.IO){it.close()} }}
    }
    private fun markGpuFailure(){
        if(modelRoute=="gpu" && comparisonId==null)loadedEvidenceKey?.let{backendPrefs.edit().putBoolean("blocked:$it",true).apply()}
    }
    private suspend fun prepareAutoForTurn():Boolean {
        val key=loadedEvidenceKey?:return model!=null
        if(selectedRoute!="auto" || modelRoute!="gpu" || !backendPrefs.getBoolean("blocked:$key",false))return model!=null
        val file=loadedModelFile?:return false
        val ctx=loadedContext
        val savedHistory=history.toList()
        val savedText=output.snapshot()
        autoRecoveryLoading=true
        return try{
            status.text="Предыдущий GPU-тест не подтверждён: восстановление CPU"
            load(file,"cpu",ctx);true
        } catch(e:CancellationException){throw e}
        catch(_:Throwable){status.text="CPU не удалось загрузить; повторите после охлаждения или освобождения ОЗУ";false}
        finally{
            autoRecoveryLoading=false
            output.restore(savedText)
            history.clear();if(model!=null)history.addAll(savedHistory)
        }
    }
    private suspend fun closeModel(){
        val old=model;model=null;loadedModelFile=null;loadedEvidenceKey=null;loadedContext=LocalPolicy.CONTEXT;history.clear();pendingContinuation=null;lastLocalCompletion=null;pendingMemoryAssisted=false;testReport.invalidate()
        if(old!=null) withContext(NonCancellable+Dispatchers.IO){old.close()}
    }
    private data class PreparedInteractive(val formatted:String,val plan:ChatCompletionBudget.Plan,val memoryCount:Int=0)
    private fun knownBundledByteBpe()=loadedModelFile?.name==bundledPrimary().fileName
    private fun continueLocalAnswer(){
        val pending=pendingContinuation
        if(pending==null || !pending.canContinue() || model==null || active!=null || thermal>=3){
            Toast.makeText(this,"Нет доступного продолжения или модель занята",Toast.LENGTH_SHORT).show();return
        }
        // Explicit local continuation, never uses selected cloud mode.
        val assisted=pendingMemoryAssisted
        launchOperation(true){
            if(prepareAutoForTurn() && !stopping && !closing)generate(pending.question,continuation=pending,continuationMemoryAssisted=assisted)
            else if(!closing && model!=null){pendingContinuation=pending;pendingMemoryAssisted=assisted}
        }
    }
    private suspend fun prepareInteractive(engine:LlmWrapper,text:String,continuation:ChatCompletionBudget.Pending?,allowMemory:Boolean):PreparedInteractive {
        val kind=if(continuation==null)ChatCompletionBudget.kind(text) else ChatCompletionBudget.Kind.CONTINUATION
        val known=knownBundledByteBpe()
        var instruction=ChatCompletionBudget.systemInstruction(kind)
        suspend fun format(messages:List<ChatMessage>):String =
            engine.applyChatTemplate(messages.toTypedArray(),null,false).getOrThrow().formattedText
        suspend fun formatWithInstruction(messages:List<ChatMessage>):String {
            if(instruction.isEmpty())return format(messages)
            return try { format(listOf(ChatMessage("system",instruction))+messages) }
            catch(e:CancellationException){throw e}
            catch(e:Exception){instruction="";format(messages)} // imported template may reject system role
        }
        if(continuation!=null){
            // Preserve exact original user question; trim only previous assistant tail.
            // Each attempt is a fresh bounded context, not a second model or larger KV cache.
            var best:PreparedInteractive?=null
            for(limit in listOf(384,256,128,64,32)){
                val tail=continuation.tail(limit)
                if(tail.isEmpty())continue
                val formatted=formatWithInstruction(listOf(ChatMessage("user",continuation.question),
                    ChatMessage("assistant",tail),ChatMessage("user",ChatCompletionBudget.CONTINUE_USER)))
                val plan=ChatCompletionBudget.plan(formatted,loadedContext,known,kind,0)
                if(plan.canGenerate() || plan.canProbe()){
                    val candidate=PreparedInteractive(formatted,plan)
                    if(plan.maxOutput>=plan.preferredOutput)return candidate
                    if(best==null || plan.maxOutput>best.plan.maxOutput)best=candidate
                }
            }
            // System instruction is redundant with continuation user message; allow a tighter fallback.
            if(best==null && instruction.isNotEmpty()){
                instruction=""
                val tail=continuation.tail(32)
                if(tail.isNotEmpty()){
                    val formatted=formatWithInstruction(listOf(ChatMessage("user",continuation.question),
                        ChatMessage("assistant",tail),ChatMessage("user",ChatCompletionBudget.CONTINUE_USER)))
                    val plan=ChatCompletionBudget.plan(formatted,loadedContext,known,kind,0)
                    if(plan.canGenerate() || plan.canProbe())return PreparedInteractive(formatted,plan)
                }
            }
            return best?:error("Недостаточно места в контексте для продолжения. Исходный вопрос не обрезан; задайте более короткий запрос.")
        }
        if(allowMemory){
            val memory=withContext(Dispatchers.IO){
                runCatching { MemoryPrompt.localContext(ExperienceStore.get(applicationContext),text,loadedContext,offline=true,test=false) }.getOrNull()
            }
            if(memory!=null){
                // Local memory stays out of normal history and is optional if it doesn't fit.
                val withMemory=try {
                    val system=MemoryPrompt.SYSTEM+(if(instruction.isNotEmpty())"\n"+instruction else "")
                    val formatted=format(listOf(ChatMessage("system",system),ChatMessage("user",memory.data)))
                    val plan=ChatCompletionBudget.plan(formatted,loadedContext,known,kind,0)
                    if(plan.canGenerate() || plan.canProbe())PreparedInteractive(formatted,plan,memory.count) else null
                }catch(e:CancellationException){throw e}
                catch(_:Exception){null}
                if(withMemory!=null)return withMemory
            }
        }
        val recent=history.takeLast(4).toMutableList()
        if(recent.size%2!=0 || recent.chunked(2).any{it.size!=2 || it[0].role!="user" || it[1].role!="assistant"})recent.clear()
        var dropped=0
        while(true){
            val formatted=formatWithInstruction(recent+ChatMessage("user",text))
            val plan=ChatCompletionBudget.plan(formatted,loadedContext,known,kind,dropped)
            if(plan.shouldDropHistory(recent.size/2)){
                recent.removeAt(0);recent.removeAt(0);dropped++;continue
            }
            if(!plan.canGenerate() && !plan.canProbe() && instruction.isNotEmpty()){
                instruction="";continue // preserve original question before removing optional guidance
            }
            check(plan.canGenerate() || plan.canProbe()){"Запрос не помещается с запасом на ответ в текущий контекст. Сократите запрос; его текст не был обрезан."}
            return PreparedInteractive(formatted,plan)
        }
    }
    private suspend fun generate(text:String,test:TestReport.Case?=null,identity:TestReport.Identity?=null,allowMemory:Boolean=false,continuation:ChatCompletionBudget.Pending?=null,continuationMemoryAssisted:Boolean=false)=coroutineScope {
        val engine=checkNotNull(model)
        require(thermal<3){"Высокая температура"}
        val request=modelRoute
        status.text=request+" • генерация; GPU не считается доказанным до отчёта"
        output.beginTurn(if(continuation==null)text else "Продолжи локально",if(test!=null) "Тест "+test.id else if(continuation!=null)"Продолжение" else "Вы")
        if(test==null){lastLocalCompletion=null;pendingContinuation=null;pendingMemoryAssisted=false;latestProof="";interactivePreparing=true}
        val answer=StringBuilder()
        val pss=AtomicLong(Debug.getPss())
        val testBeforeRam=if(test!=null)memoryAvailable() else 0L
        val testBeforeThermal=thermal
        val maxThermal=AtomicLong(testBeforeThermal.toLong())
        val startedWall=System.currentTimeMillis()
        val monitor=launch(Dispatchers.IO){
            while(isActive){pss.accumulateAndGet(Debug.getPss()) { a,b -> maxOf(a,b) };if(test!=null)maxThermal.accumulateAndGet(thermal.toLong()){a,b->maxOf(a,b)};delay(250)}
        }
        var completed=false
        var first:Long?=null
        val started=SystemClock.elapsedRealtime()
        var counterBefore=withContext(Dispatchers.IO){gpuCounters()}
        var profile:com.geniex.sdk.bean.ProfilingData?=null
        var testError:String?=null
        var testDelta:List<Long> = emptyList()
        var testProven=false
        var interactivePlan:ChatCompletionBudget.Plan?=null
        var nativeStarted=false
        var probeMs:Long?=null
        var probeProfile:com.geniex.sdk.bean.ProfilingData?=null
        var probeError:String?=null
        var probeContextError=false
        var memoryAssisted=continuationMemoryAssisted
        try {
            check(engine.reset()==0){"Не удалось сбросить контекст"}
            val formatted:String
            val maxTokens:Int
            if(test!=null){
                formatted=engine.applyChatTemplate(arrayOf(ChatMessage("user",text)),null,false).getOrThrow().formattedText
                maxTokens=if(comparisonId!=null)DeviceComparisonPlan.MAX_OUTPUT else LocalPolicy.MAX_OUTPUT
            }else{
                val prepared=prepareInteractive(engine,text,continuation,allowMemory && comparisonId==null)
                formatted=prepared.formatted
                if(prepared.memoryCount>0){memoryAssisted=true;output.note("Локальная память: ${prepared.memoryCount} подтверждённых записей")}
                var resolved=prepared.plan
                if(stopping || thermal>=3){output.note("Отменено до начала ответа");status.text="Отмена";return@coroutineScope}
                if(resolved.canProbe()){
                    // Safe upper bound already fits context+reserve with 1 token.
                    // Same exact formatted string, same engine; initial reset above cleared KV.
                    // Never stream probe output to chat/history or call cloud.
                    status.text=request+" • проверка размера запроса (1 локальный токен)…"
                    val probeStart=SystemClock.elapsedRealtime()
                    var probeCompleted=false
                    interactivePreparing=false
                    try{
                        engine.generateStreamFlow(prompt=formatted,config=GenerationConfig(maxTokens=1))
                            .collect { event ->
                                when(event){
                                    is LlmStreamResult.Token -> {if(thermal>=3 && !stopping)requestStop()}
                                    is LlmStreamResult.Error -> throw event.throwable
                                    is LlmStreamResult.Completed -> {probeCompleted=true;probeProfile=event.profile}
                                }
                            }
                    }catch(e:CancellationException){throw e}
                    catch(e:Exception){probeError=e.javaClass.simpleName;val detail=e.message.orEmpty().lowercase(java.util.Locale.ROOT)
                        probeContextError=(detail.contains("context") && detail.contains("length")) || detail.contains("-200004")}
                    finally{interactivePreparing=true}
                    probeMs=SystemClock.elapsedRealtime()-probeStart
                    val measured=probeProfile
                    val probeReason=measured?.stopReason?.trim()?.lowercase(java.util.Locale.ROOT)
                    if(stopping || thermal>=3 || probeReason=="user" || probeReason=="cancelled" || probeReason=="canceled"){
                        output.note("Отменено до начала ответа");status.text="Отмена проверки размера запроса";return@coroutineScope
                    }
                    resolved=ChatCompletionBudget.refineFromProbe(resolved,probeCompleted && probeError==null,measured?.stopReason,
                        measured?.promptTokens,measured?.generatedTokens)
                    // Pinned SDK reset clears KV cache and sampling; no reuse/count contamination.
                    check(engine.reset()==0){"Не удалось сбросить контекст после проверки размера запроса"}
                    // Proof for the actual answer must not include GPU work from the probe/reset.
                    counterBefore=withContext(Dispatchers.IO){gpuCounters()}
                    probeMs=SystemClock.elapsedRealtime()-probeStart
                    if(stopping || thermal>=3){
                        output.note("Отменено до начала ответа");status.text="Отмена проверки размера запроса";return@coroutineScope
                    }
                }
                if(stopping || thermal>=3){output.note("Отменено до начала ответа");status.text="Отмена";return@coroutineScope}
                check(!probeContextError && !resolved.probeConflict){"Нативная проверка противоречит безопасному лимиту; генерация прекращена."}
                check(resolved.canGenerate()){"Не удалось подтвердить достаточный бюджет ответа. Исходный вопрос не обрезан; сократите запрос."}
                interactivePlan=resolved;maxTokens=resolved.maxOutput
                status.text=request+" • лимит ответа "+maxTokens+"; контекст "+loadedContext+
                    (if(resolved.historyPairsDropped>0)" • без "+resolved.historyPairsDropped+" старых пар" else "")
            }
            if(test==null)interactivePreparing=false
            nativeStarted=true
            engine.generateStreamFlow(prompt=formatted,config=GenerationConfig(maxTokens=maxTokens))
                .buffer(Channel.UNLIMITED).collect{ event ->
                    when(event){
                        is LlmStreamResult.Token -> {
                            if(first==null) first=SystemClock.elapsedRealtime()-started
                            answer.append(event.text);output.appendAnswer(event.text);scroll.post{scroll.fullScroll(View.FOCUS_DOWN)}
                            if(thermal>=3 && !stopping) requestStop()
                        }
                        is LlmStreamResult.Error -> { if(!stopping && !closing)markGpuFailure();throw event.throwable }
                        is LlmStreamResult.Completed -> {
                            completed=true
                            profile=event.profile
                        }
                    }
                }
            if(test==null)interactivePreparing=true
            val after=withContext(Dispatchers.IO){gpuCounters()}
            val proven=request=="gpu" && completed && LocalPolicy.gpuProof(counterBefore,after)
            val delta=if(counterBefore.size==3 && after.size==3) after.indices.map{if(counterBefore[it]<0||after[it]<counterBefore[it])-1 else after[it]-counterBefore[it]} else emptyList()
            testDelta=delta;testProven=proven
            val p=profile
            val verdict=if(request=="cpu") "CPU requested" else if(proven) "GPU validated: OpenCL kernels + sync + scheduler split" else "GPU NOT PROVEN — reject benchmark; no CPU fallback requested"
            latestProof=verdict+"; request="+request+"; deltas(gpuKernels,syncs,splits)="+delta+"; generated="+(p?.generatedTokens?:0)+"; TTFT_ms="+(p?.ttftMs?:-1)+"; tok_per_sec="+(p?.decodingSpeed?:-1)+"; peak_sampled_PSS_KiB="+pss.get()+"; thermal="+thermal+"; completed="+completed
            if(test==null){
                val budget=checkNotNull(interactivePlan)
                latestProof+="; prompt_bound_bytes_based="+budget.promptUpperBound+"; budget="+budget.maxOutput+
                    "; context="+budget.context+"; prompt_tokens="+(p?.promptTokens?:"unknown")+"; sdk_stop_reason="+(p?.stopReason?:"unknown")+
                    "; budget_prompt_tokens="+budget.budgetPromptTokens+"; measured_prompt_tokens="+(budget.measuredPromptTokens?:"none")+
                    "; budget_probe_ms="+(probeMs?:"none")+"; budget_probe_stop_reason="+(probeProfile?.stopReason?:"unknown")+
                    "; budget_probe_error="+(probeError?:"none")
            }
            android.util.Log.i("NeuroFusionProof",latestProof)
            if(p!=null)status.text=latestProof
            if(request=="gpu" && !proven){if(!stopping && !closing)markGpuFailure();output.note("GPU не подтверждён: этот ответ не учитывается как GPU-бенчмарк");return@coroutineScope}
            if(test==null){
                val completion=ChatCompletionBudget.finish(answer.toString(),p?.stopReason,p?.promptTokens,p?.generatedTokens,
                    completed,stopping,checkNotNull(interactivePlan))
                lastLocalCompletion=completion
                val combined=if(answer.isNotBlank())runCatching {
                    if(continuation==null)ChatCompletionBudget.Pending.initial(text,answer.toString()) else continuation.append(answer.toString())
                }.getOrNull() else null
                if(completion.finalAnswer() && combined!=null && !memoryAssisted){
                    history.add(ChatMessage("user",combined.question));history.add(ChatMessage("assistant",combined.combinedAnswer))
                    while(history.size>4){history.removeAt(0);history.removeAt(0)}
                }
                if(completion.mayContinue() && combined?.canContinue()==true){pendingContinuation=combined;pendingMemoryAssisted=memoryAssisted}
                val stopLabel=when(completion.outcome){
                    ChatCompletionBudget.Outcome.COMPLETE -> "Ответ завершён"
                    ChatCompletionBudget.Outcome.TRUNCATED -> "Ответ достиг лимита SDK; возможен неполный итог"
                    ChatCompletionBudget.Outcome.POSSIBLE_BUDGET_LIMIT -> "Достигнут заданный бюджет; причина остановки SDK не подтверждена"
                    ChatCompletionBudget.Outcome.CONTEXT_OVERFLOW -> "Профиль сообщает превышение контекста; ответ не считается полным"
                    ChatCompletionBudget.Outcome.PROBE_MISMATCH -> "Размер запроса в двух профилях не совпал; завершение не подтверждено"
                    ChatCompletionBudget.Outcome.CANCELLED -> "Генерация остановлена"
                    ChatCompletionBudget.Outcome.UNCONFIRMED -> "Полное завершение ответа не подтверждено SDK"
                }
                if(!completion.finalAnswer()){
                    output.note(stopLabel+(if(pendingContinuation!=null)". Меню → Продолжить ответ локально" else ""))
                    scroll.post{scroll.fullScroll(View.FOCUS_DOWN)}
                }
                status.text=request+" • "+stopLabel+" • "+(completion.generatedTokens?:"?")+"/"+completion.plan.maxOutput+" токенов • SDK: "+(completion.sdkStopReason?:"не указан")
            }else if(!completed)status.text="Поток завершён без профиля. Первый фрагмент: "+(first?.toString()?:"нет")
        } catch(e:Throwable){
            if(test!=null)testError=e.javaClass.simpleName
            if(request=="gpu" && nativeStarted && e !is CancellationException && !stopping)markGpuFailure()
            throw e
        } finally {
            if(test==null)interactivePreparing=false
            output.finishTurn()
            withContext(NonCancellable){monitor.cancelAndJoin();stopJob?.join();stopJob=null
                if(test!=null && identity!=null){
                    val p=profile
                    val row=org.json.JSONObject().apply {
                        put("type","llm_local_test");put("timestamp_epoch_ms",startedWall)
                        if(comparisonId!=null){put("comparison_id",comparisonId);put("backend_load_ms",comparisonLoadMs?:org.json.JSONObject.NULL)}
                        put("app_version",packageManager.getPackageInfo(packageName,0).versionName)
                        put("model_sha256",identity.sha256);put("model_bytes",identity.bytes)
                        val bundled=bundledRegistry.firstOrNull{ it.sha256==identity.sha256 && it.bytes==identity.bytes }
                        if(bundled!=null){put("model_id",bundled.id);put("quant",bundled.asset.substringAfterLast("-").substringBefore(".gguf"))}
                        put("runtime","GenieX llama_cpp");put("runtime_build",MeasuredBackend.RUNTIME);put("backend_device_key",evidenceKey(identity,loadedContext));put("case_id",test.id);put("prompt",test.prompt)
                        put("expected_json",test.expected?:org.json.JSONObject.NULL)
                        put("requested_backend",request);put("actual_backend",if(testProven)"gpu_compute_proven" else if(request=="cpu")"cpu_requested" else "unknown")
                        put("gpu_deltas",org.json.JSONArray(testDelta));put("npu_verified",false)
                        put("max_tokens",if(comparisonId!=null)DeviceComparisonPlan.MAX_OUTPUT else LocalPolicy.MAX_OUTPUT);put("context",loadedContext);put("sampler","SDK default (not explicitly overridden)")
                        put("status",if(stopping)"cancelled" else if(testError!=null)"error" else if(completed)"completed" else "incomplete")
                        put("error_type",testError?:org.json.JSONObject.NULL);put("stop_reason",p?.stopReason?:org.json.JSONObject.NULL)
                        put("wall_ms",SystemClock.elapsedRealtime()-started);put("first_fragment_ms",first?:org.json.JSONObject.NULL)
                        put("ttft_ms",p?.ttftMs?.let{TestReport.finite(it)}?:org.json.JSONObject.NULL)
                        put("prefill_ms",p?.promptTimeMs?.let{TestReport.finite(it)}?:org.json.JSONObject.NULL)
                        put("decode_ms",p?.decodeTimeMs?.let{TestReport.finite(it)}?:org.json.JSONObject.NULL)
                        put("prefill_tps",p?.prefillSpeed?.let{TestReport.finite(it)}?:org.json.JSONObject.NULL)
                        put("decode_tps",p?.decodingSpeed?.let{TestReport.finite(it)}?:org.json.JSONObject.NULL)
                        put("input_tokens",p?.promptTokens?:org.json.JSONObject.NULL);put("output_tokens",p?.generatedTokens?:org.json.JSONObject.NULL)
                        put("available_ram_before_bytes",testBeforeRam);put("available_ram_after_bytes",memoryAvailable());put("peak_sampled_pss_kib",pss.get())
                        put("thermal_before",testBeforeThermal);put("thermal_max_sampled",maxOf(thermal.toLong(),maxThermal.get()));put("thermal_after",thermal)
                        val fields=TestReport.answerFields(answer.toString());put("answer",fields.getString("answer"));put("answer_truncated",fields.getBoolean("answer_truncated"))
                    }
                    try{withContext(Dispatchers.IO){testReport.record(row)}}catch(_:Exception){if(!closing)status.text="Не удалось сохранить журнал теста"}
                }
            }
        }
    }
    // No credential reads or outbound calls in the default LOCAL_ONLY stream.
    private fun networkValidated():Boolean = runCatching {
        val cm=getSystemService(android.net.ConnectivityManager::class.java)
        val cap=cm.getNetworkCapabilities(cm.activeNetwork)
        cap!=null && cap.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                cap.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    }.getOrDefault(false)
    private fun newCloudClient()=AndroidCloudClient.create(applicationContext)

    private suspend fun confirmHybrid(title:String, message:String, yes:String):Boolean =
        suspendCancellableCoroutine { continuation ->
            if(closing || !continuation.isActive) {
                if(continuation.isActive) continuation.resume(false)
                return@suspendCancellableCoroutine
            }
            val dialog=android.app.AlertDialog.Builder(this).setTitle(title).setMessage(message)
                .setNegativeButton("Только локально"){_,_->if(continuation.isActive)continuation.resume(false)}
                .setPositiveButton(yes){_,_->if(continuation.isActive)continuation.resume(true)}
                .create()
            hybridDialog=dialog
            dialog.setOnDismissListener {
                if(hybridDialog===dialog)hybridDialog=null
                if(continuation.isActive)continuation.resume(false)
            }
            continuation.invokeOnCancellation { runOnUiThread { dialog.dismiss() } }
            dialog.show()
        }

    private suspend fun adaptiveTurn(text:String, mode:AdaptiveRouter.Mode) {
        val engine=checkNotNull(model)
        val token=AdaptiveRouter.Cancel()
        hybridCancel=token
        latestProof=""
        var client:OpenRouterClient?=null
        try {
            val vault=CloudKeyVault(applicationContext)
            if(!networkValidated() || !vault.hasKey()){
                status.text="Облако недоступно или не подключено; локально."
                hybridCancel=null;generate(text);return
            }
            output.beginTurn(text,"Вы")
            status.text="Локальный черновик · проверяем задачу…"
            // One draft, before any metadata or disclosure. Cache only in this turn.
            val rawDraft=withContext(Dispatchers.IO){
                try { structuredLocal(engine,AdaptiveRouter.DRAFT_SYSTEM,AdaptiveRouter.draftData(text),LocalPolicy.MAX_OUTPUT,token) }
                catch(e:CancellationException){throw e}
                catch(_:Exception){""}
            }
            if(token.cancelled())return
            val consider=mode==AdaptiveRouter.Mode.CLOUD_ASSIST || AdaptiveRouter.needsAssistance(text,rawDraft)
            var exactModel:String?=null
            var grant:AdaptiveRouter.Disclosure?=null
            if(consider && networkValidated()){
                if(!cloudMetadataApproved) cloudMetadataApproved=com.neurofusion.ai.cloud.CloudActivity.hasSavedSetupConsent(applicationContext,vault) || confirmHybrid("Разрешить бесплатное облако?",
                    "Получим публичный каталог OpenRouter без текста запроса. Подтвердите бесплатный аккаунт без BYOK (сторонних ключей). Сам текст отправляется только после отдельного подтверждения.",
                    "Разрешаю · без BYOK")
                if(token.cancelled())return
                if(cloudMetadataApproved && networkValidated()){
                    status.text="Проверка бесплатного каталога…"
                    val c=newCloudClient()
                    client=c
                    val stop=Runnable { c.setEnabled(false,false) }
                    token.attach(stop)
                    val catalogue=withContext(Dispatchers.IO){
                        try {
                            if(token.cancelled() || !networkValidated())emptyList()
                            else {
                                c.setEnabled(true,true)
                                if(token.cancelled())emptyList() else {
                                    val result=c.refreshCatalog(true)
                                    if(result.code==OpenRouterClient.Code.OK)result.value ?: emptyList() else emptyList()
                                }
                            }
                        } finally { token.detach(stop) }
                    }
                    if(token.cancelled())return
                    val minContext=text.toByteArray(Charsets.UTF_8).size+ZeroCostPolicy.MAX_OUTPUT_TOKENS+64
                    exactModel=FreeModelCapabilities.rank(c.freshCapabilities(),minContext,ZeroCostPolicy.MAX_OUTPUT_TOKENS,null)
                        .firstOrNull()?.id?.takeIf{it in catalogue}
                    if(exactModel!=null){
                        val disclosed=confirmHybrid("Разрешить облачную помощь?",
                            "Модель: "+exactModel+"\n\nТолько этот запрос может быть отправлен OpenRouter:\n\n"+text+
                            "\n\nЧерновик, история и результат локальной проверки не передаются. Автоматического платного перехода нет.", "Разрешить один запрос")
                        if(token.cancelled())return
                        if(disclosed) grant=AdaptiveRouter.Disclosure.afterExplicitConfirmation(text,exactModel,true)
                    }
                }
            }
            val local=object:AdaptiveRouter.Local {
                override fun draft(prompt:String,cancel:AdaptiveRouter.Cancel)=rawDraft
                override fun verify(prompt:String,localDraft:String,cloudAnswer:String,cancel:AdaptiveRouter.Cancel):String=runBlocking {
                    runOnUiThread { if(!closing && !cancel.cancelled())status.text="Локальная проверка ответа облака…" }
                    structuredLocal(engine,AdaptiveRouter.CHECK_SYSTEM,AdaptiveRouter.verificationData(prompt,localDraft,cloudAnswer),128,cancel)
                }
            }
            val bridge=client?.let { c -> OpenRouterAssist(c){
                val credential=vault.read()
                OpenRouterAssist.Credentials(credential.key,credential.accountRef)
            } }
            // No client exists in simple AUTO turns; defensive cloud port denies if called.
            val cloud=AdaptiveRouter.Cloud { prompt, model, network, cancel ->
                if(bridge==null) AdaptiveRouter.CloudOutcome.of(OpenRouterClient.Code.OFFLINE,"")
                else bridge.assist(prompt,model,network,cancel)
            }
            val router=AdaptiveRouter(local,cloud,AdaptiveRouter.Network { networkValidated() })
            val result=withContext(Dispatchers.IO){router.run(AdaptiveRouter.Request(text,mode,exactModel,grant),token)}
            if(token.cancelled() || result.reason==AdaptiveRouter.Reason.CANCELLED){
                output.note("Отменено");status.text="Отменено";return
            }
            val label=when(result.source){
                AdaptiveRouter.Source.CLOUD_LOCALLY_CHECKED -> "Облачный ответ · проверен локальной моделью, не гарантия фактов"
                AdaptiveRouter.Source.LOCAL -> if(result.cloudAttempted) "Локальный ответ · облако не прошло проверку или недоступно" else if(consider && exactModel==null && cloudMetadataApproved) "Локальный ответ · подходящая бесплатная модель не подтверждена" else "Локальный ответ · облако не использовано"
                else -> "Ответ не получен"
            }
            if(result.answer.isNotBlank())output.appendAnswer(result.answer) else output.note("Нет проверенного ответа")
            output.note(label)
            if(result.answer.isNotBlank()){
                history.add(ChatMessage("user",text));history.add(ChatMessage("assistant",result.answer))
                while(history.size>4){history.removeAt(0);history.removeAt(0)}
            }
            status.text=label
            scroll.post{scroll.fullScroll(View.FOCUS_DOWN)}
        } finally {
            output.finishTurn()
            client?.setEnabled(false,false)
            if(hybridCancel===token)hybridCancel=null
            hybridDialog?.dismiss();hybridDialog=null
        }
    }

    /** Fresh context for each local structured pass. No simultaneous second model in memory. */
    private suspend fun structuredLocal(engine:LlmWrapper, system:String, data:String, maxTokens:Int, cancel:AdaptiveRouter.Cancel):String {
        require(data.length<=4000){"Контекст проверки слишком велик"}
        require(!cancel.cancelled() && thermal<3){"Отмена или температура"}
        val lock=Any()
        var open=true
        var stopper:Job?=null
        val stop=Runnable {
            synchronized(lock){
                if(open && stopper==null){
                    stopper=scope.launch(Dispatchers.IO,start=CoroutineStart.LAZY){ engine.stopStream() }
                    stopper?.start()
                }
            }
        }
        cancel.attach(stop)
        try {
            require(!cancel.cancelled())
            check(engine.reset()==0){"Не удалось сбросить контекст"}
            val template=engine.applyChatTemplate(arrayOf(ChatMessage("system",system),ChatMessage("user",data)),null,false).getOrThrow()
            val out=StringBuilder()
            var completed=false
            engine.generateStreamFlow(prompt=template.formattedText,config=GenerationConfig(maxTokens=maxTokens,
                samplerConfig=SamplerConfig(seed=42,grammarString=AdaptiveGrammar.forSystem(system)))).collect { event ->
                when(event){
                    is LlmStreamResult.Token -> {
                        if(thermal>=3)cancel.cancel()
                        if(cancel.cancelled())throw CancellationException("Отменено")
                        out.append(event.text)
                        require(out.length<=32768){"Ответ слишком велик"}
                    }
                    is LlmStreamResult.Error -> { markGpuFailure();throw event.throwable }
                    is LlmStreamResult.Completed -> completed=true
                }
            }
            require(completed && !cancel.cancelled()){"Неполный ответ"}
            return out.toString()
        } finally {
            cancel.detach(stop)
            val task=synchronized(lock){open=false;stopper}
            withContext(NonCancellable){task?.join()}
        }
    }
    private fun requestStop(){
        if(autoRecoveryLoading){stopping=true;status.text="Отмена после восстановления CPU…";refresh();return}
        if(autoBench && benchRestoring){status.text="Восстановление CPU…";return}
        if(autoBench && benchLoading){stopping=true;status.text="Отмена после завершения загрузки…";refresh();return}
        if(testHashing){active?.cancel(); status.text="Проверка модели отменена";return}
        hybridCancel?.let { token -> token.cancel(); active?.cancel(); status.text="Отмена…";return }
        if (preparingBundle) { active?.cancel(); status.text="Подготовка отменена. Нажмите «Загрузить» для повторной попытки."; return }
        val engine=model?:return
        if(!generation || stopping) return
        stopping=true;if(!closing){status.text="Остановка…";refresh()}
        if(interactivePreparing)return
        stopJob=scope.launch { engine.stopStream().onFailure{if(!closing)status.text="Ошибка остановки: "+it.message} }
    }
    override fun onStop(){
        if(autoRecoveryLoading || (autoBench && !benchRestoring))requestStop()
        cloudMetadataApproved=false
        if(testHashing)active?.cancel()
        hybridCancel?.let { it.cancel();active?.cancel() }
        super.onStop()
    }
    override fun onDestroy(){
        closing=true
        val task=active
        if(hybridCancel!=null){hybridCancel?.cancel();task?.cancel()} else if(generation)requestStop() else task?.cancel()
        scope.launch { task?.join();closeModel();scope.cancel() }
        super.onDestroy()
    }
}
