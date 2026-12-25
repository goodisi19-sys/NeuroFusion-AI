package com.neurofusion.ai.cloud;

import android.content.Context;
import android.os.SystemClock;

/** Creates a per-screen client while keeping the HTTPS transport package-private. */
public final class AndroidCloudClient {
    private AndroidCloudClient() {}
    public static OpenRouterClient create(Context context) {
        return new OpenRouterClient(SystemClock::elapsedRealtime, new OpenRouterHttps(),new PersistentCloudLedger(context.getApplicationContext()));
    }
}
