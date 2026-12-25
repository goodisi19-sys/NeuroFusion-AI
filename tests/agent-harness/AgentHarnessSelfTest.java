package com.neurofusion.ai.harness;

import java.io.*;
import java.nio.file.*;
import java.util.concurrent.atomic.*;
import static com.neurofusion.ai.harness.TaskHarness.*;

/** Plain JVM tests: real atomic files, child process death, mock tools only. */
public final class AgentHarnessSelfTest {
    private static int passed=0;
    private static void check(boolean b){if(!b)throw new AssertionError();}
    private interface Checked {void run()throws Exception;}
    private static void rejects(Checked fn)throws Exception{
        try{fn.run();throw new AssertionError("Expected failure");}catch(IllegalArgumentException|IOException expected){}
    }
    private static String local(){return "{\"tool\":\"LOCAL_CHECKPOINT\",\"args\":{\"label\":\"checked\"}}";}
    private static String send(String body){return "{\"tool\":\"MAIL_SEND\",\"args\":{\"recipient\":\"owner@example.com\",\"subject\":\"Review\",\"body\":\""+body+"\"}}";}
    private static String plan(String... steps){return "{\"steps\":["+String.join(",",steps)+"]}";}
    private static File fresh()throws IOException{return Files.createTempDirectory("nf-harness-test").toFile();}
    private static void test(String name,Checked f)throws Exception{f.run();passed++;System.out.println("PASS "+name);}
    private static class Mock implements Adapter{
        int calls=0;boolean enabled=true;Outcome result=Outcome.VERIFIED_OK;
        public boolean available(AgentPlan.Tool t){return enabled;}
        public Outcome execute(AgentPlan.Action a,String key,AtomicBoolean c){
            calls++;check(key.matches("[a-f0-9]{64}"));return result;
        }
    }
    private static class FakeClock implements Clock{
        long wall=1_000_000L;
        public long wallMs(){return wall;}
        public long monotonicMs(){return 1000L;}
    }
    public static void main(String[] args)throws Exception{
        if(args.length==2&&args[0].equals("crash")){
            File dir=new File(args[1]);
            TaskHarness h=new TaskHarness(dir,new Adapter(){
                public boolean available(AgentPlan.Tool t){return true;}
                public Outcome execute(AgentPlan.Action a,String key,AtomicBoolean c){
                    // Simulate process death at uncertain external effect; no actual network.
                    Runtime.getRuntime().halt(17);return Outcome.UNKNOWN;
                }
            });
            Snapshot v=h.view();h.runNext(v.revision);throw new AssertionError("Didn't crash");
        }
        test("strict schema, duplicates, unknown commands, malformed bounds",()->{
            check(AgentPlan.parse(plan(local(),send("hello"))).steps.size()==2);
            rejects(()->AgentPlan.parse(plan("{\"tool\":\"SHELL\",\"args\":{\"command\":\"echo hi\"}}")));
            rejects(()->AgentPlan.parse(plan("{\"tool\":\"LOCAL_CHECKPOINT\",\"tool\":\"MAIL_SEND\",\"args\":{\"label\":\"hi\"}}")));
            rejects(()->AgentPlan.parse(plan("{\"tool\":\"LOCAL_CHECKPOINT\",\"args\":{\"label\":\"hi\",\"label\":\"other\"}}")));
            rejects(()->AgentPlan.parse(plan("{\"tool\":\"LOCAL_CHECKPOINT\",\"args\":{\"label\":{\"evil\":\"hi\"}}}")));
            rejects(()->AgentPlan.parse(plan(local())+"garbage"));
            rejects(()->AgentPlan.parse(plan("{\"tool\":\"GITHUB_READ_ISSUE\",\"args\":{\"repository\":\"../secrets\",\"number\":\"1\"}}")));
            rejects(()->AgentPlan.parse(plan("{\"tool\":\"AI_DELEGATE_FREE\",\"args\":{\"provider\":\"openrouter\",\"model\":\"provider/paid\",\"prompt\":\"hi\"}}")));
            rejects(()->AgentPlan.parse(plan("{\"tool\":\"MAIL_SEND\",\"args\":{\"recipient\":\"a@example.com\\nBcc: b@example.com\",\"subject\":\"hi\",\"body\":\"ok\"}}")));
            rejects(()->AgentPlan.parse(plan("{\"tool\":\"LOCAL_CHECKPOINT\",\"args\":{\"label\":\""+ "x".repeat(300)+"\"}}")));
            rejects(()->AgentPlan.parse(plan(local(),local(),local(),local(),local(),local(),local(),local(),local())));
        });
        test("local steps complete without adapters or network",()->{
            File dir=fresh();TaskHarness h=new TaskHarness(dir,disabledAdapters());
            Snapshot s=h.create(plan(local(),local()));
            s=h.runNext(s.revision);check(s.completed==1&&s.status==Status.PENDING);
            // New controller after process restart preserves completed step.
            h=new TaskHarness(dir,disabledAdapters());s=h.view();check(s.completed==1);
            s=h.runNext(s.revision);check(s.status==Status.COMPLETED&&s.completed==2);
            long rev=s.revision;check(h.runNext(rev).revision==rev);
        });
        test("scoped single use approval and stale revisions",()->{
            Mock mock=new Mock();TaskHarness h=new TaskHarness(fresh(),mock);
            Snapshot s=h.create(plan(send("first"),send("second")));
            long old=s.revision;s=h.runNext(s.revision);check(s.reason==Reason.WAIT_APPROVAL&&mock.calls==0);
            rejects(()->h.runNext(old));long rev=s.revision;rejects(()->h.approve(rev,"bad-digest"));
            String first=s.approvalDigest;s=h.approve(s.revision,first);s=h.runNext(s.revision);
            check(s.completed==1&&mock.calls==1);s=h.runNext(s.revision);check(s.reason==Reason.WAIT_APPROVAL&&mock.calls==1);
            long next=s.revision;rejects(()->h.approve(next,first));s=h.approve(s.revision,s.approvalDigest);s=h.runNext(s.revision);
            check(s.status==Status.COMPLETED&&mock.calls==2);
        });
        test("expired approval and disabled adapter",()->{
            Mock m=new Mock();FakeClock c=new FakeClock();TaskHarness h=new TaskHarness(fresh(),m,c,1000);
            Snapshot s=h.create(plan(send("test")));s=h.approve(s.revision,s.approvalDigest);c.wall+=600001;
            s=h.runNext(s.revision);check(s.reason==Reason.WAIT_APPROVAL&&m.calls==0);
            m.enabled=false;s=h.approve(s.revision,s.approvalDigest);s=h.runNext(s.revision);check(s.reason==Reason.UNAVAILABLE&&m.calls==0);
        });
        test("retry with proven no effect needs new approval and same idempotency key",()->{
            AtomicReference<String> previous=new AtomicReference<>();AtomicInteger calls=new AtomicInteger();
            TaskHarness h=new TaskHarness(fresh(),new Adapter(){
                public boolean available(AgentPlan.Tool t){return true;}
                public Outcome execute(AgentPlan.Action a,String key,AtomicBoolean c){
                    int n=calls.incrementAndGet();if(n==1){previous.set(key);return Outcome.PROVEN_NO_EFFECT_RETRY;}
                    check(previous.get().equals(key));return Outcome.VERIFIED_OK;
                }
            });
            Snapshot s=h.create(plan(send("retry")));s=h.approve(s.revision,s.approvalDigest);s=h.runNext(s.revision);check(s.reason==Reason.RETRYABLE&&calls.get()==1);
            s=h.runNext(s.revision);check(s.reason==Reason.WAIT_APPROVAL&&calls.get()==1);
            s=h.approve(s.revision,s.approvalDigest);s=h.runNext(s.revision);check(s.status==Status.COMPLETED&&calls.get()==2);
        });
        test("uncertain failure blocks all later actions",()->{
            Mock m=new Mock();m.result=Outcome.UNKNOWN;TaskHarness h=new TaskHarness(fresh(),m);
            Snapshot s=h.create(plan(send("one"),local()));s=h.approve(s.revision,s.approvalDigest);s=h.runNext(s.revision);
            check(s.reason==Reason.INTERRUPTED_UNCERTAIN&&m.calls==1);check(h.runNext(s.revision).completed==0);
            long rev=s.revision;String digest=s.approvalDigest;rejects(()->h.approve(rev,digest));
        });
        test("cancellation prevents further work",()->{
            Mock m=new Mock();TaskHarness h=new TaskHarness(fresh(),m);Snapshot s=h.create(plan(send("cancel")));
            s=h.approve(s.revision,s.approvalDigest);h.requestCancel();s=h.runNext(s.revision);
            check(s.status==Status.CANCELLED&&m.calls==0);
        });
        test("timeout uncertain, no retry",()->{
            TaskHarness h=new TaskHarness(fresh(),new Adapter(){
                public boolean available(AgentPlan.Tool t){return true;}
                public Outcome execute(AgentPlan.Action a,String key,AtomicBoolean c)throws Exception{Thread.sleep(1000L);return Outcome.VERIFIED_OK;}
            },new FakeClock(),20);
            Snapshot s=h.create(plan(send("slow")));s=h.approve(s.revision,s.approvalDigest);s=h.runNext(s.revision);
            check(s.reason==Reason.INTERRUPTED_UNCERTAIN&&s.completed==0);
        });
        test("real child process crash prevents repeating external effect",()->{
            File dir=fresh();Mock m=new Mock();TaskHarness h=new TaskHarness(dir,m);
            Snapshot s=h.create(plan(send("crash")));h.approve(s.revision,s.approvalDigest);
            String java=new File(System.getProperty("java.home"),"bin/java").toString();
            Process p=new ProcessBuilder(java,"-cp",System.getProperty("java.class.path"),AgentHarnessSelfTest.class.getName(),"crash",dir.toString()).inheritIO().start();
            check(p.waitFor()==17);h=new TaskHarness(dir,m);s=h.view();
            check(s.reason==Reason.INTERRUPTED_UNCERTAIN&&s.completed==0&&m.calls==0);
            h.runNext(s.revision);check(m.calls==0);
        });
        test("screen and share are typed, local capture ID and external consent",()->{
            Mock m=new Mock();TaskHarness h=new TaskHarness(fresh(),m);
            Snapshot s=h.create(plan("{\"tool\":\"SCREEN_ANALYZE_SELECTED\",\"args\":{\"captureId\":\"selection_1\",\"purpose\":\"Extract visible text\"}}",
                "{\"tool\":\"ANDROID_SHARE_DRAFT\",\"args\":{\"text\":\"Please summarize\"}}"));
            s=h.runNext(s.revision);check(s.reason==Reason.WAIT_APPROVAL&&m.calls==0);
            rejects(()->AgentPlan.parse(plan("{\"tool\":\"SCREEN_ANALYZE_SELECTED\",\"args\":{\"captureId\":\"file:///private\",\"purpose\":\"read\"}}")));
        });
        System.out.println("Agent harness tests passed: "+passed);
    }
}
