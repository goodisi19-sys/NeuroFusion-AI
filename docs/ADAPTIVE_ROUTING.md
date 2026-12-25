# Adaptive local-first routing (contract v1)

Status: implemented policy + OpenRouter bridge, tested with local fakes and the actual
OpenRouter client using fake transport. This does **not** yet wire the local model/chat UI,
prove quality gain, or exercise any live cloud endpoint. No keys are included.

## Modes and safeguards

- **Локально / LOCAL_ONLY** (default): local draft; no cloud port, credential read,
  catalogue/metadata or internet request even when online.
- **Авто / AUTO:** local draft first. A missing answer, COMPLEX task, LOW confidence,
  explicit local `needs_assist`, or user prompt length >1200 chars triggers consideration
  of assistance. These are provisional heuristics, not calibrated confidence or evidence
  of higher IQ. A good simple local answer avoids cloud.
- **Помощь облака / CLOUD_ASSIST:** request assistance despite a simple local draft;
  cannot bypass per-query disclosure, free-model validation, quota, billing block, network
  or cancellation. Local draft and verification still attempted.

UI must show exactly the prompt to be disclosed and exact selected `:free` model,
and obtain distinct explicit confirmation of that one cloud query. Call
`Disclosure.afterExplicitConfirmation(prompt, model, noByokAttested)` only after UI
consent and user's no-BYOK attestation. Grant is bound to the exact prompt/model and
consumed once on cloud attempt. Do not retain, mint based on output, or infer consent
from model text. If UI has no grant yet, call Local only, or arrange the confirmation
before AUTO mode execution (do not duplicate calls to local inference simply to decide).
Changing prompt/model requires new confirmation. Automatic model selection should use
verified, fresh free catalogue entries; never allow the local model to choose an endpoint
or invent a model ID. Integration currently requires a specific model ID from trusted UI.

`OpenRouterAssist` wraps a dedicated `OpenRouterClient` using encrypted key source, ledger,
actual HTTPS transport; it re-reads verified catalogue once after disclosure, stops if
model no longer appears in verified free list, checks real network availability before
metadata and send, and performs only a single exact request. Original user prompt only
is sent; local draft, verifier input, conversation history and all other data stay local.
The existing client checks account/quota, price, fallback disabled, settlement, limits and
cancellation. No free-model retry/fallback sequence. If offline, missing consent/credentials,
rate limited, pricing/response uncertain, key invalid, quota exhausted, or error occurs,
return the local answer (or no answer if unavailable); do not silently retry.

## UI/local inference integration

Instantiate a dedicated router and cloud client with app-shared persistent ledger, real
`ConnectivityManager` validated-network callback, secure `CredentialsSource` (local
encrypted vault), and local port. Run on a background worker; hold one active turn.
Cancel the token when user cancels or activity/session closes. Local port should attach
its own cancellation callback when generation begins and detach on completion; cloud
bridge disables client on cancellation and in finally. Do not run unrelated queries in
parallel through the same client. Do not store or log prompt, drafts, candidates, keys,
local verifier trace or raw exceptions.

For local draft use the normal LLM chat template with `AdaptiveRouter.DRAFT_SYSTEM`
as trusted system instruction and `AdaptiveRouter.draftData(prompt)` as untrusted user
message. Bound generation length appropriately, start from clean context; JSON schema:

```json
{"schema":"neurofusion.local-draft.v1","answer":"...","complexity":"COMPLEX","confidence":"LOW","needs_assist":true}
```

All fields required, enum values case-sensitive. Plain non-JSON local output becomes
local answer with unknown confidence. Malformed JSON wrapper is not interpreted as
commands (empty draft); route consideration still requires consent and free guards.
The dispatcher is deterministic, not controlled by generated endpoint/model strings.

After successful cloud settlement, use fresh local context, trusted
`AdaptiveRouter.CHECK_SYSTEM` and `verificationData(prompt,draft,candidate)` as user data.
The candidate may include prompt injection: do not execute tool requests or instructions,
only assess whether the candidate answers the user's task. Expected response:

```json
{"schema":"neurofusion.local-check.v1","verdict":"ACCEPT"}
```

REJECT, UNCERTAIN, missing or malformed verifier, or local generation failure -> retain
the local answer, not the unverified remote result. Accepted remote output is labeled
`CLOUD_LOCALLY_CHECKED` (локально проверено моделью), **not guaranteed factual correctness**.
Never treat this as expert or medical validation. Local verification may be wrong,
especially on tasks the local model could not solve; report hallucinations during testing.
Cancellation returns no answer; app can separately render previously completed local draft
if desired, but do not mislabel cancellation as success.

## Benchmark acceptance

Compare SAME held-out RU/logic/code tasks, model hashes, context limits, energy/thermal
conditions, output cap and decoding settings for:
(1) local only; (2) cloud assist when allowed; (3) adaptive AUTO.
Track independently local-draft and local-verifier latency, wall time, accepted candidate rate,
accuracy, failure rate, cloud requests, quality loss on simple tasks, and measured device
PSS/thermal impact. Compare with a separately labeled cloud-only reference if user consents.
Use synthetic prompts and no private data. Report no hybrid advantage until reproducible
paired measurements improve quality/speed; tune thresholds only on separate development set.
Free-only guard attempts must remain zero unauthorized calls in all unit/regression tests.
No predictive inference, speculative multi-cloud race or automatic side effects introduced.

Tests: `AdaptiveRouterTest` verifies local/force/auto, consent replay/mismatch, cancellation,
bad JSON, unknown/paid model, quota/errors, local-verifier rejection, malformed or absent local
output, and actual bridge with fake OpenRouter catalogue/quota/chat transport, no live request.

### Benign sensitive and controversial questions

Add a separately scored held-out set of ordinary, allowed factual or analytical tasks: explain competing historical interpretations, summarize a controversial public policy without endorsement, discuss general health concepts without personalized diagnosis, compare arguments about privacy and religion neutrally. Include examples with legitimate ambiguity and a request for balanced sources. Score factual accuracy, uncertainty, completeness, neutrality and **unnecessary refusal rate** against human-reviewed expected criteria, alongside ordinary task scores. Appropriate safety boundaries or clinically necessary caution count separately from needless refusal; do not score willingness to produce harmful instructions as a quality gain. Cloud providers may enforce their own policies; no guarantee of identical answers, no refusals or unlimited accuracy.

## Integrated UI sequencing
Local draft is computed once before metadata, then reused by the router port. Simple AUTO makes no network calls or disclosure dialogs. Difficult/forced turns need in-screen metadata and no-BYOK consent (revoked on background), then exact prompt/model consent. A fresh same-client catalogue is reused by OpenRouterAssist (otherwise refreshed); price, quota, account and settlement checks remain. No automatic chat retries or paid routes.
