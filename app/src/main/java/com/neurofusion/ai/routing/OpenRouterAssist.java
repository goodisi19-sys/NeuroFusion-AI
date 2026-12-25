package com.neurofusion.ai.routing;

import com.neurofusion.ai.cloud.OpenRouterClient;
import java.util.List;

/** Real OpenRouter transport bridge, using existing fail-closed client unchanged.
 * Dedicated client per chat owner; callers must not use it concurrently outside this port.
 * Credentials are read only after route consent; implementation must use secure key storage.
 */
public final class OpenRouterAssist implements AdaptiveRouter.Cloud {
    public interface CredentialsSource {
        Credentials read() throws Exception;
    }
    public static final class Credentials {
        public final String apiKey,accountRef;
        public Credentials(String apiKey,String accountRef){this.apiKey=apiKey;this.accountRef=accountRef;}
    }
    private final OpenRouterClient client;
    private final CredentialsSource credentials;
    public OpenRouterAssist(OpenRouterClient client,CredentialsSource credentials) {
        if(client==null || credentials==null)throw new IllegalArgumentException();
        this.client=client;this.credentials=credentials;
    }
    @Override public synchronized AdaptiveRouter.CloudOutcome assist(String prompt,String model,
                AdaptiveRouter.Network network,AdaptiveRouter.Cancel cancel) {
        if(cancel==null || cancel.cancelled())return fail(OpenRouterClient.Code.CANCELLED);
        if(!AdaptiveRouter.online(network))return fail(OpenRouterClient.Code.OFFLINE);
        if(!AdaptiveRouter.freeModel(model) || !AdaptiveRouter.validPrompt(prompt))
            return fail(OpenRouterClient.Code.INVALID_REQUEST);
        // Router already consumed exact per-query disclosure. The source must not trigger network.
        Credentials c;
        try{c=credentials.read();}catch(Exception e){return fail(OpenRouterClient.Code.NO_KEY);}
        if(c==null || !OpenRouterClient.validApiKey(c.apiKey) || c.accountRef==null || c.accountRef.isEmpty())
            return fail(OpenRouterClient.Code.NO_KEY);
        Runnable stop=()->client.setEnabled(false,false);
        try {
            if(cancel.cancelled())return fail(OpenRouterClient.Code.CANCELLED);
            if(!AdaptiveRouter.online(network))return fail(OpenRouterClient.Code.OFFLINE);
            client.setEnabled(true,true);
            cancel.attach(stop);
            if(cancel.cancelled())return fail(OpenRouterClient.Code.CANCELLED);
            if(!AdaptiveRouter.online(network))return fail(OpenRouterClient.Code.OFFLINE);
            if(!client.isFreshFreeModel(model)){
                OpenRouterClient.Result<List<String>> catalog=client.refreshCatalog(true);
                if(cancel.cancelled())return fail(OpenRouterClient.Code.CANCELLED);
                if(catalog.code!=OpenRouterClient.Code.OK)return fail(catalog.code);
                if(catalog.value==null || !catalog.value.contains(model))return fail(OpenRouterClient.Code.MODEL_NOT_ALLOWED);
            }
            if(!AdaptiveRouter.online(network))return fail(OpenRouterClient.Code.OFFLINE);
            if(cancel.cancelled())return fail(OpenRouterClient.Code.CANCELLED);
            // Original user prompt only: no local transcript, draft, history, third-party instructions.
            OpenRouterClient.Result<String> result=client.send(model,prompt,c.apiKey,c.accountRef,true,true);
            return AdaptiveRouter.CloudOutcome.of(result.code,result.value);
        } finally {
            client.setEnabled(false,false);
            cancel.detach(stop);
        }
    }
    private static AdaptiveRouter.CloudOutcome fail(OpenRouterClient.Code c) {
        return AdaptiveRouter.CloudOutcome.of(c,"");
    }
}
