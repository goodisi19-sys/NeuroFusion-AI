package com.neurofusion.ai.cloud;

import android.content.Context;
import android.content.SharedPreferences;
import org.json.JSONArray;
import org.json.JSONObject;

/** Non-secret local safety ledger. Pending POST survives process death; never refunds attempts. */
public final class PersistentCloudLedger implements OpenRouterClient.Ledger {
    private static final Object LOCK=new Object();
    private static volatile boolean storageFailed;
    private static final String STATE="ledger_v1";
    private static final long MINUTE=60_000L,DAY=86_400_000L;
    private final SharedPreferences prefs;
    public PersistentCloudLedger(Context context) {
        prefs=context.getApplicationContext().getSharedPreferences("cloud_guard",Context.MODE_PRIVATE);
    }
    private JSONObject read(long now) throws Exception {
        String raw=prefs.getString(STATE,null);
        if(raw==null)return new JSONObject().put("last",now).put("blocked",false).put("pending",false)
                .put("cooldown",0).put("meta",new JSONArray()).put("inference",new JSONArray());
        JSONObject state=new JSONObject(raw);
        if(!(state.get("blocked") instanceof Boolean) || !(state.get("pending") instanceof Boolean) ||
                now<state.getLong("last") || state.getLong("cooldown")<0)
            throw new IllegalStateException("Unsafe ledger");
        state.getJSONArray("meta");state.getJSONArray("inference");
        return state;
    }
    private void write(JSONObject state) {
        if(!prefs.edit().putString(STATE,state.toString()).commit())storageFailed=true;
    }
    private static long now(){return System.currentTimeMillis();}
    @Override public boolean blocked() {
        synchronized(LOCK) {
            if(storageFailed)return true;
            try {
                JSONObject s=read(now());
                return s.getBoolean("blocked") || s.getBoolean("pending");
            }catch(Exception e){storageFailed=true;return true;}
        }
    }
    @Override public boolean reserveMetadata(){return reserve(false);}
    @Override public boolean reserveInference(){return reserve(true);}
    private boolean reserve(boolean inference) {
        synchronized(LOCK) {
            if(storageFailed)return false;
            try {
                long t=now();JSONObject s=read(t);
                if(s.getBoolean("blocked") || s.getBoolean("pending") || t<s.getLong("cooldown"))return false;
                String field=inference?"inference":"meta";
                JSONArray source=s.getJSONArray(field),retained=new JSONArray();
                int minute=0;
                for(int i=0;i<source.length();i++) {
                    long then=source.getLong(i);if(then<0 || then>t)throw new IllegalStateException("Invalid time");
                    if(t-then<DAY) {retained.put(then);if(t-then<MINUTE)minute++;}
                }
                int maxMinute=inference?ZeroCostPolicy.MAX_REQUESTS_PER_MINUTE:4;
                int maxDay=inference?ZeroCostPolicy.MAX_REQUESTS_PER_DAY:50;
                if(minute>=maxMinute || retained.length()>=maxDay)return false;
                retained.put(t);s.put(field,retained).put("last",t);
                if(inference)s.put("pending",true);
                write(s);return !storageFailed;
            }catch(Exception e){storageFailed=true;return false;}
        }
    }
    @Override public void finishInference(boolean verified) {
        synchronized(LOCK) {
            if(storageFailed)return;
            try {
                long t=now();JSONObject s=read(t);
                if(!verified)s.put("blocked",true);
                s.put("pending",false).put("last",t);write(s);
            }catch(Exception e){storageFailed=true;}
        }
    }
    @Override public void cooldown(long milliseconds) {
        synchronized(LOCK) {
            if(storageFailed)return;
            try {
                long t=now();JSONObject s=read(t);
                s.put("last",t).put("cooldown",Math.max(s.getLong("cooldown"),
                        t+Math.max(MINUTE,Math.min(DAY,milliseconds))));write(s);
            }catch(Exception e){storageFailed=true;}
        }
    }
    @Override public void blockBilling(){finishInference(false);}
}
