package com.neurofusion.ai.cloud;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.json.JSONObject;

/** Single-use OAuth PKCE session. Only an explicit user action can create one.
 * No prompts, API keys, passwords, codes, verifier or state in logs or persistence.
 * Callback is documented numeric IPv4 loopback URI; no DNS/IPv6 ambiguity. Optional documented headless code flow.
 */
public final class OpenRouterPkce implements AutoCloseable {
    static final String AUTH="https://openrouter.ai/auth";
    static final String EXCHANGE="https://openrouter.ai/api/v1/auth/keys";
    static final int TIMEOUT_MS=600_000;
    private static final int MAX_REQUEST=8192, MAX_ATTEMPTS=20;
    public enum Code { OK, CANCELLED, EXPIRED, INVALID_CALLBACK, EXCHANGE_FAILED, IO_ERROR, OFFLINE }
    public interface Exchange {
        String exchange(String json,OpenRouterClient.Abort cancel) throws Exception;
    }
    public interface Online { boolean available(); }
    public static final class Result {
        public final Code code;
        final String key;
        private Result(Code code,String key){this.code=code;this.key=key;}
        public String key(){return key;}
    }
    private final ServerSocket listener;
    private final boolean headless;
    private final String state;
    private String verifier;
    private final String challenge;
    private final long deadlineNanos;
    private final AtomicBoolean started=new AtomicBoolean(),closed=new AtomicBoolean();
    private final OpenRouterClient.Abort abort=new OpenRouterClient.Abort();
    private volatile Socket active;

    public OpenRouterPkce() throws IOException {this(new SecureRandom(),TIMEOUT_MS,false);}
    public static OpenRouterPkce headless() throws IOException {return new OpenRouterPkce(new SecureRandom(),TIMEOUT_MS,true);}
    OpenRouterPkce(SecureRandom random,int timeoutMs) throws IOException {this(random,timeoutMs,false);}
    OpenRouterPkce(SecureRandom random,int timeoutMs,boolean headless) throws IOException {
        this.headless=headless;
        state=randomToken(random);verifier=randomToken(random);challenge=challenge(verifier);
        deadlineNanos=System.nanoTime()+TimeUnit.MILLISECONDS.toNanos(timeoutMs);
        if(headless){listener=null;return;}
        listener=new ServerSocket();
        try {listener.setReuseAddress(false);listener.bind(new InetSocketAddress(InetAddress.getByAddress(new byte[]{127,0,0,1}),0),4);}
        catch(IOException e){listener.close();throw e;}
    }
    public int port(){return listener==null?-1:listener.getLocalPort();}
    public String authorizationUrl() {
        // Official /auth flow: state is echoed on callbacks; headless mode omits callback_url.
        String common="code_challenge="+challenge+"&code_challenge_method=S256"+
            "&key_label="+encode("NeuroFusion AI")+"&expiration=30-days";
        if(headless)return AUTH+"?"+common;
        return AUTH+"?callback_url="+encode("http://127.0.0.1:"+port()+"/callback")+"&state="+state+"&"+common;
    }
    static String randomToken(SecureRandom random){
        byte[] raw=new byte[32];random.nextBytes(raw);return Base64.getUrlEncoder().withoutPadding().encodeToString(raw);
    }
    static String challenge(String verifier) {
        try{return Base64.getUrlEncoder().withoutPadding().encodeToString(
                MessageDigest.getInstance("SHA-256").digest(verifier.getBytes(StandardCharsets.US_ASCII)));}
        catch(Exception e){throw new IllegalStateException("PKCE unavailable");}
    }
    private static String encode(String s){try{return URLEncoder.encode(s,"UTF-8");}catch(Exception e){throw new IllegalStateException();}}
    static boolean same(String a,String b) {
        return a!=null && b!=null && MessageDigest.isEqual(a.getBytes(StandardCharsets.UTF_8),b.getBytes(StandardCharsets.UTF_8));
    }
    private int remainingMs(){return (int)Math.max(0,Math.min(Integer.MAX_VALUE,TimeUnit.NANOSECONDS.toMillis(deadlineNanos-System.nanoTime())));}
    private static boolean online(Online n){try{return n!=null && n.available();}catch(RuntimeException e){return false;}}

