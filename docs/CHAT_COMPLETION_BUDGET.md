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
silently clip the current user question. Where the byte ceiling safely fits
but under-allocates output, refine with the following bounded local probe.

Interactive output target cap: greeting/ack 256, ordinary 768, direct logic/math
896, explicit continuation 896; always at most loadedContext minus bound minus
reserve. Require at least 96 output tokens. Drop oldest *whole* prior user/
assistant pairs to approach the preferred reserve (half context or target cap).
Never truncate current user text. Optional short answer-first system guidance
only for direct reasoning questions, not creative writing/code/translation or
explicit detail requests. If model template rejects system role, retry without
optional instruction. If even current question does not leave minimum reserve and cannot safely use
the one-token probe, report a shorter-question requirement; do not generate
or hide a clipped prompt.
The actual model may ignore style instructions: compare the expected final
answer, not just stream success.

### One-token prefill probe (known bundled Qwen3 only)

The exact reported RU problem is 451 UTF-8 bytes before template overhead.
An illustrative Qwen template + answer-first guidance is ~606 bytes, leaving
only 386 output tokens with the conservative byte ceiling: worse than old512.
Do not declare this safe estimate an improvement. When the conservative
formatted ceiling + reserve + 1 fits loaded context, but output is below
preferred target (e.g. 512 for direct reasoning at 1024), perform **one silent
local one-token generation** on the exact formatted prompt. No probe on ample
budget, unknown imported tokenizer, or unsafe upper bound. The engine is reset
before probe; pinned SDK documents reset as clearing KV and sampling state.
Capture native Completed profile promptTokens/generatedTokens/stopReason, accept
only completed, plausible count, <=1 generated token and explicit normal reason
length/eos/stop_sequence. This is measured native count, not an estimate.
Do not display or keep the probe's output, add history, or send cloud.
If cancelled or hot, stop without answering or latching proof. If invalid or
missing profile/error, retain the conservative plan if it can still generate;
contradictory native evidence (over-context count, exceeded one-token cap,
context_length or native cancellation) fails closed instead of trusting a
contradicted upper bound. Reset the same engine again (no model reload/new KV
allocation), reuse byte-for-byte identical formatted prompt, and compute max
output <= loadedContext - actual measured promptTokens - reserve. Native GPU
counter baseline is re-captured **after** probe/reset; proof must measure
actual generation, not probe. Record added probe overhead ms, measured count,
raw probe reason/error and final native prompt/output metrics separately.
Actual-generation count must agree with probe count; mismatch is not treated as
final completion. User cancellation checked before actual generation. In non-streaming formatting/reset phases, Stop marks intent without invoking native stopStream concurrently with reset; during probe/answer stream it stops native generation. Explicit native context error also fails closed. Extra
prefill is material on CPU and included in wall/first-fragment latency; do not
run it unnecessarily. A future count-only API on the same loaded tokenizer
would be preferable once available. No context or model memory increase.

## Completion, copy, and continuation

`ChatCompletionBudget.Completion` contains exact `answerText` (current fragment,
without labels), nullable raw `sdkStopReason`, nullable native token metrics,
requested plan, streamCompleted and outcome. EOS/stop_sequence are normal
termination, length/context_length truncated, user cancellation distinct,
unknown/missing reason stays unknown. If native generated count reaches the
request cap but reason is missing/unknown, label possible budget limit, **do not**
substitute a reason. Any observed context overflow or measured probe/final prompt-count mismatch is distinctly marked. These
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

`ChatCompletionBudgetTest` verifies short RU logic template has >512 safe output tokens without probe, exact long
reported RU prompt's conservative regression and **synthetic** native probe refinement
(does not claim actual device count), safe/unsafe probe cases and mismatch detection,
history-pair eviction decision,
large-input refusal, optional direct-answer guidance, imported estimate, raw
length/context/eos/user/unknown reasons, profile overflow, copy text isolation,
Unicode tail and two-continuation cap. It does not test native inference or
guarantee semantic correctness. Physical acceptance: same 4B model/context,
ask the exact professions problem after greeting; capture native stop_reason,
input/output token counts, requested budget, measured probe count/overhead if used, response and expected Anna=engineer,
Victor=doctor, Boris=teacher, age B>V>A. If truncated, confirm visible label,
manual continuation locally, no unexpected cloud, final conclusion. Compare
wall time/PSS/thermal to 0.3. No change to benchmark prompts/samplers or fixed
512 standard / 128 CPU-GPU comparison output caps; keep benchmark results
comparable.
