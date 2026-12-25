# Журнал разработки
## 0.1-diagnostic — исходники
- Android arm64-v8a, русский диагностический экран, экспорт JSON; нет разрешения INTERNET.
- CPU: целочисленная операция и проверяемая сумма. GPU: GLES 3.1 pbuffer/SSBO, результат каждого элемента проверяется после синхронизации, renderer записывается (может быть software).
- NNAPI: перечисление драйверов, операция ADD на одном явно выбранном ACCELERATOR через createForDevices, проверка 256 результатов; системный fallback не допускается, внутренний путь vendor неизвестен. NNAPI deprecated API 35. Это не доказательство физического NPU.
- Отчёт включает SoC, ABI, SDK, память, thermal до/после; это не LLM-бенчмарк и не сопоставимый CPU/GPU/NPU throughput.
- Следующий этап: QNN/GenieX, проверка лицензий и подготовки моделей SM8750/SM8850, аппаратное профилирование; далее llama.cpp CPU/OpenCL/Vulkan и качество модели.
- CI, установка, фактическое выполнение на телефоне и SHA APK подтверждаются отдельно, после сборки.

## Проверенные upstream-кандидаты (2026-12-25)
- [GenieX](https://github.com/qualcomm/GenieX) BSD-3, Qualcomm SDK SM8750/SM8850; QAIRT имеет отдельные условия. Не включать проприетарный runtime без проверки лицензии.
- [llama.cpp Snapdragon](https://github.com/ggml-org/llama.cpp/blob/master/docs/backend/snapdragon/README.md) MIT, CPU/GPU/NPU бэкенды; тестировать фактически.
- [LiteRT-LM](https://github.com/google-ai-edge/LiteRT-LM) Apache-2; [Qualcomm samples](https://github.com/google-ai-edge/litert-samples/tree/main/samples/litert/qualcomm), SM8750.
- [MLC-LLM](https://github.com/mlc-ai/mlc-llm) Apache-2, Android GPU; [PocketOrca](https://github.com/PocketOrca/PocketOrca-LLM/blob/master/docs/RELEASE-NOTES-v1.4.3.en.md) MIT, MoE ускорение заявлено автором, не проверено здесь.
- [HybridInference](https://github.com/HarvardMadSys/hybridInference) серверный проект; [LocalFirst](https://github.com/MasteraSnackin/LFO) hackathon prototype; AgentFlow неоднозначное название, не проверенный мобильный backend.
- OpenRouter — только явные free IDs и нулевая цена, без платного fallback; Gemini/Groq — проверять фактический free-tier аккаунта, fail closed. Ни один облачный адаптер пока не подключён.

## CI run #1
Setup succeeded, Android packages installation failed. Job log endpoint returned BlobNotFound, so cause unconfirmed. Updated package installation: absolute SDK manager path, explicit license acceptance, sdk_root. Added window insets and compatible text share. Re-run required.

## CI run #2
Android SDK setup and Java compile succeeded; CPU unit test task completed. Native compilation failed: NNAPI header belongs under android/NeuralNetworks.h, fixed include. APK not yet delivered.

## 0.2-local-cpu — feature/local-inference
- Diagnostic build 0.1 preserved on main. New branch uses official [GenieX CPU-only AAR v0.10.0](https://github.com/qualcomm/GenieX/releases/tag/v0.10.0), sha256 pinned from official release sidecar: 7b3ac1b8c49a0eec409492dc799ed1b75069d72e41311833349167ca84c71af3. API verified from tag [LlmWrapper](https://github.com/qualcomm/GenieX/blob/v0.10.0/bindings/android/app/src/main/java/com/geniex/sdk/LlmWrapper.kt). Maven full AAR contains QAIRT proprietary runtime, deferred pending terms. CPU-only build has BSD GenieX/llama.cpp and notices bundled; no unsupported claim of hardware acceleration.
- SAF import app-private GGUF file, validates magic, atomic rename, bounded copy, reserves disk space; no model download/network permission, CPU explicit. Model chosen by user; no model weights distributed.
- Model create/reset/stream/cancel/close using SDK. TTFT and tokens/sec from SDK profile, sampled PSS, thermal state, short history, cap response 512 tokens. Diagnostic remains accessible. Screen and lifecycle acceptance on physical device pending.
- CPU policy unit tests and ARM64 compile via Actions; statuses separate, APK not promised until CI success. No cloud API wired.

## Физическая диагностика 0.1 (пользователь, iQOO V2463A)
Android SDK 37; QTI SM8750; 8 CPU; RAM 11,661,385,728 B; initially available 3,619,397,632 B; thermal 0 before/after. CPU validated=true, checksum 32985464176640, wall 18,265,625ns/20 runs. GPU Adreno 830 GLES 3.2 validated_compute, checksum 6442811392, wall 1,855,833 ns/65536 elements. NNAPI only nnapi-reference type2 nonaccelerator; NPU execution remains unknown (direct vendor runtime to be checked). CPU and GLES computations are different and not directly comparable or LLM throughput. 
- Local CPU proof uses a conservative load gate: available RAM minus model file size, 1 GiB reserve and 256 MiB minimum context estimate. This is admission, not guaranteed OOM avoidance. On user's current available RAM, 2B Q4 baseline is preferred to 4B Q4; model selection still needs measured inference.

- CI #6 (9fcaa51e51d446291a683582b3c6c2c03a88950d): verified build/unit tests, pinned CPU runtime checksum, artifact uploaded. Runtime inference on physical device still pending. RAM gate added afterward, rebuild required.

## Подтверждение на устройстве и интеграция 0.2 (25 декабря)
- CI #3, commit `290ea60741103c301bb698399eec35ede031ce02`, diagnostic APK SHA-256 `72b9f08a9cc3bed2c69e3782951a6bbf877ba68748b045d39e2188920d47fb08`; CPU/GPU validated на iQOO, NNAPI reference only. [Run #3](https://github.com/goodisi19-sys/NeuroFusion-AI/actions/runs/51807065223).
- CI #13, source `23eadccc6a3a2c2d874cdd305645eea2b984c7a9`, build/test/runtime pin/artifact successful. [Run #13](https://github.com/goodisi19-sys/NeuroFusion-AI/actions/runs/51807999488). APK переподписан стабильной приватной development-подписью, apksigner verify V3 passed, arm64, launchable ChatActivity, no INTERNET permission; delivered APK SHA-256 `95e1b87f0b01ca984606d72b5c96054e3aa51a4d062f7ada521403123c8a96e1`. Публичный fingerprint сертификата SHA-256 `7c7276b22a6168ea3d7c381f39acb7c9c7cb78ebd32d697c934c1e082079532f`.
- Владелец подтвердил реальную локальную генерацию с тестовой 0.6B моделью: быстро отвечает, но качество недостаточное. Это функциональный smoke test, не измеренный LLM benchmark и не приёмка качества. Пользователь отказался от множества промежуточных тестов; следующий APK после существенного улучшения.
- Повторная диагностика: CPU/GPU validated, свободная RAM 3,276,910,592 B, thermal light (1). NNAPI снова только reference. Нужен отдельный аппаратный путь.
- Main fast-forward до 0.2, исходная диагностика сохранена в истории. Эксперименты отдельно: GPU OpenCL `feature/hardware-inference`, quality `feature/benchmark-suite`, free cloud policy `feature/zero-cost-policy`, OpenRouter adapter и modern UI в самостоятельных ветках. Ни один из них ещё не считается интегрированным или проверенным на устройстве.

## 0.3 GPU prototype (feature/hardware-inference)
- Source-built GenieX 071f609995470bdb0e0769ab964754adfaab7e47 and llama.cpp 19cce6919992fdffd92e0ac152caaf1e2b8f254e. Derived official toolchain image v0.2.0 pinned digest sha256:15ee49683b054763f0173eed3b5e7bae9bfb0f90ccb4609d5a8a0b05d77259fc. See upstream notes/build.md and _build-sdk.yml. QAIRT source not fetched; GENIEX_PLUGIN_QAIRT=OFF, GGML_HEXAGON=OFF, GGML_OPENCL=ON. HTP deferred until separate Hexagon SDK terms are confirmed. Source modifications and proof exported in scripts; upstream BSD/MIT notices preserved.
- CPU explicit mode and GPUOpenCL explicit mode, selected at load. Missing device is rejected by GenieX resolve_devices(), which returns nullopt when explicit list resolves empty. OpenCL GPU scheduling and execution are not claimed based on load. Instrumentation counts successful CL_DEVICE_TYPE_GPU kernel enqueue, queue sync with successful event wait, and successful scheduler OpenCL graph dispatch during inference; all three positive deltas plus completion are needed to mark GPU validated. No added blocking waits or tensor/prompt logging. Some direct OpenCL kernels bypass wrapped enqueue; counters conservative. CPU work may still occur on unsupported ops, not a pure GPU claim. Proof counters unavailable => GPU benchmark rejected. 
- Runtime verification rejects QAIRT, HTP, proprietary OpenCL and RPC libraries in AAR. Android device libOpenCL declared by upstream manifest; physical test required. NPU remains explicitly unavailable in this prototype, not a conclusion about hardware.
- CI source runtime build pending; no hardware claims. Device proof report includes requested mode, deltas, metrics and thermal state only.
- Isolated GPU source branch CI #16 passed. Integration keeps validated UI and benchmark suite; physical Adreno inference proof pending.

## Integration: manual free OpenRouter
- Separate cloud adapter CI #30 passed; merged strict opt-in cloud screen, key vault, quota policy and tests. Local inference UI never routes automatically. Android manifest now allows INTERNET and ACCESS_NETWORK_STATE for the explicit cloud screen; cleartext disabled. Real API credentials/network inference have not been tested. Source-built OpenCL and benchmark suite remain unchanged.

## Bundled model integration
- Confirmed loader branch CI #36: registry, verified copy and cancellation, atomic installation, optional imported-model selection. Integrated auto-load selects shipped Qwen3.5-2B GGUF if present; otherwise preserves imported file and never claims a lean test build has bundled weights. CPU/GPU route selection preserved without NPU claim. Manual bundled-model workflow uses same OpenCL source and proof verification as lean CI. No gigabyte weights in normal CI. Physical install, generation, packaging and model quality must be verified separately.

## Adaptive chat integration
- CI #38 confirmed routing policy and fake transport. Single chat supports local-only (unchanged streaming generation, default), Auto and Cloud Assist. Explicit metadata opt-in and no-BYOK attestation, deterministic verified free catalogue choice, exact model+prompt confirmation, then local draft, at most one cloud inference, fresh local verification or local fallback. No conversation history/drafts sent; no background requests. User stop/onStop cancels active hybrid request. Existing cloud settings retained. Adaptive mode consumes the loaded local engine with reset, never loads two full models simultaneously. Local proof stays separate from hybrid labels. Actual cloud request, quality and latency remain unmeasured on device.

## Local-first sequencing and browser connection
- CI #49 confirmed adaptive app base. Auto now computes exactly one local structured draft before metadata or disclosure; simple/adequate answers use no cloud calls. Difficult/forced turns need in-screen metadata/no-BYOK consent and exact prompt/model consent, reuse fresh same-client catalogue, one cloud call and local verifier. Browser PKCE connection merged from CI #48; separate non-exported Activity, local-only callback, encrypted key vault, explicit user sign-in, no auto approval, manual key fallback. All live provider/device tests pending. FreeModelSelector uses verified free IDs only with deterministic provisional unranked selection.

## Integrated explicit local test report
- CI #45 confirmed report storage and fixture tests; merged into bundle + GPU + adaptive + OAuth integration after CI #50 success. Tests bypass adaptive/cloud and conversation history; four-case quick suite and explicit export/delete. Model identity taken from actual loaded file, SHA-256 and bytes, registry match ID/quant where established. GPU deltas/actual evidence, profile, RAM and thermal sampled; no ordinary chat or credential logging. Physical quality and thermal/latency acceptance still pending.

## Preliminary desktop-only quality smoke (not accepted)
- llama.cpp b11938, CPU only, Qwen3.5-2B-Q4_0 (SHA-256 cd70221bebaee0503e0f6717e174250cd7825aa88438b3aabec9ad55731d9bb1), 9 fixed corpus smoke cases, nonthinking, temperature 0, seed 42, context 2048. Strict score 2/9 (ru05, ru09). ru01 facts correct but room was a string; logic02 numeric value correct but wrapper object; logic01/05 and three code tasks incorrect. Desktop median decode 0.372 tokens/s is cloud CPU only, not phone speed. Model not accepted as quality.
- Matched desktop comparison: six tasks, provisional Qwen3-4B-Instruct-2507 Q3_K_S semantically 6/6 vs 2B 3/6; strict JSON 1/6 vs 2/6. Malformed/wrapped outputs remain a weakness, not a formal quality acceptance. Exact 4B SHA-256 0ce20058cc0ed6b6c9213bb383589327e458c12ffce0842fc96867042d669c75, bytes 1,886,997,600; HF revision a06e946bb6b655725eafa393f4a9745d460374c9. 0.3-hybrid-test (versionCode 4) ships only provisional 4B, 2B remains user-importable; CPU default and actual GPU proof required. Context 1024 for bundled 4B, 2048 imported; report records configured actual context. RAM admission uses unchanged 1.25 GiB headroom, rechecks before preparation, after verified copy and after SDK initialization. Prior 3,276,910,592 B available allows ~48 MB headroom beyond gate; OOM still possible and device test remains pending.

- Adaptive structured draft/check only: trusted constant GBNF selects exact schema/fields/enums, samplerConfig seed 42. Retain strict JSON parse and conservative fallback; grammar constrains representation, not truth. SDK numeric sampler zero maps to runtime defaults; ordinary chat and test report remain SDK defaults (not desktop greedy). Device grammar execution not yet verified.

- Auto CPU/GPU comparison: explicitly selected menu, same actual loaded model hash, same captured context, bounded real CPU and then GPU ru01 runs, no cloud or personal conversation data. Logs load time, actual route evidence, cancellation/thermal/RAM failure; restores CPU if possible without changing model preferences. Not a calibrated repeated benchmark; device result pending.

## Isolated 0.4 memory and incremental update
- 0.3 physical user report confirmed CPU/GPU working, correct JSON, Adreno evidence; 0.3 signed artifact untouched.
- Integrated Experience Engine 6d4289f as explicit opt-in local memory editor; manual facts only, explicit verification, correction invalidates approval, rejection/forget/reset. Retrieval only ordinary local offline, bounded and untrusted-data role; no cloud, adaptive or test injection. Aggregate learning dormant pending evidence. Unit tests and physical verification separate.
- Optional lean 0.4 upgrade path (versionCode 5): existing exact verified extracted model can survive in-place same-signer Android upgrade; missing/corrupt cache requires full APK. No fresh lean-release claim. Physical incremental install not verified.

- User physical feedback 0.3: chat too small; move model/backend/mode controls, imports and secondary actions to compact settings/menu. 0.4 toolbar with tap-to-expand single-line status, conversation occupies remaining height and send/stop share compact bottom composer. Each visible response bubble has its own clipboard action, excludes prompt/metadata/hidden draft; comparison snapshots/restores bubble state. Unit test copy isolation; physical layout and clipboard validation still pending.

- Measured GPU policy source feature a333027cc32530ce71c5bfebf89126b4b7450a1f passed CI #66. Matched real 0.3 local pair ru01 CPU vs proven GPU: load 3.477s/40.265s, warm wall 12.104s/4.762s, prefill 8.602s/0.885s, decode 3.416s/3.818s, thermal 2. GPU ~2.54x warm total faster, decode slightly slower, one-time load amortization ~6 turns. Explicit auto opt-in only exact local evidence, fresh unsupported CPU, validated proof/price untouched; no per-query reload, failure latch and next-turn CPU recovery. User cancellation is not a GPU fault. Integrated menu ID12 and compact chat snapshot/restore; local memory preserved. Physical auto behavior pending.
