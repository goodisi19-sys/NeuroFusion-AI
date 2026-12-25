# Offline bundled model
One main Qwen3.5-2B Q4_0 candidate, Apache-2.0 upstream and quantized model card. GenieX v0.10.0 README demonstrates this exact model/precision with llama_cpp; on-device generation and quality remain to be verified before release. No smoke model, draft or embedding weights included. Registry supports optional roles after measured improvement.
- Model source: https://huggingface.co/Qwen/Qwen3.5-2B and https://huggingface.co/unsloth/Qwen3.5-2B-GGUF, pinned revision f6d5376be1edb4d416d56da11e5397a961aca8ae, 1214873856 bytes, SHA256 cd70221bebaee0503e0f6717e174250cd7825aa88438b3aabec9ad55731d9bb1.
- Manual workflow bundled-model.yml (available via Dispatch after integration to default branch) fetches only this model, verifies the size and SHA, checks stored asset and APK size under 2 GiB. Normal CI is lean and not a release. No weights committed to Git. Build output is debug-signed; stable release signing and actual device install must follow. Large APK artifact can be downloaded as ZIP from Actions; extraction and re-signing need a machine with multiple GB of free storage. Do not promise mobile chat upload for >1GB.
- First launch uses bundled main by default even if an old imported smoke model exists. Imported data remains untouched, user may select by explicit import; switch to main via Встроенная. Source-only APK uses imported file. First preparation requires model copy plus 512MiB disk headroom in addition to the APK: about 2.95 GB total including installed asset and reserve; installer may require further temporary space. First install verifies SHA-256; subsequent runs use app-private atomic verification marker bound to descriptor digest, length and modification time. Missing/changed marker triggers rehash; valid marker avoids recopy and rehash. This detects ordinary file changes, not malicious tampering of private file+metadata. Partial copy canceled/deleted; invalid destination replaced atomically only after verified. Runtime remains guarded by existing memory and thermal policy.
- Integration: copy BundledModels.kt, tests, noCompress gguf, gitignore, licenses and verification script; merge ChatActivity model selection + onCreate auto-load, load() local chosen path/prepare block, requestStop cancel and refresh state. Maintain the UI/GPU and cloud logic. Update manual workflow to use integrated runtime CI steps (integrated OpenCL runtime and proof verification).

## Offline assembly fallback after integration CI
Only use the verified integration CI APK containing the new bundle loader/registry and licenses. Obtain its SHA-256 from the exact run, never from an unknown third party. Download the pinned GGUF URL above and verify length/hash; use a scratch machine with at least 5 GB free. The assembler reconstructs an unsigned ZIP, strips old v1 signature entries, preserves every other runtime entry and compares their uncompressed SHA-256, adds precisely one stored asset, and enforces a 2 GiB conservative limit. Tiny synthetic tests are not model/runtime validation.

```bash
python3 scripts/test_assemble_bundled_apk.py
python3 scripts/assemble-bundled-apk.py integration.apk model.gguf unsigned.apk --base-sha '<CI SHA256>'
# Official Android SDK build-tools (e.g. 35.0.0), align before signing.
zipalign -P 16 -f -v 4 unsigned.apk aligned.apk
# Use existing user-owned stable keystore and local protected password file, never commit either.
apksigner sign --ks "$KEYSTORE" --ks-key-alias "$KEY_ALIAS" --ks-pass "file:$PASSFILE" --out NeuroFusion-AI-bundled.apk aligned.apk
apksigner verify --verbose --print-certs NeuroFusion-AI-bundled.apk
zipalign -c -P 16 -v 4 NeuroFusion-AI-bundled.apk
python3 scripts/verify-bundled-apk.py NeuroFusion-AI-bundled.apk
sha256sum NeuroFusion-AI-bundled.apk
```

Check signer fingerprint equals prior accepted 0.2 signer from DEVELOPMENT.md and package/ABI/version through aapt. Install on target device before calling a release accepted. Never distribute key or password. Release asset limits: https://docs.github.com/en/repositories/releasing-projects-on-github/about-releases (individual files under 2 GiB); GitHub release single APK requires authenticated release upload, not exposed by available connector. Prefer private user Drive single APK upload where authorized and feasible; the connector accepts local file paths but 1.2 GB transfer is unverified. If blocked, authenticated GitHub release upload or a deliberate CI release job under owner's approval is a valid single-file path. Actions artifacts are ZIP downloads requiring signed-in read access and expire, not preferred final delivery. No multipart unless user explicitly accepts.
