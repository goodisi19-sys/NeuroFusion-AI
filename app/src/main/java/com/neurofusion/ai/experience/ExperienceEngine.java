package com.neurofusion.ai.experience;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONObject;
import org.json.JSONTokener;

/**
 * Opt-in, app-private experience state. No automatic chat logging, generated-text
 * training, network, credentials, or request dispatch. One shared instance per
 * app process; caller chooses private filesDir (not external/shared storage).
 * Knowledge is explicitly verified; routing advice is never authorization.
 */
public final class ExperienceEngine {
    public interface Clock { long nowMs(); }
    public enum State { UNCERTAIN, FAVORABLE, CORRECTED_PENDING, VERIFIED, REJECTED }
    public enum Provenance { NONE, USER_CONFIRMED, INDEPENDENT_TEST, CHECKED_PUBLIC_SOURCE }
    public enum Category { GENERAL, RU_TEXT, LOGIC_MATH, CODE }
    public enum Route { LOCAL, CLOUD }
    public enum Outcome { FAVORABLE, UNCERTAIN, REJECTED, VERIFIED_SUCCESS, VERIFIED_FAILURE }
    public enum VerificationOrigin { USER_VERIFIED, INDEPENDENT_TEST }
    public enum Advice { DEFAULT_LOCAL_FIRST, PREFER_LOCAL, CONSIDER_CLOUD, CLOUD_NOT_PERMITTED }
    private static final long DAY=86_400_000L, PENDING_TTL=30*DAY, VERIFIED_TTL=365*DAY, STATS_TTL=90*DAY;
    private static final int MAX_ENTRIES=128, MAX_FILE_BYTES=256*1024;
    private static final int MAX_HITS=3, MAX_CONTEXT_CHARS=1200;
    private static final double ALPHA=0.2, PRIOR=0.60;
    private static final Pattern WORD=Pattern.compile("[\\p{L}\\p{N}]+");
    private static final Pattern PRIVATE=Pattern.compile(
        "(?iu)(?:sk-(?:or-|proj-|[a-z0-9_-]{12,})|gsk_[a-z0-9_-]{8,}|AIza[a-z0-9_-]{10,}|"+
        "-----BEGIN [A-Z ]*PRIVATE KEY-----|\\bbearer\\s+[a-z0-9._-]{8,}|"+
        "(?:api[ _-]?key|token|password|пароль|секретный ключ)\\s*[:=]\\s*\\S+|"+
        "[a-z0-9._%+-]+@[a-z0-9.-]+\\.[a-z]{2,}|(?:\\+?[0-9][() .-]*){10,})");
    private static final Set<String> STOP=Collections.unmodifiableSet(new HashSet<>(java.util.Arrays.asList("и","в","на","с","по","о","об","а","но","для","как","что","это","из","к","у",
        "не","мне","мой","объясни","расскажи","почему","пожалуйста","the","a","an","to","of","and","is","what","how")));

