package com.neurofusion.ai;

import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.regex.Pattern;

/** Pure interactive chat budget/stop interpretation. Benchmarks must not call this.
 * Pinned GenieX has no Android tokenizer-count API. For bundled Qwen3 byte-BPE,
 * formatted UTF-8 bytes conservatively bound ordinary tokens; reserve 32 tokens
 * for boundary/special handling. Unknown imported tokenizers use a more conservative
 * estimate, not a proven exact count. Never change loaded context or dispatch cloud.
 */
public final class ChatCompletionBudget {
    private ChatCompletionBudget(){}
    public static final int RESERVE=32;
    public static final int MIN_OUTPUT=96;
    public static final int MAX_CONTINUATIONS=2;
    public static final int MAX_COMBINED_CHARS=32768;
    public enum Kind { SHORT, DIRECT_REASONING, GENERAL, CONTINUATION }
    public enum Outcome { COMPLETE, TRUNCATED, POSSIBLE_BUDGET_LIMIT, CONTEXT_OVERFLOW, PROBE_MISMATCH, CANCELLED, UNCONFIRMED }
    private static final Pattern DIRECT=Pattern.compile("(?iu)(?<![\\p{L}\\p{N}])(?:кто|сколько|реши|вычисли|рассчитай|задача|логика|профессии|возраст|докажи|solve|calculate|how many|who is|logic puzzle)(?![\\p{L}\\p{N}])");
    private static final Pattern OTHER=Pattern.compile("(?iu)(?<![\\p{L}\\p{N}])(?:напиши|сочини|стих|рассказ|переведи|код|программу|подробно|пошагово|эссе|write|translate|poem|story|code|detailed)(?![\\p{L}\\p{N}])");
    public static final String ANSWER_FIRST="Answer in the user's language. Give the result first, then brief reasoning.";
    public static final String CONTINUE_SYSTEM="Continue. Give missing final answer first. Do not repeat.";
    public static final String CONTINUE_USER="Продолжи. Если итог не дан, сначала итог.";
    public static Kind kind(String question) {
        String q=question==null?"":question.trim().toLowerCase(Locale.ROOT);
        if(q.matches("(?:привет|здравствуй(?:те)?|добрый день|спасибо|ок|hi|hello|thanks)[.!? ]*"))return Kind.SHORT;
        if(!OTHER.matcher(q).find() && DIRECT.matcher(q).find())return Kind.DIRECT_REASONING;
        return Kind.GENERAL;
    }
    public static String systemInstruction(Kind kind) {
        if(kind==Kind.DIRECT_REASONING)return ANSWER_FIRST;
        if(kind==Kind.CONTINUATION)return CONTINUE_SYSTEM;
        return "";
    }
    public static int desired(Kind kind) {
        if(kind==Kind.SHORT)return 256;
        if(kind==Kind.DIRECT_REASONING || kind==Kind.CONTINUATION)return 896;
        return 768;
    }
    public static final class Plan {
        public final int context, promptUpperBound, budgetPromptTokens, reserve, maxOutput, preferredOutput, historyPairsDropped;
        public final Integer measuredPromptTokens;
        public final boolean knownByteBpe,probeConflict;
        public final Kind kind;
        private Plan(int context,int bound,Integer measured,int output,int preferred,int dropped,boolean known,Kind kind,boolean conflict){
            this.context=context;this.promptUpperBound=bound;this.measuredPromptTokens=measured;
            this.budgetPromptTokens=measured==null?bound:measured;this.reserve=RESERVE;this.maxOutput=output;
            this.preferredOutput=preferred;this.historyPairsDropped=dropped;this.knownByteBpe=known;this.kind=kind;this.probeConflict=conflict;
        }
        public boolean canGenerate(){return !probeConflict && maxOutput>=MIN_OUTPUT;}
        public boolean canProbe(){return !probeConflict && knownByteBpe && measuredPromptTokens==null && maxOutput>0 && maxOutput<preferredOutput;}
        public boolean shouldDropHistory(int remainingPairs){return remainingPairs>0 && maxOutput<preferredOutput;}
    }
    public static Plan plan(String formatted,int context,boolean knownByteBpe,Kind kind,int droppedPairs) {
        if(formatted==null || context<1 || kind==null || droppedPairs<0)throw new IllegalArgumentException("Invalid budget input");
        long bytes=formatted.getBytes(StandardCharsets.UTF_8).length;
        // Generic GGUF normalization can expand text; add conservative estimate for unknown tokenizer.
        long bound=knownByteBpe?bytes:bytes+2L*formatted.codePointCount(0,formatted.length());
        int estimate=(int)Math.min(Integer.MAX_VALUE,bound);
        int available=(int)Math.max(0L,(long)context-estimate-RESERVE);
        int output=Math.min(desired(kind),available);
        int preferred=Math.min(desired(kind),Math.max(MIN_OUTPUT,context/2));
        return new Plan(context,estimate,null,output,preferred,droppedPairs,knownByteBpe,kind,false);
    }
    /** Refine a safe known-byte-BPE plan with a one-token prefill probe on the exact
     * formatted prompt and same loaded engine, after reset. Only trust completed
     * native profiles with a normal one-token termination. Actual generation must
     * reset the engine again and reuse the exact same formatted text.
     */
    public static Plan refineFromProbe(Plan original,boolean completed,String rawReason,Long promptTokens,Long generatedTokens){
        if(original==null)throw new IllegalArgumentException("Missing plan");
        String reason=rawReason==null?"":rawReason.trim().toLowerCase(Locale.ROOT);
        if(!original.canProbe() || !completed)return original;
        // A contradictory native result is not merely missing evidence. Do not
        // trust a fallback bound or cap if the backend exceeded it.
        if("context_length".equals(reason) || "user".equals(reason) || "cancelled".equals(reason) || "canceled".equals(reason) ||
           (promptTokens!=null && (promptTokens>original.context || promptTokens>(long)original.promptUpperBound+original.reserve)) ||
           (generatedTokens!=null && generatedTokens>1))
            return new Plan(original.context,original.promptUpperBound,null,0,original.preferredOutput,
                    original.historyPairsDropped,original.knownByteBpe,original.kind,true);
        if(promptTokens==null || generatedTokens==null || promptTokens<=0 || generatedTokens<0 ||
            !("length".equals(reason) || "eos".equals(reason) || "stop_sequence".equals(reason)))return original;
        int available=Math.max(0,original.context-promptTokens.intValue()-original.reserve);
        return new Plan(original.context,original.promptUpperBound,promptTokens.intValue(),
                Math.min(desired(original.kind),available),original.preferredOutput,
                original.historyPairsDropped,original.knownByteBpe,original.kind,false);
    }
    /** Exact response text kept separate from status and diagnostic metadata. */
    public static final class Completion {
        public final String answerText;
        /** Raw SDK stop reason, may be null or unknown; never invented. */
        public final String sdkStopReason;
        public final Long promptTokens,generatedTokens;
        public final boolean streamCompleted;
        public final Outcome outcome;
        public final Plan plan;
        private Completion(String answer,String reason,Long prompt,Long generated,boolean completed,Outcome outcome,Plan plan){
            this.answerText=answer;this.sdkStopReason=reason;this.promptTokens=prompt;this.generatedTokens=generated;
            this.streamCompleted=completed;this.outcome=outcome;this.plan=plan;
        }
        public boolean mayContinue(){
            return !answerText.trim().isEmpty() && (outcome==Outcome.TRUNCATED ||
                outcome==Outcome.POSSIBLE_BUDGET_LIMIT || outcome==Outcome.CONTEXT_OVERFLOW);
        }
        public boolean finalAnswer(){return outcome==Outcome.COMPLETE;}
    }
    public static Completion finish(String answer,String rawReason,Long promptTokens,Long generatedTokens,
                                    boolean completed,boolean userStopping,Plan plan) {
        if(plan==null)throw new IllegalArgumentException("Missing plan");
        String raw=rawReason==null?"":rawReason.trim().toLowerCase(Locale.ROOT);
        Outcome outcome;
        if(userStopping || "user".equals(raw) || "cancelled".equals(raw) || "canceled".equals(raw))
            outcome=Outcome.CANCELLED;
        else if(!completed)outcome=Outcome.UNCONFIRMED;
        else if(promptTokens!=null && generatedTokens!=null && promptTokens>=0 && generatedTokens>=0 &&
                (promptTokens>plan.context || generatedTokens>(long)plan.context-promptTokens))
            outcome=Outcome.CONTEXT_OVERFLOW;
        else if(plan.measuredPromptTokens!=null && (promptTokens==null || promptTokens.longValue()!=plan.measuredPromptTokens.longValue()))
            outcome=Outcome.PROBE_MISMATCH;
        else if("length".equals(raw) || "context_length".equals(raw) || "max_tokens".equals(raw))
            outcome=Outcome.TRUNCATED;
        else if("eos".equals(raw) || "stop_sequence".equals(raw))outcome=Outcome.COMPLETE;
        else if(generatedTokens!=null && generatedTokens>=plan.maxOutput && plan.maxOutput>0)
            outcome=Outcome.POSSIBLE_BUDGET_LIMIT;
        else outcome=Outcome.UNCONFIRMED;
        return new Completion(answer==null?"":answer,rawReason,promptTokens,generatedTokens,completed,outcome,plan);
    }
    /** In-memory, local-only continuation. Original question retained unchanged.
     * Each new generation gets a bounded tail, not an unbounded history or extra KV cache.
     */
    public static final class Pending {
        public final String question,combinedAnswer;
        public final int attempts;
        private Pending(String question,String combined,int attempts){
            this.question=question;this.combinedAnswer=combined;this.attempts=attempts;
        }
        public static Pending initial(String question,String answer) {
            if(question==null || question.trim().isEmpty() || answer==null || answer.trim().isEmpty() ||
                    answer.length()>MAX_COMBINED_CHARS)throw new IllegalArgumentException("Invalid continuation");
            return new Pending(question,answer,0);
        }
        public boolean canContinue(){return attempts<MAX_CONTINUATIONS && combinedAnswer.length()<MAX_COMBINED_CHARS;}
        public Pending append(String fragment){
            if(!canContinue() || fragment==null || fragment.trim().isEmpty() || combinedAnswer.length()+fragment.length()+1>MAX_COMBINED_CHARS)
                throw new IllegalArgumentException("Continuation limit");
            return new Pending(question,combinedAnswer+"\n"+fragment,attempts+1);
        }
        public String tail(int maxUtf8Bytes){
            if(maxUtf8Bytes<=0)return "";
            int i=combinedAnswer.length(),remaining=maxUtf8Bytes;
            while(i>0){
                int cp=combinedAnswer.codePointBefore(i),len=utf8Bytes(cp);
                if(len>remaining)break;
                i-=Character.charCount(cp);remaining-=len;
            }
            return combinedAnswer.substring(i);
        }
    }
    private static int utf8Bytes(int cp){return cp<=0x7f?1:cp<=0x7ff?2:cp<=0xffff?3:4;}
}
