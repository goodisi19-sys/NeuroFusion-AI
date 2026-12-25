package com.neurofusion.ai.harness;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;

/** Strict, intentionally small tool proposal JSON schema: no arbitrary code, URLs, credentials or nested arguments. */
public final class AgentPlan {
    public static final int MAX_STEPS=8, MAX_JSON_BYTES=16384;
    public enum Tool {
        LOCAL_CHECKPOINT(false,"label"),
        GITHUB_READ_ISSUE(true,"repository","number"),
        GITHUB_REPO_METADATA(true,"repository"),
        GITHUB_LIST_ISSUES(true,"repository","state"),
        GITHUB_READ_FILE(true,"repository","ref","path"),
        GITHUB_CREATE_ISSUE(true,"repository","title","body"),
        MAIL_PREPARE_DRAFT(true,"recipient","subject","body"),
        MAIL_SEND(true,"recipient","subject","body"),
        AI_DELEGATE_FREE(true,"provider","model","prompt"),
        ANDROID_SHARE_DRAFT(true,"text"),
        SCREEN_ANALYZE_SELECTED(true,"captureId","purpose");
        public final boolean external;
        private final Set<String> fields;
        Tool(boolean external,String... fields){this.external=external;this.fields=Collections.unmodifiableSet(new HashSet<>(Arrays.asList(fields)));}
    }
    public static final class Action {
        public final Tool tool;
        public final Map<String,String> args;
        private Action(Tool tool,Map<String,String> args){
            this.tool=tool;this.args=Collections.unmodifiableMap(new TreeMap<>(args));
        }
        /** Bind consent to exact text, target and task/step. Length-prefix prevents ambiguous concatenation. */
        public String digest(String taskId,int step) {
            try {
                MessageDigest md=MessageDigest.getInstance("SHA-256");
                put(md,taskId);put(md,Integer.toString(step));put(md,tool.name());
                for(Map.Entry<String,String> e:args.entrySet()){put(md,e.getKey());put(md,e.getValue());}
                StringBuilder hex=new StringBuilder();for(byte b:md.digest())hex.append(String.format(Locale.ROOT,"%02x",b&255));return hex.toString();
            } catch(java.security.NoSuchAlgorithmException e){throw new AssertionError(e);}
        }
    }
    private static void put(MessageDigest d,String text){
        byte[] bytes=text.getBytes(StandardCharsets.UTF_8);int n=bytes.length;
        d.update((byte)(n>>>24));d.update((byte)(n>>>16));d.update((byte)(n>>>8));d.update((byte)n);d.update(bytes);
    }
    public final List<Action> steps;
    private AgentPlan(List<Action> steps){this.steps=Collections.unmodifiableList(new ArrayList<>(steps));}
    public static AgentPlan parse(String json) {
        require(json!=null && json.length()<=MAX_JSON_BYTES && json.getBytes(StandardCharsets.UTF_8).length<=MAX_JSON_BYTES,"size");
        Parser p=new Parser(json);p.take('{');require(p.string().equals("steps"),"root");p.take(':');p.take('[');
        List<Action> steps=new ArrayList<>();
        if(!p.sees(']'))do {require(steps.size()<MAX_STEPS,"step limit");steps.add(p.action());} while(p.comma());
        p.take(']');p.take('}');p.ws();require(p.pos==json.length(),"trailing");require(!steps.isEmpty(),"empty");
        return new AgentPlan(steps);
    }
    static Action checked(String name,Map<String,String> args){
        Tool tool;
        try{tool=Tool.valueOf(name);}catch(RuntimeException e){throw new IllegalArgumentException("Invalid tool");}
        require(args.keySet().equals(tool.fields),"arguments");
        for(Map.Entry<String,String> e:args.entrySet()){
            String key=e.getKey(),v=e.getValue();
            int max=key.equals("body")||key.equals("prompt")||key.equals("text")?2000:200;
            require(v!=null && !v.trim().isEmpty() && v.length()<=max,"value");
            for(int i=0;i<v.length();i++){
                char ch=v.charAt(i);
                require(ch>=' ' || (key.equals("body")||key.equals("prompt")||key.equals("text")) && (ch=='\n'||ch=='\t'),"control");
                if(Character.isHighSurrogate(ch)){
                    require(i+1<v.length() && Character.isLowSurrogate(v.charAt(++i)),"unicode");
                }else require(!Character.isLowSurrogate(ch),"unicode");
            }
        }
        if(args.containsKey("repository")){
            String r=args.get("repository");
            require(r.matches("[A-Za-z0-9._-]{1,39}/[A-Za-z0-9._-]{1,100}")&&!r.contains("..")&&!r.startsWith(".")&&!r.endsWith("/."),"repository");
        }
        if(tool==Tool.GITHUB_LIST_ISSUES)require(Arrays.asList("open","closed","all").contains(args.get("state")),"issue state");
        if(tool==Tool.GITHUB_READ_FILE){require(args.get("ref").matches("[a-f0-9]{40}"),"immutable commit ref");validateGithubPath(args.get("path"));}
        if(args.containsKey("number"))require(args.get("number").matches("[1-9][0-9]{0,8}"),"issue number");
        if(args.containsKey("recipient"))require(args.get("recipient").matches("[A-Za-z0-9._%+!-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,63}")&&!args.get("recipient").contains(".."),"recipient");
        if(tool==Tool.SCREEN_ANALYZE_SELECTED)require(args.get("captureId").matches("[A-Za-z0-9_-]{1,64}"),"capture selection");
        if(tool==Tool.AI_DELEGATE_FREE){
            require(args.get("provider").equals("openrouter"),"provider");
            require(args.get("model").matches("[A-Za-z0-9._-]+/[A-Za-z0-9._-]+:free"),"free model");
        }
        return new Action(tool,args);
    }
    static void validateGithubPath(String path) {
        require(path!=null&&path.length()<=200&&!path.startsWith("/")&&!path.endsWith("/"),"file path");
        String[] parts=path.split("/",-1);require(parts.length<=16,"file path");
        for(String part:parts)require(part.length()>0&&part.length()<=80&&!part.equals(".")&&!part.equals("..")&&part.matches("[\\p{L}\\p{N}._ -]+"),"file path");
    }
    private static void require(boolean valid,String reason){if(!valid)throw new IllegalArgumentException("Invalid plan: "+reason);}
    private static final class Parser {
        final String s;int pos;
        Parser(String s){this.s=s;}
        void ws(){while(pos<s.length()&&" \t\r\n".indexOf(s.charAt(pos))>=0)pos++;}
        boolean sees(char c){ws();return pos<s.length()&&s.charAt(pos)==c;}
        void take(char c){require(sees(c),"syntax");pos++;}
        boolean comma(){if(sees(',')){pos++;return true;}return false;}
        String string(){
            take('"');StringBuilder b=new StringBuilder();
            while(pos<s.length()){
                char c=s.charAt(pos++);if(c=='"')return b.toString();
                require(c>=0x20,"control in JSON");
                if(c=='\\'){
                    require(pos<s.length(),"escape");c=s.charAt(pos++);
                    switch(c){case '"':case '\\':case '/':b.append(c);break;
                        case 'b':b.append('\b');break;case 'f':b.append('\f');break;case 'n':b.append('\n');break;
                        case 'r':b.append('\r');break;case 't':b.append('\t');break;
                        case 'u': require(pos+4<=s.length(),"unicode");int code=0;for(int i=0;i<4;i++){int digit=Character.digit(s.charAt(pos++),16);require(digit>=0,"unicode");code=code*16+digit;}b.append((char)code);break;
                        default:throw new IllegalArgumentException("Invalid plan: escape");}
                }else b.append(c);
                require(b.length()<=2000,"string size");
            }
            throw new IllegalArgumentException("Invalid plan: unterminated string");
        }
        Action action(){
            take('{');String tool=null;Map<String,String> args=null;
            do {
                String key=string();take(':');
                if(key.equals("tool")){require(tool==null,"duplicate");tool=string();}
                else if(key.equals("args")){require(args==null,"duplicate");args=arguments();}
                else throw new IllegalArgumentException("Invalid plan: field");
            }while(comma());
            take('}');require(tool!=null&&args!=null,"missing fields");
            return checked(tool,args);
        }
        Map<String,String> arguments(){
            take('{');Map<String,String> m=new HashMap<>();
            if(!sees('}'))do{
                String k=string();require(m.size()<4&&!m.containsKey(k),"argument count/duplicate");take(':');m.put(k,string());
            }while(comma());
            take('}');return m;
        }
    }
}