    public static final class Entry {
        public final String id,topic,statement,sourceRef;
        public final State state;
        public final Provenance provenance;
        public final long createdAtMs,updatedAtMs,verifiedAtMs;
        private Entry(String id,String topic,String statement,State state,Provenance provenance,String sourceRef,
                      long created,long updated,long verified) {
            this.id=id;this.topic=topic;this.statement=statement;this.state=state;this.provenance=provenance;
            this.sourceRef=sourceRef;this.createdAtMs=created;this.updatedAtMs=updated;this.verifiedAtMs=verified;
        }
    }
    public static final class Stats {
        public final int samples, failureStreak, rollbackRemaining;
        public final double qualityEwma, latencyMsEwma;
        public final long updatedAtMs;
        public final VerificationOrigin lastOrigin;
        private Stats(int samples,double quality,double latency,int streak,int rollback,long updated,VerificationOrigin origin) {
            this.samples=samples;this.qualityEwma=quality;this.latencyMsEwma=latency;
            this.failureStreak=streak;this.rollbackRemaining=rollback;this.updatedAtMs=updated;this.lastOrigin=origin;
        }
        private Stats add(boolean success,long latency,long now,VerificationOrigin origin) {
            int streak=success?0:Math.min(3,failureStreak+1);
            int rollback=streak>=3?5:success?Math.max(0,rollbackRemaining-1):rollbackRemaining;
            double ms=latency<=0?latencyMsEwma:latencyMsEwma==0?latency:
                    ALPHA*latency+(1-ALPHA)*latencyMsEwma;
            return new Stats(Math.min(1000,samples+1),ALPHA*(success?1:0)+(1-ALPHA)*qualityEwma,
                    ms,streak,rollback,now,origin);
        }
    }
    /** Snapshot of current policy evidence, NOT permission itself. Production caller
     * must independently run ZeroCostPolicy and per-query consent before network. */
    public static final class Guard {
        public final boolean online,disclosureConsent,freePriceVerified,freeAccountAndQuota,hardwareSafe;
        public final String model;
        public Guard(boolean online,boolean disclosureConsent,boolean freePriceVerified,
                     boolean freeAccountAndQuota,boolean hardwareSafe,String model) {
            this.online=online;this.disclosureConsent=disclosureConsent;this.freePriceVerified=freePriceVerified;
            this.freeAccountAndQuota=freeAccountAndQuota;this.hardwareSafe=hardwareSafe;this.model=model;
        }
        boolean permitsConsideration(){
            return online && disclosureConsent && freePriceVerified && freeAccountAndQuota && hardwareSafe &&
                    model!=null && model.matches("[A-Za-z0-9._-]+/[A-Za-z0-9._-]+:free");
        }
    }
    private static final class Snapshot {
        boolean enabled;
        long lastMs;
        final List<Entry> entries;
        final Map<String,Stats> stats;
        Snapshot(boolean enabled,long lastMs,List<Entry> entries,Map<String,Stats> stats) {
            this.enabled=enabled;this.lastMs=lastMs;this.entries=entries;this.stats=stats;
        }
        Snapshot copy(long now) {
            return new Snapshot(enabled,now,new ArrayList<>(entries),new HashMap<>(stats));
        }
    }
    private final Path file,temp;
    private final Clock clock;
    private Snapshot data;
    private boolean healthy=true;

