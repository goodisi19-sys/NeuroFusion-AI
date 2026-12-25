package com.neurofusion.ai.cloud;

/**
 * Provisional routing preference only. This class cannot grant cloud access,
 * allocate network quota, start a transport, or claim calibrated confidence.
 * Local fallback means offline execution, not another cloud request.
 */
public final class RoutingHeuristics {
    private RoutingHeuristics() {}
    public enum Preference { LOCAL, CONSIDER_CLOUD, UNAVAILABLE }
    public static Preference choose(boolean localAvailable, boolean cloudOptIn,
                                    boolean disclosureConsent, boolean networkAvailable,
                                    boolean offline, boolean thermalSevere,
                                    boolean memoryLow, int batteryPct,
                                    double confidence, double complexity) {
        if (offline || !networkAvailable || !cloudOptIn || !disclosureConsent)
            return localAvailable ? Preference.LOCAL : Preference.UNAVAILABLE;
        if (!localAvailable) return Preference.CONSIDER_CLOUD;
        // Invalid scores must not escalate merely because they are unknown.
        if (!Double.isFinite(confidence) || !Double.isFinite(complexity) ||
            confidence < 0 || confidence > 1 || complexity < 0 || complexity > 1 ||
            batteryPct < 0 || batteryPct > 100) return Preference.LOCAL;
        if (thermalSevere || memoryLow || batteryPct <= 15 ||
                (complexity >= 0.75 && confidence <= 0.55)) return Preference.CONSIDER_CLOUD;
        return Preference.LOCAL;
    }
}
