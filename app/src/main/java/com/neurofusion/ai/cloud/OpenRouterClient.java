package com.neurofusion.ai.cloud;

import org.json.JSONArray;
import org.json.JSONObject;
import org.json.JSONException;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

/** Single manual OpenRouter query. No background jobs, history, retries or fallback. */
public final class OpenRouterClient {
    public static final String MODELS = "https://openrouter.ai/api/v1/models";
    public static final String KEY = "https://openrouter.ai/api/v1/key";
    public static final String CHAT = "https://openrouter.ai/api/v1/chat/completions";

    public enum Code { OK, OFFLINE, NO_CONSENT, BUSY, CANCELLED, NO_KEY,
        CATALOG_STALE, MODEL_NOT_ALLOWED, INVALID_REQUEST, QUOTA_UNKNOWN, QUOTA_EMPTY,
        FREE_ACCOUNT_UNVERIFIED, POLICY_DENIED, LIMIT, BILLING_BLOCKED, NETWORK_ERROR,
        HTTP_ERROR, RATE_LIMITED, REDIRECT_DENIED, BILLING_UNVERIFIED, INVALID_RESPONSE }
    public static final class Result<T> {
        public final Code code;
        public final T value;
        private Result(Code code,T value) { this.code=code;this.value=value; }
        static <T> Result<T> ok(T value) { return new Result<>(Code.OK,value); }
        static <T> Result<T> fail(Code code) { return new Result<>(code,null); }
    }

    /** Response bodies may contain private content. Never log response, header, or caught exception. */
    public static final class Response {
        public final int status;
        public final String body;
        public final long retryAfterMs;
        public Response(int status,String body,long retryAfterMs) {
            this.status=status;this.body=body;this.retryAfterMs=retryAfterMs;
        }
    }
    public interface Transport {
        Response execute(String method,String endpoint,String key,String body,Abort abort) throws IOException;
    }
    public interface Ledger {
        boolean blocked();
        boolean reserveMetadata();
        boolean reserveInference();
        void cooldown(long milliseconds);
        void blockBilling();
        /** Clear pending marker only when no request was sent or settlement/rejection is verified. */
        void finishInference(boolean verified);
    }
    public static final class Abort {
        private final AtomicBoolean flag=new AtomicBoolean();
        private Runnable action;
        public boolean cancelled(){return flag.get();}
        public synchronized void hook(Runnable next) {
            action=next;
            if(flag.get() && next!=null) next.run();
        }
        public synchronized void cancel() {
            flag.set(true);
            if(action!=null) action.run();
            action=null;
        }
    }
    private final ZeroCostPolicy.Clock clock;
    private final ZeroCostPolicy policy;
    private final Transport transport;
    private final Ledger ledger;
    private boolean enabled;
    private Abort active;
    private Map<String,Long> catalog=Collections.emptyMap();
    private List<FreeModelCapabilities> capabilities=Collections.emptyList();
    public OpenRouterClient(ZeroCostPolicy.Clock clock,Transport transport,Ledger ledger) {
        this.clock=clock;this.transport=transport;this.ledger=ledger;
        this.policy=new ZeroCostPolicy(clock);
    }

