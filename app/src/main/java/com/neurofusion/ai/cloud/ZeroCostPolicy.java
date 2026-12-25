package com.neurofusion.ai.cloud;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.Collections;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Fail-closed policy for future cloud adapters. No transport, API calls or credentials.
 * Only dispatch() may mint an AuthorizedRequest. Real adapters must honor cancellation
 * before each network send, use the fixed host/model, and not retry or follow redirects.
 */
public final class ZeroCostPolicy {
    public enum Provider {
        OPENROUTER("https://openrouter.ai/api/v1/chat/completions"),
        GEMINI("https://generativelanguage.googleapis.com/v1beta/models/"),
        GROQ("https://api.groq.com/openai/v1/chat/completions");
        public final String fixedEndpoint;
        Provider(String endpoint) { fixedEndpoint = endpoint; }
    }

    public enum Reason {
        ALLOWED, OFFLINE, NO_NETWORK, DISCLOSURE_DENIED, PROVIDER_NOT_ALLOWED,
        UNSAFE_MODEL, PRICING_UNKNOWN, PRICING_STALE, NONZERO_PRICE,
        FREE_ACCOUNT_UNVERIFIED, QUOTA_UNKNOWN, QUOTA_EXHAUSTED,
        LOCAL_LIMIT, COOLING_DOWN, BILLING_BLOCKED, BUSY, CANCELLED, INVALID_REQUEST,
        ADAPTER_MISMATCH, ADAPTER_ERROR, CLOCK_INVALID
    }

    public enum Outcome { SUCCESS, CANCELLED, ERROR, RATE_LIMITED, BILLING_ERROR }
    public static final long PRICE_TTL_MS = 5 * 60_000L;
    public static final long QUOTA_TTL_MS = 60_000L;
    public static final long ACCOUNT_TTL_MS = 5 * 60_000L;
    public static final int MAX_REQUESTS_PER_MINUTE = 2;
    public static final int MAX_REQUESTS_PER_DAY = 20;
    public static final int MAX_INPUT_UTF8_BYTES = 4096;
    public static final int MAX_OUTPUT_TOKENS = 512;
    private static final long MINUTE = 60_000L;
    private static final long DAY = 24 * 60 * MINUTE;
    private static final long ERROR_COOLDOWN = MINUTE;

    /** Offline default. Enabled providers reflect explicit user opt-in, never a guess. */
    public static final class Settings {
        public final boolean offline;
        public final boolean networkAvailable;
        private final Set<Provider> allowed;
        public Settings(boolean offline, boolean networkAvailable, Set<Provider> allowed) {
            this.offline = offline;
            this.networkAvailable = networkAvailable;
            Set<Provider> copy = allowed == null || allowed.isEmpty()
                    ? EnumSet.noneOf(Provider.class) : EnumSet.copyOf(allowed);
            this.allowed = Collections.unmodifiableSet(copy);
        }
        public static Settings offline() {
            return new Settings(true, false, Collections.emptySet());
        }
        public boolean allows(Provider provider) { return allowed.contains(provider); }
    }

    /**
     * Prompt is held only in memory and never included in an error message.
     * accountRef is an opaque local account ID, NOT an API key/fingerprint.
     * disclosureConsent must be granted for this specific text and chosen provider.
     */
    public static final class Request {
        public final Provider provider;
        public final String model;
        public final String accountRef;
        private final String prompt;
        public final int maxOutputTokens;
        public final boolean disclosureConsent;
        public final boolean textOnly;
        public Request(Provider provider, String model, String accountRef, String prompt,
                       int maxOutputTokens, boolean disclosureConsent, boolean textOnly) {
            this.provider = provider;
            this.model = model;
            this.accountRef = accountRef;
            this.prompt = prompt;
            this.maxOutputTokens = maxOutputTokens;
            this.disclosureConsent = disclosureConsent;
            this.textOnly = textOnly;
        }
    }

    /**
     * Trusted adapter metadata, not arbitrary user text. All known billable text fields
     * must be checked, including hidden fee / reasoning pricing; null is unknown.
     * "allTextFeesKnown" is false when a provider schema cannot prove zero exposure.
     * Never infer zero solely from a model suffix or a user-entered price.
     */
    public static final class Pricing {
        public final Provider provider;
        public final String model;
        public final String accountRef;
        public final long observedAtMs;
        public final boolean observedFromProvider;
        public final boolean allTextFeesKnown;
        public final BigDecimal input, output, requestFee, reasoningFee;
        public Pricing(Provider provider, String model, String accountRef, long observedAtMs,
                       boolean observedFromProvider, boolean allTextFeesKnown,
                       BigDecimal input, BigDecimal output, BigDecimal requestFee,
                       BigDecimal reasoningFee) {
            this.provider = provider;
            this.model = model;
            this.accountRef = accountRef;
            this.observedAtMs = observedAtMs;
            this.observedFromProvider = observedFromProvider;
            this.allTextFeesKnown = allTextFeesKnown;
            this.input = input;
            this.output = output;
            this.requestFee = requestFee;
            this.reasoningFee = reasoningFee;
        }
    }

