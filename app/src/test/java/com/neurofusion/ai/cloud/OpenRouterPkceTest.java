package com.neurofusion.ai.cloud;

import org.junit.Test;
import org.json.JSONObject;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.Socket;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.Assert.*;

public final class OpenRouterPkceTest {
    private static final String KEY="sk-or-v1-test-only-not-a-real-key-0000";
    private static Map<String,String> params(String url)throws Exception{
        Map<String,String> p=new HashMap<>();
        for(String pair:URI.create(url).getRawQuery().split("&")){
            String[] kv=pair.split("=",2);p.put(kv[0],URLDecoder.decode(kv[1],"UTF-8"));
        }
        return p;
    }
    private static String req(int port,String target){
        return "GET "+target+" HTTP/1.1\r\nHost: 127.0.0.1:"+port+"\r\nConnection: close\r\n\r\n";
    }
    private static String send(int port,String request)throws Exception{
        try(Socket s=new Socket(InetAddress.getByAddress(new byte[]{127,0,0,1}),port)){
            s.setSoTimeout(3000);s.getOutputStream().write(request.getBytes(StandardCharsets.US_ASCII));s.getOutputStream().flush();
            ByteArrayOutputStream out=new ByteArrayOutputStream();
            try(InputStream in=s.getInputStream()){byte[] b=new byte[1024];int n;while((n=in.read(b))!=-1)out.write(b,0,n);}
            return new String(out.toByteArray(),StandardCharsets.UTF_8);
        }
    }
    @Test public void s256Rfc7636VectorAndFreshRandomState()throws Exception{
        assertEquals("E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM",
                OpenRouterPkce.challenge("dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk"));
        try(OpenRouterPkce a=new OpenRouterPkce();OpenRouterPkce b=new OpenRouterPkce()){
            URI url=URI.create(a.authorizationUrl());Map<String,String> p=params(a.authorizationUrl());
            assertEquals("https",url.getScheme());assertEquals("openrouter.ai",url.getHost());assertEquals("/auth",url.getPath());
            assertEquals("http://127.0.0.1:"+a.port()+"/callback",p.get("callback_url"));
            assertEquals("S256",p.get("code_challenge_method"));assertEquals(43,p.get("state").length());
            assertNotEquals(p.get("state"),params(b.authorizationUrl()).get("state"));
            assertNotEquals(p.get("code_challenge"),params(b.authorizationUrl()).get("code_challenge"));
            assertFalse(p.containsKey("code_verifier"));assertFalse(p.containsKey("key"));assertFalse(p.containsKey("limit"));
        }
    }
    @Test public void exactCallbackStateHostMethodAndUniqueFields(){
        int port=31415;String state="abc";
        assertEquals("one",OpenRouterPkce.parseCallback(req(port,"/callback?code=one&state=abc"),port,state));
        for(String query:new String[]{"/callback?code=one","/callback?code=one&state=no","/callback?code=one&state=abc&state=abc",
                "/callback?code=one&state=abc&code=two","/callback?code=one&state=abc&extra=1",
                "/wrong?code=one&state=abc","/callback?code=%0A&state=abc","/callback?error=denied&state=abc"}){
            assertNull(query,OpenRouterPkce.parseCallback(req(port,query),port,state));
        }
        assertNull(OpenRouterPkce.parseCallback(req(port,"/callback?code=one&state=abc").replace("127.0.0.1:","evil:"),port,state));
        assertNull(OpenRouterPkce.parseCallback(req(port,"/callback?code=one&state=abc").replace("GET ","POST "),port,state));
        assertNull(OpenRouterPkce.parseCallback(req(port,"/callback?code=one&state=abc").replace("Connection:","Host: localhost:"+port+"\r\nConnection:"),port,state));
    }
    @Test public void actualLoopbackBadStateThenCorrectCodeOneExchangeNoDisclosure()throws Exception{
        ExecutorService worker=Executors.newSingleThreadExecutor();
        try(OpenRouterPkce session=new OpenRouterPkce(new SecureRandom(),5000)){
            int port=session.port();Map<String,String> p=params(session.authorizationUrl());
            AtomicInteger exchanges=new AtomicInteger();
            Future<OpenRouterPkce.Result> future=worker.submit(()->session.await((json,abort)->{
                assertFalse(abort.cancelled());JSONObject j=new JSONObject(json);
                assertEquals(3,j.length());assertEquals("auth-code",j.getString("code"));
                assertEquals(p.get("code_challenge"),OpenRouterPkce.challenge(j.getString("code_verifier")));
                assertEquals("S256",j.getString("code_challenge_method"));assertTrue(OpenRouterOAuthHttps.validPayload(json));
                exchanges.incrementAndGet();return KEY;
            },()->true));
            String bad=send(port,req(port,"/callback?code=bad&state=wrong"));
            assertTrue(bad.startsWith("HTTP/1.1 400"));assertEquals(0,exchanges.get());
            String ok=send(port,req(port,"/callback?code=auth-code&state="+p.get("state")));
            assertTrue(ok.startsWith("HTTP/1.1 200"));assertTrue(ok.contains("Cache-Control: no-store"));
            assertFalse(ok.contains("auth-code"));assertFalse(ok.contains(p.get("state")));assertFalse(ok.contains(KEY));
            OpenRouterPkce.Result r=future.get(5,TimeUnit.SECONDS);assertEquals(OpenRouterPkce.Code.OK,r.code);assertEquals(KEY,r.key());
            assertEquals(1,exchanges.get());
            assertEquals(OpenRouterPkce.Code.CANCELLED,session.await((j,c)->{fail();return null;},()->true).code);
        }finally{worker.shutdownNow();}
    }
    @Test public void numericLoopbackRejectsOtherHostAndHeadlessIsOneShot()throws Exception {
        int port=31415;
        assertNull(OpenRouterPkce.parseCallback(req(port,"/callback?code=one&state=abc").replace("127.0.0.1:","localhost:"),port,"abc"));
        try(OpenRouterPkce session=new OpenRouterPkce(new SecureRandom(),5000,true)){
            Map<String,String> p=params(session.authorizationUrl());
            assertFalse(p.containsKey("callback_url"));assertFalse(p.containsKey("state"));
            assertEquals("S256",p.get("code_challenge_method"));assertEquals(-1,session.port());
            AtomicInteger exchanges=new AtomicInteger();
            assertEquals(OpenRouterPkce.Code.INVALID_CALLBACK,session.exchangeHeadless("bad\n", (j,a)->{fail();return null;},()->true).code);
            OpenRouterPkce.Result r=session.exchangeHeadless("one-time-code",(json,abort)->{
                JSONObject j=new JSONObject(json);assertEquals("one-time-code",j.getString("code"));
                assertEquals(p.get("code_challenge"),OpenRouterPkce.challenge(j.getString("code_verifier")));
                exchanges.incrementAndGet();return KEY;
            },()->true);
            assertEquals(OpenRouterPkce.Code.OK,r.code);assertEquals(KEY,r.key());assertEquals(1,exchanges.get());
            assertEquals(OpenRouterPkce.Code.CANCELLED,session.exchangeHeadless("second",(j,a)->{fail();return null;},()->true).code);
        }
    }

