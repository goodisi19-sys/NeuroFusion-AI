# Interactive chat completion budget (0.4 candidate)

Scope: ordinary local chat at the unchanged 1024-token context of bundled
Qwen3-4B-Instruct-2507 Q3_K_S, including local fallback from AUTO. No RAM/context
increase, model/backend change, network request, automatic cloud fallback or
benchmark change. Structured adaptive draft and verifier retain their existing
fixed grammar/caps; not redefined by this feature.

## Observed issue vs hypothesis

The 0.3 ChatActivity calls native generation with fixed maxTokens=512 and retains
last four messages subject only to a 1800-character limit. It does not reserve
the final formatted prompt against loadedContext or distinguish a native
`Completed` stream event with stopReason=length/context_length from a complete
answer. A phone answer to the professions/ages problem ended mid-sentence after
a partially correct analysis. This is consistent with the fixed cap, not proof
of that particular stop reason because the earlier physical trace is absent.
We now retain/display the real SDK stop reason unchanged and actual prompt/output
token counts when returned, plus the requested budget.

Pinned SDK [LlmWrapper](https://github.com/qualcomm/GenieX/blob/071f609995470bdb0e0769ab964754adfaab7e47/bindings/android/app/src/main/java/com/geniex/sdk/LlmWrapper.kt)
has no public Android token-count method. Its [ProfilingData](https://github.com/qualcomm/GenieX/blob/071f609995470bdb0e0769ab964754adfaab7e47/bindings/android/app/src/main/java/com/geniex/sdk/bean/ProfilingData.kt)
returns promptTokens, generatedTokens and stopReason; the [C header](https://github.com/qualcomm/GenieX/blob/071f609995470bdb0e0769ab964754adfaab7e47/sdk/include/geniex.h)
also documents context_length. Do not equate transport Completed with finished
meaning or fabricate a stop reason when not returned.

## Budget and clipping

For the known bundled Qwen3 byte-BPE tokenizer, conservatively count UTF-8 bytes
of the **actual final rendered chat template** as an upper bound on ordinary
tokens: byte pieces are merged, not multiplied. Reserve 32 extra tokens for
special/boundary handling. This is deliberately an upper bound, not an actual
token count. Context=1024 unchanged. Unknown imported GGUF tokenizers get an even
more conservative estimate (bytes + 2 per Unicode code point); this is not a
formal bound for every possible normalization/tokenizer. Verify on returned
native profile, flag overflow if prompt + generated > loaded context. A safe
overestimate can reject a prompt that would actually fit; report it and never
silently clip the current user question. Implement a real count from the same
loaded tokenizer in a future SDK revision if benchmark evidence requires it;
do not load a second model or context just for counting.

Interactive output target cap: greeting/ack 256, ordinary 768, direct logic/math
896, explicit continuation 896; always at most loadedContext minus bound minus
reserve. Require at least 96 output tokens. Drop oldest *whole* prior user/
assistant pairs to approach the preferred reserve (half context or target cap).
Never truncate current user text. Optional short answer-first system guidance
only for direct reasoning questions, not creative writing/code/translation or
explicit detail requests. If model template rejects system role, retry without
optional instruction. If even current question does not leave minimum reserve,
report a shorter-question requirement; do not generate or hide a clipped prompt.
The actual model may ignore style instructions: compare the expected final
answer, not just stream success.

## Completion, copy, and continuation

`ChatCompletionBudget.Completion` contains exact `answerText` (current fragment,
without labels), nullable raw `sdkStopReason`, nullable native token metrics,
requested plan, streamCompleted and outcome. EOS/stop_sequence are normal
termination, length/context_length truncated, user cancellation distinct,
unknown/missing reason stays unknown. If native generated count reaches the
request cap but reason is missing/unknown, label possible budget limit, **do not**
substitute a reason. Any observed context overflow is distinctly marked. These
are mechanical termination classifications, not correctness guarantees.

Only final normally-terminated answers are added to history. Partial fragments
stay visible and clearly labeled, not misrepresented as fully completed.
The existing menu includes explicit "Продолжить ответ локально" (ID13) if latest
local fragment is truncated/likely capped and not cancelled. No auto retry or
network. Each continuation resets the same engine, keeps original user question
verbatim, and supplies bounded Unicode-safe tail of previous assistant response
(384→32 UTF-8 bytes chosen to fit rendered budget) as context, plus a short
continuation instruction. Maximum two user-initiated continuations per answer,
combined in-memory text capped 32768 chars. This is a new bounded generation,
not proven token-exact resume; it can repeat/alter text. If original question
and tail do not fit, report instead of silently clipping the question. On final
completion, history receives the original question and joined answer fragments.

UI integration: `lastLocalCompletion.answerText` is copyable raw response only;
append notes separately. `pendingContinuation` indicates whether to render a
continuation control; invoke `continueLocalAnswer()` via explicit local action.
Clear state on new user question / model close; keep separate from test output.
New compact transcript UI can map beginTurn, appendAnswer, note, finishTurn
without putting stop metadata in copied text. If opt-in local memory is included,
budget actual final template; omit optional memory when it cannot fit before
altering the original question. Never include memory in cloud requests/continuation.

## Acceptance and tests

`ChatCompletionBudgetTest` verifies representative RU logic template has >512
safe output tokens while staying in 1024 context, history-pair eviction decision,
large-input refusal, optional direct-answer guidance, imported estimate, raw
length/context/eos/user/unknown reasons, profile overflow, copy text isolation,
Unicode tail and two-continuation cap. It does not test native inference or
guarantee semantic correctness. Physical acceptance: same 4B model/context,
ask the exact professions problem after greeting; capture native stop_reason,
input/output token counts, budget, response and expected Anna=engineer,
Victor=doctor, Boris=teacher, age B>V>A. If truncated, confirm visible label,
manual continuation locally, no unexpected cloud, final conclusion. Compare
wall time/PSS/thermal to 0.3. No change to benchmark prompts/samplers or fixed
512 standard / 128 CPU-GPU comparison output caps; keep benchmark results
comparable.
