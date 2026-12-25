package com.neurofusion.ai.harness

import android.app.Activity
import android.app.AlertDialog
import android.os.Bundle
import android.text.InputFilter
import android.text.InputType
import android.widget.*
import com.neurofusion.ai.NeuroUi
import kotlinx.coroutines.*
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference

/**
 * Foreground, deterministic public-reading workflow. No model planning, credentials,
 * external app automation or background request. Every actual request has its own confirmation.
 */
class GitHubReadActivity : Activity() {
    private data class Session(val selection:GitHubPlanFactory.Selection,val dir:File)
    private val scope=CoroutineScope(SupervisorJob()+Dispatchers.Main.immediate)
    private lateinit var input:EditText
    private lateinit var status:TextView
    private lateinit var planView:TextView
    private lateinit var output:TextView
    private lateinit var createButton:Button
    private lateinit var nextButton:Button
    private lateinit var cancelButton:Button
    private var active:Job?=null
    private var session:Session?=null
    private var snap:TaskHarness.Snapshot?=null
    private var restored=false
    private var message=""
    @Volatile private var foreground=false
    @Volatile private var cancelRequested=false
    @Volatile private var activeHarness:TaskHarness?=null
    private val prefs get()=getSharedPreferences("githubReadSession",MODE_PRIVATE)
    private val quotaPrefs get()=getSharedPreferences("githubPublicQuota",MODE_PRIVATE)
    private val home get()=File(noBackupFilesDir,"github-agent-read")
    companion object {private val quotaLock=Any();private const val HOUR=3600000L;private const val LIMIT=20}

    override fun onCreate(savedInstanceState:Bundle?) {
        super.onCreate(savedInstanceState)
        val ui=NeuroUi(this);val root=ui.screen()
        root.addView(ui.title("Агент · GitHub"))
        root.addView(ui.caption("Только чтение публичных репозиториев. Без токенов, облачных ИИ и фоновых задач."))
        val card=ui.card()
        input=ui.composer().apply {
            hint="https://github.com/owner/repo"
            inputType=InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            isSingleLine=true;filters=arrayOf(InputFilter.LengthFilter(700))
        }
        card.addView(input)
        card.addView(ui.caption("Для файла вставьте постоянную ссылку /blob/<SHA>/путь; ветка main не подходит."))
        createButton=ui.primary("Подготовить локальный план").apply {setOnClickListener{prepare()}}
        card.addView(createButton)
        planView=ui.body("План пока не создан.");card.addView(planView)
        val row=ui.row()
        nextButton=ui.primary("Следующий шаг").apply {setOnClickListener{confirmNext()}}
        cancelButton=ui.secondary("Остановить").apply {setOnClickListener{cancelTask()}}
        row.addView(nextButton,LinearLayout.LayoutParams(0,-2,1f));row.addView(cancelButton,LinearLayout.LayoutParams(0,-2,1f))
        card.addView(row);status=ui.body("");card.addView(status);root.addView(card)
        output=ui.body("").apply {setTextIsSelectable(true)}
        val scroll=ScrollView(this);scroll.addView(output);root.addView(scroll,LinearLayout.LayoutParams(-1,0,1f))
        setContentView(root)
        launch {
            try {
            val existing=withContext(Dispatchers.IO){
                val id=prefs.getString("id",null);val link=prefs.getString("link",null)
                if(id==null||link==null) null else {
                    if(!id.matches(Regex("[a-f0-9-]{36}")))throw IOException("Invalid session")
                    Session(GitHubPlanFactory.select(link),File(home,id))
                }
            }
            if(existing!=null){session=existing;input.setText(existing.selection.input);refreshFromDisk()}
            } finally {restored=true}
        }
    }

    private fun launch(block:suspend ()->Unit){
        if(active!=null)return
        message=""
        cancelRequested=false
        active=scope.launch(start=CoroutineStart.LAZY){
            try { block() }
            catch(e:CancellationException){throw e}
            catch(e:Exception){message="Операция не выполнена. Данные не отправляются повторно автоматически."}
            finally{active=null;activeHarness=null;render()}
        }
        render();active?.start()
    }