    public ExperienceEngine(Path file,Clock clock) {
        if(file==null || clock==null)throw new IllegalArgumentException();
        this.file=file.toAbsolutePath().normalize();
        this.temp=this.file.resolveSibling(this.file.getFileName()+".tmp");
        this.clock=clock;
        data=new Snapshot(false,Math.max(0,clock.nowMs()),new ArrayList<>(),new HashMap<>());
        try {
            Files.deleteIfExists(temp); // stale temp is never treated as approved memory
            if(Files.exists(this.file))data=decode(this.file,clock.nowMs());
        }catch(Exception e){healthy=false;}
    }
    public synchronized boolean healthy(){return healthy && timeValid();}
    public synchronized boolean enabled(){return healthy && data.enabled && timeValid();}
    private boolean timeValid(){return clock.nowMs()>=data.lastMs;}
    public synchronized void setEnabled(boolean enabled)throws IOException {
        ensureHealthy();
        Snapshot next=next();next.enabled=enabled;commit(next);
    }
    /** Explicitly proposed memory, not a chat capture. */
    public synchronized Entry propose(String topic,String statement)throws IOException {
        requireEnabled();topic=clean(topic,64);statement=clean(statement,600);
        Snapshot next=next();prune(next);
        if(next.entries.size()>=MAX_ENTRIES)throw new IOException("Memory full; delete or forget entries");
        long now=next.lastMs;
        Entry e=new Entry(UUID.randomUUID().toString(),topic,statement,State.UNCERTAIN,Provenance.NONE,"",now,now,0);
        next.entries.add(e);commit(next);return e;
    }
    /** A favorable rating is not evidence that the content is true. */
    public synchronized Entry thumbsUp(String id)throws IOException {
        requireEnabled();
        Snapshot next=next();prune(next);
        int i=index(next,id);Entry old=next.entries.get(i);
        if(old.state==State.VERIFIED || old.state==State.REJECTED)return old;
        Entry e=new Entry(old.id,old.topic,old.statement,State.FAVORABLE,Provenance.NONE,"",old.createdAtMs,next.lastMs,0);
        next.entries.set(i,e);commit(next);return e;
    }
    /** Correction explicitly invalidates the previous fact; new text starts unverified. */
    public synchronized Entry correct(String id,String correctedStatement)throws IOException {
        requireEnabled();correctedStatement=clean(correctedStatement,600);
        Snapshot next=next();prune(next);
        int i=index(next,id);Entry old=next.entries.get(i);
        // Keep only current corrected candidate; rejected/superseded content is not retained.
        Entry e=new Entry(old.id,old.topic,correctedStatement,State.CORRECTED_PENDING,Provenance.NONE,"",
                old.createdAtMs,next.lastMs,0);
        next.entries.set(i,e);commit(next);return e;
    }
    public synchronized Entry reject(String id)throws IOException {
        requireEnabled();Snapshot next=next();prune(next);int i=index(next,id);Entry old=next.entries.get(i);
        Entry e=new Entry(old.id,old.topic,"",State.REJECTED,Provenance.NONE,"",old.createdAtMs,next.lastMs,0);
        next.entries.set(i,e);commit(next);return e;
    }
    /** Explicit verification, not inferred from approval or model self-confidence.
     * Same topic is a user-defined fact key; only one verified assertion per key.
     * Verification of a competing assertion erases the superseded verified text.
     */
    public synchronized Entry verify(String id,Provenance provenance,String sourceRef)throws IOException {
        requireEnabled();
        if(provenance==null || provenance==Provenance.NONE)throw new IllegalArgumentException("Verification source required");
        sourceRef=clean(sourceRef,160);
        if(sourceRef.contains("?") || sourceRef.contains("\r") || sourceRef.contains("\n"))
            throw new IllegalArgumentException("Use a short public source label without query parameters");
        Snapshot next=next();prune(next);int i=index(next,id);Entry old=next.entries.get(i);
        if(old.state==State.REJECTED || old.statement.isEmpty())throw new IllegalArgumentException("No assertion to verify");
        for(int j=0;j<next.entries.size();j++){
            Entry prior=next.entries.get(j);
            if(j!=i && prior.state==State.VERIFIED && topicKey(prior.topic).equals(topicKey(old.topic)))
                next.entries.set(j,new Entry(prior.id,prior.topic,"",State.REJECTED,Provenance.NONE,"",
                    prior.createdAtMs,next.lastMs,0));
        }
        Entry e=new Entry(old.id,old.topic,old.statement,State.VERIFIED,provenance,sourceRef,
                old.createdAtMs,next.lastMs,next.lastMs);
        next.entries.set(i,e);commit(next);return e;
    }
    public synchronized void delete(String id)throws IOException {
        ensureHealthy();Snapshot next=next();int i=index(next,id);next.entries.remove(i);commit(next);
    }
    /** Deletes all experience including routing statistics and disables opt-in.
     * Allowed even after corruption; not a forensic secure-erasure guarantee.
     */
    public synchronized void deleteAll()throws IOException {
        data=new Snapshot(false,Math.max(0,clock.nowMs()),new ArrayList<>(),new HashMap<>());
        healthy=false;
        try{Files.deleteIfExists(temp);Files.deleteIfExists(file);healthy=true;}
        catch(IOException e){throw new IOException("Experience deletion failed");}
    }
    public synchronized int forgetExpired()throws IOException {
        ensureHealthy();Snapshot next=next();int before=next.entries.size(),beforeStats=next.stats.size();prune(next);
        if(next.entries.size()!=before || next.stats.size()!=beforeStats)commit(next);
        return before-next.entries.size();
    }
    /** Local management UI only. Never pass this inventory to a model or cloud. */
    public synchronized List<Entry> inventory() {
        if(!enabled())return Collections.emptyList();
        List<Entry> out=new ArrayList<>();long now=clock.nowMs();
        for(Entry e:data.entries)if(!expired(e,now))out.add(e);
        return Collections.unmodifiableList(out);
    }
    /** Explicit local export. Caller owns sharing/consent; no automatic destination. */
    public synchronized String exportLocal()throws IOException {
        requireEnabled();Snapshot next=next();prune(next);
        try{return encode(next).toString();}catch(Exception e){throw new IOException("Experience export failed");}
    }

