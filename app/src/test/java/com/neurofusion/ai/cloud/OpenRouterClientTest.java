package com.neurofusion.ai.cloud;

import org.json.JSONObject;
import org.json.JSONArray;
import org.junit.Test;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import static org.junit.Assert.*;

public final class OpenRouterClientTest {
    private static final String FREE="example/free-model:free";
    private static final String KEY="sk-or-v1-test-only-not-a-real-key-0000";
    private static final String ACCOUNT="test-account";
    private static final class Clock implements ZeroCostPolicy.Clock {
        long now=60_000;
        public long elapsedRealtimeMs(){return now;}
    }
    private static final class Ledger implements OpenRouterClient.Ledger {
        int metas,attempts,blocks,cooldowns;
        boolean denied,pending,blocked;
        public boolean blocked(){return blocked||pending;}
        public boolean reserveMetadata(){metas++;return !denied;}
        public boolean reserveInference(){if(denied)return false;attempts++;pending=true;return true;}
        public void cooldown(long ms){cooldowns++;}
        public void blockBilling(){blocks++;blocked=true;pending=false;}
        public void finishInference(boolean verified){pending=false;if(!verified)blockBilling();}
    }
    private static final class FakeTransport implements OpenRouterClient.Transport {
        final List<String> endpoints=new ArrayList<>();
        String catalog,quota,answer,lastBody,lastKey;
        int chatStatus=200,catalogStatus=200,quotaStatus=200;
        boolean cancelPost,throwPost;
        public OpenRouterClient.Response execute(String method,String endpoint,String key,String body,OpenRouterClient.Abort abort) throws IOException {
            if(abort.cancelled())throw new IOException();
            endpoints.add(method+" "+endpoint);
            if(OpenRouterClient.MODELS.equals(endpoint)){assertNull(key);assertNull(body);return new OpenRouterClient.Response(catalogStatus,catalog,0);}
            if(OpenRouterClient.KEY.equals(endpoint)){assertEquals(KEY,key);assertNull(body);return new OpenRouterClient.Response(quotaStatus,quota,120_000);}
            assertEquals(OpenRouterClient.CHAT,endpoint);assertEquals("POST",method);
            lastBody=body;lastKey=key;
            if(cancelPost)abort.cancel();
            if(throwPost || cancelPost)throw new IOException();
            return new OpenRouterClient.Response(chatStatus,answer,120_000);
        }
    }
    private final Clock clock=new Clock();
    private final Ledger ledger=new Ledger();
    private final FakeTransport transport=new FakeTransport();
    private final OpenRouterClient client=new OpenRouterClient(clock,transport,ledger);

    private static JSONObject model(String name, String price, boolean withRequest, boolean reasoning, boolean text) throws Exception {
        JSONObject p=new JSONObject().put("prompt",price).put("completion","0");
        if(withRequest)p.put("request","0");
        return new JSONObject().put("id",name).put("architecture",new JSONObject()
                .put("input_modalities",new JSONArray().put(text?"text":"image"))
                .put("output_modalities",new JSONArray().put("text")))
                .put("pricing",p).put("supported_parameters",reasoning?new JSONArray().put("reasoning"):new JSONArray().put("max_tokens"));
    }
    private static String catalog(JSONObject... models) throws Exception {
        JSONArray array=new JSONArray();for(JSONObject model:models)array.put(model);
        return new JSONObject().put("data",array).toString();
    }
    private static String quota(int remaining,boolean free,boolean byok) throws Exception {
        return new JSONObject().put("data",new JSONObject().put("is_free_tier",free).put("byok_usage",byok?"1":"0")
                .put("is_management_key",false).put("free_model_daily_requests",new JSONObject()
                        .put("limit",50).put("used",50-remaining).put("remaining",remaining))).toString();
    }
    private static String answer(String model,String cost,boolean byok) throws Exception {
        return new JSONObject().put("model",model)
                .put("usage",new JSONObject().put("cost",cost).put("is_byok",byok))
                .put("choices",new JSONArray().put(new JSONObject().put("finish_reason","stop")
                        .put("message",new JSONObject().put("role","assistant").put("content","Ответ")))).toString();
    }
    private void setup() throws Exception {
        transport.catalog=catalog(model(FREE,"0",true,false,true));
        transport.quota=quota(2,true,false);
        transport.answer=answer(FREE,"0",false);
        client.setEnabled(true,true);
        assertEquals(OpenRouterClient.Code.OK,client.refreshCatalog(true).code);
    }
    private OpenRouterClient.Result<String> send(){return client.send(FREE,"Тест",KEY,ACCOUNT,true,true);}