    private fun canCreate():Boolean{
        val s=snap?:return true
        return s.status==TaskHarness.Status.COMPLETED||s.status==TaskHarness.Status.FAILED||
               s.status==TaskHarness.Status.CANCELLED||s.reason==TaskHarness.Reason.INTERRUPTED_UNCERTAIN
    }
    private fun prepare(){
        if(active!=null||!restored||!canCreate())return
        val selection=try{GitHubPlanFactory.select(input.text.toString())}
        catch(e:IllegalArgumentException){message=e.message?:"Некорректная ссылка";render();return}
        AlertDialog.Builder(this).setTitle("Локальная подготовка")
            .setMessage(selection.preview()+"\n\nНи одного запроса сейчас не будет. Каждый шаг потребует подтверждения.")
            .setNegativeButton("Отмена",null).setPositiveButton("Создать план"){_,_->
                launch {
                    val created=withContext(Dispatchers.IO){
                        check(home.mkdirs()||home.isDirectory)
                        val id=UUID.randomUUID().toString();val dir=File(home,id);check(dir.mkdir())
                        val h=TaskHarness(dir,TaskHarness.disabledAdapters())
                        val s=h.create(selection.proposal)
                        check(prefs.edit().putString("id",id).putString("link",selection.input).commit())
                        Session(selection,dir) to s
                    }
                    session=created.first;snap=created.second;output.text="";render()
                }
            }.show()
    }

    private fun confirmNext(){
        val selected=session?:return
        val current=snap?:return
        val action=current.next?:return
        if(active!=null||!foreground||canCreate())return
        val details=when(action.tool){
            AgentPlan.Tool.GITHUB_REPO_METADATA->"Метаданные репозитория"
            AgentPlan.Tool.GITHUB_LIST_ISSUES->"До 10 открытых Issues"
            AgentPlan.Tool.GITHUB_READ_FILE->"Текст файла: "+action.args["path"]+"\nКоммит: "+action.args["ref"]
            else->return
        }
        AlertDialog.Builder(this).setTitle("Разрешить один запрос?")
            .setMessage("HTTPS: api.github.com\nРепозиторий: "+action.args["repository"]+"\nДействие: "+details+
                    "\n\nБез авторизации и изменения репозитория. Полученные данные хранятся только в закрытом хранилище приложения.")
            .setNegativeButton("Не сейчас",null).setPositiveButton("Прочитать"){_,_->
                if(!foreground)return@setPositiveButton
                launch {
                    val responseCode=AtomicReference<GitHubPublicClient.Code?>()
                    withContext(Dispatchers.IO){
                        val live=GitHubPublicClient.HttpsTransport()
                        val checked=GitHubPublicClient.Transport { uri,max,cancel ->
                            if(cancel.get()||cancelRequested||!foreground)throw IOException("Cancelled")
                            if(!reserveQuota())return@Transport GitHubPublicClient.Response(429,ByteArray(0),"0")
                            val result=live.get(uri,max,cancel)
                            if(result.status==403||result.status==429||result.remaining=="0")blockQuota()
                            result
                        }
                        val grant=GitHubPublicClient.Grant(selected.selection.repository,selected.selection.commitRef,true)
                        val client=GitHubPublicClient(grant,checked)
                        val resultStore=GitHubResultStore(selected.dir)
                        val h=TaskHarness(selected.dir,client.adapter { result ->
                            responseCode.set(result.code)
                            if(result.code==GitHubPublicClient.Code.OK)resultStore.save(current.completed,result)
                        })
                        activeHarness=h
                        if(!foreground||cancelRequested)return@withContext
                        val allowed=h.approve(current.revision,current.approvalDigest)
                        if(!foreground||cancelRequested)h.requestCancel()
                        h.runNext(allowed.revision)
                    }
                    refreshFromDisk()
                    val code=responseCode.get()
                    if(code!=null&&code!=GitHubPublicClient.Code.OK)message=when(code){
                        GitHubPublicClient.Code.RATE_LIMITED->"Лимит чтения исчерпан; повторите позже."
                        GitHubPublicClient.Code.NOT_FOUND->"Публичный ресурс не найден. Проверьте ссылку и SHA."
                        GitHubPublicClient.Code.TOO_LARGE->"Файл или ответ превышает безопасный лимит."
                        GitHubPublicClient.Code.DENIED->"Доступ запрещён выбранными разрешениями."
                        GitHubPublicClient.Code.REDIRECT_REJECTED->"Перенаправление отклонено."
                        GitHubPublicClient.Code.CANCELLED->"Запрос отменён."
                        GitHubPublicClient.Code.NETWORK_ERROR->"Сетевая ошибка. Для повтора нужно новое подтверждение."
                        else->"Не удалось подтвердить корректный ответ."
                    }
                }
            }.show()
    }