    /** Explicit foreground opt-in only; does not itself call network. */
    public synchronized void setEnabled(boolean online,boolean networkAvailable) {
        enabled=online && networkAvailable;
        policy.setSettings(enabled ? new ZeroCostPolicy.Settings(false,true,
                EnumSet.of(ZeroCostPolicy.Provider.OPENROUTER)) : ZeroCostPolicy.Settings.offline());
        if (!enabled) {
            if(active!=null)active.cancel();
            catalog=Collections.emptyMap();capabilities=Collections.emptyList();
        }
    }
    public synchronized void cancel() {
        if(active!=null)active.cancel();
        policy.cancelActive();
    }
    private synchronized Code gate(boolean consent) {
        if(!enabled)return Code.OFFLINE;
        if(!consent)return Code.NO_CONSENT;
        if(ledger.blocked())return Code.BILLING_BLOCKED;
        if(active!=null)return Code.BUSY;
        return policy.metadataPermission(ZeroCostPolicy.Provider.OPENROUTER,true)==ZeroCostPolicy.Reason.ALLOWED
                ?Code.OK:Code.POLICY_DENIED;
    }
    private synchronized Abort begin() {
        if(!enabled || active!=null)return null;
        active=new Abort();return active;
    }
    private synchronized void end(Abort abort) {
        if(active==abort)active=null;
    }
    private synchronized Code startGate(boolean consent) { return gate(consent); }
    private boolean metadataAllowed(Abort abort) {
        synchronized(this) {
            return enabled && active==abort && !abort.cancelled() &&
                    policy.metadataPermission(ZeroCostPolicy.Provider.OPENROUTER,true)==ZeroCostPolicy.Reason.ALLOWED &&
                    !ledger.blocked() && ledger.reserveMetadata();
        }
    }
    private synchronized boolean freshModel(String model) {
        Long then=catalog.get(model);long now=clock.elapsedRealtimeMs();
        return then!=null && then>=0 && now>=then && now-then<=ZeroCostPolicy.PRICE_TTL_MS;
    }
    /** Safe reuse of fresh, already verified public metadata within the same client. */
    public synchronized boolean isFreshFreeModel(String model) { return enabled && exactFree(model) && freshModel(model); }
    /** Display/ranking metadata only, never authorization. Reuses one catalogue request. */
    public synchronized List<FreeModelCapabilities> freshCapabilities() {
        if(!enabled)return Collections.emptyList();
        List<FreeModelCapabilities> out=new ArrayList<>();
        for(FreeModelCapabilities item:capabilities)
            if(isFreshFreeModel(item.id))out.add(item);
        return Collections.unmodifiableList(out);
    }
    static boolean exactFree(String model) {
        return model!=null && model.length()<=150 && model.matches("[A-Za-z0-9._-]+/[A-Za-z0-9._-]+:free");
    }
    public static boolean validApiKey(String key) {
        return key!=null && key.length()>=25 && key.length()<=300 && key.matches("sk-or-v1-[A-Za-z0-9_-]+");
    }
    private static BigDecimal number(Object value) {
        if(!(value instanceof String) && !(value instanceof Number))return null;
        String s=value.toString();
        if(s.length()>64)return null;
        try{return new BigDecimal(s);}catch(NumberFormatException e){return null;}
    }
    private static boolean zero(Object value) {
        BigDecimal n=number(value);return n!=null && n.signum()==0;
    }
    private static Integer integer(Object value) {
        BigDecimal n=number(value);if(n==null)return null;
        try{return n.intValueExact();}catch(ArithmeticException e){return null;}
    }
    private static boolean includes(JSONArray array,String expected) {
        if(array==null)return false;
        for(int i=0;i<array.length();i++)if(expected.equals(array.opt(i)))return true;
        return false;
    }
    /** Strict applicable pricing: known explicit input/output, no nonzero/unknown provided price.
     * Absent request fee is explicitly documented as zero by OpenRouter provider selection.
     * Reasoning fee absent is allowed only if reasoning is not advertised.
     */
    static List<String> parseCatalog(String body) throws JSONException {
        JSONArray array=new JSONObject(body).getJSONArray("data");
        List<String> out=new ArrayList<>();
        java.util.Set<String> seen=new java.util.HashSet<>(),duplicate=new java.util.HashSet<>();
        for(int i=0;i<array.length();i++) {
            JSONObject m=array.optJSONObject(i);if(m==null)continue;
            Object id=m.opt("id");if(!(id instanceof String))continue;
            String name=(String)id;if(!exactFree(name))continue;
            if(!seen.add(name)){duplicate.add(name);continue;}
            JSONObject a=m.optJSONObject("architecture"),p=m.optJSONObject("pricing");
            JSONArray params=m.optJSONArray("supported_parameters");
            if(a==null || p==null || params==null ||
                    !includes(a.optJSONArray("input_modalities"),"text") ||
                    !includes(a.optJSONArray("output_modalities"),"text") ||
                    !zero(p.opt("prompt")) || !zero(p.opt("completion")))continue;
            if((includes(params,"reasoning") || includes(params,"include_reasoning")) &&
                    !zero(p.opt("internal_reasoning")))continue;
            // All provided prices (request, cached reads/writes, reasoning, images, etc.) must be known zero.
            boolean allZero=true;
            java.util.Iterator<String> keys=p.keys();
            while(keys.hasNext())if(!zero(p.opt(keys.next()))) {allZero=false;break;}
            if(allZero)out.add(name);
        }
        out.removeAll(duplicate);
        Collections.sort(out);
        return out;
    }

