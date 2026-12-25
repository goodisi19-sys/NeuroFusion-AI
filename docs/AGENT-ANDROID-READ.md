# Agent · GitHub read (Android prototype)

Base: accepted integration commit 247ecbbabc38dbfef08620526e06a655127a487e. The tested harness and public GitHub reader code were imported from ca4a0c22eccb294c20ac537aa71845de098cea95. Integrated into isolated 0.4 core after source CI #67 and completion #78; 0.3 unchanged. No model or signed APK changed.

## Actual workflow

1. Chat menu → Agent · GitHub (read). Activity is internal/non-exported, no external app access or new manifest permissions.
2. Enter `https://github.com/owner/repo`, or a GitHub file permalink `https://github.com/owner/repo/blob/<40hex commit SHA>/path`. No branch lookup/redirect/URL fetch. Mutable ref, other host, query, credential, port, or traversal is refused.
3. Preview a deterministic locally constructed two/three-step plan: metadata, up to 10 open issues, optional text file (exact immutable commit ref). This is not a model planner or full autonomous agent. Preparing/checkpointing performs zero network requests.
4. Each step opens a local confirmation showing fixed host api.github.com, exact repository, operation, and path/SHA where applicable. Only that specific user-confirmed step runs. No source text can authorize additional steps. No credentials, paid services, AI delegation, write endpoints or mail.
5. Result is presented as untrusted display-only public text (including a clear provenance label, repo/ref/path). No HTML rendering, no auto-link fetching, no execution, no model prompt. Issue bodies are truncated with marker; file is strict UTF-8 <=64KiB. No secret collection or private repository access.
6. Read result is committed atomically in app-private no-backup directory before the successful task step checkpoint. Only completed-step files are displayed. On restart, the active task and already completed results restore. Remaining steps still require new confirmation. Process death in an in-progress operation is treated as uncertain and blocked, not automatically repeated. Stop cancels future actions; the user may create a new plan after a stop/terminal/uncertain state. Leaving Activity signals cancellation; current bounded network call may unwind for up to its timeout. No hidden background agent.
7. App-private quota reserves each request before transport (20 per rolling hour window persisted across plans/restarts); 403/429 or zero remaining blocks for an hour. No automatic retry/scheduler. Client retains its fixed 8-call cap, 12-second total timeout, no redirects/auth/cookies, exact read route restrictions.

Data persisted only in app private no-backup task directory and preferences: selected public link, plan/checkpoint, bounded result files, quota. No raw content written to public logs. Previous task directories are kept rather than overwritten; no task-history UI or purge controls yet. Checkpoint is not encrypted, and atomic replacement is process-restart recovery not a power-loss durability guarantee. Do not feed confidential content into a public reader. Production external mutations remain blocked pending encrypted transactional outbox and explicit confirmations from AGENT-HARNESS.md.

## Validation

- JVM harness and public reader mocks from previous branches plus Android unit tests for deterministic repo/file plan, immutable SHA, rejected hosts/paths and committed-result recovery.
- Source Android CI compiles current CPU/GPU project and runs all unit tests; integration CI also builds lean APK, retaining the pinned GPU runtime and JVM harness self-check. No model weights. Physical real network workflow still requires user-requested device smoke (select known public repo/commit and compare returned text). No live GitHub request made by development agents.
- Future private/modify GitHub OAuth, Gmail compose/read, screen/other AI app integration, model-generated tool plan, and real long-running agent scheduler remain separate tasks; no claims of implementation.