    /** Separate opt-in + provider-verified free-account status. Self-attestation alone is insufficient. */
    public static final class Account {
        public final Provider provider;
        public final String accountRef;
        public final boolean userConfirmedFreeTier;
        public final boolean providerVerifiedFreeTier;
        public final long verifiedAtMs;
        public Account(Provider provider, String accountRef, boolean userConfirmedFreeTier,
                       boolean providerVerifiedFreeTier, long verifiedAtMs) {
            this.provider = provider;
            this.accountRef = accountRef;
            this.userConfirmedFreeTier = userConfirmedFreeTier;
            this.providerVerifiedFreeTier = providerVerifiedFreeTier;
            this.verifiedAtMs = verifiedAtMs;
        }
    }

    /** Independently observed remote free request allowance; conservative local caps also apply. */
    public static final class Quota {
        public final Provider provider;
        public final String accountRef;
        public final String model;
        public final long observedAtMs;
        public final boolean verified;
        public final int remainingRequests;
        public Quota(Provider provider, String accountRef, String model, long observedAtMs,
                     boolean verified, int remainingRequests) {
            this.provider = provider;
            this.accountRef = accountRef;
            this.model = model;
            this.observedAtMs = observedAtMs;
            this.verified = verified;
            this.remainingRequests = remainingRequests;
        }
    }

    public static final class Evidence {
        public final Pricing price;
        public final Account account;
        public final Quota quota;
        public Evidence(Pricing price, Account account, Quota quota) {
            this.price = price;
            this.account = account;
            this.quota = quota;
        }
    }

    /** For this exact call only. No fallback model, tools, images, search, or paid options. */
    public static final class AuthorizedRequest {
        public final Provider provider;
        public final String endpoint;
        public final String model;
        public final String accountRef;
        public final String prompt;
        public final int maxOutputTokens;
        public final boolean allowFallback = false;
        public final boolean allowTools = false;
        private AuthorizedRequest(Request request) {
            provider = request.provider;
            endpoint = provider.fixedEndpoint;
            model = request.model;
            accountRef = request.accountRef;
            prompt = request.prompt;
            maxOutputTokens = request.maxOutputTokens;
        }
    }

    /** Adapters implement a single non-blocking attempt; cancellation must reach HTTP transport. */
    public interface Adapter {
        Provider provider();
        Call start(AuthorizedRequest request, Cancellation cancellation, Completion completion);
    }
    public interface Call { void cancel(); }
    public interface Completion { void complete(Outcome outcome, long retryAfterMs); }
    public interface Clock { long elapsedRealtimeMs(); }

    public static final class Cancellation {
        private final AtomicBoolean cancelled = new AtomicBoolean(false);
        public boolean isCancelled() { return cancelled.get(); }
        private void cancel() { cancelled.set(true); }
    }

    private static final class QuotaState {
        long observedAt;
        int remaining;
        QuotaState(long observedAt, int remaining) {
            this.observedAt = observedAt;
            this.remaining = remaining;
        }
    }

    private static final class Active {
        final Provider provider;
        final Cancellation cancellation = new Cancellation();
        Call call;
        Active(Provider provider) { this.provider = provider; }
    }

    private final Clock clock;
    private Settings settings = Settings.offline();
    // Global device cap plus per-provider cooldown; switching model/provider cannot evade it.
    private final ArrayDeque<Long> attempts = new ArrayDeque<>();
    private final Map<Provider,Long> cooldownUntil = new EnumMap<>(Provider.class);
    private final Set<Provider> billingBlocked = EnumSet.noneOf(Provider.class);
    // Provider/account/model-specific observations. Bound cache to avoid unbounded keys.
    private final Map<Provider,QuotaState> quotaState = new EnumMap<>(Provider.class);
    private final Map<Provider,String> quotaAccounts = new EnumMap<>(Provider.class);
    private final Map<Provider,String> quotaModels = new EnumMap<>(Provider.class);
    private long lastClock = -1;
    private Active active;

    public ZeroCostPolicy(Clock clock) { this.clock = Objects.requireNonNull(clock); }

    /**
     * Revokes active transport if offline/network/provider consent changed.
     * Cancellation is cooperative; a request already sent cannot be recalled.
     */
    public synchronized void setSettings(Settings next) {
        settings = Objects.requireNonNull(next);
        if (active != null && (next.offline || !next.networkAvailable || !next.allows(active.provider))) {
            cancelActive();
        }
    }

