package com.neurofusion.ai
import org.junit.Test
import org.junit.Assert.*
class ChatTurnTest {
    @Test fun copiesOnlyTheAssistantAnswer(){
        val t=ChatTurn("user secret","Вы","answer\nsecond line",listOf("private local note","route label"))
        assertEquals("answer\nsecond line",t.copyText())
        assertFalse(t.copyText().contains(t.prompt))
        assertEquals("",ChatTurn("question","Вы").copyText())
    }
}