    private suspend fun refreshFromDisk(){
        val selected=session?:return
        val pair=withContext(Dispatchers.IO){
            val current=TaskHarness(selected.dir,TaskHarness.disabledAdapters()).view()
            val store=GitHubResultStore(selected.dir)
            val text=StringBuilder()
            for(i in 0 until current.completed){
                text.append("Шаг ").append(i+1).append("\n")
                try{text.append(store.display(i))}catch(e:IOException){text.append("Результат недоступен. Не повторяется автоматически.")}
                text.append("\n\n")
            }
            current to text.toString()
        }
        snap=pair.first;output.text=pair.second;render()
    }

    private fun cancelTask(){
        if(active!=null){cancelRequested=true;activeHarness?.requestCancel();message="Остановка текущего запроса…";render();return}
        val selected=session?:return
        val current=snap?:return
        if(canCreate())return
        AlertDialog.Builder(this).setTitle("Остановить план?")
            .setMessage("Готовые результаты сохранятся. Новых запросов не будет; для другого задания создайте новый план.")
            .setNegativeButton("Продолжить",null).setPositiveButton("Остановить"){_,_->launch {
                withContext(Dispatchers.IO){TaskHarness(selected.dir,TaskHarness.disabledAdapters()).cancel(current.revision)}
                refreshFromDisk()
            }}.show()
    }

    // Global device-local quota persists across new plans/process restart; no auto retry.
    private fun reserveQuota():Boolean=synchronized(quotaLock){
        val now=System.currentTimeMillis();val start=quotaPrefs.getLong("window",0L)
        if(now<start||now<quotaPrefs.getLong("blockedUntil",0L))return@synchronized false
        val same=start>0&&now-start<HOUR
        val count=if(same)quotaPrefs.getInt("count",0)else 0
        if(count<0||count>=LIMIT)return@synchronized false
        quotaPrefs.edit().putLong("window",if(same)start else now).putInt("count",count+1).commit()
    }
    private fun blockQuota(){synchronized(quotaLock){check(quotaPrefs.edit().putLong("blockedUntil",System.currentTimeMillis()+HOUR).commit())}}

    private fun render(){
        val s=snap
        planView.text=session?.selection?.preview()?:"План пока не создан."
        val state=when(s?.status){
            TaskHarness.Status.PENDING->"Готов к подтверждению следующего шага."
            TaskHarness.Status.IN_PROGRESS->"Запрос выполняется."
            TaskHarness.Status.COMPLETED->"План завершён."
            TaskHarness.Status.CANCELLED->"План остановлен."
            TaskHarness.Status.FAILED->"План завершился ошибкой."
            TaskHarness.Status.BLOCKED->if(s.reason==TaskHarness.Reason.INTERRUPTED_UNCERTAIN)"Результат запроса не подтверждён; автоматического повтора не будет." else "Ожидает подтверждения / устранения ограничения."
            else->"Вставьте публичную ссылку."
        }
        status.text=(if(s==null)"" else "Выполнено ${s.completed}/${s.total}. ")+(if(active!=null)"Операция выполняется…" else state)+(if(message.isEmpty())"" else "\n"+message)
        val idle=active==null
        createButton.isEnabled=idle&&restored&&canCreate()
        input.isEnabled=idle&&restored&&canCreate()
        nextButton.isEnabled=idle&&restored&&s?.next!=null&&!canCreate()
        cancelButton.isEnabled=if(idle)restored&&s!=null&&!canCreate() else true
    }
    override fun onStart(){super.onStart();foreground=true}
    override fun onStop(){foreground=false;cancelRequested=true;activeHarness?.requestCancel();super.onStop()}
    override fun onDestroy(){foreground=false;cancelRequested=true;activeHarness?.requestCancel();scope.cancel();super.onDestroy()}
}
