# NeuroFusion AI

Experimental general-purpose hybrid AI for Android, targeting Snapdragon 8 Elite / 12 GB RAM. No domain specialization.

## Architecture
- Kotlin Android UI; native inference adapters via JNI.
- Local backends: evaluate Qualcomm QNN/Genie HTP, llama.cpp Vulkan and CPU. Verify device compatibility and redistribution licenses before integration.
- Model selection: benchmark 7–8B quantized targets and compatible small draft models. Evaluate larger sparse models only within measured memory limits.
- Cloud adapters: opt-in free-tier providers, explicit API keys, encrypted storage, no paid requests by default. Verify current provider terms and quotas.
- Adaptive router: quality, latency, memory, thermal state, availability and quota. Offline mode must never transmit prompts.
- Speculative decoding: enable only for compatible draft/target pairs after measured improvement. Do not assume NPU/GPU concurrent execution is faster.
- Collective reasoning: bounded parallel independent tasks, evidence checking and cancellation; no mandatory ensemble for simple requests.
- Local memory, semantic retrieval and feedback-driven routing; no automatic claims of model weight improvement.

## Milestones
1. Reproducible Android build and device diagnostics.
2. Real CPU/Vulkan inference and QNN HTP feasibility test.
3. Quality/latency benchmark across candidate models.
4. Cloud adapters and adaptive routing with offline and quota tests.
5. Speculative inference, memory and optional ensemble experiments.
6. UI, release APK and on-device acceptance tests.

## Acceptance criteria
Measure first-token latency, decode tokens/s, peak memory, sustained thermal performance, energy and blinded answer quality. Compare each optimization against a single-model baseline. Verify actual NPU execution with runtime profiling, not just hardware detection. Never label a mock backend as working inference. Check upstream repository existence, licenses and compatibility before adoption. Keep credentials out of Git.

Status: initial design only; no APK or validated inference yet.
