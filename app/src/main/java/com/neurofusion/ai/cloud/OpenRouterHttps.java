package com.neurofusion.ai.cloud;

import okhttp3.Authenticator;
import okhttp3.Call;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.ResponseBody;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/** HTTPS single exchange, fixed destinations only. No cookie jar, auth challenge, redirects, or retries. */
final class OpenRouterHttps implements OpenRouterClient.Transport {
    private static final long MAX_CATALOG=4*1024*1024L;
    private static final long MAX_RESPONSE=256*1024L;
    private final OkHttpClient client=new OkHttpClient.Builder()
            .followRedirects(false).followSslRedirects(false)
            .retryOnConnectionFailure(false).authenticator(Authenticator.NONE)
            .proxyAuthenticator(Authenticator.NONE)
            .protocols(Collections.singletonList(Protocol.HTTP_1_1))
            .connectTimeout(10,TimeUnit.SECONDS).readTimeout(35,TimeUnit.SECONDS)
            .writeTimeout(10,TimeUnit.SECONDS).callTimeout(50,TimeUnit.SECONDS)
            .addNetworkInterceptor(chain->{
                AtomicBoolean once=chain.request().tag(AtomicBoolean.class);
                if(once==null || !once.compareAndSet(false,true))throw new IOException("Second exchange blocked");
                return chain.proceed(chain.request());
            }).build();

    static boolean allowed(String method,String endpoint,String key,String body) {
        if("GET".equals(method) && OpenRouterClient.MODELS.equals(endpoint))
            return key==null && body==null;
        if("GET".equals(method) && OpenRouterClient.KEY.equals(endpoint))
            return OpenRouterClient.validApiKey(key) && body==null;
        if("POST".equals(method) && OpenRouterClient.CHAT.equals(endpoint))
            return OpenRouterClient.validApiKey(key) && validBody(body);
        return false;
    }

    private static boolean validBody(String body) {
        if(body==null || body.length()>20_000)return false;
        try {
            org.json.JSONObject j=new org.json.JSONObject(body),p=j.getJSONObject("provider"),caps=p.getJSONObject("max_price");
            // Exactly the fields emitted by the authorized builder. Reject alternate routes/tools at wire boundary.
            if(j.length()!=6 || p.length()!=4 || caps.length()!=4 ||
                    !OpenRouterClient.exactFree(j.getString("model")) || !Boolean.FALSE.equals(j.opt("stream")) ||
                    !Boolean.FALSE.equals(p.opt("allow_fallbacks")) || !Boolean.TRUE.equals(p.opt("require_parameters")) ||
                    !"deny".equals(p.opt("data_collection")))return false;
            for(String field:new String[]{"prompt","completion","request","image"}) {
                Object value=caps.opt(field);if(!(value instanceof Number) ||
                        new java.math.BigDecimal(value.toString()).signum()!=0)return false;
            }
            org.json.JSONObject usage=j.getJSONObject("usage");
            if(usage.length()!=1 || !Boolean.TRUE.equals(usage.opt("include")))return false;
            org.json.JSONArray messages=j.getJSONArray("messages");
            if(messages.length()!=1)return false;
            org.json.JSONObject msg=messages.getJSONObject(0);
            if(msg.length()!=2 || !"user".equals(msg.opt("role")) || !(msg.opt("content") instanceof String))return false;
            String prompt=msg.getString("content");
            if(prompt.trim().isEmpty() || prompt.getBytes(StandardCharsets.UTF_8).length>ZeroCostPolicy.MAX_INPUT_UTF8_BYTES)return false;
            Object cap=j.opt("max_tokens");
            return cap instanceof Integer && (Integer)cap>0 && (Integer)cap<=ZeroCostPolicy.MAX_OUTPUT_TOKENS;
        }catch(Exception e){return false;}
    }

    @Override public OpenRouterClient.Response execute(String method,String endpoint,String key,String body,
                                                      OpenRouterClient.Abort abort) throws IOException {
        if(!allowed(method,endpoint,key,body) || abort==null || abort.cancelled())
            throw new IOException("Request prohibited");
        Request.Builder request=new Request.Builder().url(endpoint).header("Accept","application/json")
                .header("Connection","close").tag(AtomicBoolean.class,new AtomicBoolean(false));
        if(key!=null)request.header("Authorization","Bearer "+key);
        if("POST".equals(method))request.post(RequestBody.create(body,MediaType.get("application/json; charset=utf-8")));
        else request.get();
        Call call=client.newCall(request.build());
        abort.hook(call::cancel);
        try {
            if(abort.cancelled())throw new IOException("Cancelled");
            try(okhttp3.Response response=call.execute()) {
                int status=response.code();
                long retry=retryMs(response.header("Retry-After"));
                // Do not read arbitrary error body; it can echo prompt/key or provider internals.
                if(status!=200)return new OpenRouterClient.Response(status,"",retry);
                ResponseBody rb=response.body();
                if(rb==null)throw new IOException("Missing response");
                long max=OpenRouterClient.MODELS.equals(endpoint)?MAX_CATALOG:MAX_RESPONSE;
                if(rb.contentLength()>max)throw new IOException("Response too large");
                try(InputStream in=rb.byteStream();ByteArrayOutputStream out=new ByteArrayOutputStream()) {
                    byte[] chunk=new byte[8192];long total=0;int n;
                    while((n=in.read(chunk))!=-1) {
                        if(abort.cancelled())throw new IOException("Cancelled");
                        total+=n;if(total>max)throw new IOException("Response too large");
                        out.write(chunk,0,n);
                    }
                    return new OpenRouterClient.Response(status,new String(out.toByteArray(),StandardCharsets.UTF_8),retry);
                }
            }
        } finally {abort.hook(null);}
    }
    static long retryMs(String header) {
        if(header==null || header.length()>128)return 0;
        try{
            long seconds=Long.parseLong(header);
            if(seconds<=0)return 0;
            return Math.min(86_400L,seconds)*1000;
        }catch(NumberFormatException e){
            // HTTP-date is also legal Retry-After; malformed dates get policy default cooldown.
            try {
                long wait=java.time.ZonedDateTime.parse(header,java.time.format.DateTimeFormatter.RFC_1123_DATE_TIME)
                        .toInstant().toEpochMilli()-System.currentTimeMillis();
                return Math.max(0,Math.min(86_400_000L,wait));
            }catch(RuntimeException invalid){return 0;}
        }
    }
    // Testable configuration only, no network triggered.
    boolean redirectsEnabled(){return client.followRedirects() || client.followSslRedirects();}
    boolean retriesEnabled(){return client.retryOnConnectionFailure();}
}
