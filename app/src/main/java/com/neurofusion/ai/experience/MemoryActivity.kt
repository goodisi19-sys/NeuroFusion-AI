package com.neurofusion.ai.experience

import android.app.Activity
import android.app.AlertDialog
import android.os.Bundle
import android.text.InputFilter
import android.widget.*
import com.neurofusion.ai.NeuroUi
import kotlinx.coroutines.*

/** Explicit local editor; no conversation capture, no networking or automatic verification. */
class MemoryActivity:Activity() {
    private val scope=CoroutineScope(SupervisorJob()+Dispatchers.Main.immediate)
    private lateinit var ui:NeuroUi
    private lateinit var panel:LinearLayout
    private lateinit var status:TextView
    private var busy=false
    private var closing=false
    private var engine:ExperienceEngine?=null

    override fun onCreate(savedInstanceState:Bundle?) {
        super.onCreate(savedInstanceState)
        ui=NeuroUi(this)
        val root=ui.screen()
        root.addView(ui.title("Личная память"))
        root.addView(ui.body("Только на устройстве. Добавляйте проверенные факты или исправления вручную. Не сохраняйте пароли, медицинские, финансовые и другие чувствительные данные. Память не обучает веса модели."))
        status=ui.caption("Открытие…")
        root.addView(status)
        val scroller=ScrollView(this)
        panel=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL}
        scroller.addView(panel); root.addView(scroller,LinearLayout.LayoutParams(-1,0,1f))
        root.addView(ui.secondary("Назад").apply{setOnClickListener{finish()}})
        setContentView(root)
        perform("Загрузка"){ }
    }

    private data class Snapshot(val healthy:Boolean,val enabled:Boolean,val entries:List<ExperienceEngine.Entry>)
    private fun perform(label:String, action:(ExperienceEngine)->Unit) {
        if(busy || closing)return
        busy=true
        panel.removeAllViews()
        status.text=label+"…"
        scope.launch {
            var issue:String?=null
            val snapshot=withContext(Dispatchers.IO) {
                val store=engine?:ExperienceStore.get(applicationContext).also{engine=it}
                try{action(store)}catch(_:Exception){issue="Не удалось сохранить. Проверьте длину и формат либо доступность памяти."}
                Snapshot(store.healthy(),store.enabled(),store.inventory())
            }
            if(closing)return@launch
            busy=false; render(snapshot,issue)
        }
    }
    private fun confirm(title:String, message:String, action:()->Unit){
        AlertDialog.Builder(this).setTitle(title).setMessage(message).setNegativeButton("Отмена",null)
            .setPositiveButton("Подтвердить"){_,_->action()}.show()
    }
    private fun field(hint:String,length:Int,initial:String="")=ui.composer().apply{
        this.hint=hint;setSingleLine(true);filters=arrayOf(InputFilter.LengthFilter(length));setText(initial)
    }
    private fun addFact(){
        val form=ui.card()
        val topic=field("Тема (до 64 символов)",64)
        val statement=field("Факт (до 600 символов)",600)
        form.addView(topic);form.addView(statement)
        AlertDialog.Builder(this).setTitle("Добавить факт").setView(form)
            .setMessage("Запись сначала непроверенная, в ответы не попадёт.")
            .setNegativeButton("Отмена",null).setPositiveButton("Сохранить"){_,_->
                val key=topic.text.toString();val value=statement.text.toString()
                perform("Сохранение"){it.propose(key,value)}
            }.show()
    }
    private fun correction(entry:ExperienceEngine.Entry){
        val edit=field("Исправленный факт",600,entry.statement)
        AlertDialog.Builder(this).setTitle("Исправить").setView(edit)
            .setMessage("Предыдущий факт будет удалён; исправление нужно подтвердить отдельно.")
            .setNegativeButton("Отмена",null).setPositiveButton("Исправить"){_,_->
                val text=edit.text.toString();perform("Исправление"){it.correct(entry.id,text)}
            }.show()
    }
    private fun render(s:Snapshot,error:String?){
        panel.removeAllViews()
        status.text=error ?: if(!s.healthy)"Память недоступна: ошибка формата, времени или записи" else if(s.enabled)"Память включена · ${s.entries.size} записей" else "Память выключена"
        fun addAction(label:String,primary:Boolean=false,action:()->Unit){
            panel.addView((if(primary)ui.primary(label) else ui.secondary(label)).apply{setOnClickListener{action()}})
        }
        if(s.healthy){
            if(!s.enabled)addAction("Включить личную память",true){
                confirm("Включить память","Будут сохраняться только ваши явно добавленные факты. Подтверждённые записи могут учитываться в локальном режиме. Не отправляются в облако."){perform("Включение"){it.setEnabled(true)}}
            } else {
                addAction("Добавить факт",true){addFact()}
                addAction("Отключить память"){perform("Отключение"){it.setEnabled(false)}}
                addAction("Удалить просроченные записи"){perform("Очистка"){it.forgetExpired()}}
            }
        }
        addAction("Удалить всю память"){
            confirm("Удалить всю память","Будут необратимо удалены сохранённые факты и агрегаты обратной связи, память отключится. Текущий чат не изменится."){perform("Удаление"){it.deleteAll()}}
        }
        for(entry in s.entries){
            ui.space(panel,8)
            val card=ui.card()
            val state=when(entry.state){
                ExperienceEngine.State.UNCERTAIN -> "Не проверено"
                ExperienceEngine.State.FAVORABLE -> "Понравилось · не проверено"
                ExperienceEngine.State.CORRECTED_PENDING -> "Исправлено · ожидает подтверждения"
                ExperienceEngine.State.VERIFIED -> "Подтверждено пользователем/источником"
                ExperienceEngine.State.REJECTED -> "Отклонено"
            }
            card.addView(ui.caption(state));card.addView(ui.body(entry.topic));card.addView(ui.body(entry.statement))
            if(entry.state!=ExperienceEngine.State.REJECTED){
                if(entry.state!=ExperienceEngine.State.VERIFIED){
                    card.addView(ui.secondary("Понравилось (не факт)").apply{setOnClickListener{perform("Отметка"){it.thumbsUp(entry.id)}}})
                    card.addView(ui.primary("Подтверждаю правильность").apply{setOnClickListener{
                        confirm("Подтвердить факт",entry.statement+"\n\nПодтвердите только то, что вы действительно проверили."){perform("Подтверждение"){it.verify(entry.id,ExperienceEngine.Provenance.USER_CONFIRMED,"Подтверждено пользователем")}}
                    }})
                }
                card.addView(ui.secondary("Исправить").apply{setOnClickListener{correction(entry)}})
                card.addView(ui.secondary("Отклонить").apply{setOnClickListener{
                    confirm("Отклонить","Текст и подтверждение этой записи будут удалены."){perform("Отклонение"){it.reject(entry.id)}}
                }})
            }
            card.addView(ui.secondary("Забыть запись").apply{setOnClickListener{
                confirm("Забыть", "Удалить запись «"+entry.topic+"»?"){perform("Удаление"){it.delete(entry.id)}}
            }})
            panel.addView(card)
        }
    }
    override fun onDestroy(){closing=true;scope.cancel();super.onDestroy()}
}
