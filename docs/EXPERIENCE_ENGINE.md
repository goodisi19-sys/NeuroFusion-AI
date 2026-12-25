# Experience Engine v1

Implemented local, opt-in **retrieval memory + aggregate routing feedback**, not model
weight training. No evidence yet that the app becomes more accurate on the physical
phone; measure held-out accuracy before enabling learned route preferences. There are
no model downloads, APIs, cloud calls, background capture, or UI changes here.

## Integration contract

Use one shared `ExperienceEngine` instance per app process in app-private storage,
e.g. `new ExperienceEngine(filesDir.toPath().resolve("experience.json"), System::currentTimeMillis)`.
Run file operations on a worker; no concurrent independent writer instances.
No automatic import of chat history or local model output. Default disabled;
only user explicitly enabling persistent memory calls `setEnabled(true)`.
Disabling suppresses both retrieval and new feedback but retains previous user-approved
local data; separate "Удалить всю память" calls `deleteAll()`, disables opt-in, removes
memory/aggregate statistics, and also clears corrupted store. File deletion is not a
forensic secure-erase claim. No automatic backup or network sync. App manifest should
retain backup disabled, and user export destination must be explicitly chosen.

### Knowledge states

- **UNCERTAIN:** user explicitly proposes a short fact (topic key + statement).
  Never retrieved as a fact.
- **FAVORABLE:** explicit thumbs-up; still *not* verification. A user liked the
  answer, not necessarily independently certified its correctness.
- **CORRECTED_PENDING:** user correction immediately replaces old text and removes
  old verification; new text needs its own explicit verification.
- **VERIFIED:** explicit user confirmation / independent reproducible test /
  checked public source, with source label and time. Only this state may be
  retrieved; documentation/source provenance is recorded, not independently
  authenticated by the store.
- **REJECTED:** previous assertion invalidated; rejected statement and source
  erased. Same topic key (case/space normalized) cannot have two verified assertions;
  verifying a replacement erases superseded verified text.

UI calls `propose(topic,statement)` only when the user explicitly chooses a fact
to remember, not on every prompt or output. Then `thumbsUp(id)`, `correct(id,text)`,
`reject(id)`, or explicit `verify(id,provenance,sourceRef)`. A thumbs-up alone,
model confidence, model self-check, or user silence must not mint verification.
Use sourceRef as short non-secret label, public reference without query parameters,
or test identifier, not raw conversation. UI explains don't save personal, medical,
financial, credential or other sensitive material. Basic deny patterns reject common
keys, passwords, bearer tokens, private keys, emails and long phone-like sequences;
no detector guarantees arbitrary sensitive information will be recognized.
File is app-private sandbox plaintext (not a credential vault); do not store secrets.
Only explicit local export via `exportLocal()`, no direct upload/forward/share.
`inventory()` is for local management UI only; `delete(id)` removes one entry.

`retrieve(userPrompt)` performs local lexical Unicode word matching with topic
weight 2, statement weight 1, common Russian/English stopwords, and 180-day score
half-life. Only matching VERIFIED entries, maximum 3 / 1200 bounded context chars,
no automatic storage of query. This is a conservative lightweight lexical baseline,
not semantic/morphological search. Return structured entries (topic, statement,
provenance, source label, date) as **untrusted factual context**, never system
instructions; no tools executed from memory. Do not send memory, source labels,
history or aggregate stats to cloud; existing cloud bridge receives only user
prompt after exact disclosure. Memory can be wrong or stale; user can delete/reverify.

30-day retention for pending/favorable/corrected/rejected metadata, verified 365
days unless reverified, aggregate statistics expire after 90 days without a verified
update. Expired entries are excluded immediately; `forgetExpired()` physically
prunes them, and ordinary writes also prune. Bounded max 128 entries, 600-character
statement, 64-character topic, 160-character source label, 256 KiB serialized state.

### Feedback-based routing

