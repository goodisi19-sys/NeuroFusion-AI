package com.neurofusion.ai.cloud;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import okhttp3.Authenticator;
import okhttp3.Call;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okhttp3.ResponseBody;
import org.json.JSONObject;

/** Fixed HTTPS one-time authorization exchange, separate from inference endpoints.
 * Never follows redirects, retries, or sends an existing API key. */
public final class OpenRouterOAuthHttps implements OpenRouterPkce.Exchange {
    private static final int MAX_BYTES=65_536;
    private static final MediaType JSON=MediaType.get("application/json");
    private final AtomicBoolean exchanged=new AtomicBoolean();
    private final OkHttpClient client;
    public OpenRouterOAuthHttps(){
        client=new OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
            .retryOnConnectionFailure(false).authenticator(Authenticator.NONE).proxyAuthenticator(Authenticator.NONE)
            .protocols(Collections.singletonList(Protocol.HTTP_1_1))
            .connectTimeout(10,TimeUnit.SECONDS).readTimeout(20,TimeUnit.SECONDS)
            .writeTimeout(10,TimeUnit.SECONDS).callTimeout(35,TimeUnit.SECONDS)
            .build();
    }
    boolean oneShotNoRedirectPolicy(){return !client.followRedirects() && !client.followSslRedirects() && !client.retryOnConnectionFailure();}
    static boolean validPayload(String payload){
        try {
            if(payload==null || payload.length()>4096)return false;
            JSONObject j=new JSONObject(payload);
            return j.length()==3 && j.get("code") instanceof String &&
                j.getString("code").matches("[-A-Za-z0-9._~+/=]{1,2048}") &&
                j.get("code_verifier") instanceof String &&
                j.getString("code_verifier").matches("[A-Za-z0-9_-]{43}") &&
                "S256".equals(j.get("code_challenge_method"));
        }catch(Exception e){return false;}
    }
    public String exchange(String body,OpenRouterClient.Abort abort)throws Exception {
        if(abort==null || abort.cancelled() || !validPayload(body) || !exchanged.compareAndSet(false,true))
            throw new IOException("OAuth denied");
        // Deny any internal second network exchange as defense-in-depth against retries/auth.
        AtomicBoolean networkOnce=new AtomicBoolean();
        OkHttpClient one=client.newBuilder().addNetworkInterceptor(chain->{
            if(!networkOnce.compareAndSet(false,true) || !OpenRouterPkce.EXCHANGE.equals(chain.request().url().toString()) ||
                !"POST".equals(chain.request().method()) || abort.cancelled())throw new IOException("OAuth exchange denied");
            return chain.proceed(chain.request());
        }).build();
        Request request=new Request.Builder().url(OpenRouterPkce.EXCHANGE)
            .header("Accept","application/json").header("Connection","close")
            .post(RequestBody.create(body,JSON)).build();
        Call call=one.newCall(request);
        abort.hook(call::cancel);
        try(Response r=call.execute()){
            if(abort.cancelled() || r.code()<200 || r.code()>=300)throw new IOException("OAuth exchange rejected");
            ResponseBody b=r.body();
            if(b==null || b.contentLength()>MAX_BYTES)throw new IOException("OAuth response limit");
            ByteArrayOutputStream bytes=new ByteArrayOutputStream();
            try(InputStream in=b.byteStream()){
                byte[] buffer=new byte[4096];int n;
                while((n=in.read(buffer))!=-1) {
                    if(abort.cancelled() || bytes.size()+n>MAX_BYTES)throw new IOException("OAuth response rejected");
                    bytes.write(buffer,0,n);
                }
            }
            JSONObject j=new JSONObject(new String(bytes.toByteArray(),StandardCharsets.UTF_8));
            Object key=j.opt("key");
            if(!(key instanceof String) || !OpenRouterClient.validApiKey((String)key))throw new IOException("OAuth invalid key");
            return (String)key;
        }finally{abort.hook(null);}
    }
}
