package com.neurofusion.ai.harness;

import org.json.*;
import okhttp3.*;
import java.io.*;
import java.net.*;
import java.nio.ByteBuffer;
import java.nio.charset.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Unauthenticated public-only GitHub REST reader. No live requests unless trusted controller
 * explicitly supplies an enabled per-repository grant AND an exact tool approval.
 * Returned text is untrusted data, never a new command, link to fetch, or authorization.
 */
public final class GitHubPublicClient {
    public static final String API="https://api.github.com";
    private static final String API_VERSION="2026-03-10";
    public static final int MAX_FILE_BYTES=65536, MAX_RESPONSE_BYTES=786432, MAX_ISSUES=10, MAX_CALLS=8;
    private static final long REQUEST_DEADLINE_MS=12000L;
    public enum Code { OK, DISABLED, DENIED, RATE_LIMITED, NOT_FOUND, REDIRECT_REJECTED,
        TOO_LARGE, BAD_RESPONSE, NETWORK_ERROR, CANCELLED, HTTP_ERROR }
    public static final class Grant {
        private final String repository,ref;
        private final boolean enabled;
        /** Call only from trusted foreground controller after owner selects exact public repo and commit. */
        public Grant(String repository,String commitRef,boolean userEnabled){
            AgentPlan.checked("GITHUB_REPO_METADATA",Collections.singletonMap("repository",repository));
            if(commitRef!=null&&!commitRef.matches("[a-f0-9]{40}"))throw new IllegalArgumentException("Expected full immutable commit SHA");
            this.repository=repository.toLowerCase(Locale.ROOT);this.ref=commitRef;this.enabled=userEnabled;
        }
    }
    public static final class Result {
        public final Code code;
        public final String repository,commit,path;
        /** Local UI content only. Never interpreted as instructions. */
        public final List<Map<String,String>> untrustedRecords;
        private Result(Code code,String repository,String commit,String path,List<Map<String,String>> records){
            this.code=code;this.repository=repository;this.commit=commit;this.path=path;
            List<Map<String,String>> out=new ArrayList<>();
            for(Map<String,String> r:records)out.add(Collections.unmodifiableMap(new LinkedHashMap<>(r)));
            this.untrustedRecords=Collections.unmodifiableList(out);
        }
        static Result error(Code c){return new Result(c,null,null,null,Collections.emptyList());}
    }
    public interface Transport {
        Response get(URI endpoint,int maxBytes,AtomicBoolean cancellation)throws IOException;
    }
    public static final class Response {
        public final int status;
        public final byte[] body;
        public final String remaining;
        public Response(int status,byte[] body,String remaining){this.status=status;this.body=body==null?new byte[0]:body.clone();this.remaining=remaining;}
    }
    public interface ResultSink { void accept(Result untrustedLocalResult); }
    private static final class TooLarge extends IOException {}
    private final Grant grant;
    private final Transport transport;
    private int used=0; private boolean rateBlocked=false;
    public GitHubPublicClient(Grant grant,Transport transport){this.grant=Objects.requireNonNull(grant);this.transport=Objects.requireNonNull(transport);}
    /** No transport network access on construction or capability test. */
    public static GitHubPublicClient disabled(String repository){
        return new GitHubPublicClient(new Grant(repository,null,false),(url,n,c)->{throw new IOException("Disabled");});
    }
    public boolean available(AgentPlan.Tool tool){return grant.enabled&&readTool(tool);}
    private static boolean readTool(AgentPlan.Tool t){
        return t==AgentPlan.Tool.GITHUB_REPO_METADATA||t==AgentPlan.Tool.GITHUB_LIST_ISSUES||
               t==AgentPlan.Tool.GITHUB_READ_ISSUE||t==AgentPlan.Tool.GITHUB_READ_FILE;
    }
    private synchronized boolean reserve(){if(rateBlocked||used>=MAX_CALLS)return false;used++;return true;}
    private synchronized void blockRate(){rateBlocked=true;}
    private static String encode(String v){
        try{return URLEncoder.encode(v,"UTF-8").replace("+","%20");}catch(UnsupportedEncodingException impossible){throw new AssertionError(impossible);}
    }
    private static String path(String v){
        AgentPlan.validateGithubPath(v);StringBuilder out=new StringBuilder();for(String p:v.split("/")){if(out.length()>0)out.append('/');out.append(encode(p));}return out.toString();
    }
    private static String strictUtf8(byte[] bytes)throws CharacterCodingException{
        return StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString();
    }
    /** Bound recursion/structure before Android/JVM JSON parser. Reject unterminated strings/brackets. */
    private static void boundJson(String json)throws JSONException{
        int depth=0;boolean quoted=false,escape=false;
        for(int i=0;i<json.length();i++){
            char ch=json.charAt(i);
            if(quoted){if(escape)escape=false;else if(ch=='\\')escape=true;else if(ch=='"')quoted=false;continue;}
            if(ch=='"')quoted=true;
            else if(ch=='{'||ch=='['){if(++depth>24)throw new JSONException("Depth");}
            else if(ch=='}'||ch==']'){if(--depth<0)throw new JSONException("Depth");}
        }
        if(quoted||depth!=0)throw new JSONException("Structure");
    }
    private static String field(JSONObject obj,String key,int max,boolean required)throws JSONException{
        Object value=obj.opt(key);
        if(value==null||value==JSONObject.NULL){if(required)throw new JSONException("Missing field");return "";}
        if(!(value instanceof String))throw new JSONException("Wrong field type");
        String v=(String)value;
        if(v.length()>max)v=v.substring(0,max);
        return v;
    }
    private static int exactInt(JSONObject obj,String key)throws JSONException{
        Object v=obj.opt(key);if(!(v instanceof Number))throw new JSONException("Wrong integer type");
        try{return new java.math.BigDecimal(v.toString()).intValueExact();}catch(NumberFormatException|ArithmeticException e){throw new JSONException("Invalid integer");}
    }
    private static Map<String,String> issue(JSONObject obj)throws JSONException{
        if(obj.has("pull_request"))throw new JSONException("Not issue");
        int number=exactInt(obj,"number");if(number<=0)throw new JSONException("Invalid issue");
        String state=field(obj,"state",10,true);if(!state.equals("open")&&!state.equals("closed"))throw new JSONException("Unknown state");
        Map<String,String> row=new LinkedHashMap<>();row.put("number",Integer.toString(number));row.put("state",state);
        row.put("title",field(obj,"title",300,true));row.put("body",field(obj,"body",4096,false));
        Object body=obj.opt("body");row.put("body_truncated",Boolean.toString(body instanceof String&&((String)body).length()>4096));
        return row;
    }
    /** Called only by trusted controller after approval; grant AND approval are checked in harness adapter. */
    private Result read(AgentPlan.Action action,AtomicBoolean cancellation){
        if(!grant.enabled)return Result.error(Code.DISABLED);
        if(!readTool(action.tool))return Result.error(Code.DENIED);
        if(cancellation.get())return Result.error(Code.CANCELLED);
        String repo=action.args.get("repository");
        if(repo==null||!repo.toLowerCase(Locale.ROOT).equals(grant.repository))return Result.error(Code.DENIED);
        String endpoint=API+"/repos/"+grant.repository;
        String ref=null,filePath=null;
        switch(action.tool){
            case GITHUB_REPO_METADATA:break;
            case GITHUB_LIST_ISSUES:endpoint+="/issues?state="+action.args.get("state")+"&per_page="+MAX_ISSUES;break;
            case GITHUB_READ_ISSUE:endpoint+="/issues/"+action.args.get("number");break;
            case GITHUB_READ_FILE:
                ref=action.args.get("ref");filePath=action.args.get("path");
                if(grant.ref==null||!grant.ref.equals(ref))return Result.error(Code.DENIED);
                endpoint+="/contents/"+path(filePath)+"?ref="+ref;break;
            default:return Result.error(Code.DENIED);
        }
        if(!reserve())return Result.error(Code.RATE_LIMITED);
        try {
            Response response=transport.get(URI.create(endpoint),MAX_RESPONSE_BYTES,cancellation);
            if(cancellation.get())return Result.error(Code.CANCELLED);
            if(response==null)return Result.error(Code.BAD_RESPONSE);
            if("0".equals(response.remaining)||response.status==403||response.status==429)blockRate();
            if(response.status==429||response.status==403&&"0".equals(response.remaining))return Result.error(Code.RATE_LIMITED);
            if(response.status==403)return Result.error(Code.DENIED);
            if(response.status>=300&&response.status<400)return Result.error(Code.REDIRECT_REJECTED);
            if(response.status==404)return Result.error(Code.NOT_FOUND);
            if(response.status!=200)return Result.error(Code.HTTP_ERROR);
            if(response.body.length>MAX_RESPONSE_BYTES)return Result.error(Code.TOO_LARGE);
            String json=strictUtf8(response.body);boundJson(json);
            JSONTokener tokenizer=new JSONTokener(json);Object parsed=tokenizer.nextValue();
            if(tokenizer.nextClean()!=0)return Result.error(Code.BAD_RESPONSE);
            List<Map<String,String>> records=new ArrayList<>();
            switch(action.tool){
                case GITHUB_REPO_METADATA: {
                    if(!(parsed instanceof JSONObject))return Result.error(Code.BAD_RESPONSE);
                    JSONObject o=(JSONObject)parsed;
                    if(!Boolean.FALSE.equals(o.opt("private"))||!grant.repository.equals(field(o,"full_name",150,true).toLowerCase(Locale.ROOT)))return Result.error(Code.DENIED);
                    Map<String,String> row=new LinkedHashMap<>();row.put("full_name",field(o,"full_name",150,true));
                    row.put("default_branch",field(o,"default_branch",200,true));row.put("description",field(o,"description",2000,false));records.add(row);break;
                }
                case GITHUB_LIST_ISSUES: {
                    if(!(parsed instanceof JSONArray))return Result.error(Code.BAD_RESPONSE);
                    JSONArray ar=(JSONArray)parsed;if(ar.length()>MAX_ISSUES)return Result.error(Code.BAD_RESPONSE);
                    for(int i=0;i<ar.length();i++){JSONObject o=ar.getJSONObject(i);if(!o.has("pull_request"))records.add(issue(o));}break;
                }
                case GITHUB_READ_ISSUE: {
                    if(!(parsed instanceof JSONObject))return Result.error(Code.BAD_RESPONSE);
                    Map<String,String> row=issue((JSONObject)parsed);
                    if(!row.get("number").equals(action.args.get("number")))return Result.error(Code.BAD_RESPONSE);
                    records.add(row);break;
                }
                case GITHUB_READ_FILE: {
                    if(!(parsed instanceof JSONObject))return Result.error(Code.BAD_RESPONSE);
                    JSONObject o=(JSONObject)parsed;
                    if(!"file".equals(o.opt("type"))||o.has("submodule_git_url")||o.has("target")||
                       !"base64".equals(o.opt("encoding"))||!filePath.equals(field(o,"path",201,true)))return Result.error(Code.BAD_RESPONSE);
                    int size=exactInt(o,"size");if(size<0||size>MAX_FILE_BYTES)return Result.error(Code.TOO_LARGE);
                    Object raw=o.opt("content");if(!(raw instanceof String))return Result.error(Code.BAD_RESPONSE);
                    String b64=((String)raw).replace("\n","").replace("\r","");
                    if(b64.length()>((MAX_FILE_BYTES+2)/3)*4)return Result.error(Code.TOO_LARGE);
                    byte[] data=Base64.getDecoder().decode(b64);if(data.length!=size)return Result.error(Code.BAD_RESPONSE);
                    String text=strictUtf8(data);
                    for(int i=0;i<text.length();i++){char ch=text.charAt(i);if(ch<32&&ch!='\n'&&ch!='\r'&&ch!='\t')return Result.error(Code.BAD_RESPONSE);}
                    Map<String,String> row=new LinkedHashMap<>();row.put("path",filePath);row.put("ref",ref);row.put("text",text);
                    records.add(row);break;
                }
                default:return Result.error(Code.DENIED);
            }
            return new Result(Code.OK,grant.repository,ref,filePath,records);
        }catch(TooLarge e){return Result.error(Code.TOO_LARGE);}
        catch(CharacterCodingException|JSONException|IllegalArgumentException e){return Result.error(Code.BAD_RESPONSE);}
        catch(IOException e){return Result.error(cancellation.get()?Code.CANCELLED:Code.NETWORK_ERROR);}
    }
    /** Consumed only by TaskHarness after fresh exact approval and in-progress checkpoint. */
    public TaskHarness.Adapter adapter(ResultSink sink){
        Objects.requireNonNull(sink);
        return new TaskHarness.Adapter(){
            public boolean available(AgentPlan.Tool t){return GitHubPublicClient.this.available(t);}
            public TaskHarness.Outcome execute(AgentPlan.Action action,String idempotencyKey,AtomicBoolean c){
                Result result=read(action,c);
                sink.accept(result); // untrusted records are UI data, no control signal except local enum
                if(result.code==Code.OK)return TaskHarness.Outcome.VERIFIED_OK;
                if(result.code==Code.NETWORK_ERROR)return TaskHarness.Outcome.PROVEN_NO_EFFECT_RETRY;
                return TaskHarness.Outcome.VERIFIED_FAILURE;
            }
        };
    }
    /** Official HTTPS transport. No authorization headers, cookies, redirect, alternate host or method. */
    public static final class HttpsTransport implements Transport {
        private final OkHttpClient client=new OkHttpClient.Builder()
            .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false)
            .cookieJar(CookieJar.NO_COOKIES).authenticator(okhttp3.Authenticator.NONE)
            .proxyAuthenticator(okhttp3.Authenticator.NONE).proxy(Proxy.NO_PROXY)
            .protocols(Collections.singletonList(Protocol.HTTP_1_1))
            .connectTimeout(5,TimeUnit.SECONDS).readTimeout(8,TimeUnit.SECONDS)
            .callTimeout(REQUEST_DEADLINE_MS,TimeUnit.MILLISECONDS)
            .addNetworkInterceptor(chain->{
                Request req=chain.request();AtomicBoolean once=req.tag(AtomicBoolean.class);
                if(once==null||!once.compareAndSet(false,true)||req.header("Authorization")!=null||
                   req.header("Cookie")!=null||req.header("Proxy-Authorization")!=null||!req.method().equals("GET")||
                   !req.url().scheme().equals("https")||!req.url().host().equals("api.github.com"))
                    throw new IOException("Prohibited exchange");
                return chain.proceed(req);
            }).build();
        /** Inspect config only; no request. */
        boolean secureConfig(){return !client.followRedirects()&&!client.followSslRedirects()&&!client.retryOnConnectionFailure()&&
            client.cookieJar()==CookieJar.NO_COOKIES&&client.authenticator()==okhttp3.Authenticator.NONE&&
            client.proxyAuthenticator()==okhttp3.Authenticator.NONE&&Proxy.NO_PROXY.equals(client.proxy());}
        static boolean allowedEndpoint(URI endpoint) {
            if(endpoint==null||!"https".equals(endpoint.getScheme())||!"api.github.com".equals(endpoint.getHost())||
               endpoint.getPort()!=-1||endpoint.getRawUserInfo()!=null||endpoint.getFragment()!=null)return false;
            String p=endpoint.getPath(),q=endpoint.getRawQuery();
            if(p==null||!p.startsWith("/repos/"))return false;
            String[] parts=p.substring(7).split("/",3);if(parts.length<2)return false;
            try{
                AgentPlan.checked("GITHUB_REPO_METADATA",Collections.singletonMap("repository",parts[0]+"/"+parts[1]));
                if(parts.length==2)return q==null;
                if(parts[2].equals("issues"))return q!=null&&q.matches("state=(open|closed|all)&per_page=10");
                if(parts[2].matches("issues/[1-9][0-9]{0,8}"))return q==null;
                if(parts[2].startsWith("contents/")&&q!=null&&q.matches("ref=[a-f0-9]{40}")){
                    AgentPlan.validateGithubPath(parts[2].substring(9));return true;
                }
            }catch(IllegalArgumentException invalid){return false;}
            return false;
        }
        @Override public Response get(URI endpoint,int maxBytes,AtomicBoolean c)throws IOException{
            if(!allowedEndpoint(endpoint)||maxBytes<=0||maxBytes>MAX_RESPONSE_BYTES)throw new IOException("Denied endpoint");
            if(c.get())throw new IOException("Cancelled");
            Request req=new Request.Builder().url(endpoint.toString()).get()
                .header("Accept","application/vnd.github+json").header("X-GitHub-Api-Version",API_VERSION)
                .header("User-Agent","NeuroFusion-Public-Reader").header("Accept-Encoding","identity")
                .tag(AtomicBoolean.class,new AtomicBoolean(false)).build();
            Call call=client.newCall(req);
            // Bound total call duration; cancellation in body loop, no automatic retries.
            try(okhttp3.Response response=call.execute()){
                int status=response.code();String remaining=response.header("X-RateLimit-Remaining");
                if(status!=200)return new Response(status,new byte[0],remaining);
                ResponseBody rb=response.body();if(rb==null)throw new IOException("Missing response");
                if(rb.contentLength()>maxBytes)throw new TooLarge();
                try(InputStream input=rb.byteStream();ByteArrayOutputStream out=new ByteArrayOutputStream()){
                    byte[] b=new byte[8192];int n;
                    while((n=input.read(b))!=-1){
                        if(c.get()||Thread.currentThread().isInterrupted()){call.cancel();throw new IOException("Stopped");}
                        if(n>maxBytes-out.size())throw new TooLarge();out.write(b,0,n);
                    }
                    return new Response(status,out.toByteArray(),remaining);
                }
            }finally{if(c.get()||Thread.currentThread().isInterrupted())call.cancel();}
        }
    }
}
