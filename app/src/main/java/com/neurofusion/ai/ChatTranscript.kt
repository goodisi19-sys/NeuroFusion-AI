package com.neurofusion.ai

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.view.View
import android.widget.*

/** Per-turn bubbles; streaming updates only the current answer view. */
internal class ChatTranscript(private val activity:Activity,private val ui:NeuroUi):LinearLayout(activity) {
    private data class Bubble(val prompt:String,val label:String,val answer:TextView,val notes:MutableList<String>,
        val noteView:TextView,val copy:Button)
    private val bubbles=ArrayList<Bubble>()
    private var active:Bubble?=null
    init {orientation=VERTICAL}
    fun beginTurn(prompt:String,label:String){
        finishTurn()
        active=add(ChatTurn(prompt,label),false)
    }
    fun appendAnswer(text:String){active?.answer?.append(text)}
    fun note(text:String){active?.let{it.notes.add(text);it.noteView.text=it.notes.joinToString("\n");it.noteView.visibility=View.VISIBLE}}
    fun finishTurn(){
        active?.let{it.copy.visibility=if(it.answer.text.isNotBlank()) View.VISIBLE else View.GONE}
        active=null
    }
    fun snapshot():List<ChatTurn> = bubbles.map { ChatTurn(it.prompt,it.label,it.answer.text.toString(),it.notes.toList()) }
    fun restore(turns:List<ChatTurn>){clear();turns.forEach{add(it,true)}}
    fun clear(){active=null;bubbles.clear();removeAllViews()}
    private fun add(turn:ChatTurn,finished:Boolean):Bubble {
        val user=ui.card()
        user.addView(ui.caption(turn.label))
        user.addView(ui.body(turn.prompt).apply { textSize=16f;setTextIsSelectable(true) })
        addView(user,LayoutParams(-1,-2).also{it.bottomMargin=ui.dp(4)})
        val reply=ui.card()
        reply.addView(ui.caption("ИИ"))
        val answer=ui.body(turn.answer).apply { textSize=16f;setTextIsSelectable(true);setLineSpacing(ui.dp(3).toFloat(),1f) }
        reply.addView(answer)
        val note=ui.caption(turn.notes.joinToString("\n")).apply{visibility=if(turn.notes.isEmpty())View.GONE else View.VISIBLE}
        reply.addView(note)
        val copy=ui.secondary("Копировать").apply {
            contentDescription="Копировать ответ ИИ"
            visibility=if(finished && turn.answer.isNotBlank())View.VISIBLE else View.GONE
            setOnClickListener {
                val text=ChatTurn(turn.prompt,turn.label,answer.text.toString()).copyText()
                if(text.isNotBlank()){
                    activity.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Ответ ИИ",text))
                    Toast.makeText(activity,"Ответ скопирован",Toast.LENGTH_SHORT).show()
                }
            }
        }
        reply.addView(copy,LayoutParams(-2,-2))
        addView(reply,LayoutParams(-1,-2).also{it.bottomMargin=ui.dp(8)})
        return Bubble(turn.prompt,turn.label,answer,turn.notes.toMutableList(),note,copy).also{bubbles.add(it)}
    }
}
