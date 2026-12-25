package com.neurofusion.ai.harness;

import org.json.*;
import java.net.URI;
import java.util.*;

/** Deterministic plan for a user-selected public repository or immutable GitHub file permalink. */
public final class GitHubPlanFactory {
    private GitHubPlanFactory(){}
    public static final class Selection {
        public final String input,repository,commitRef,filePath,proposal;
        Selection(String input,String r,String ref,String p,String plan){this.input=input;repository=r;commitRef=ref;filePath=p;proposal=plan;}
        public String preview(){
            return "1. Метаданные: "+repository+"\n2. До 10 открытых Issues: "+repository+
                (filePath==null?"":"\n3. Файл: "+filePath+"\nКоммит: "+commitRef);
        }
    }
    public static Selection select(String input) {
        if(input==null||input.length()>700)throw new IllegalArgumentException("Ссылка слишком длинная");
        String text=input.trim();URI uri;
        try{uri=URI.create(text);}catch(IllegalArgumentException e){throw new IllegalArgumentException("Некорректная ссылка GitHub");}
        if(!"https".equals(uri.getScheme())||!"github.com".equals(uri.getHost())||uri.getPort()!=-1||
           uri.getRawUserInfo()!=null||uri.getRawQuery()!=null||uri.getRawFragment()!=null)throw new IllegalArgumentException("Нужна HTTPS-ссылка github.com без параметров");
        if(uri.getRawPath()!=null&&uri.getRawPath().matches("(?i).*(%2f|%5c|%2e|%25).*"))throw new IllegalArgumentException("Недопустимый кодированный путь");
        String p=uri.getPath();if(p==null||!p.startsWith("/"))throw new IllegalArgumentException("Укажите репозиторий");
        if(p.endsWith("/")&&p.length()>1)p=p.substring(0,p.length()-1);
        String[] parts=p.substring(1).split("/",-1);
        if(parts.length<2)throw new IllegalArgumentException("Укажите owner/repo");
        String repo=parts[0]+"/"+parts[1],ref=null,file=null;
        if(parts.length>2){
            if(parts.length<5||!"blob".equals(parts[2])||!parts[3].matches("[a-f0-9]{40}"))
                throw new IllegalArgumentException("Для файла нужна постоянная ссылка на 40-символьный SHA коммита, не main/ветка");
            ref=parts[3];file=String.join("/",Arrays.copyOfRange(parts,4,parts.length));AgentPlan.validateGithubPath(file);
        }
        try {
            JSONArray steps=new JSONArray();
            steps.put(action("GITHUB_REPO_METADATA","repository",repo));
            steps.put(action("GITHUB_LIST_ISSUES","repository",repo,"state","open"));
            if(file!=null)steps.put(action("GITHUB_READ_FILE","repository",repo,"ref",ref,"path",file));
            String proposal=new JSONObject().put("steps",steps).toString();AgentPlan.parse(proposal);
            return new Selection(text,repo.toLowerCase(Locale.ROOT),ref,file,proposal);
        }catch(JSONException e){throw new IllegalArgumentException("Некорректный план");}
    }
    private static JSONObject action(String tool,String... args)throws JSONException {
        JSONObject a=new JSONObject();for(int i=0;i<args.length;i+=2)a.put(args[i],args[i+1]);
        return new JSONObject().put("tool",tool).put("args",a);
    }
}
