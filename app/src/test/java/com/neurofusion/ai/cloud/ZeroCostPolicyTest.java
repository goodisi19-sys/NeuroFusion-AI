package com.neurofusion.ai.cloud;

import org.junit.Test;
import java.math.BigDecimal;
import java.util.EnumSet;
import static org.junit.Assert.*;
import static com.neurofusion.ai.cloud.ZeroCostPolicy.*;

public final class ZeroCostPolicyTest {
    private static final String FREE = "vendor/model:free";
    private static final class FakeClock implements Clock {
        long now = 60_000;
        public long elapsedRealtimeMs() { return now; }
    }
    private static final class FakeAdapter implements Adapter {
        final Provider provider;
        int starts, cancels;
        AuthorizedRequest request;
        Cancellation token;
        Completion completion;
        FakeAdapter(Provider provider) { this.provider=provider; }
        public Provider provider() { return provider; }
        public Call start(AuthorizedRequest r, Cancellation t, Completion c) {
            starts++; request=r; token=t; completion=c; return () -> cancels++;
        }
        void done(Outcome status, long retry) { completion.complete(status,retry); }
    }
    private final FakeClock clock = new FakeClock();
    private final ZeroCostPolicy policy = new ZeroCostPolicy(clock);
    private final FakeAdapter or = new FakeAdapter(Provider.OPENROUTER);

    private void connect() {
        policy.setSettings(new Settings(false,true,EnumSet.allOf(Provider.class)));
    }
    private Request r(Provider p,String model,boolean consent) {
        return new Request(p,model,"account-A","Пример текста",128,consent,true);
    }
    private Evidence e(Provider p,String model,long timestamp,int quota, BigDecimal input,
                       boolean allFees, boolean confirmed, boolean verified) {
        return new Evidence(new Pricing(p,model,"account-A",timestamp,true,allFees,
                    input,BigDecimal.ZERO,BigDecimal.ZERO,BigDecimal.ZERO),
                new Account(p,"account-A",confirmed,verified,timestamp),
                new Quota(p,"account-A",model,timestamp,true,quota));
    }
    private Evidence good(int quota) {
        return e(Provider.OPENROUTER,FREE,clock.now,quota,BigDecimal.ZERO,true,true,true);
    }

