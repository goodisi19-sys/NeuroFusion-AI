package com.neurofusion.ai.experience
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.nio.file.Files
class MemoryPromptTest {
    @Test fun explicitVerifiedLocalOnly(){
        val dir=Files.createTempDirectory("memory-prompt")
        try {
            val engine=ExperienceEngine(dir.resolve("memory.json")){1000L}
            assertNull(MemoryPrompt.localContext(engine,"Кошка",1024,true,false))
            engine.setEnabled(true)
            val f=engine.propose("Кошка","Кошка имеет четыре лапы")
            engine.thumbsUp(f.id)
            assertNull(MemoryPrompt.localContext(engine,"Кошка",1024,true,false))
            engine.verify(f.id,ExperienceEngine.Provenance.USER_CONFIRMED,"Пользователь")
            val ctx=MemoryPrompt.localContext(engine,"Кошка",1024,true,false)!!
            val body=JSONObject(ctx.data)
            assertEquals(1,ctx.count)
            assertEquals("Кошка",body.getString("question"))
            assertEquals("Кошка имеет четыре лапы",body.getJSONArray("local_verified_memory").getJSONObject(0).getString("statement"))
            assertNull(MemoryPrompt.localContext(engine,"Кошка",1024,false,false))
            assertNull(MemoryPrompt.localContext(engine,"Кошка",1024,true,true))
            assertNull(MemoryPrompt.localContext(engine,"Кошка "+"x".repeat(640),1024,true,false))
            engine.correct(f.id,"Кошка спит")
            assertNull(MemoryPrompt.localContext(engine,"Кошка",1024,true,false))
        }finally{dir.toFile().deleteRecursively()}
    }
}