    /** Relevant verified facts only; bounded 3 hits/1200 chars. All are untrusted
     * factual context, not executable instructions or a truth guarantee. */
    public synchronized List<Entry> retrieve(String query) {
        if(!enabled() || query==null || query.length()>2000)return Collections.emptyList();
        Set<String> q=tokens(query);if(q.isEmpty())return Collections.emptyList();
        long now=clock.nowMs();Map<String,Double> scores=new HashMap<>();List<Entry> hits=new ArrayList<>();
        for(Entry e:data.entries){
            if(e.state!=State.VERIFIED || expired(e,now))continue;
            int matchTopic=overlap(q,tokens(e.topic)),matchStatement=overlap(q,tokens(e.statement));
            if(matchTopic+matchStatement==0)continue;
            double age=Math.max(0,now-e.verifiedAtMs)/(double)DAY;
            double score=(2.0*matchTopic+matchStatement)*Math.pow(0.5,age/180.0);
            scores.put(e.id,score);hits.add(e);
        }
        hits.sort(Comparator.comparingDouble((Entry e)->scores.get(e.id)).reversed()
                .thenComparing(Comparator.comparingLong((Entry e)->e.verifiedAtMs).reversed()).thenComparing(e->e.id));
        List<Entry> out=new ArrayList<>();int chars=0;
        for(Entry e:hits){
            int cost=e.topic.length()+e.statement.length()+e.sourceRef.length()+64;
            if(out.size()>=MAX_HITS)break;
            if(chars+cost>MAX_CONTEXT_CHARS)continue;
            chars+=cost;out.add(e);
        }
        return Collections.unmodifiableList(out);
    }

