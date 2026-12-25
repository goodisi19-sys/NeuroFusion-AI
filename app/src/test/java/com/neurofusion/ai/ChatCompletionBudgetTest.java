package com.neurofusion.ai;

import org.junit.Test;
import java.nio.charset.StandardCharsets;
import static org.junit.Assert.*;
import static com.neurofusion.ai.ChatCompletionBudget.*;

public final class ChatCompletionBudgetTest {
    @Test public void realisticLogicQuestionGetsMoreThanOld512WhenContextAllows(){
        String formatted="<|im_start|>system\n"+ANSWER_FIRST+"<|im_end|>\n<|im_start|>user\n"+
            "Анна, Борис и Виктор — инженер, врач и учитель. Борис старше врача, врач старше Анны. Кто кем работает?"+
            "<|im_end|>\n<|im_start|>assistant\n";
        Plan p=plan(formatted,1024,true,Kind.DIRECT_REASONING,1);
        assertTrue(p.canGenerate());assertTrue(p.maxOutput>512);
        assertEquals(formatted.getBytes(StandardCharsets.UTF_8).length,p.promptUpperBound);
        assertTrue(p.promptUpperBound+p.maxOutput+p.reserve<=1024);
    }
    @Test public void historyPairsEvictedOnlyWhenBudgetInsufficient(){
        Plan full=plan("a".repeat(780),1024,true,Kind.DIRECT_REASONING,0);
        assertTrue(full.shouldDropHistory(2));assertFalse(full.shouldDropHistory(0));
        Plan after=plan("a".repeat(350),1024,true,Kind.DIRECT_REASONING,2);
        assertFalse(after.shouldDropHistory(0));assertTrue(after.maxOutput>full.maxOutput);
        assertEquals(2,after.historyPairsDropped);
    }
    @Test public void refusesTooLargePromptWithoutIncreasingContext(){
        assertFalse(plan("Я".repeat(700),1024,true,Kind.GENERAL,0).canGenerate());
        Plan tight=plan("a".repeat(930),1024,true,Kind.GENERAL,0);
        assertFalse(tight.canGenerate());assertTrue(tight.promptUpperBound+tight.maxOutput+tight.reserve<=1024);
    }
    @Test public void shortGeneralAndUnknownTokenizerCaps(){
        assertEquals(Kind.SHORT,kind("Привет!"));assertEquals(256,plan("hello",1024,true,Kind.SHORT,0).maxOutput);
        assertEquals(Kind.DIRECT_REASONING,kind("Кто кем работает?"));
        assertEquals(Kind.DIRECT_REASONING,kind("Реши задачу"));
        assertEquals(Kind.GENERAL,kind("Напиши код, кто кем работает"));
        assertEquals(Kind.GENERAL,kind("Подробно объясни, сколько вариантов"));
        assertEquals("",systemInstruction(Kind.GENERAL));assertEquals(ANSWER_FIRST,systemInstruction(Kind.DIRECT_REASONING));
        Plan a=plan("Привет мир",1024,true,Kind.GENERAL,0),b=plan("Привет мир",1024,false,Kind.GENERAL,0);
        assertTrue(b.promptUpperBound>a.promptUpperBound);assertFalse(b.knownByteBpe);
        assertEquals(768,plan("hello",2048,true,Kind.GENERAL,0).maxOutput);
    }
    private final Plan p=plan("token context",1024,true,Kind.DIRECT_REASONING,0);
    @Test public void explicitSdkLengthNotMistakenForFinal(){
        Completion c=finish("Поскольку Б","length",100L,512L,true,false,p);
        assertEquals(Outcome.TRUNCATED,c.outcome);assertTrue(c.mayContinue());assertFalse(c.finalAnswer());
        assertEquals("length",c.sdkStopReason);assertEquals("Поскольку Б",c.answerText);
        Completion context=finish("часть","context_length",100L,20L,true,false,p);
        assertEquals(Outcome.TRUNCATED,context.outcome);assertEquals("context_length",context.sdkStopReason);
    }
    @Test public void eosAndStopSequenceActuallyComplete(){
        for(String reason:new String[]{"eos","stop_sequence"}){
            Completion c=finish("Анна — инженер",reason,100L,30L,true,false,p);
            assertTrue(c.finalAnswer());assertFalse(c.mayContinue());assertEquals(reason,c.sdkStopReason);
        }
    }
    @Test public void missingOrUnknownReasonRemainsUnknownEvenAtCap(){
        Completion c=finish("fragment",null,70L,(long)p.maxOutput,true,false,p);
        assertEquals(Outcome.POSSIBLE_BUDGET_LIMIT,c.outcome);assertNull(c.sdkStopReason);assertTrue(c.mayContinue());
        c=finish("fragment","vendor_reason",70L,25L,true,false,p);
        assertEquals(Outcome.UNCONFIRMED,c.outcome);assertEquals("vendor_reason",c.sdkStopReason);assertFalse(c.mayContinue());
        c=finish("fragment",null,null,null,false,false,p);
        assertEquals(Outcome.UNCONFIRMED,c.outcome);assertNull(c.sdkStopReason);
    }
    @Test public void cancellationAndReportedOverflowDoNotBecomeHistory(){
        Completion cancelled=finish("часть","length",100L,20L,true,true,p);
        assertEquals(Outcome.CANCELLED,cancelled.outcome);assertFalse(cancelled.finalAnswer());assertFalse(cancelled.mayContinue());
        Completion overflow=finish("часть","eos",900L,200L,true,false,p);
        assertEquals(Outcome.CONTEXT_OVERFLOW,overflow.outcome);assertEquals("eos",overflow.sdkStopReason);assertFalse(overflow.finalAnswer());
    }
    @Test public void continuationRetainsOriginalQuestionAndUnicodeTailWithoutSplitting(){
        String question="Кто кем работает? ";
        Pending a=Pending.initial(question,"Длинный предыдущий текст: 🐭Борис");
        assertEquals(question,a.question);assertTrue(a.canContinue());
        String tail=a.tail(5);assertTrue(tail.getBytes(StandardCharsets.UTF_8).length<=5);
        assertTrue(a.combinedAnswer.endsWith(tail));assertEquals("🐭",Pending.initial("q","x🐭").tail(4));
        assertEquals("",Pending.initial("q","x🐭").tail(3));
        Pending b=a.append("Анна — инженер");assertEquals(question,b.question);assertEquals(1,b.attempts);
        assertTrue(b.combinedAnswer.endsWith("Анна — инженер"));assertTrue(b.canContinue());
        Pending c=b.append("Виктор — врач");assertFalse(c.canContinue());
        try{c.append("лишнее");fail();}catch(IllegalArgumentException expected){}
    }
    @Test public void blankOrExcessiveContinuationDenied(){
        try{Pending.initial("q"," ");fail();}catch(IllegalArgumentException expected){}
        Pending a=Pending.initial("q","a".repeat(MAX_COMBINED_CHARS-1));
        try{a.append("xx");fail();}catch(IllegalArgumentException expected){}
        assertFalse(finish("", "length",100L,20L,true,false,p).mayContinue());
    }
}