    @Test public void initialOfflineBlocksEvenMetadata() {
        assertEquals(Reason.OFFLINE,policy.dispatch(r(Provider.OPENROUTER,FREE,true),good(5),or));
        assertEquals(Reason.OFFLINE,policy.metadataPermission(Provider.OPENROUTER,true));
        assertEquals(0,or.starts);
    }
    @Test public void noNetworkAndNoConsentDeny() {
        policy.setSettings(new Settings(false,false,EnumSet.allOf(Provider.class)));
        assertEquals(Reason.NO_NETWORK,policy.dispatch(r(Provider.OPENROUTER,FREE,true),good(5),or));
        connect();
        assertEquals(Reason.DISCLOSURE_DENIED,policy.dispatch(r(Provider.OPENROUTER,FREE,false),good(5),or));
        assertEquals(0,or.starts);
    }
    @Test public void scopedOptInNotAllProviders() {
        policy.setSettings(new Settings(false,true,EnumSet.of(Provider.GEMINI)));
        assertEquals(Reason.PROVIDER_NOT_ALLOWED,policy.dispatch(r(Provider.OPENROUTER,FREE,true),good(3),or));
        assertEquals(0,or.starts);
    }
    @Test public void paidAutoAndFallbackModelsRejected() {
        connect();
        for(String bad:new String[]{"vendor/paid","openrouter/auto","vendor/model:free,vendor/paid",
                                   "https://evil.example/model:free","vendor/model:free?x=1"}) {
            assertEquals(Reason.UNSAFE_MODEL,policy.dispatch(r(Provider.OPENROUTER,bad,true),good(5),or));
        }
        assertEquals(0,or.starts);
    }
    @Test public void observedZeroPricingAndEndpointOnly() {
        connect();
        assertEquals(Reason.ALLOWED,policy.dispatch(r(Provider.OPENROUTER,FREE,true),good(5),or));
        assertEquals(1,or.starts);
        assertEquals(Provider.OPENROUTER.fixedEndpoint,or.request.endpoint);
        assertEquals(FREE,or.request.model);
        assertFalse(or.request.allowFallback);
        assertFalse(or.request.allowTools);
        or.done(Outcome.SUCCESS,0);
    }
    @Test public void routerFreeAliasAllowedOnlyWithMetadata() {
        connect();
        String id="openrouter/free";
        assertEquals(Reason.PRICING_UNKNOWN,policy.preview(r(Provider.OPENROUTER,id,true),good(3)));
        Evidence exact=e(Provider.OPENROUTER,id,clock.now,3,BigDecimal.ZERO,true,true,true);
        assertEquals(Reason.ALLOWED,policy.preview(r(Provider.OPENROUTER,id,true),exact));
    }
    @Test public void priceUnknownMissingChargeAndNonzeroRejected() {
        connect();
        assertEquals(Reason.PRICING_UNKNOWN,policy.preview(r(Provider.OPENROUTER,FREE,true),null));
        assertEquals(Reason.PRICING_UNKNOWN,policy.preview(r(Provider.OPENROUTER,FREE,true),
                e(Provider.OPENROUTER,FREE,clock.now,5,null,true,true,true)));
        assertEquals(Reason.PRICING_UNKNOWN,policy.preview(r(Provider.OPENROUTER,FREE,true),
                e(Provider.OPENROUTER,FREE,clock.now,5,BigDecimal.ZERO,false,true,true)));
        assertEquals(Reason.NONZERO_PRICE,policy.preview(r(Provider.OPENROUTER,FREE,true),
                e(Provider.OPENROUTER,FREE,clock.now,5,new BigDecimal("0.000000001"),true,true,true)));
        assertEquals(0,or.starts);
    }
    @Test public void staleFutureAndUnverifiedPriceDeny() {
        connect(); Evidence old=good(5);
        clock.now+=PRICE_TTL_MS+1;
        assertEquals(Reason.PRICING_STALE,policy.preview(r(Provider.OPENROUTER,FREE,true),old));
        Evidence future=e(Provider.OPENROUTER,FREE,clock.now+1,5,BigDecimal.ZERO,true,true,true);
        assertEquals(Reason.PRICING_STALE,policy.preview(r(Provider.OPENROUTER,FREE,true),future));
        Pricing notObserved=new Pricing(Provider.OPENROUTER,FREE,"account-A",clock.now,false,true,
                BigDecimal.ZERO,BigDecimal.ZERO,BigDecimal.ZERO,BigDecimal.ZERO);
        assertEquals(Reason.PRICING_UNKNOWN,policy.preview(r(Provider.OPENROUTER,FREE,true),
                new Evidence(notObserved,good(5).account,good(5).quota)));
    }
    @Test public void accountMustBeSeparatelyVerifiedForGeminiAndGroq() {
        connect();
        for(Provider p:new Provider[]{Provider.GEMINI,Provider.GROQ}) {
            String id=p==Provider.GEMINI?"gemini-test":"vendor/test";
            assertEquals(Reason.FREE_ACCOUNT_UNVERIFIED,policy.preview(r(p,id,true),
                    e(p,id,clock.now,5,BigDecimal.ZERO,true,true,false)));
            assertEquals(Reason.FREE_ACCOUNT_UNVERIFIED,policy.preview(r(p,id,true),
                    e(p,id,clock.now,5,BigDecimal.ZERO,true,false,true)));
            assertEquals(Reason.ALLOWED,policy.preview(r(p,id,true),
                    e(p,id,clock.now,5,BigDecimal.ZERO,true,true,true)));
        }
    }
    @Test public void quotaUnknownExpiredEmpty() {
        connect(); Evidence evidence=good(5);
        assertEquals(Reason.QUOTA_UNKNOWN,policy.preview(r(Provider.OPENROUTER,FREE,true),
                new Evidence(evidence.price,evidence.account,null)));
        assertEquals(Reason.QUOTA_EXHAUSTED,policy.preview(r(Provider.OPENROUTER,FREE,true),good(0)));
        clock.now+=QUOTA_TTL_MS+1;
        assertEquals(Reason.QUOTA_UNKNOWN,policy.preview(r(Provider.OPENROUTER,FREE,true),evidence));
    }
    @Test public void reusedQuotaCannotBeSpentTwice() {
        connect(); Evidence one=good(1);
        assertEquals(Reason.ALLOWED,policy.dispatch(r(Provider.OPENROUTER,FREE,true),one,or));
        or.done(Outcome.SUCCESS,0);
        assertEquals(Reason.QUOTA_EXHAUSTED,policy.dispatch(r(Provider.OPENROUTER,FREE,true),one,or));
        assertEquals(1,or.starts);
    }
    @Test public void staleQuotaCannotResetBySwitchingModel() {
        connect(); Evidence one=good(1);
        policy.dispatch(r(Provider.OPENROUTER,FREE,true),one,or); or.done(Outcome.SUCCESS,0);
        String other="vendor/other:free";
        Evidence oldScope=e(Provider.OPENROUTER,other,clock.now,10,BigDecimal.ZERO,true,true,true);
        assertEquals(Reason.QUOTA_UNKNOWN,policy.preview(r(Provider.OPENROUTER,other,true),oldScope));
    }
    @Test public void localMinuteLimitAcrossProviders() {
        connect(); Evidence many=good(20);
        for(int i=0;i<MAX_REQUESTS_PER_MINUTE;i++){
            assertEquals(Reason.ALLOWED,policy.dispatch(r(Provider.OPENROUTER,FREE,true),many,or));
            or.done(Outcome.SUCCESS,0);
        }
        assertEquals(Reason.LOCAL_LIMIT,policy.preview(r(Provider.OPENROUTER,FREE,true),many));
        assertEquals(Reason.LOCAL_LIMIT,policy.preview(r(Provider.GROQ,"vendor/test",true),
                e(Provider.GROQ,"vendor/test",clock.now,20,BigDecimal.ZERO,true,true,true)));
        assertEquals(MAX_REQUESTS_PER_MINUTE,or.starts);
    }
    @Test public void dailyLimitCannotResetOnNewProviderMetadata() {
        connect();
        for(int i=0;i<MAX_REQUESTS_PER_DAY;i++){
            assertEquals(Reason.ALLOWED,policy.dispatch(r(Provider.OPENROUTER,FREE,true),good(20),or));
            or.done(Outcome.SUCCESS,0); clock.now+=61_000;
        }
        assertEquals(Reason.LOCAL_LIMIT,policy.preview(r(Provider.OPENROUTER,FREE,true),good(20)));
    }
    @Test public void rateLimitNoRetryStormAndCooldown() {
        connect(); policy.dispatch(r(Provider.OPENROUTER,FREE,true),good(5),or);
        or.done(Outcome.RATE_LIMITED,120_000);
        assertEquals(Reason.COOLING_DOWN,policy.dispatch(r(Provider.OPENROUTER,FREE,true),good(5),or));
        assertEquals(1,or.starts);
        clock.now+=120_001;
        assertEquals(Reason.ALLOWED,policy.preview(r(Provider.OPENROUTER,FREE,true),good(5)));
    }
    @Test public void billingErrorFailsClosedAndNoAutomaticFallback() {
        connect(); policy.dispatch(r(Provider.OPENROUTER,FREE,true),good(5),or);
        or.done(Outcome.BILLING_ERROR,0);
        assertEquals(Reason.BILLING_BLOCKED,policy.dispatch(r(Provider.OPENROUTER,FREE,true),good(5),or));
        clock.now+=2_000_000;
        assertEquals(Reason.BILLING_BLOCKED,policy.preview(r(Provider.OPENROUTER,FREE,true),good(5)));
        assertEquals(1,or.starts);
    }
    @Test public void offlineTransitionCancelsAndStaleCallbackIgnored() {
        connect(); policy.dispatch(r(Provider.OPENROUTER,FREE,true),good(5),or);
        Completion old=or.completion;
        policy.setSettings(Settings.offline());
        assertTrue(or.token.isCancelled()); assertEquals(1,or.cancels);
        assertEquals(Reason.OFFLINE,policy.dispatch(r(Provider.OPENROUTER,FREE,true),good(5),or));
        connect(); old.complete(Outcome.ERROR,999_999);
        assertEquals(Reason.ALLOWED,policy.preview(r(Provider.OPENROUTER,FREE,true),good(5)));
    }
    @Test public void busyAndAdapterMismatchPreventExtraStarts() {
        connect();
        FakeAdapter wrong=new FakeAdapter(Provider.GROQ);
        assertEquals(Reason.ADAPTER_MISMATCH,policy.dispatch(r(Provider.OPENROUTER,FREE,true),good(5),wrong));
        assertEquals(0,wrong.starts);
        policy.dispatch(r(Provider.OPENROUTER,FREE,true),good(5),or);
        assertEquals(Reason.BUSY,policy.dispatch(r(Provider.OPENROUTER,FREE,true),good(5),or));
        policy.cancelActive();
        assertEquals(1,or.cancels);
    }
    @Test public void invalidInputAndNonTextDenied() {
        connect();
        for(Request bad:new Request[]{
                new Request(Provider.OPENROUTER,FREE,"account-A","test",513,true,true),
                new Request(Provider.OPENROUTER,FREE,"account-A","test",5,true,false),
                new Request(Provider.OPENROUTER,FREE,"account-A"," ",5,true,true)})
            assertEquals(Reason.INVALID_REQUEST,policy.dispatch(bad,good(5),or));
        assertEquals(0,or.starts);
    }
    @Test public void clockRollbackFailsClosed() {
        connect();
        policy.dispatch(r(Provider.OPENROUTER,FREE,true),good(5),or);
        or.done(Outcome.SUCCESS,0); clock.now--;
        assertEquals(Reason.CLOCK_INVALID,policy.preview(r(Provider.OPENROUTER,FREE,true),good(5)));
    }
    @Test public void routerNeverOverridesOfflineOrConsent() {
        assertEquals(RoutingHeuristics.Preference.LOCAL,
                RoutingHeuristics.choose(true,true,true,true,true,true,true,5,0.2,0.9));
        assertEquals(RoutingHeuristics.Preference.UNAVAILABLE,
                RoutingHeuristics.choose(false,true,false,true,false,false,false,80,0.2,0.9));
        assertEquals(RoutingHeuristics.Preference.CONSIDER_CLOUD,
                RoutingHeuristics.choose(true,true,true,true,false,false,false,80,0.2,0.9));
        assertEquals(RoutingHeuristics.Preference.LOCAL,
                RoutingHeuristics.choose(true,true,true,true,false,false,false,80,Double.NaN,0.9));
    }
}
