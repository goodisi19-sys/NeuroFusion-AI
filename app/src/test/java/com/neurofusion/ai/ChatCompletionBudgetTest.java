package com.neurofusion.ai;

import org.junit.Test;
import java.nio.charset.StandardCharsets;
import static org.junit.Assert.*;
import static com.neurofusion.ai.ChatCompletionBudget.*;

public final class ChatCompletionBudgetTest {
    @Test public void shortLogicQuestionGetsMoreThanOld512WithoutProbe(){
        String formatted="<|im_start|>system\n"+ANSWER_FIRST+"<|im_end|>\n<|im_start|>user\n"+
            "Анна, Борис и Виктор — инженер, врач и учитель. Борис старше врача, врач старше Анны. Кто кем работает?"+
            "<|im_end|>\n<|im_start|>assistant\n";
        Plan p=plan(formatted,1024,true,Kind.DIRECT_REASONING,1);
        assertTrue(p.canGenerate());assertTrue(p.maxOutput>512);assertFalse(p.canProbe());
        assertEquals(formatted.getBytes(StandardCharsets.UTF_8).length,p.promptUpperBound);
        assertTrue(p.promptUpperBound+p.maxOutput+p.reserve<=1024);
    }
    @Test public void exactLongRussianQuestionWouldRegressWithoutNativeProbe(){
        String q="У Анны, Бориса и Виктора разные профессии: врач, инженер и учитель. Анна не врач, Борис не инженер, Виктор не учитель. Врач старше Анны, а Борис старше врача. Кто кем работает и какой порядок возраста? Обоснуй ответ и проверь, все ли условия соблюдены.";
        String rendered="<|im_start|>system\n"+ANSWER_FIRST+"<|im_end|>\n<|im_start|>user\n"+
                q+"<|im_end|>\n<|im_start|>assistant\n";
        // Illustrative rendered template, actual app counts native template output.
        Plan conservative=plan(rendered,1024,true,Kind.DIRECT_REASONING,1);
        assertTrue(conservative.maxOutput<512);assertTrue(conservative.canProbe());
        assertTrue(conservative.promptUpperBound+conservative.reserve+1<=1024);
        // Synthetic native profile, NOT a measured physical/model token count.
        Plan measured=refineFromProbe(conservative,true,"length",128L,1L);
        assertEquals(Integer.valueOf(128),measured.measuredPromptTokens);
        assertEquals(864,measured.maxOutput);assertTrue(measured.maxOutput>512);
        assertTrue(measured.budgetPromptTokens+measured.maxOutput+measured.reserve<=1024);
        assertFalse(measured.canProbe());
    }
    @Test public void probeOnlyKnownSafeAndNeededAndOneValidNativeProfile(){
        Plan enough=plan("a".repeat(300),1024,true,Kind.DIRECT_REASONING,0);
        Plan tight=plan("a".repeat(700),1024,true,Kind.DIRECT_REASONING,0);
        Plan unsafe=plan("a".repeat(993),1024,true,Kind.DIRECT_REASONING,0);
        Plan unknown=plan("a".repeat(250),1024,false,Kind.DIRECT_REASONING,0);
        assertFalse(enough.canProbe());assertTrue(tight.canProbe());assertFalse(unsafe.canProbe());assertFalse(unknown.canProbe());
        assertSame(unsafe,refineFromProbe(unsafe,true,"length",100L,1L));
        assertSame(unknown,refineFromProbe(unknown,true,"length",100L,1L));
        assertSame(enough,refineFromProbe(enough,true,"length",100L,1L));
        assertSame(tight,refineFromProbe(tight,false,"length",100L,1L));
        assertSame(tight,refineFromProbe(tight,true,null,100L,1L));
        assertTrue(refineFromProbe(tight,true,"user",100L,1L).probeConflict);
        assertSame(tight,refineFromProbe(tight,true,"length",0L,1L));
        assertTrue(refineFromProbe(tight,true,"length",900L,1L).probeConflict);
        assertFalse(refineFromProbe(tight,true,"length",900L,1L).canGenerate());
        assertTrue(refineFromProbe(tight,true,"length",100L,2L).probeConflict);
        assertTrue(refineFromProbe(tight,true,"context_length",100L,1L).probeConflict);
        assertSame(tight,refineFromProbe(tight,true,"length",null,1L));
        Plan veryTight=plan("a".repeat(980),1024,true,Kind.DIRECT_REASONING,0);
        assertFalse(veryTight.canGenerate());assertTrue(veryTight.canProbe());
        assertTrue(refineFromProbe(veryTight,true,"eos",200L,0L).canGenerate());
    }
    @Test public void nativePromptCountMustMatchAfterReset(){
        Plan original=plan("a".repeat(700),1024,true,Kind.DIRECT_REASONING,0);
        Plan refined=refineFromProbe(original,true,"length",125L,1L);
        Completion good=finish("Итог","eos",125L,200L,true,false,refined);
        assertTrue(good.finalAnswer());
        Completion mismatched=finish("Итог","eos",126L,200L,true,false,refined);
        assertEquals(Outcome.PROBE_MISMATCH,mismatched.outcome);assertEquals("eos",mismatched.sdkStopReason);
        assertFalse(mismatched.finalAnswer());assertFalse(mismatched.mayContinue());
        assertEquals(Outcome.PROBE_MISMATCH,finish("Итог","eos",null,200L,true,false,refined).outcome);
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