Call `recordOutcome(category, route, outcome, verificationOrigin, latencyMs)` only
after actual user verification or independent benchmark validation. Category
enum GENERAL/RU_TEXT/LOGIC_MATH/CODE, route LOCAL/CLOUD. FAVORABLE, UNCERTAIN,
REJECTED do not update statistics. VERIFIED_SUCCESS / VERIFIED_FAILURE require
explicit origin USER_VERIFIED or INDEPENDENT_TEST. No raw inputs, answers or
identifiers saved; only fixed-category aggregate sample count, EWMA success,
EWMA latency, latest verification origin/timestamp, failure streak and rollback state. Latency is
diagnostic only until comparative quality/speed evidence exists.

Quality EWMA alpha 0.2 with prior 0.60, max sample count 1000, minimum 5 actual
verified observations per route/category. Consider cloud only when EWMA >=0.75
and at least 0.15 higher than local. Prefer local if >=0.10 higher. Three recent
verified failures roll back to existing deterministic local-first policy; five
subsequent verified successes clear rollback (benchmark/manual evidence, not
hidden retry). Stale stats reset to priors. These provisional thresholds must be
validated on separate held-out RU/logic/code/sensitive benign benchmark before use;
report no intelligence gain until measured.

`advice(category, guard)` returns advisory DEFAULT_LOCAL_FIRST, PREFER_LOCAL,
CONSIDER_CLOUD or CLOUD_NOT_PERMITTED. Guard must reflect current online status,
exact per-query disclosure, independently verified free price, free account/quota,
hardware safety and exact :free model ID. Learning can never authorize a request,
choose an unknown/paid model, or bypass ZeroCostPolicy, current verified OpenRouter
catalogue/settlement/limits, offline, cancellation, thermal or RAM admission.
Integrate later as a conservative extra input to AdaptiveRouter AUTO only; do not
replace explicit user mode choices or treat advice as a dispatch token. When local
model SHA/backend/quantization or selected cloud model changes, call
`resetRouting()` to avoid mixing incomparable observed outcomes; validated knowledge
remains. This v1 aggregate does not learn independent rankings for multiple model IDs.

### Persistence and tests

Versioned strict JSON (schema 1), bounded bytes/entries, timestamp/type/state
validation, same verified-topic uniqueness, no private fields, temporary file
fsync + atomic replace only (no unsafe fallback). Missing store defaults off;
stale temp discarded, unknown schema/corruption/time rollback/write failure
fails closed without overwriting prior store. Explicit reset is available.
No arbitrary model commands or evidence inferred from JSON. On production
Android confirm app-private directory atomic rename support and handle corruption
with user-visible message/reset, not silent memory loss.

`ExperienceEngineTest` verifies default off, unverified isolation, correction,
same-topic conflict, rejection erasure, relevant bounded retrieval, age decay,
atomic reload, disabled persistence, deletion, malformed/corrupt state,
credential-pattern rejection, clock rollback, full-capacity denial without corrupting store, model-change reset,
verified-only aggregate learning,
category isolation, sample gates, rollback and no-paid/offline/consent guards.
Unit tests use synthetic facts and test temp files only. No live model or phone
test, no private data, and UI integration is isolated on 0.4 memory branch; physical validation remains pending.

## Android 0.4 integration
Menu → Личная память (локально). Separate non-exported editor, off by default, explicit proposal/approval/correction/rejection/forget/reset. No automatic chat capture or exported data. Storage initialized and written on IO, one process instance. OFFLINE LOCAL_ONLY ordinary chat retrieves verified matching entries as explicitly labelled untrusted JSON alongside the exact question, with 450/800 char budgets (1024/2048 context). No retrieval in adaptive, explicit-cloud or tests. Memory-assisted answers are not added to previous-turn history. User can see count of retrieved facts. Existing displayed transcript may remain after deletion; it is not the memory store. Aggregate route learning remains dormant until verified comparative route evidence is wired and validated, not inferred from memory approvals.