    /** Real catalog request, but only on the explicit metadata action. Sends no key or prompt. */
    public Result<List<String>> refreshCatalog(boolean consent) {
        Code pre=startGate(consent);if(pre!=Code.OK)return Result.fail(pre);
        Abort abort=begin();if(abort==null)return Result.fail(Code.BUSY);
        synchronized(this){catalog=Collections.emptyMap();capabilities=Collections.emptyList();}
        try {
            if(!metadataAllowed(abort))return Result.fail(abort.cancelled()?Code.CANCELLED:Code.LIMIT);
            Response response=transport.execute("GET",MODELS,null,null,abort);
            if(abort.cancelled())return Result.fail(Code.CANCELLED);
            Code status=http(response);if(status!=Code.OK){record(status,response.retryAfterMs);return Result.fail(status);}
            List<String> result=parseCatalog(response.body);
            List<FreeModelCapabilities> details=FreeModelCapabilities.fromVerifiedCatalog(response.body,result);
            synchronized(this) {
                if(!enabled || abort.cancelled())return Result.fail(Code.CANCELLED);
                long now=clock.elapsedRealtimeMs();Map<String,Long> next=new LinkedHashMap<>();
                for(String model:result)next.put(model,now);
                catalog=Collections.unmodifiableMap(next);
                capabilities=details;
            }
            return Result.ok(Collections.unmodifiableList(result));
        } catch(IOException | JSONException | RuntimeException e) {
            if(abort.cancelled())return Result.fail(Code.CANCELLED);
            ledger.cooldown(60_000);return Result.fail(Code.NETWORK_ERROR);
        } finally {end(abort);}
    }

    /** Valid account response: documented free-tier flag + quota, no BYOK usage. */
    static int parseQuota(String body) throws JSONException {
        JSONObject data=new JSONObject(body).getJSONObject("data");
        if(!Boolean.TRUE.equals(data.opt("is_free_tier")) ||
                Boolean.TRUE.equals(data.opt("is_management_key")) ||
                Boolean.TRUE.equals(data.opt("is_provisioning_key")) ||
                !zero(data.opt("byok_usage")))return -2;
        JSONObject q=data.optJSONObject("free_model_daily_requests");if(q==null)return -1;
        Integer used=integer(q.opt("used")),limit=integer(q.opt("limit")),remaining=integer(q.opt("remaining"));
        if(used==null || limit==null || remaining==null || used<0 || limit<0 || remaining<0 ||
                remaining!=Math.max(0,limit-used))return -1;
        return remaining;
    }