    /** For catalog/quota metadata reads only. No prompt, credentials, or network is sent here. */
    public synchronized Reason metadataPermission(Provider provider, boolean disclosureConsent) {
        if (settings.offline) return Reason.OFFLINE;
        if (!settings.networkAvailable) return Reason.NO_NETWORK;
        if (provider == null || !settings.allows(provider)) return Reason.PROVIDER_NOT_ALLOWED;
        if (!disclosureConsent) return Reason.DISCLOSURE_DENIED;
        if (billingBlocked.contains(provider)) return Reason.BILLING_BLOCKED;
        long now = clock.elapsedRealtimeMs();
        if (now < 0 || now < lastClock) return Reason.CLOCK_INVALID;
        if (now < cooldownUntil.getOrDefault(provider,0L)) return Reason.COOLING_DOWN;
        return Reason.ALLOWED;
    }

    private static boolean fresh(long now, long then, long ttl) {
        return then >= 0 && then <= now && now - then <= ttl;
    }
    private static boolean validId(String id) {
        return id != null && id.length() > 0 && id.length() <= 150 &&
                id.matches("[a-zA-Z0-9._:/-]+");
    }
    private static boolean zero(BigDecimal value) {
        return value != null && value.compareTo(BigDecimal.ZERO) == 0;
    }
    private static boolean legalModel(Provider provider, String model) {
        if (!validId(model)) return false;
        if (provider == Provider.OPENROUTER)
            return model.equals("openrouter/free") ||
                    model.matches("[A-Za-z0-9._-]+/[A-Za-z0-9._-]+:free");
        // No "auto", URL, fallback model list, suffixes or arbitrary routes.
        if (provider == Provider.GEMINI)
            return model.matches("gemini-[A-Za-z0-9._-]+");
        return model.matches("[A-Za-z0-9._-]+(?:/[A-Za-z0-9._-]+)?")
                && !model.equalsIgnoreCase("auto");
    }

    private Reason evaluate(Request request, Evidence evidence, long now) {
        if (settings.offline) return Reason.OFFLINE;
        if (!settings.networkAvailable) return Reason.NO_NETWORK;
        if (now < 0 || now < lastClock) return Reason.CLOCK_INVALID;
        if (request == null || request.provider == null) return Reason.INVALID_REQUEST;
        if (!request.disclosureConsent) return Reason.DISCLOSURE_DENIED;
        if (!settings.allows(request.provider)) return Reason.PROVIDER_NOT_ALLOWED;
        if (billingBlocked.contains(request.provider)) return Reason.BILLING_BLOCKED;
        if (!legalModel(request.provider, request.model)) return Reason.UNSAFE_MODEL;
        if (!request.textOnly || request.accountRef == null || !validId(request.accountRef) ||
                request.prompt == null || request.prompt.trim().isEmpty() ||
                request.prompt.getBytes(StandardCharsets.UTF_8).length > MAX_INPUT_UTF8_BYTES ||
                request.maxOutputTokens <= 0 || request.maxOutputTokens > MAX_OUTPUT_TOKENS)
            return Reason.INVALID_REQUEST;
        if (active != null) return Reason.BUSY;

        Pricing p = evidence == null ? null : evidence.price;
        if (p == null || !p.observedFromProvider || !p.allTextFeesKnown ||
                p.provider != request.provider || !request.model.equals(p.model) ||
                !request.accountRef.equals(p.accountRef) ||
                p.input == null || p.output == null || p.requestFee == null || p.reasoningFee == null)
            return Reason.PRICING_UNKNOWN;
        if (!fresh(now, p.observedAtMs, PRICE_TTL_MS)) return Reason.PRICING_STALE;
        if (!zero(p.input) || !zero(p.output) || !zero(p.requestFee) || !zero(p.reasoningFee))
            return Reason.NONZERO_PRICE;

        if (request.provider != Provider.OPENROUTER) {
            Account a = evidence.account;
            if (a == null || a.provider != request.provider || !request.accountRef.equals(a.accountRef) ||
                    !a.userConfirmedFreeTier || !a.providerVerifiedFreeTier ||
                    !fresh(now, a.verifiedAtMs, ACCOUNT_TTL_MS))
                return Reason.FREE_ACCOUNT_UNVERIFIED;
        }
        Quota q = evidence.quota;
        if (q == null || !q.verified || q.provider != request.provider ||
                !request.accountRef.equals(q.accountRef) || !request.model.equals(q.model) ||
                !fresh(now, q.observedAtMs, QUOTA_TTL_MS) || q.remainingRequests < 0)
            return Reason.QUOTA_UNKNOWN;
        if (q.remainingRequests == 0) return Reason.QUOTA_EXHAUSTED;
        QuotaState state = quotaState.get(request.provider);
        boolean sameScope = request.accountRef.equals(quotaAccounts.get(request.provider)) &&
                request.model.equals(quotaModels.get(request.provider));
        if (state != null && q.observedAtMs <= state.observedAt) {
            // Swapping models/accounts with old snapshots cannot replenish quota.
            if (!sameScope || q.observedAtMs < state.observedAt) return Reason.QUOTA_UNKNOWN;
            if (state.remaining <= 0) return Reason.QUOTA_EXHAUSTED;
        }
        if (now < cooldownUntil.getOrDefault(request.provider, 0L)) return Reason.COOLING_DOWN;
        while (!attempts.isEmpty() && now - attempts.peekFirst() >= DAY) attempts.removeFirst();
        if (attempts.size() >= MAX_REQUESTS_PER_DAY) return Reason.LOCAL_LIMIT;
        int minuteCount = 0;
        for (Long timestamp : attempts) if (now - timestamp < MINUTE) minuteCount++;
        if (minuteCount >= MAX_REQUESTS_PER_MINUTE) return Reason.LOCAL_LIMIT;
        return Reason.ALLOWED;
    }