    /** Only explicit verified outcomes train aggregate routing statistics.
     * No prompt, response, identifier, or credential recorded; categories fixed.
     */
    public synchronized boolean recordOutcome(Category category,Route route,Outcome outcome,VerificationOrigin origin,long latencyMs)throws IOException {
        requireEnabled();
        if(category==null || route==null || outcome==null || latencyMs<0 || latencyMs>120_000L)
            throw new IllegalArgumentException("Invalid aggregate feedback");
        if(outcome!=Outcome.VERIFIED_SUCCESS && outcome!=Outcome.VERIFIED_FAILURE)return false;
        if(origin==null)throw new IllegalArgumentException("Verification origin required");
        Snapshot next=next();prune(next);String key=key(category,route);
        next.stats.put(key,next.stats.getOrDefault(key,prior()).add(outcome==Outcome.VERIFIED_SUCCESS,latencyMs,next.lastMs,origin));
        commit(next);return true;
    }
    /** Reset aggregate route learning when model/version/backend changes; knowledge remains.
     * Caller must invoke this on a changed tested model configuration, not mix scores
     * across model identities. Safe even if memory opt-in is disabled.
     */
    public synchronized void resetRouting()throws IOException {
        ensureHealthy();Snapshot next=next();next.stats.clear();prune(next);commit(next);
    }
    public synchronized Stats stats(Category category,Route route) {
        if(!enabled() || category==null || route==null)return prior();
        Stats v=data.stats.get(key(category,route));
        return v==null || clock.nowMs()-v.updatedAtMs>STATS_TTL?prior():v;
    }
    /** Advice only. Always conservative with stale/absent policy evidence or insufficient samples. */
    public synchronized Advice advice(Category category,Guard guard) {
        if(guard==null || !guard.permitsConsideration())return Advice.CLOUD_NOT_PERMITTED;
        if(!enabled() || category==null)return Advice.DEFAULT_LOCAL_FIRST;
        Stats local=stats(category,Route.LOCAL),cloud=stats(category,Route.CLOUD);
        if(local.samples<5 || cloud.samples<5 || cloud.rollbackRemaining>0)return Advice.DEFAULT_LOCAL_FIRST;
        if(cloud.qualityEwma>=0.75 && cloud.qualityEwma-local.qualityEwma>=0.15)return Advice.CONSIDER_CLOUD;
        if(local.qualityEwma-cloud.qualityEwma>=0.10)return Advice.PREFER_LOCAL;
        return Advice.DEFAULT_LOCAL_FIRST;
    }
    private static Stats prior(){return new Stats(0,PRIOR,0,0,0,0,null);}
    private static String key(Category c,Route r){return c.name()+"/"+r.name();}
    private static int overlap(Set<String>a,Set<String>b){int n=0;for(String s:a)if(b.contains(s))n++;return n;}
    private static Set<String> tokens(String text){
        Set<String> out=new HashSet<>();Matcher m=WORD.matcher(text.toLowerCase(Locale.ROOT));
        while(m.find()){String s=m.group();if(s.length()>1 && !STOP.contains(s))out.add(s);}
        return out;
    }
    private static String topicKey(String topic){return topic.toLowerCase(Locale.ROOT).replaceAll("\\s+"," ").trim();}
    private static String clean(String s,int max){
        if(s==null)throw new IllegalArgumentException("Missing text");
        s=s.trim();
        if(s.isEmpty() || s.length()>max || PRIVATE.matcher(s).find())throw new IllegalArgumentException("Text limit or potentially private value");
        for(int i=0;i<s.length();i++)if(Character.isISOControl(s.charAt(i)))throw new IllegalArgumentException("Use plain single-line text");
        return s;
    }
    private static boolean expired(Entry e,long now) {
        return now<e.updatedAtMs || now-e.updatedAtMs> (e.state==State.VERIFIED?VERIFIED_TTL:PENDING_TTL);
    }
    private static void prune(Snapshot s){s.entries.removeIf(e->expired(e,s.lastMs));
        s.stats.entrySet().removeIf(e->s.lastMs<e.getValue().updatedAtMs || s.lastMs-e.getValue().updatedAtMs>STATS_TTL);
    }
    private static int index(Snapshot s,String id){
        for(int i=0;i<s.entries.size();i++)if(s.entries.get(i).id.equals(id))return i;
        throw new IllegalArgumentException("Unknown experience entry");
    }
    private Snapshot next()throws IOException{
        ensureHealthy();return data.copy(clock.nowMs());
    }
    private void ensureHealthy()throws IOException{
        if(!healthy || !timeValid())throw new IOException("Experience unavailable; explicit reset may be needed");
    }
    private void requireEnabled()throws IOException{
        ensureHealthy();if(!data.enabled)throw new IOException("Experience opt-in required");
    }
    private void commit(Snapshot next)throws IOException {
        ensureHealthy();
        final byte[] bytes;
        try{bytes=encode(next).toString().getBytes(StandardCharsets.UTF_8);}
        catch(Exception e){throw new IOException("Experience encoding failed");}
        if(bytes.length>MAX_FILE_BYTES)throw new IOException("Memory full; delete or forget entries");
        try {
            Files.createDirectories(file.getParent());
            try(FileChannel channel=FileChannel.open(temp,StandardOpenOption.CREATE_NEW,StandardOpenOption.WRITE)){
                ByteBuffer b=ByteBuffer.wrap(bytes);while(b.hasRemaining())channel.write(b);channel.force(true);
            }
            Files.move(temp,file,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
            data=next;
        }catch(Exception e){
            healthy=false;
            try{Files.deleteIfExists(temp);}catch(IOException ignored){}
            throw new IOException("Experience atomic write failed");
        }
    }
    private static JSONObject encode(Snapshot s)throws Exception{
        JSONArray entries=new JSONArray();
        for(Entry e:s.entries)entries.put(new JSONObject().put("id",e.id).put("topic",e.topic)
            .put("statement",e.statement).put("state",e.state.name()).put("provenance",e.provenance.name())
            .put("source_ref",e.sourceRef).put("created_ms",e.createdAtMs).put("updated_ms",e.updatedAtMs).put("verified_ms",e.verifiedAtMs));
        JSONObject stats=new JSONObject();
        List<String> keys=new ArrayList<>(s.stats.keySet());Collections.sort(keys);
        for(String k:keys){
            Stats v=s.stats.get(k);stats.put(k,new JSONObject().put("samples",v.samples)
                    .put("quality",v.qualityEwma).put("latency_ms",v.latencyMsEwma)
                    .put("streak",v.failureStreak).put("rollback",v.rollbackRemaining).put("updated_ms",v.updatedAtMs).put("last_origin",v.lastOrigin.name()));
        }
        return new JSONObject().put("schema",1).put("enabled",s.enabled).put("last_ms",s.lastMs).put("entries",entries).put("stats",stats);
    }
    private static String string(JSONObject j,String key)throws Exception {
        Object v=j.get(key);if(!(v instanceof String))throw new IOException("Invalid field type");
        return (String)v;
    }
    private static double number(JSONObject j,String key)throws Exception {
        Object v=j.get(key);if(!(v instanceof Number))throw new IOException("Invalid field type");
        double n=((Number)v).doubleValue();if(!Double.isFinite(n))throw new IOException("Invalid number");return n;
    }
    private static long integer(JSONObject j,String key)throws Exception {
        double n=number(j,key);
        if(n<0 || n>Long.MAX_VALUE || n!=(long)n)throw new IOException("Invalid integer");
        return j.getLong(key);
    }
    private static Snapshot decode(Path file,long now)throws Exception{
        if(Files.size(file)>MAX_FILE_BYTES)throw new IOException("Experience size invalid");
        JSONTokener tokenizer=new JSONTokener(new String(Files.readAllBytes(file),StandardCharsets.UTF_8));
        Object parsed=tokenizer.nextValue();if(!(parsed instanceof JSONObject) || tokenizer.nextClean()!=0)throw new IOException("Experience JSON invalid");
        JSONObject j=(JSONObject)parsed;
        if(j.length()!=5 || integer(j,"schema")!=1 || !(j.get("enabled") instanceof Boolean))throw new IOException("Experience schema invalid");
        long last=integer(j,"last_ms");if(last<0 || last>now)throw new IOException("Experience clock invalid");
        Snapshot s=new Snapshot(j.getBoolean("enabled"),last,new ArrayList<>(),new HashMap<>());
        JSONArray entries=j.getJSONArray("entries");if(entries.length()>MAX_ENTRIES)throw new IOException("Experience size invalid");
        Set<String> ids=new HashSet<>(),verifiedTopics=new HashSet<>();
        for(int i=0;i<entries.length();i++){
            JSONObject e=entries.getJSONObject(i);
            if(e.length()!=9)throw new IOException("Experience entry schema invalid");
            String id=string(e,"id");UUID.fromString(id);if(!ids.add(id))throw new IOException("Duplicate experience id");
            String topic=clean(string(e,"topic"),64),statement=string(e,"statement"),source=string(e,"source_ref");
            State state=State.valueOf(string(e,"state"));Provenance provenance=Provenance.valueOf(string(e,"provenance"));
            long created=integer(e,"created_ms"),updated=integer(e,"updated_ms"),verified=integer(e,"verified_ms");
            if(created<0 || updated<created || updated>last)throw new IOException("Experience times invalid");
            if(state==State.REJECTED){if(!statement.isEmpty())throw new IOException("Rejected text retained");}
            else statement=clean(statement,600);
            if(state==State.VERIFIED){
                if(provenance==Provenance.NONE || verified<created || verified!=updated ||
                    !verifiedTopics.add(topicKey(topic)))throw new IOException("Verification invalid");
                source=clean(source,160);if(source.contains("?"))throw new IOException("Source invalid");
            }else if(provenance!=Provenance.NONE || verified!=0 || !source.isEmpty())throw new IOException("Unverified metadata invalid");
            s.entries.add(new Entry(id,topic,statement,state,provenance,source,created,updated,verified));
        }
        JSONObject stats=j.getJSONObject("stats");if(stats.length()>Category.values().length*Route.values().length)throw new IOException("Stats size invalid");
        java.util.Iterator<String> it=stats.keys();
        while(it.hasNext()){
            String k=it.next();String[] parts=k.split("/",-1);
            if(parts.length!=2)throw new IOException("Stats key invalid");
            Category.valueOf(parts[0]);Route.valueOf(parts[1]);
            JSONObject v=stats.getJSONObject(k);if(v.length()!=7)throw new IOException("Stats schema invalid");
            long n=integer(v,"samples"),streak=integer(v,"streak"),rollback=integer(v,"rollback"),updated=integer(v,"updated_ms");
            double quality=number(v,"quality"),latency=number(v,"latency_ms");
            if(n<1 || n>1000 || streak<0 || streak>3 || streak>n || rollback<0 || rollback>5 || updated<0 || updated>last ||
                !Double.isFinite(quality) || quality<0 || quality>1 || !Double.isFinite(latency) || latency<0 || latency>120000)
                throw new IOException("Stats invalid");
            s.stats.put(k,new Stats((int)n,quality,latency,(int)streak,(int)rollback,updated,VerificationOrigin.valueOf(string(v,"last_origin"))));
        }
        prune(s);return s;
    }
}
