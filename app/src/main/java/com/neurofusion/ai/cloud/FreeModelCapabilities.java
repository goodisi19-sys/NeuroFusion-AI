package com.neurofusion.ai.cloud;

import org.json.JSONArray;
import org.json.JSONObject;
import org.json.JSONException;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Informational metadata for models already vetted by OpenRouterClient's existing pricing gate.
 * Not a provider adapter, does not call network, authorize, override consent or expand the
 * transport's text-only restrictions. Missing/invalid capacity is represented by 0 (unknown).
 */
public final class FreeModelCapabilities {
    public final String id;
    public final int contextTokens,maxCompletionTokens;
    public final boolean advertisedReasoning,advertisedStructuredOutput;
    private FreeModelCapabilities(String id,int ctx,int max,boolean reasoning,boolean structured){
        this.id=id;contextTokens=ctx;maxCompletionTokens=max;
        advertisedReasoning=reasoning;advertisedStructuredOutput=structured;
    }
    private static int positive(Object value){
        if(!(value instanceof Number) && !(value instanceof String))return 0;
        String s=value.toString();if(s.length()>16)return 0;
        try{int i=new BigDecimal(s).intValueExact();return i>0?i:0;}catch(ArithmeticException|NumberFormatException e){return 0;}
    }
    private static boolean advertised(JSONArray a,String x){
        if(a==null)return false;
        for(int i=0;i<a.length();i++)if(x.equals(a.opt(i)))return true;
        return false;
    }
    static List<FreeModelCapabilities> fromVerifiedCatalog(String json,List<String> allowed) throws JSONException {
        Set<String> eligible=new HashSet<>(allowed);
        JSONArray models=new JSONObject(json).getJSONArray("data");
        List<FreeModelCapabilities> out=new ArrayList<>();
        Set<String> seen=new HashSet<>(),duplicate=new HashSet<>();
        for(int i=0;i<models.length();i++){
            JSONObject row=models.optJSONObject(i);if(row==null)continue;
            Object ident=row.opt("id");if(!(ident instanceof String))continue;
            String id=(String)ident;
            if(!eligible.contains(id)||!OpenRouterClient.exactFree(id))continue;
            if(!seen.add(id)){duplicate.add(id);continue;}
            JSONObject top=row.optJSONObject("top_provider");
            int context=positive(row.opt("context_length"));
            int providerCtx=top==null?0:positive(top.opt("context_length"));
            if(context>0 && providerCtx>0)context=Math.min(context,providerCtx);
            int max=top==null?0:positive(top.opt("max_completion_tokens"));
            if(context>0 && max>0)max=Math.min(context,max);
            JSONArray parameters=row.optJSONArray("supported_parameters");
            out.add(new FreeModelCapabilities(id,context,max,
                advertised(parameters,"reasoning")||advertised(parameters,"include_reasoning"),
                advertised(parameters,"structured_outputs")||advertised(parameters,"response_format")));
        }
        out.removeIf(item->duplicate.contains(item.id));
        out.sort((a,b)->a.id.compareTo(b.id));
        return Collections.unmodifiableList(out);
    }
    private static double score(String id,Map<String,Double> quality){
        Double s=quality==null?null:quality.get(id);
        return s!=null && Double.isFinite(s) && s>=0 && s<=1?s:-1;
    }
    /** Optional caller-provided verified measurements only; no parameter-count/name heuristics,
     * no extra inference or fallback. Capacity bounds must already be observed if required.
     * Alphabetic tie/default is labelled unmeasured, not "best".
     */
    public static List<FreeModelCapabilities> rank(List<FreeModelCapabilities> snapshot,
                int minContext,int minOutput,Map<String,Double> measuredQuality){
        if(snapshot==null||minContext<0||minOutput<0)return Collections.emptyList();
        List<FreeModelCapabilities> out=new ArrayList<>();
        for(FreeModelCapabilities item:snapshot)
            if(item!=null && OpenRouterClient.exactFree(item.id) &&
                item.contextTokens>=minContext && item.maxCompletionTokens>=minOutput)out.add(item);
        out.sort((a,b)->{int c=Double.compare(score(b.id,measuredQuality),score(a.id,measuredQuality));
            return c!=0?c:a.id.compareTo(b.id);});
        return Collections.unmodifiableList(out);
    }
}