    /** Setup-only key metadata probe. Reuses all strict quota/no-BYOK and ledger gates.
     * No inference, prompt, or lasting send authorization. send() still rechecks its own fresh evidence.
     */
    public Result<Integer> verifyFreeAccount(String apiKey,String accountRef,boolean metadataConsent,boolean noByokConfirmed) {
        Code pre=startGate(metadataConsent);if(pre!=Code.OK)return Result.fail(pre);
        if(!validApiKey(apiKey)||accountRef==null||accountRef.isEmpty())return Result.fail(Code.NO_KEY);
        if(!noByokConfirmed)return Result.fail(Code.FREE_ACCOUNT_UNVERIFIED);
        Abort abort=begin();if(abort==null)return Result.fail(Code.BUSY);
        try {
            if(!metadataAllowed(abort))return Result.fail(abort.cancelled()?Code.CANCELLED:Code.LIMIT);
            Response res=transport.execute("GET",KEY,apiKey,null,abort);
            if(abort.cancelled())return Result.fail(Code.CANCELLED);
            Code status=http(res);if(status!=Code.OK){record(status,res.retryAfterMs);return Result.fail(status);}
            int remaining=parseQuota(res.body);
            if(remaining==-2)return Result.fail(Code.FREE_ACCOUNT_UNVERIFIED);
            if(remaining<0)return Result.fail(Code.QUOTA_UNKNOWN);
            if(remaining==0)return Result.fail(Code.QUOTA_EMPTY);
            synchronized(this){if(!enabled||abort.cancelled())return Result.fail(Code.CANCELLED);}
            return Result.ok(remaining);
        }catch(IOException|JSONException|RuntimeException e){
            if(abort.cancelled())return Result.fail(Code.CANCELLED);
            ledger.cooldown(60_000);return Result.fail(Code.NETWORK_ERROR);
        }finally{end(abort);}
    }

    static String body(ZeroCostPolicy.AuthorizedRequest request) throws JSONException {
        if(request.provider!=ZeroCostPolicy.Provider.OPENROUTER || !CHAT.equals(request.endpoint) ||
                !exactFree(request.model) || request.allowFallback || request.allowTools)
            throw new IllegalArgumentException("Invalid route");
        JSONObject caps=new JSONObject().put("prompt",0).put("completion",0).put("request",0).put("image",0);
        JSONObject provider=new JSONObject().put("allow_fallbacks",false).put("require_parameters",true)
                .put("data_collection","deny").put("max_price",caps);
        return new JSONObject().put("model",request.model)
                .put("messages",new JSONArray().put(new JSONObject().put("role","user").put("content",request.prompt)))
                .put("max_tokens",request.maxOutputTokens).put("stream",false)
                .put("provider",provider).put("usage",new JSONObject().put("include",true)).toString();
    }

    /** No paid claim is made from selected route alone; require settled zero usage and non-BYOK. */
    static Result<String> parseAnswer(String body,String model) throws JSONException {
        JSONObject root=new JSONObject(body);
        if(root.has("error"))return Result.fail(Code.BILLING_UNVERIFIED);
        JSONObject usage=root.optJSONObject("usage");
        if(usage==null || !zero(usage.opt("cost")) || !Boolean.FALSE.equals(usage.opt("is_byok")))
            return Result.fail(Code.BILLING_UNVERIFIED);
        if(!model.equals(root.opt("model")))return Result.fail(Code.BILLING_UNVERIFIED);
        JSONObject costs=usage.optJSONObject("cost_details");
        if(costs!=null) {
            java.util.Iterator<String> keys=costs.keys();
            while(keys.hasNext()) {
                Object value=costs.opt(keys.next());
                if(value!=null && value!=JSONObject.NULL && !zero(value))return Result.fail(Code.BILLING_UNVERIFIED);
            }
        }
        JSONArray choices=root.optJSONArray("choices");
        if(choices==null || choices.length()!=1)return Result.fail(Code.INVALID_RESPONSE);
        JSONObject choice=choices.optJSONObject(0);
        if(choice==null || choice.has("error") || "error".equals(choice.opt("finish_reason")) ||
                "tool_calls".equals(choice.opt("finish_reason")))return Result.fail(Code.INVALID_RESPONSE);
        JSONObject msg=choice.optJSONObject("message");
        if(msg==null || !("assistant".equals(msg.opt("role"))) || msg.has("tool_calls"))return Result.fail(Code.INVALID_RESPONSE);
        Object answer=msg.opt("content");
        if(!(answer instanceof String) || ((String)answer).trim().isEmpty())return Result.fail(Code.INVALID_RESPONSE);
        return Result.ok((String)answer);
    }

