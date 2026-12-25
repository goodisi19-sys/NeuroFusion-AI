package com.neurofusion.ai

import org.json.JSONObject
import org.json.JSONArray
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest

/** Only invoked for explicit, isolated test prompts. Reports remain in app-private storage. */
internal class TestReport(private val dir:File) {
    data class Case(val id:String,val prompt:String,val expected:String?)
    data class Identity(val sha256:String,val bytes:Long)
    private var cached:Pair<String,Identity>?=null
    private val file=File(dir,"llm-test-report.json")
    fun invalidate(){cached=null}
    fun identity(model:File):Identity {
        val key=model.absolutePath+":"+model.length()+":"+model.lastModified()
        cached?.let{ if(it.first==key)return it.second }
        val digest=MessageDigest.getInstance("SHA-256")
        model.inputStream().buffered(1024*1024).use{ input ->
            val bytes=ByteArray(1024*1024)
            while(true){if(Thread.currentThread().isInterrupted)throw InterruptedException();val n=input.read(bytes);if(n<0)break;if(n>0)digest.update(bytes,0,n)}
        }
        check(key==model.absolutePath+":"+model.length()+":"+model.lastModified()){"Model changed during digest"}
        val result=Identity(digest.digest().joinToString(""){ "%02x".format(it.toInt() and 255) },model.length())
        cached=key to result;return result
    }
    fun record(result:JSONObject){
        val rows=try{JSONArray(file.readText())}catch(_:Exception){JSONArray()}
        val next=JSONArray()
        for(i in maxOf(0,rows.length()-11) until rows.length())next.put(rows.getJSONObject(i))
        next.put(result)
        val tmp=File(dir,"llm-test-report.partial")
        try{FileOutputStream(tmp).use{it.write(next.toString(2).toByteArray(Charsets.UTF_8));it.fd.sync()};check(tmp.renameTo(file))}finally{tmp.delete()}
    }
    fun export():String?=if(file.isFile) JSONObject().put("schema","neurofusion.local-test.v1").put("rows",JSONArray(file.readText())).toString(2) else null
    fun clear(){file.delete();File(dir,"llm-test-report.partial").delete()}
    companion object {
        const val ANSWER_LIMIT=16384
        val cases=listOf(
            Case("ru01","Из текста «Собрание перенесено с 11 мая на 13 мая. Начало в 16:30, зал 5. Ответственный — Олег.» извлеки объект с ключами date (ДД.ММ), time, room (число), person.\nОтветь только одним JSON-значением, без Markdown и пояснений.","{\"date\":\"13.05\",\"time\":\"16:30\",\"room\":5,\"person\":\"Олег\"}"),
            Case("logic02","Товар стоил 2400 руб. Сначала скидка 25%, затем цена выросла на 20% относительно сниженной. Какова итоговая цена?\nОтветь только одним JSON-значением, без Markdown и пояснений.","2160"),
            Case("logic05","У всех работников отдела есть пропуск. У Веры есть пропуск. Следует ли логически, что Вера работает в этом отделе? Верни true или false.\nОтветь только одним JSON-значением, без Markdown и пояснений.","false"),
            Case("code01","Функция Python f(xs) возвращает [x*x for x in xs if x%2==0]. Для входов [[1,2,3,4],[],[-2,5,0]] верни массив результатов f каждого входа.\nОтветь только одним JSON-значением, без Markdown и пояснений.","[[4,16],[],[4,0]]")
        )
        fun answerFields(answer:String)=JSONObject().put("answer",answer.take(ANSWER_LIMIT)).put("answer_truncated",answer.length>ANSWER_LIMIT)
        fun finite(v:Double):Any=if(v.isFinite())v else JSONObject.NULL
    }
}