    @Test public void offlineAndConsentGateIncludesMetadata() throws Exception {
        assertEquals(OpenRouterClient.Code.OFFLINE,client.refreshCatalog(true).code);
        assertEquals(OpenRouterClient.Code.OFFLINE,send().code);
        client.setEnabled(true,false);
        assertEquals(OpenRouterClient.Code.OFFLINE,client.refreshCatalog(true).code);
        client.setEnabled(true,true);
        assertEquals(OpenRouterClient.Code.NO_CONSENT,client.refreshCatalog(false).code);
        assertEquals(OpenRouterClient.Code.NO_CONSENT,client.send(FREE,"foo",KEY,ACCOUNT,false,true).code);
        assertEquals(0,transport.endpoints.size());
    }

    @Test public void setupVerifyHasOwnConsentAndDoesNotAuthorizePrompt()throws Exception {
        transport.quota=quota(2,true,false);
        assertEquals(OpenRouterClient.Code.OFFLINE,client.verifyFreeAccount(KEY,ACCOUNT,true,true).code);
        client.setEnabled(true,true);
        assertEquals(OpenRouterClient.Code.NO_CONSENT,client.verifyFreeAccount(KEY,ACCOUNT,false,true).code);
        assertEquals(OpenRouterClient.Code.FREE_ACCOUNT_UNVERIFIED,client.verifyFreeAccount(KEY,ACCOUNT,true,false).code);
        assertEquals(OpenRouterClient.Code.NO_KEY,client.verifyFreeAccount("bad",ACCOUNT,true,true).code);
        assertEquals(0,transport.endpoints.size());
        OpenRouterClient.Result<Integer> result=client.verifyFreeAccount(KEY,ACCOUNT,true,true);
        assertEquals(OpenRouterClient.Code.OK,result.code);assertEquals(Integer.valueOf(2),result.value);
        assertEquals(java.util.Collections.singletonList("GET "+OpenRouterClient.KEY),transport.endpoints);
        assertEquals(0,ledger.attempts);
        assertEquals(OpenRouterClient.Code.NO_CONSENT,client.send(FREE,"secret",KEY,ACCOUNT,false,true).code);
        assertEquals(OpenRouterClient.Code.CATALOG_STALE,send().code);
        assertEquals(1,transport.endpoints.size());
        transport.catalog=catalog(model(FREE,"0",true,false,true));transport.answer=answer(FREE,"0",false);
        assertEquals(OpenRouterClient.Code.OK,client.refreshCatalog(true).code);
        assertEquals(OpenRouterClient.Code.OK,send().code);
        assertEquals("GET "+OpenRouterClient.KEY,transport.endpoints.get(2)); // checked again before send
        assertEquals("POST "+OpenRouterClient.CHAT,transport.endpoints.get(3));
    }
    @Test public void setupFreePolicyNeverRelaxesQuotaOrByok()throws Exception {
        client.setEnabled(true,true);
        transport.quota=quota(0,true,false);
        assertEquals(OpenRouterClient.Code.QUOTA_EMPTY,client.verifyFreeAccount(KEY,ACCOUNT,true,true).code);
        transport.quota=quota(5,true,true);
        assertEquals(OpenRouterClient.Code.FREE_ACCOUNT_UNVERIFIED,client.verifyFreeAccount(KEY,ACCOUNT,true,true).code);
        transport.quota="{\"data\":{\"is_free_tier\":true,\"byok_usage\":0}}";
        assertEquals(OpenRouterClient.Code.QUOTA_UNKNOWN,client.verifyFreeAccount(KEY,ACCOUNT,true,true).code);
        ledger.denied=true;
        assertEquals(OpenRouterClient.Code.LIMIT,client.verifyFreeAccount(KEY,ACCOUNT,true,true).code);
        assertEquals(3,transport.endpoints.size());assertEquals(0,ledger.attempts);
    }