    private static Code http(Response r) {
        if(r.status>=300 && r.status<400)return Code.REDIRECT_DENIED;
        if(r.status==429)return Code.RATE_LIMITED;
        if(r.status==402 || r.status==403)return Code.BILLING_BLOCKED;
        return r.status==200?Code.OK:Code.HTTP_ERROR;
    }
    private void record(Code code,long retryAfter) {
        if(code==Code.BILLING_BLOCKED || code==Code.BILLING_UNVERIFIED)ledger.blockBilling();
        else if(code!=Code.OK && code!=Code.CANCELLED)ledger.cooldown(Math.max(60_000,Math.min(86_400_000,retryAfter)));
    }
    private static ZeroCostPolicy.Outcome outcome(Code code) {
        if(code==Code.OK)return ZeroCostPolicy.Outcome.SUCCESS;
        if(code==Code.CANCELLED)return ZeroCostPolicy.Outcome.CANCELLED;
        if(code==Code.RATE_LIMITED)return ZeroCostPolicy.Outcome.RATE_LIMITED;
        if(code==Code.BILLING_BLOCKED || code==Code.BILLING_UNVERIFIED)return ZeroCostPolicy.Outcome.BILLING_ERROR;
        return ZeroCostPolicy.Outcome.ERROR;
    }

