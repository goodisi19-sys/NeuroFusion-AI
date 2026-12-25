package com.neurofusion.ai.cloud;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/** Deterministic automatic selection from the existing client's verified zero-price table.
 * No generated IDs, paid variants or aliases. Rankings only from separately trusted,
 * measured quality data; without measurements use a stable, unranked default.
 * The caller must display selected model before per-query disclosure. */
public final class FreeModelSelector {
    private FreeModelSelector(){}
    public static String choose(List<String> verifiedIds,Map<String,Double> measuredQuality){
        if(verifiedIds==null)return null;
        List<String> eligible=new ArrayList<>();
        for(String id:verifiedIds)
            if(id!=null && id.matches("[A-Za-z0-9._-]+/[A-Za-z0-9._-]+:free") && !eligible.contains(id))eligible.add(id);
        if(eligible.isEmpty())return null;
        Collections.sort(eligible);
        String best=eligible.get(0);
        double bestScore=-1;
        if(measuredQuality!=null){
            for(String id:eligible){
                Double score=measuredQuality.get(id);
                if(score!=null && Double.isFinite(score) && score>=0 && score<=1 && score>bestScore){
                    best=id;bestScore=score;
                }
            }
        }
        return best;
    }
}