    @Test public void onlyExactFreeModelsWithVerifiedPricingAndText() throws Exception {
        JSONObject strange=model("example/strange:free","0",true,false,true);
        strange.getJSONObject("pricing").put("input_cache_write","0.1");
        JSONObject noPrompt=model("example/missing:free","0",true,false,true);
        noPrompt.getJSONObject("pricing").remove("prompt");
        List<String> result=OpenRouterClient.parseCatalog(catalog(
                model(FREE,"0",false,false,true),
                model("openrouter/free","0",true,false,true),
                model("example/paid:free","0.01",true,false,true),
                model("example/image:free","0",true,false,false),
                model("example/reasoning:free","0",true,true,true),
                model("example/duplicate:free","0",true,false,true),
                model("example/duplicate:free","1",true,false,true),strange,noPrompt));
        assertEquals(java.util.Collections.singletonList(FREE),result);
    }

    @Test public void unknownPaidAndExpiredModelsNeverTriggerMetadataOrInference() throws Exception {
        setup();
        assertEquals(OpenRouterClient.Code.MODEL_NOT_ALLOWED,client.send("example/paid","x",KEY,ACCOUNT,true,true).code);
        assertEquals(OpenRouterClient.Code.CATALOG_STALE,client.send("example/unknown:free","x",KEY,ACCOUNT,true,true).code);
        clock.now+=ZeroCostPolicy.PRICE_TTL_MS+1;
        assertEquals(OpenRouterClient.Code.CATALOG_STALE,send().code);
        assertEquals(1,transport.endpoints.size());
    }
    @Test public void noByokConfirmationRequiredBeforeQuotaRequest() throws Exception {
        setup();
        assertEquals(OpenRouterClient.Code.FREE_ACCOUNT_UNVERIFIED,client.send(FREE,"x",KEY,ACCOUNT,true,false).code);
        assertEquals(1,transport.endpoints.size());
    }
    @Test public void successExactEndpointModelAndNoFallback() throws Exception {
        setup();
        OpenRouterClient.Result<String> r=send();
        assertEquals(OpenRouterClient.Code.OK,r.code);assertEquals("Ответ",r.value);
        assertEquals(3,transport.endpoints.size());
        assertEquals("GET "+OpenRouterClient.MODELS,transport.endpoints.get(0));
        assertEquals("GET "+OpenRouterClient.KEY,transport.endpoints.get(1));
        assertEquals("POST "+OpenRouterClient.CHAT,transport.endpoints.get(2));
        JSONObject body=new JSONObject(transport.lastBody);
        assertEquals(FREE,body.getString("model"));
        assertFalse(body.has("models"));assertFalse(body.has("tools"));assertFalse(body.has("plugins"));
        assertFalse(body.getJSONObject("provider").getBoolean("allow_fallbacks"));
        assertEquals(0,body.getJSONObject("provider").getJSONObject("max_price").getInt("prompt"));
        assertEquals(0,body.getJSONObject("provider").getJSONObject("max_price").getInt("completion"));
        assertEquals("deny",body.getJSONObject("provider").getString("data_collection"));
        assertEquals(1,body.getJSONArray("messages").length());
        assertTrue(OpenRouterHttps.allowed("POST",OpenRouterClient.CHAT,KEY,transport.lastBody));
        body.put("models",new JSONArray().put("example/paid"));
        assertFalse(OpenRouterHttps.allowed("POST",OpenRouterClient.CHAT,KEY,body.toString()));
        assertEquals(1,ledger.attempts);assertFalse(ledger.pending);
    }
    @Test public void quotaUnknownAndEmptyPreventPost() throws Exception {
        setup();transport.quota="{\"data\":{\"is_free_tier\":true,\"byok_usage\":0}}";
        assertEquals(OpenRouterClient.Code.QUOTA_UNKNOWN,send().code);
        assertEquals(2,transport.endpoints.size());assertEquals(0,ledger.attempts);
        transport.quota=quota(0,true,false);
        assertEquals(OpenRouterClient.Code.QUOTA_EMPTY,send().code);
        assertEquals(3,transport.endpoints.size());assertEquals(0,ledger.attempts);
    }
    @Test public void accountNotFreeOrByokPreventPost() throws Exception {
        setup();transport.quota=quota(5,false,false);
        assertEquals(OpenRouterClient.Code.FREE_ACCOUNT_UNVERIFIED,send().code);
        transport.quota=quota(5,true,true);
        assertEquals(OpenRouterClient.Code.FREE_ACCOUNT_UNVERIFIED,send().code);
        assertEquals(0,ledger.attempts);
    }
    @Test public void persistentLimitDeniesFurtherNetwork() throws Exception {
        setup();ledger.denied=true;
        assertEquals(OpenRouterClient.Code.LIMIT,send().code);
        assertEquals(1,transport.endpoints.size());
    }
    @Test public void redirectsDeniedWithoutFollowing() throws Exception {
        setup();transport.chatStatus=302;
        assertEquals(OpenRouterClient.Code.REDIRECT_DENIED,send().code);
        assertEquals(3,transport.endpoints.size());
        OpenRouterHttps actual=new OpenRouterHttps();
        assertFalse(actual.redirectsEnabled());assertFalse(actual.retriesEnabled());
        assertFalse(OpenRouterHttps.allowed("POST","https://evil.example/",KEY,"{}"));
        assertFalse(OpenRouterHttps.allowed("GET",OpenRouterClient.MODELS,KEY,null));
        assertFalse(OpenRouterHttps.allowed("POST",OpenRouterClient.KEY,KEY,"{}"));
    }
    @Test public void chargedOrWrongModelResponseLatchesBilling() throws Exception {
        setup();transport.answer=answer("example/paid","0",false);
        assertEquals(OpenRouterClient.Code.BILLING_UNVERIFIED,send().code);
        assertTrue(ledger.blocked);
        assertEquals(OpenRouterClient.Code.BILLING_BLOCKED,send().code);
        assertEquals(3,transport.endpoints.size());
    }
    @Test public void costMissingAndByokNeverAccepted() throws Exception {
        assertEquals(OpenRouterClient.Code.BILLING_UNVERIFIED,
                OpenRouterClient.parseAnswer("{\"model\":\""+FREE+"\"}",FREE).code);
        assertEquals(OpenRouterClient.Code.BILLING_UNVERIFIED,
                OpenRouterClient.parseAnswer(answer(FREE,"0.01",false),FREE).code);
        assertEquals(OpenRouterClient.Code.BILLING_UNVERIFIED,
                OpenRouterClient.parseAnswer(answer(FREE,"0",true),FREE).code);
    }
    @Test public void rateLimitNoRetryAndCooldown() throws Exception {
        setup();transport.chatStatus=429;
        assertEquals(OpenRouterClient.Code.RATE_LIMITED,send().code);
        assertEquals(3,transport.endpoints.size());assertTrue(ledger.cooldowns>0);
        assertEquals(OpenRouterClient.Code.POLICY_DENIED,send().code);
        assertEquals(3,transport.endpoints.size());
    }
    @Test public void errorAfterPostUnsettledCostLocksAndNoRetry() throws Exception {
        setup();transport.throwPost=true;
        assertEquals(OpenRouterClient.Code.BILLING_UNVERIFIED,send().code);
        assertTrue(ledger.blocked);assertEquals(3,transport.endpoints.size());
    }
    @Test public void cancelPostUnsettledCostLocksAndOfflineNoOutbound() throws Exception {
        setup();transport.cancelPost=true;
        assertEquals(OpenRouterClient.Code.CANCELLED,send().code);
        assertTrue(ledger.blocked);
        client.setEnabled(false,false);
        assertEquals(OpenRouterClient.Code.OFFLINE,client.refreshCatalog(true).code);
        assertEquals(3,transport.endpoints.size());
    }
    @Test public void noNetworkWhenKeyMissing() throws Exception {
        setup();
        assertEquals(OpenRouterClient.Code.NO_KEY,client.send(FREE,"hello","bad",ACCOUNT,true,true).code);
        assertEquals(1,transport.endpoints.size());
    }
}
