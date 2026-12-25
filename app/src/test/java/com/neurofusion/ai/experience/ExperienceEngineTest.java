package com.neurofusion.ai.experience;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.json.JSONObject;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;
import static com.neurofusion.ai.experience.ExperienceEngine.*;

public final class ExperienceEngineTest {
    private static final long DAY=86_400_000L;
    @Rule public TemporaryFolder tmp=new TemporaryFolder();
    private static final class TestClock implements Clock {long ms=1_800_000_000_000L;public long nowMs(){return ms;}}
    private final TestClock clock=new TestClock();
    private Path file() {return tmp.getRoot().toPath().resolve("experience.json");}
    private ExperienceEngine open(){return new ExperienceEngine(file(),clock);}
    private ExperienceEngine enabled()throws Exception {ExperienceEngine e=open();e.setEnabled(true);return e;}
    private Entry fact(ExperienceEngine e,String topic,String assertion)throws Exception {
        Entry entry=e.propose(topic,assertion);
        return e.verify(entry.id,Provenance.INDEPENDENT_TEST,"Синтетический тест");
    }
    private static final Guard ALLOW=new Guard(true,true,true,true,true,"example/model:free");

    @Test public void defaultOffNoAutomaticFileOrRetrieval()throws Exception{
        ExperienceEngine e=open();
        assertTrue(e.healthy());assertFalse(e.enabled());assertFalse(Files.exists(file()));
        assertTrue(e.retrieve("тест").isEmpty());
        try{e.propose("test","Example");fail();}catch(IOException expected){}
        try{e.exportLocal();fail();}catch(IOException expected){}
        assertFalse(Files.exists(file()));
    }
    @Test public void thumbsUpIsNotVerifiedAndCorrectionRequiresReverify()throws Exception{
        ExperienceEngine e=enabled();
        Entry a=e.propose("Режим PAL","Модель отвечает быстро");
        assertEquals(State.UNCERTAIN,a.state);assertTrue(e.retrieve("PAL модель").isEmpty());
        assertEquals(State.FAVORABLE,e.thumbsUp(a.id).state);assertTrue(e.retrieve("PAL").isEmpty());
        e.verify(a.id,Provenance.USER_CONFIRMED,"Явное подтверждение");
        assertEquals(1,e.retrieve("PAL").size());
        clock.ms+=100;
        Entry b=e.correct(a.id,"Модель отвечает медленно");
        assertEquals(State.CORRECTED_PENDING,b.state);assertTrue(e.retrieve("PAL").isEmpty());
        assertFalse(e.exportLocal().contains("быстро"));
        Entry updated=e.verify(b.id,Provenance.INDEPENDENT_TEST,"Контрольный тест");
        assertEquals("Модель отвечает медленно",e.retrieve("PAL").get(0).statement);
        assertEquals(Provenance.INDEPENDENT_TEST,updated.provenance);assertEquals(clock.ms,updated.verifiedAtMs);
    }
    @Test public void sameTopicConflictSupersedesVerifiedAssertion()throws Exception{
        ExperienceEngine e=enabled();Entry first=fact(e,"Параметр модели","Тест показал 10 токенов");
        Entry second=e.propose("  ПАРАМЕТР   МОДЕЛИ ","Тест показал 20 токенов");
        e.verify(second.id,Provenance.USER_CONFIRMED,"Контроль");
        List<Entry> hits=e.retrieve("параметр модели");
        assertEquals(1,hits.size());assertEquals(second.id,hits.get(0).id);
        assertFalse(e.exportLocal().contains("10 токенов"));
        assertTrue(e.inventory().stream().anyMatch(x->x.id.equals(first.id)&&x.state==State.REJECTED));
    }
    @Test public void rejectErasesTextAndCannotVerifyWithoutCorrection()throws Exception{
        ExperienceEngine e=enabled();Entry a=fact(e,"Синтетический пример","Отвергаемое утверждение");
        Entry rejected=e.reject(a.id);assertEquals(State.REJECTED,rejected.state);
        assertEquals("",rejected.statement);assertTrue(e.retrieve("пример").isEmpty());
        assertFalse(e.exportLocal().contains("Отвергаемое"));
        try{e.verify(a.id,Provenance.USER_CONFIRMED,"test");fail();}catch(IllegalArgumentException expected){}
    }
    @Test public void relevanceOnlyVerifiedAndBoundedContext()throws Exception{
        ExperienceEngine e=enabled();
        Entry coding=fact(e,"Код Python","Функция возвращает максимальное значение");
        fact(e,"География","Горы имеют разные высоты");
        Entry plausible=e.propose("Python","Непроверенный ответ");e.thumbsUp(plausible.id);
        List<Entry> hits=e.retrieve("Как работает код Python?");
        assertEquals(1,hits.size());assertEquals(coding.id,hits.get(0).id);
        assertTrue(e.retrieve("не связан запрос астрономия").isEmpty());
        for(int i=0;i<5;i++)fact(e,"Математика "+i,"Алгебра пример "+i);
        assertTrue(e.retrieve("алгебра математика").size()<=3);
        String longStatement="Математика "+String.join("",java.util.Collections.nCopies(550,"т"));
        fact(e,"Алгебра длинный факт 1",longStatement);
        fact(e,"Алгебра длинный факт 2",longStatement);
        int total=0;for(Entry x:e.retrieve("алгебра длинный факт"))total+=x.topic.length()+x.statement.length()+x.sourceRef.length()+64;
        assertTrue(total<=1200);
    }
    @Test public void forgettingAndRecencyDecay()throws Exception{
        ExperienceEngine e=enabled();Entry older=fact(e,"Алгебра один","Тест алгебра");
        clock.ms+=200*DAY;Entry recent=fact(e,"Алгебра два","Тест алгебра");
        assertEquals(recent.id,e.retrieve("алгебра").get(0).id);
        Entry pending=e.propose("Память","Непроверено");
        clock.ms+=31*DAY;
        assertFalse(e.inventory().stream().anyMatch(x->x.id.equals(pending.id)));
        assertEquals(1,e.forgetExpired());
        clock.ms+=135*DAY;
        assertFalse(e.retrieve("алгебра").stream().anyMatch(x->x.id.equals(older.id)));
        assertTrue(e.retrieve("алгебра").stream().anyMatch(x->x.id.equals(recent.id)));
    }
    @Test public void atomicPersistenceOptInAndExport()throws Exception{
        ExperienceEngine e=enabled();Entry a=fact(e,"Графика","GPU тест завершён");
        String before=e.exportLocal();
        assertTrue(Files.exists(file()));assertFalse(Files.exists(file().resolveSibling("experience.json.tmp")));
        ExperienceEngine restored=open();assertTrue(restored.healthy());assertTrue(restored.enabled());
        assertEquals(a.id,restored.retrieve("графика").get(0).id);assertEquals(before,restored.exportLocal());
        restored.setEnabled(false);assertFalse(restored.enabled());assertTrue(restored.retrieve("GPU").isEmpty());
        assertFalse(open().enabled());
        ExperienceEngine again=open();again.setEnabled(true);assertEquals(1,again.retrieve("графика").size());
    }
    @Test public void deleteAndResetEverythingPersisted()throws Exception{
        ExperienceEngine e=enabled();Entry a=fact(e,"Удаляемое","Удаляем текст");
        e.recordOutcome(Category.CODE,Route.LOCAL,Outcome.VERIFIED_SUCCESS,VerificationOrigin.INDEPENDENT_TEST,50);
        e.delete(a.id);assertTrue(open().retrieve("Удаляемое").isEmpty());
        e.deleteAll();assertFalse(e.enabled());assertFalse(Files.exists(file()));
        ExperienceEngine restarted=open();assertFalse(restarted.enabled());assertEquals(0,restarted.stats(Category.CODE,Route.LOCAL).samples);
    }
    @Test public void capacityDenialPreservesHealthyStoreAndAllowsDeletion()throws Exception{
        final int limit=256*1024;
        org.json.JSONArray entries=new org.json.JSONArray();
        JSONObject fixture=new JSONObject().put("schema",1).put("enabled",true).put("last_ms",clock.ms)
                .put("entries",entries).put("stats",new JSONObject());
        String first=null;
        while(entries.length()<127){
            int i=entries.length();String id=java.util.UUID.randomUUID().toString();
            String topic="主题"+i+"例".repeat(55), statement="测".repeat(600),source="源".repeat(160);
            JSONObject item=new JSONObject().put("id",id).put("topic",topic).put("statement",statement)
                    .put("state","VERIFIED").put("provenance","INDEPENDENT_TEST").put("source_ref",source)
                    .put("created_ms",clock.ms).put("updated_ms",clock.ms).put("verified_ms",clock.ms);
            entries.put(item);if(first==null)first=id;
            if(fixture.toString().getBytes(StandardCharsets.UTF_8).length>limit){
                entries.remove(entries.length()-1);break;
            }
        }
        // Fill remaining space with a small pending synthetic fact, if needed.
        if(fixture.toString().getBytes(StandardCharsets.UTF_8).length<limit-900){
            JSONObject pad=new JSONObject().put("id",java.util.UUID.randomUUID().toString())
                .put("topic","填充示例").put("statement","字").put("state","UNCERTAIN").put("provenance","NONE")
                .put("source_ref","").put("created_ms",clock.ms).put("updated_ms",clock.ms).put("verified_ms",0);
            entries.put(pad);
            int remaining=limit-fixture.toString().getBytes(StandardCharsets.UTF_8).length;
            int n=Math.min(600,Math.max(1,(remaining-200)/3));
            pad.put("statement","字".repeat(n));
        }
        byte[] bytes=fixture.toString().getBytes(StandardCharsets.UTF_8);
        assertTrue(bytes.length<=limit && bytes.length>limit-1800);
        Files.write(file(),bytes);
        ExperienceEngine e=open();assertTrue(e.healthy());assertTrue(e.enabled());
        try{e.propose("内存测试","测".repeat(600));fail();}catch(IOException expected){}
        assertTrue(e.healthy());assertTrue(e.enabled());assertArrayEquals(bytes,Files.readAllBytes(file()));
        e.delete(first);assertTrue(e.healthy());
    }
    @Test public void corruptSchemaAndTrailingDataFailClosedAndExplicitReset()throws Exception{
        ExperienceEngine e=enabled();fact(e,"Синтетика","Тест проверен");
        String good=e.exportLocal();
        Files.write(file(),(good+"broken").getBytes(StandardCharsets.UTF_8));
        ExperienceEngine restored=open();assertFalse(restored.healthy());assertTrue(restored.retrieve("синтетика").isEmpty());
        try{restored.setEnabled(true);fail();}catch(IOException expected){}
        assertTrue(new String(Files.readAllBytes(file()),StandardCharsets.UTF_8).endsWith("broken"));
        restored.deleteAll();assertTrue(restored.healthy());assertFalse(restored.enabled());
        Files.write(file(),good.replace("\"schema\":1","\"schema\":2").getBytes(StandardCharsets.UTF_8));
        assertFalse(open().healthy());
    }
    @Test public void restoredUnconfirmedOrManipulatedMetadataNeverInjected()throws Exception{
        ExperienceEngine e=enabled();e.propose("Тема","Непроверенный материал");
        JSONObject j=new JSONObject(e.exportLocal());
        JSONObject entry=j.getJSONArray("entries").getJSONObject(0);
        entry.put("state","VERIFIED"); // no provenance / verification timestamp
        Files.write(file(),j.toString().getBytes(StandardCharsets.UTF_8));
        ExperienceEngine restored=open();assertFalse(restored.healthy());assertTrue(restored.retrieve("тема").isEmpty());
    }
    @Test public void privatePatternsAndMissingSourceDenied()throws Exception{
        ExperienceEngine e=enabled();
        for(String dangerous:new String[]{"api_key=synthetic-secret","sk-or-v1-test-only-not-a-real-key-0000",
                "test@example.invalid","пароль: условный","https://example.invalid/?token=synthetic-secret"}){
            try{e.propose("Тест",dangerous);fail(dangerous);}catch(IllegalArgumentException expected){}
        }
        Entry entry=e.propose("Тема","Обычный синтетический факт");
        try{e.verify(entry.id,Provenance.NONE,"нет");fail();}catch(IllegalArgumentException expected){}
        assertTrue(e.retrieve("Тема").isEmpty());
    }
    @Test public void clockRollbackDisablesRetrieval()throws Exception{
        ExperienceEngine e=enabled();fact(e,"Время","Синтетика");
        clock.ms--;
        assertFalse(e.enabled());assertTrue(e.retrieve("Время").isEmpty());
        assertFalse(open().healthy());
        e.deleteAll();assertTrue(e.healthy());assertFalse(e.enabled());
    }
    @Test public void verifiedAggregateOnlyAndCategoryIsolation()throws Exception{
        ExperienceEngine e=enabled();
        for(Outcome o:new Outcome[]{Outcome.FAVORABLE,Outcome.UNCERTAIN,Outcome.REJECTED})
            assertFalse(e.recordOutcome(Category.LOGIC_MATH,Route.CLOUD,o,null,10));
        assertEquals(0,e.stats(Category.LOGIC_MATH,Route.CLOUD).samples);
        try{e.recordOutcome(Category.LOGIC_MATH,Route.CLOUD,Outcome.VERIFIED_SUCCESS,null,10);fail();}
        catch(IllegalArgumentException expected){}
        assertTrue(e.recordOutcome(Category.LOGIC_MATH,Route.CLOUD,Outcome.VERIFIED_SUCCESS,VerificationOrigin.USER_VERIFIED,20));
        assertEquals(1,e.stats(Category.LOGIC_MATH,Route.CLOUD).samples);
        assertEquals(0,e.stats(Category.CODE,Route.CLOUD).samples);
        assertEquals(Advice.DEFAULT_LOCAL_FIRST,e.advice(Category.LOGIC_MATH,ALLOW));
        assertEquals(1,open().stats(Category.LOGIC_MATH,Route.CLOUD).samples);
        assertEquals(VerificationOrigin.USER_VERIFIED,open().stats(Category.LOGIC_MATH,Route.CLOUD).lastOrigin);
    }
    private void cloudBetter(ExperienceEngine e)throws Exception{
        for(int i=0;i<5;i++){
            e.recordOutcome(Category.CODE,Route.LOCAL,Outcome.VERIFIED_FAILURE,VerificationOrigin.INDEPENDENT_TEST,400);
            e.recordOutcome(Category.CODE,Route.CLOUD,Outcome.VERIFIED_SUCCESS,VerificationOrigin.INDEPENDENT_TEST,200);
        }
    }
    @Test public void modelChangeResetPreservesVerifiedKnowledge()throws Exception{
        ExperienceEngine e=enabled();fact(e,"Алгоритм","Синтетическое решение");
        cloudBetter(e);assertEquals(Advice.CONSIDER_CLOUD,e.advice(Category.CODE,ALLOW));
        e.resetRouting();assertEquals(0,e.stats(Category.CODE,Route.CLOUD).samples);
        assertEquals(Advice.DEFAULT_LOCAL_FIRST,e.advice(Category.CODE,ALLOW));
        assertEquals(1,e.retrieve("Алгоритм").size());assertEquals(0,open().stats(Category.CODE,Route.CLOUD).samples);
    }
    @Test public void conservativeLearningAndRollback()throws Exception{
        ExperienceEngine e=enabled();cloudBetter(e);
        assertEquals(Advice.CONSIDER_CLOUD,e.advice(Category.CODE,ALLOW));
        for(int i=0;i<3;i++)e.recordOutcome(Category.CODE,Route.CLOUD,Outcome.VERIFIED_FAILURE,VerificationOrigin.INDEPENDENT_TEST,100);
        assertEquals(5,e.stats(Category.CODE,Route.CLOUD).rollbackRemaining);
        assertEquals(Advice.DEFAULT_LOCAL_FIRST,e.advice(Category.CODE,ALLOW));
        for(int i=0;i<5;i++)e.recordOutcome(Category.CODE,Route.CLOUD,Outcome.VERIFIED_SUCCESS,VerificationOrigin.INDEPENDENT_TEST,200);
        assertEquals(0,e.stats(Category.CODE,Route.CLOUD).rollbackRemaining);
        assertEquals(Advice.CONSIDER_CLOUD,e.advice(Category.CODE,ALLOW));
        clock.ms+=91*DAY;
        assertEquals(0,e.stats(Category.CODE,Route.CLOUD).samples);
        assertEquals(Advice.DEFAULT_LOCAL_FIRST,e.advice(Category.CODE,ALLOW));
    }
    @Test public void noPaidOfflineOrConsentOverrideEvenWhenCloudBetter()throws Exception{
        ExperienceEngine e=enabled();cloudBetter(e);
        Guard[] denied={null,new Guard(false,true,true,true,true,"example/model:free"),
            new Guard(true,false,true,true,true,"example/model:free"),new Guard(true,true,false,true,true,"example/model:free"),
            new Guard(true,true,true,false,true,"example/model:free"),new Guard(true,true,true,true,false,"example/model:free"),
            new Guard(true,true,true,true,true,"example/paid"),new Guard(true,true,true,true,true,"openrouter/free")};
        for(Guard g:denied)assertEquals(Advice.CLOUD_NOT_PERMITTED,e.advice(Category.CODE,g));
        e.setEnabled(false);assertEquals(Advice.DEFAULT_LOCAL_FIRST,e.advice(Category.CODE,ALLOW));
    }
    @Test public void verifiedAdviceCanPreferLocal()throws Exception{
        ExperienceEngine e=enabled();
        for(int i=0;i<5;i++){
            e.recordOutcome(Category.GENERAL,Route.LOCAL,Outcome.VERIFIED_SUCCESS,VerificationOrigin.INDEPENDENT_TEST,100);
            e.recordOutcome(Category.GENERAL,Route.CLOUD,i%2==0?Outcome.VERIFIED_FAILURE:Outcome.VERIFIED_SUCCESS,VerificationOrigin.INDEPENDENT_TEST,200);
        }
        assertEquals(Advice.PREFER_LOCAL,e.advice(Category.GENERAL,ALLOW));
    }
}