    @Test public void cancelAndOfflineNeverExchange()throws Exception{
        try(OpenRouterPkce session=new OpenRouterPkce(new SecureRandom(),2000)){
            session.close();assertEquals(OpenRouterPkce.Code.CANCELLED,session.await((j,c)->{fail();return null;},()->true).code);
        }
        try(OpenRouterPkce session=new OpenRouterPkce(new SecureRandom(),2000)){
            assertEquals(OpenRouterPkce.Code.OFFLINE,session.await((j,c)->{fail();return null;},()->false).code);
        }
    }
    @Test public void cancelWhileWaitingUnblocksListener()throws Exception{
        ExecutorService worker=Executors.newSingleThreadExecutor();
        try(OpenRouterPkce session=new OpenRouterPkce(new SecureRandom(),4000)){
            Future<OpenRouterPkce.Result> f=worker.submit(()->session.await((j,c)->{fail();return null;},()->true));
            session.close();assertEquals(OpenRouterPkce.Code.CANCELLED,f.get(2,TimeUnit.SECONDS).code);
        }finally{worker.shutdownNow();}
    }
    @Test public void timeoutDoesNotExchange()throws Exception{
        try(OpenRouterPkce session=new OpenRouterPkce(new SecureRandom(),30)){
            assertEquals(OpenRouterPkce.Code.EXPIRED,session.await((j,c)->{fail();return null;},()->true).code);
        }
    }
    @Test public void transportPayloadRejectsNoVerifierPlainAndAlternateEndpointFields()throws Exception{
        String verifier=OpenRouterPkce.randomToken(new SecureRandom());
        JSONObject good=new JSONObject().put("code","auth-code").put("code_verifier",verifier).put("code_challenge_method","S256");
        assertTrue(OpenRouterOAuthHttps.validPayload(good.toString()));
        JSONObject plain=new JSONObject(good.toString()).put("code_challenge_method","plain");
        assertFalse(OpenRouterOAuthHttps.validPayload(plain.toString()));
        JSONObject injected=new JSONObject(good.toString()).put("endpoint","https://bad.example");
        assertFalse(OpenRouterOAuthHttps.validPayload(injected.toString()));
        good.remove("code_verifier");assertFalse(OpenRouterOAuthHttps.validPayload(good.toString()));
        assertEquals("https://openrouter.ai/api/v1/auth/keys",OpenRouterPkce.EXCHANGE);
    }
    @Test public void transportConfigNoRedirectNoRetryAndInvalidNeverCallsNetwork()throws Exception{
        OpenRouterOAuthHttps transport=new OpenRouterOAuthHttps();assertTrue(transport.oneShotNoRedirectPolicy());
        try{transport.exchange("{}",new OpenRouterClient.Abort());fail();}catch(java.io.IOException expected){}
        OpenRouterClient.Abort abort=new OpenRouterClient.Abort();abort.cancel();
        String valid=new JSONObject().put("code","auth-code").put("code_verifier",OpenRouterPkce.randomToken(new SecureRandom()))
                .put("code_challenge_method","S256").toString();
        try{transport.exchange(valid,abort);fail();}catch(java.io.IOException expected){}
    }
    @Test public void selectorOnlyVerifiedExactFreeAndMeasuredRank(){
        java.util.List<String> ids=Arrays.asList("example/z:free","example/a:free","example/paid","openrouter/free");
        assertEquals("example/a:free",FreeModelSelector.choose(ids,null));
        Map<String,Double> quality=new HashMap<>();quality.put("example/z:free",0.9);quality.put("example/a:free",0.6);
        quality.put("example/paid",1.0);quality.put("example/unknown:free",1.0);
        assertEquals("example/z:free",FreeModelSelector.choose(ids,quality));
        assertNull(FreeModelSelector.choose(Arrays.asList("example/paid","openrouter/free"),quality));
    }
}