    /** Preview cannot mint a permit or consume quota. */
    public synchronized Reason preview(Request request, Evidence evidence) {
        return evaluate(request, evidence, clock.elapsedRealtimeMs());
    }

    /**
     * Only call time gate: evaluates settings and evidence again, reserves the attempt
     * before handing prompt to the exact adapter. Never invokes a backup provider.
     */
    public synchronized Reason dispatch(Request request, Evidence evidence, Adapter adapter) {
        long now = clock.elapsedRealtimeMs();
        Reason allowed = evaluate(request, evidence, now);
        if (allowed != Reason.ALLOWED) return allowed;
        if (adapter == null || adapter.provider() != request.provider) return Reason.ADAPTER_MISMATCH;
        lastClock = now;
        attempts.addLast(now);
        Quota q = evidence.quota;
        QuotaState state = quotaState.get(request.provider);
        if (state == null || q.observedAtMs > state.observedAt) {
            state = new QuotaState(q.observedAtMs, q.remainingRequests);
            quotaState.put(request.provider, state);
            quotaAccounts.put(request.provider, request.accountRef);
            quotaModels.put(request.provider, request.model);
        } else {
            // Never replenish a reused snapshot; accept conservative lower observation.
            state.remaining = Math.min(state.remaining, q.remainingRequests);
        }
        state.remaining--;
        Active attempt = new Active(request.provider);
        active = attempt;
        try {
            Call call = adapter.start(new AuthorizedRequest(request), attempt.cancellation,
                    (outcome, retryAfterMs) -> finish(attempt, outcome, retryAfterMs));
            if (call == null) {
                finish(attempt, Outcome.ERROR, 0);
                return Reason.ADAPTER_ERROR;
            }
            if (active == attempt) attempt.call = call;
            else if (attempt.cancellation.isCancelled()) call.cancel();
            return Reason.ALLOWED;
        } catch (RuntimeException error) {
            // Do not log exceptions that might contain credentials or prompt text.
            finish(attempt, Outcome.ERROR, 0);
            return Reason.ADAPTER_ERROR;
        }
    }

    private synchronized void finish(Active attempt, Outcome outcome, long retryAfterMs) {
        // Ignore stale callbacks after cancellation or newer attempts.
        if (active != attempt) return;
        active = null;
        long now = clock.elapsedRealtimeMs();
        now = Math.max(lastClock, now);
        if (outcome == Outcome.BILLING_ERROR) billingBlocked.add(attempt.provider);
        if (outcome == null || outcome == Outcome.ERROR || outcome == Outcome.RATE_LIMITED ||
                outcome == Outcome.BILLING_ERROR) {
            long base = outcome == Outcome.BILLING_ERROR ? 30 * MINUTE : ERROR_COOLDOWN;
            // Do not auto-retry. Respect remote wait, capped at 24h against overflow.
            long wait = Math.max(base, Math.min(DAY, Math.max(0, retryAfterMs)));
            cooldownUntil.put(attempt.provider, now > Long.MAX_VALUE - wait ? Long.MAX_VALUE : now + wait);
        }
    }

    public synchronized void cancelActive() {
        Active old = active;
        if (old == null) return;
        active = null;
        old.cancellation.cancel();
        if (old.call != null) {
            try { old.call.cancel(); } catch (RuntimeException ignored) { /* no secret-bearing logs */ }
        }
        // Attempt not refunded: a request might already have reached the server.
    }
}