    /** One explicit prompt. NO automatically submitted local history or model switch. */
    public Result<String> send(String model,String prompt,String apiKey,String accountRef,
                               boolean disclosureConsent,boolean noByokConfirmed) {
        Code pre=startGate(disclosureConsent);if(pre!=Code.OK)return Result.fail(pre);
        if(!exactFree(model))return Result.fail(Code.MODEL_NOT_ALLOWED);
        if(!freshModel(model))return Result.fail(Code.CATALOG_STALE);
        if(!validApiKey(apiKey) || accountRef==null || accountRef.isEmpty())return Result.fail(Code.NO_KEY);
        if(!noByokConfirmed)return Result.fail(Code.FREE_ACCOUNT_UNVERIFIED);
        if(prompt==null || prompt.trim().isEmpty() ||
                prompt.getBytes(StandardCharsets.UTF_8).length>ZeroCostPolicy.MAX_INPUT_UTF8_BYTES)
            return Result.fail(Code.INVALID_REQUEST);
        Abort abort=begin();if(abort==null)return Result.fail(Code.BUSY);
        ZeroCostPolicy.Completion[] completion=new ZeroCostPolicy.Completion[1];
        boolean submitted=false;
        try {
            if(!freshModel(model))return Result.fail(Code.CATALOG_STALE);
            if(!metadataAllowed(abort))return Result.fail(abort.cancelled()?Code.CANCELLED:Code.LIMIT);
            Response q=transport.execute("GET",KEY,apiKey,null,abort);
            if(abort.cancelled())return Result.fail(Code.CANCELLED);
            Code qStatus=http(q);if(qStatus!=Code.OK){record(qStatus,q.retryAfterMs);return Result.fail(qStatus);}
            int remaining=parseQuota(q.body);
            if(remaining==-2)return Result.fail(Code.FREE_ACCOUNT_UNVERIFIED);
            if(remaining<0)return Result.fail(Code.QUOTA_UNKNOWN);
            if(remaining==0)return Result.fail(Code.QUOTA_EMPTY);
            long now=clock.elapsedRealtimeMs();Long observed;
            synchronized(this){if(!enabled || abort.cancelled())return Result.fail(Code.CANCELLED);observed=catalog.get(model);}
            if(observed==null || !freshModel(model))return Result.fail(Code.CATALOG_STALE);
            ZeroCostPolicy.Evidence evidence=new ZeroCostPolicy.Evidence(
                    new ZeroCostPolicy.Pricing(ZeroCostPolicy.Provider.OPENROUTER,model,accountRef,observed,
                            true,true,BigDecimal.ZERO,BigDecimal.ZERO,BigDecimal.ZERO,BigDecimal.ZERO),null,
                    new ZeroCostPolicy.Quota(ZeroCostPolicy.Provider.OPENROUTER,accountRef,model,now,true,remaining));
            ZeroCostPolicy.Request request=new ZeroCostPolicy.Request(ZeroCostPolicy.Provider.OPENROUTER,model,
                    accountRef,prompt,ZeroCostPolicy.MAX_OUTPUT_TOKENS,true,true);
            ZeroCostPolicy.AuthorizedRequest[] permit=new ZeroCostPolicy.AuthorizedRequest[1];
            ZeroCostPolicy.Cancellation[] policyCancel=new ZeroCostPolicy.Cancellation[1];
            synchronized(this) {
                if(!enabled || abort.cancelled())return Result.fail(Code.CANCELLED);
                if(policy.preview(request,evidence)!=ZeroCostPolicy.Reason.ALLOWED)return Result.fail(Code.POLICY_DENIED);
                if(!ledger.reserveInference())return Result.fail(Code.LIMIT);
                ZeroCostPolicy.Reason allowed=policy.dispatch(request,evidence,new ZeroCostPolicy.Adapter(){
                    public ZeroCostPolicy.Provider provider(){return ZeroCostPolicy.Provider.OPENROUTER;}
                    public ZeroCostPolicy.Call start(ZeroCostPolicy.AuthorizedRequest r,ZeroCostPolicy.Cancellation c,
                            ZeroCostPolicy.Completion cb){
                        permit[0]=r;policyCancel[0]=c;completion[0]=cb;return abort::cancel;
                    }
                });
                if(allowed!=ZeroCostPolicy.Reason.ALLOWED || permit[0]==null){ledger.finishInference(true);return Result.fail(Code.POLICY_DENIED);}
            }
            if(abort.cancelled() || policyCancel[0].isCancelled()){ledger.finishInference(true);completion[0].complete(ZeroCostPolicy.Outcome.CANCELLED,0);return Result.fail(Code.CANCELLED);}
            submitted=true;
            Response response=transport.execute("POST",CHAT,apiKey,body(permit[0]),abort);
            Code responseCode=http(response);
            Result<String> result=responseCode==Code.OK?parseAnswer(response.body,model):Result.fail(responseCode);
            // Even on cancel, account response evidence is inspected before discarding the answer.
            if(response.status>=500 || responseCode==Code.BILLING_BLOCKED || result.code==Code.BILLING_UNVERIFIED) {
                ledger.finishInference(false);
                result=Result.fail(responseCode==Code.BILLING_BLOCKED?Code.BILLING_BLOCKED:Code.BILLING_UNVERIFIED);
            } else ledger.finishInference(true);
            record(result.code,response.retryAfterMs);
            completion[0].complete(outcome(result.code),response.retryAfterMs);
            return abort.cancelled()?Result.fail(Code.CANCELLED):result;
        } catch(IOException | JSONException | RuntimeException e) {
            // After a POST starts, an incomplete result cannot establish $0; block future calls until account review.
            if(submitted){ledger.finishInference(false);if(completion[0]!=null)completion[0].complete(ZeroCostPolicy.Outcome.BILLING_ERROR,0);}
            else {ledger.cooldown(60_000);if(completion[0]!=null)completion[0].complete(ZeroCostPolicy.Outcome.ERROR,0);}
            return Result.fail(abort.cancelled()?Code.CANCELLED:(submitted?Code.BILLING_UNVERIFIED:Code.NETWORK_ERROR));
        } finally {end(abort);}
    }
}
