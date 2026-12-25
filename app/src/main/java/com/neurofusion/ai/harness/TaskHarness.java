package com.neurofusion.ai.harness;

import java.io.*;
import java.nio.channels.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Single private task file, one active step. Never dispatch model-generated code.
 * The UI/controller (not the model) owns approve(), cancel() and adapter registration.
 */
public final class TaskHarness {
    public enum Status { PENDING, IN_PROGRESS, BLOCKED, COMPLETED, FAILED, CANCELLED }
    public enum Reason { NONE, WAIT_APPROVAL, UNAVAILABLE, INTERRUPTED_UNCERTAIN, RETRYABLE, TIME_LIMIT, FAILED, CANCELLED }
    // Only trusted adapter may attest that a retry would be safe; arbitrary tool content is not returned here.
    public enum Outcome { VERIFIED_OK, PROVEN_NO_EFFECT_RETRY, VERIFIED_FAILURE, UNKNOWN }
    public interface Adapter {
        /** Pure capability check, no network or private reads. */
        boolean available(AgentPlan.Tool tool);
        /** Must honor cancellation/timeout, use only its fixed API and verify the actual postcondition. */
        Outcome execute(AgentPlan.Action action,String idempotencyKey,AtomicBoolean cancel) throws Exception;
    }
    public interface Clock { long wallMs(); long monotonicMs(); }
    private static final long APPROVAL_TTL_MS=10*60_000L;
    private static final long TOTAL_BUDGET_MS=120_000L;
    private static final int MAX_ATTEMPTS=2;
    private final long stepTimeoutMs;
    private final File file,lockFile;
    private final Adapter adapter;
    private final Clock clock;
    private final AtomicBoolean cancellation=new AtomicBoolean(false);
    public TaskHarness(File privateDir,Adapter adapter){
        this(privateDir,adapter,new Clock(){
            public long wallMs(){return System.currentTimeMillis();}
            public long monotonicMs(){return System.nanoTime()/1_000_000L;}
        },30_000L);
    }
    // Package-private testing seam. Production thresholds not configurable by model.
    TaskHarness(File dir,Adapter adapter,Clock clock,long timeout){
        if(!dir.isDirectory()||timeout<=0||timeout>30_000L)throw new IllegalArgumentException("Invalid private directory/timeout");
        this.file=new File(dir,"agent-task.nfh");this.lockFile=new File(dir,"agent-task.lock");
        this.adapter=Objects.requireNonNull(adapter);this.clock=Objects.requireNonNull(clock);this.stepTimeoutMs=timeout;
    }
    public static Adapter disabledAdapters(){
        return new Adapter(){public boolean available(AgentPlan.Tool t){return false;}
            public Outcome execute(AgentPlan.Action a,String key,AtomicBoolean c){throw new IllegalStateException("External tools disabled");}};
    }
    /** Snapshot/preview provided only to local trusted UI, not model or generic log. */
    public static final class Snapshot {
        public final String taskId;
        public final long revision,remainingMs;
        public final Status status;
        public final Reason reason;
        public final int completed,total,attempts;
        public final AgentPlan.Action next;
        public final String approvalDigest;
        private Snapshot(State s){
            taskId=s.id;revision=s.rev;remainingMs=s.remaining;status=s.status;reason=s.reason;completed=s.index;total=s.plan.steps.size();attempts=s.attempts;
            next=s.terminal()||s.index>=total?null:s.plan.steps.get(s.index);
            approvalDigest=next!=null&&next.tool.external?next.digest(s.id,s.index):null;
        }
    }
    private static final class State {
        String id,proposal,approved="";
        AgentPlan plan;
        long rev=1,remaining=TOTAL_BUDGET_MS,approvalAt;
        int index=0,attempts=0;
        Status status=Status.PENDING;
        Reason reason=Reason.NONE;
        boolean terminal(){return status==Status.COMPLETED||status==Status.FAILED||status==Status.CANCELLED;}
    }
    private interface Locked<T>{T run()throws IOException;}
    private <T> T locked(Locked<T> op)throws IOException {
        try(RandomAccessFile lock=new RandomAccessFile(lockFile,"rw");FileLock held=lock.getChannel().tryLock()){
            if(held==null)throw new IOException("Task busy");
            return op.run();
        }catch(OverlappingFileLockException e){throw new IOException("Task busy");}
    }
    public Snapshot create(String userApprovedPlanProposal)throws IOException {
        AgentPlan parsed=AgentPlan.parse(userApprovedPlanProposal);
        return locked(()->{
            if(file.exists())throw new IOException("Task already exists; preserve its journal");
            State s=new State();s.id=UUID.randomUUID().toString();s.proposal=userApprovedPlanProposal;s.plan=parsed;save(s);return new Snapshot(s);
        });
    }
    public Snapshot view()throws IOException{return locked(()->new Snapshot(recover(read())));}
    private static void version(State s,long expected)throws IOException {
        if(s.rev!=expected)throw new IOException("Stale task revision");
    }
    /** Foreground UI must show exact action & args; never call this method from a model parser/tool result. */
    public Snapshot approve(long revision,String digest)throws IOException {
        return locked(()->{
            State s=recover(read());version(s,revision);
            if(s.terminal()||s.reason==Reason.INTERRUPTED_UNCERTAIN||s.index>=s.plan.steps.size())throw new IOException("Task cannot be approved");
            AgentPlan.Action a=s.plan.steps.get(s.index);
            if(!a.tool.external||!a.digest(s.id,s.index).equals(digest))throw new IOException("Consent scope mismatch");
            s.approved=digest;s.approvalAt=clock.wallMs();s.status=Status.PENDING;s.reason=Reason.NONE;bump(s);
            return new Snapshot(s);
        });
    }
    /** UI may signal while operation is running. It never grants approval. */
    public void requestCancel(){cancellation.set(true);}
    public Snapshot cancel(long revision)throws IOException {
        requestCancel();
        return locked(()->{
            State s=recover(read());version(s,revision);
            if(!s.terminal()){
                // Preserve uncertainty, never erase evidence about a possible external side effect.
                if(s.reason!=Reason.INTERRUPTED_UNCERTAIN){s.status=Status.CANCELLED;s.reason=Reason.CANCELLED;}
                s.approved="";bump(s);
            }return new Snapshot(s);
        });
    }
    public Snapshot runNext(long revision)throws IOException {
        return locked(()->{
            State s=recover(read());version(s,revision);
            if(s.terminal()||s.reason==Reason.INTERRUPTED_UNCERTAIN||s.reason==Reason.TIME_LIMIT)return new Snapshot(s);
            if(cancellation.get()){s.status=Status.CANCELLED;s.reason=Reason.CANCELLED;s.approved="";bump(s);return new Snapshot(s);}
            if(s.index>=s.plan.steps.size()||s.remaining<=0){s.status=Status.FAILED;s.reason=Reason.TIME_LIMIT;bump(s);return new Snapshot(s);}
            AgentPlan.Action a=s.plan.steps.get(s.index);
            if(a.tool.external){
                // No authorization from adapter results; approval strictly bound to current action.
                long now=clock.wallMs();
                if(!a.digest(s.id,s.index).equals(s.approved)||now<s.approvalAt||now-s.approvalAt>APPROVAL_TTL_MS){
                    s.approved="";s.status=Status.BLOCKED;s.reason=Reason.WAIT_APPROVAL;bump(s);return new Snapshot(s);
                }
                if(!adapter.available(a.tool)){
                    s.approved="";s.status=Status.BLOCKED;s.reason=Reason.UNAVAILABLE;bump(s);return new Snapshot(s);
                }
            }
            if(s.attempts>=MAX_ATTEMPTS){s.status=Status.FAILED;s.reason=Reason.FAILED;bump(s);return new Snapshot(s);}
            // Consume approval, persist in-progress BEFORE any possible external action.
            s.approved="";s.approvalAt=0;s.attempts++;s.status=Status.IN_PROGRESS;s.reason=Reason.NONE;bump(s);
            long start=clock.monotonicMs();
            long limit=Math.min(stepTimeoutMs,s.remaining);
            Outcome result=a.tool==AgentPlan.Tool.LOCAL_CHECKPOINT?Outcome.VERIFIED_OK:boundedExecute(a,a.digest(s.id,s.index),limit);
            long elapsed=clock.monotonicMs()-start;
            if(elapsed<0||elapsed>limit)elapsed=limit;
            s.remaining-=Math.max(1,elapsed);
            if(result==Outcome.VERIFIED_OK){
                s.index++;s.attempts=0;s.reason=Reason.NONE;
                s.status=s.index==s.plan.steps.size()?Status.COMPLETED:Status.PENDING;
                if(cancellation.get()&&s.status!=Status.COMPLETED){s.status=Status.CANCELLED;s.reason=Reason.CANCELLED;}
            }else if(result==Outcome.PROVEN_NO_EFFECT_RETRY&&!cancellation.get()&&s.attempts<MAX_ATTEMPTS&&s.remaining>0){
                s.status=Status.BLOCKED;s.reason=Reason.RETRYABLE; // external retry needs a new exact approval
            }else if(result==Outcome.UNKNOWN){
                s.status=Status.BLOCKED;s.reason=Reason.INTERRUPTED_UNCERTAIN;
            }else{
                s.status=cancellation.get()?Status.CANCELLED:Status.FAILED;
                s.reason=cancellation.get()?Reason.CANCELLED:Reason.FAILED;
            }
            bump(s);return new Snapshot(s);
        });
    }
    private Outcome boundedExecute(AgentPlan.Action a,String key,long limit){
        ExecutorService pool=Executors.newSingleThreadExecutor(r->{Thread t=new Thread(r,"agent-step");t.setDaemon(true);return t;});
        Future<Outcome> future=pool.submit(()->adapter.execute(a,key,cancellation));
        long started=System.nanoTime();
        try {
            while(true){
                long spent=TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-started);
                if(cancellation.get()||spent>=limit){future.cancel(true);return Outcome.UNKNOWN;}
                try {Outcome x=future.get(Math.min(100L,limit-spent),TimeUnit.MILLISECONDS);return x==null?Outcome.UNKNOWN:x;}
                catch(TimeoutException e){/* check cancellation/deadline */}
            }
        }catch(InterruptedException e){Thread.currentThread().interrupt();future.cancel(true);return Outcome.UNKNOWN;}
        catch(ExecutionException|CancellationException e){return Outcome.UNKNOWN;} // never leak exception or private data
        finally {pool.shutdownNow();}
    }
    private State recover(State s)throws IOException {
        if(s.status==Status.IN_PROGRESS) {
            // Crash after pre-effect marker: no blind replay of external effects, regardless of timeout.
            s.remaining=Math.max(0,s.remaining-stepTimeoutMs);
            s.approved="";s.approvalAt=0;
            if(s.plan.steps.get(s.index).tool.external){s.status=Status.BLOCKED;s.reason=Reason.INTERRUPTED_UNCERTAIN;}
            else if(s.attempts<MAX_ATTEMPTS&&s.remaining>0){s.status=Status.BLOCKED;s.reason=Reason.RETRYABLE;}
            else {s.status=Status.FAILED;s.reason=Reason.FAILED;}
            bump(s);
        }
        return s;
    }
    private void bump(State s)throws IOException{s.rev++;save(s);}
    private State read()throws IOException {
        if(!file.isFile()||file.length()>AgentPlan.MAX_JSON_BYTES+1024)throw new IOException("Invalid checkpoint");
        try(DataInputStream d=new DataInputStream(new BufferedInputStream(new FileInputStream(file)))){
            if(d.readInt()!=0x4e464831)throw new IOException("Unexpected checkpoint");
            State s=new State();s.id=d.readUTF();s.proposal=d.readUTF();s.plan=AgentPlan.parse(s.proposal);
            s.rev=d.readLong();s.remaining=d.readLong();s.index=d.readInt();s.attempts=d.readInt();
            s.status=Status.valueOf(d.readUTF());s.reason=Reason.valueOf(d.readUTF());s.approved=d.readUTF();s.approvalAt=d.readLong();
            if(d.read()!=-1||s.rev<1||s.remaining<0||s.remaining>TOTAL_BUDGET_MS||s.index<0||s.index>s.plan.steps.size()||
               s.attempts<0||s.attempts>MAX_ATTEMPTS||s.id.length()!=36||
               (!s.terminal()&&s.index>=s.plan.steps.size())||(!s.approved.isEmpty()&&!s.approved.matches("[a-f0-9]{64}")))throw new IOException("Invalid checkpoint");
            return s;
        }catch(IllegalArgumentException|EOFException e){throw new IOException("Invalid checkpoint");}
    }
    private void save(State s)throws IOException {
        File tmp=File.createTempFile("agent-task-", ".partial",file.getParentFile());
        try {
            try(FileOutputStream out=new FileOutputStream(tmp);DataOutputStream d=new DataOutputStream(out)){
                d.writeInt(0x4e464831);d.writeUTF(s.id);d.writeUTF(s.proposal);d.writeLong(s.rev);d.writeLong(s.remaining);d.writeInt(s.index);d.writeInt(s.attempts);
                d.writeUTF(s.status.name());d.writeUTF(s.reason.name());d.writeUTF(s.approved);d.writeLong(s.approvalAt);d.flush();out.getFD().sync();
            }
            // No non-atomic fallback: checkpoint failure must prevent side effects.
            Files.move(tmp.toPath(),file.toPath(),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
        }finally{tmp.delete();}
    }
}