    /** One exchange at most. Invalid loopback requests get generic 400 and do not consume
     * session until bounded attempt count; valid callback consumes listener before exchange.
     */
    public Result await(Exchange exchange,Online network) {
        if(headless)return result(Code.INVALID_CALLBACK);
        if(!started.compareAndSet(false,true))return result(Code.CANCELLED);
        try {
            if(closed.get())return result(Code.CANCELLED);
            if(!online(network))return result(Code.OFFLINE);
            String code=null;
            for(int i=0;i<MAX_ATTEMPTS && code==null;i++){
                if(closed.get())return result(Code.CANCELLED);
                int remain=remainingMs();if(remain<=0)return result(Code.EXPIRED);
                listener.setSoTimeout(remain);
                try(Socket socket=listener.accept()){
                    active=socket;
                    if(closed.get())return result(Code.CANCELLED);
                    socket.setSoTimeout(Math.min(2000,Math.max(1,remainingMs())));
                    try {
                        String request=readHeaders(socket.getInputStream(),deadlineNanos);
                        code=parseCallback(request,port(),state);
                        // A browser may close after navigation; valid state/code still remains valid.
                        try{reply(socket.getOutputStream(),code!=null);}catch(IOException ignored){}
                    }catch(Exception ignored){code=null;}
                    finally{active=null;}
                }catch(SocketTimeoutException e){
                    if(remainingMs()<=0)return result(Code.EXPIRED);
                }
            }
            if(code==null)return result(Code.INVALID_CALLBACK);
            listener.close(); // no additional code after first valid callback
            return exchangeCode(code,exchange,network);
        }catch(Exception e){return result(closed.get()?Code.CANCELLED:Code.IO_ERROR);}
        finally{close();}
    }
    /** Official no-callback backup: user explicitly pastes a single-use code into this very PKCE session.
     * Provider does not return state in headless mode; verifier remains private and bound to the code challenge.
     */
    public Result exchangeHeadless(String code,Exchange exchange,Online network) {
        if(!headless||!validCode(code))return result(Code.INVALID_CALLBACK);
        if(!started.compareAndSet(false,true))return result(Code.CANCELLED);
        try{return exchangeCode(code,exchange,network);}
        catch(Exception e){return result(closed.get()?Code.CANCELLED:Code.IO_ERROR);}
        finally{close();}
    }
    private static boolean validCode(String code){return code!=null&&code.matches("[-A-Za-z0-9._~+/=]{1,2048}");}
    private Result exchangeCode(String code,Exchange exchange,Online network)throws Exception {
        if(closed.get()||abort.cancelled())return result(Code.CANCELLED);
        if(remainingMs()<=0)return result(Code.EXPIRED);
        if(!online(network))return result(Code.OFFLINE);
        String payload=new JSONObject().put("code",code).put("code_verifier",verifier)
            .put("code_challenge_method","S256").toString();
        String key;
        try{key=exchange.exchange(payload,abort);}catch(Exception e){return result(closed.get()?Code.CANCELLED:Code.EXCHANGE_FAILED);}
        if(closed.get()||abort.cancelled())return result(Code.CANCELLED);
        if(!OpenRouterClient.validApiKey(key))return result(Code.EXCHANGE_FAILED);
        return new Result(Code.OK,key);
    }
    private static Result result(Code c){return new Result(c,null);}
    @Override public void close(){
        if(closed.compareAndSet(false,true)){
            abort.cancel();
            if(listener!=null)try{listener.close();}catch(IOException ignored){}
            Socket s=active;if(s!=null)try{s.close();}catch(IOException ignored){}
            verifier=null;
        }
    }

    private static String readHeaders(InputStream in,long deadlineNanos) throws IOException {
        ByteArrayOutputStream out=new ByteArrayOutputStream();
        int tail=0;
        while(out.size()<MAX_REQUEST){
            if(System.nanoTime()>=deadlineNanos)throw new IOException("Expired");
            int b=in.read();if(b==-1)throw new IOException();
            if(b>127 || b==0)throw new IOException();
            out.write(b);tail=(tail<<8)|b;
            if(tail==0x0d0a0d0a)return new String(out.toByteArray(),StandardCharsets.US_ASCII);
        }
        throw new IOException("Header limit");
    }
    static String parseCallback(String request,int port,String state){
        try {
            if(request==null || request.length()>MAX_REQUEST)return null;
            String[] lines=request.split("\\r\\n",-1);
            String[] first=lines[0].split(" ",-1);
            if(first.length!=3 || !"GET".equals(first[0]) ||
                    !("HTTP/1.1".equals(first[2]) || "HTTP/1.0".equals(first[2])) || !first[1].startsWith("/callback?"))return null;
            String host=null;
            for(int i=1;i<lines.length && !lines[i].isEmpty();i++){
                int colon=lines[i].indexOf(':');if(colon<=0)return null;
                String name=lines[i].substring(0,colon).trim();
                String value=lines[i].substring(colon+1).trim();
                if(name.equalsIgnoreCase("host")){if(host!=null)return null;host=value;}
                if(name.equalsIgnoreCase("transfer-encoding") ||
                    (name.equalsIgnoreCase("content-length") && !"0".equals(value)))return null;
            }
            if(!("127.0.0.1:"+port).equals(host))return null;
            URI target=URI.create(first[1]);
            if(target.isAbsolute() || target.getRawAuthority()!=null || !"/callback".equals(target.getRawPath()) || target.getRawFragment()!=null)return null;
            Map<String,String> params=new HashMap<>();
            for(String part:target.getRawQuery().split("&",-1)){
                int eq=part.indexOf('=');if(eq<=0)return null;
                String name=URLDecoder.decode(part.substring(0,eq),"UTF-8");
                String value=URLDecoder.decode(part.substring(eq+1),"UTF-8");
                if(params.put(name,value)!=null)return null;
            }
            String code=params.get("code");
            if(params.size()!=2 || !same(state,params.get("state")) || code==null ||
                    !code.matches("[-A-Za-z0-9._~+/=]{1,2048}"))return null;
            return code;
        }catch(Exception ignored){return null;}
    }
    private static void reply(OutputStream out,boolean ok)throws IOException {
        String body=ok?"<!doctype html><meta charset=utf-8><title>NeuroFusion AI</title>Вернитесь в NeuroFusion AI. Проверка подключения продолжается.":
            "<!doctype html><meta charset=utf-8><title>NeuroFusion AI</title>Ответ не принят.";
        byte[] bytes=body.getBytes(StandardCharsets.UTF_8);
        String headers="HTTP/1.1 "+(ok?"200 OK":"400 Bad Request")+"\r\nContent-Type: text/html; charset=utf-8\r\n"+
                "Cache-Control: no-store\r\nReferrer-Policy: no-referrer\r\nContent-Security-Policy: default-src 'none'; frame-ancestors 'none'\r\n"+
                "X-Content-Type-Options: nosniff\r\nConnection: close\r\nContent-Length: "+bytes.length+"\r\n\r\n";
        out.write(headers.getBytes(StandardCharsets.US_ASCII));out.write(bytes);out.flush();
    }
}
