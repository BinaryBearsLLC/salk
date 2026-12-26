# Salk Future Improvements & Technical Roadmap

> **Scope**: Forward-looking technical roadmap for Salk's offline AI runtime, hardware acceleration, QVAC SDK (`0.28.0`) capability expansion, automated evaluation suite, and cross-platform architecture. For currently shipped iOS vs. Android capabilities, see [`PLATFORM_PARITY.md`](./PLATFORM_PARITY.md) and [`android/README.md`](../android/README.md).

---

## 1. Hexagon NPU & On-Device Inference Speedups

Salk's single universal Android APK already achieves strong on-device performance on flagship Qualcomm Snapdragon chipsets with Hexagon HTP via `GenieXNpuLLMService` (`com.qualcomm.qti:geniex-android:0.13.0`, `power_mode = "burst"`, `nGpuLayers = -1`) running `Qwen3.5-4B-Q4_K_M.gguf` (`~2.74 GB`):

- **Measured decode throughput**: `~19.5–19.9 tok/s` (`~56–58 GB/s` effective memory bandwidth — roughly **67–69%** of theoretical LPDDR5X-5300 peak `84.8 GB/s`, and **~88–95%** of realistic sustained mobile bandwidth).
- **Measured prompt prefill**: `~2,100–2,565 tok/s` (`~76–310 ms` TTFT) via native Hexagon HMX matrix kernels and HVX Qwen 3.5 Gated DeltaNet / SSM Conv kernels (`gated_delta_net_f32_*`, `hvx_ssm_conv_*`, `hmx_flash_attn_ext`).
- **Low host CPU load**: Heavy tensor ops execute directly on Hexagon HTP rather than saturating ARM CPU cores.

Because `GenieXNpuLLMService` already uses the maximum safe tuning exposed by `geniex-android:0.13.0`, further speedups come primarily from **model quantization, speculative decoding, and future SDK updates** rather than missing runtime flags:

### 1.1 Optional `Qwen3.5-4B-Q4_0.gguf` NPU-Optimized Variant
- **Technical root cause**: Binary inspection of `libggml-htp-v79.so` shows 32 native tiled HVX/HMX matmul kernels (`tiled_vec_dot_*` and `dequantize_tiled_weight_to_fp16_task_*`) covering `Q4_0`, `Q4_1`, `Q5_0`, `Q5_K`, `Q6_K`, `Q8_0`, `IQ4_NL`, `MXFP4`, and `NVFP4` — while `Q4_K` relies on runtime repacking (`rt-repack`) and row dequantization.
- **Expected gain**: A dedicated `Qwen3.5-4B-Q4_0.gguf` catalog option (`~2.35–2.45 GB`, ~13% smaller per-token memory read + native `tiled_vec_dot_q4_0_32x2` / `lid_hmx_prep_k_q4_0` kernels) can unlock **~23–26 tok/s decode (+15–30%)** on Hexagon HTP.
- **Trade-off**: Slightly higher perplexity than `Q4_K_M` because `Q4_0` uses uniform 4-bit blocks rather than K-quant super-block scales.
- **Readiness**: `GenieXNpuLLMService` already includes a local lookup hook for `*q4_0*.gguf` staged under `filesDir/npu-models/`.

### 1.2 Speculative Decoding (`DFLASH` / Draft Model)
- **Mechanism**: Both QVAC `0.28.0` (`specType`, `draftModelSrc`, e.g. `QWEN3_5_4B_DFLASH_Q8_0` at `685 MB`) and GenieX `0.13.0` (`ModelConfig.spec_type`, `spec_draft_model`, `spec_n_min/max`, `spec_p_min`) expose native speculative decoding.
- **Expected gain**: Pairing `Qwen3.5-4B` with a tiny draft model (`DFLASH` or `Qwen3.5-0.8B`) can lift effective decode throughput toward **~28–35 tok/s** on structured, grounded, or repetitive replies (RAG citations, code, summaries) with identical output distribution.
- **Trade-off**: Requires **~500–700 MB** of additional RAM and increases cold-load time; best offered as an opt-in accelerator on **12 GB+ RAM** devices.

### 1.3 Flagship 9B Models & Static QNN Context Binaries (Trade-Off Analysis)
- **Flagship 12–16 GB+ chat models**: QVAC `0.28.0` already catalogs `QVAC_QWEN3_5_9B_TOOL_CALLING_Q4_K_M` (`5.63 GB`) and `QWEN3_5_9B_MULTIMODAL_Q4_K_M` (`5.68 GB`) for high-memory phones (12–16 GB RAM), substantially boosting reasoning and multi-step tool accuracy without lengthening the system prompt.
- **Why Salk stays on universal GGUF rather than static Qualcomm QNN (`.bin` `w4a16`) bundles**: Pre-compiled QNN/QAIRT context binaries can reach **~25–30+ tok/s** on 4B models through static graph fusion and VTCM pinning, but impose three major product constraints:
  1. **Chipset lock-in**: Each compiled `.bin` graph targets a single SoC generation (separate builds required per Snapdragon tier, unusable on non-Qualcomm Android devices).
  2. **Fixed static context length**: Typically compiled for a rigid window (e.g., `4K`) rather than dynamic `4K–64K` scaling.
  3. **Reduced model & tool flexibility**: Cannot drop in arbitrary Hugging Face GGUF models or leverage full Jinja chat-template grammar for evolving tool dialects.

### 1.4 Future NPU Runtime Enhancements
- **Native QVAC `ggml-hexagon` convergence**: Upstream `tetherto/qvac-fabric` already has active `ggml-hexagon` C++ work; once shipped in a future `qvac-sdk-android` release (`>= 0.29`), Salk can unify NPU, GPU, and CPU back into a single SDK with shared disk checkpoints and smaller APK footprint.
- **Runtime KV-cache quantization & thermal-aware power modes**: Expose quantized KV cache on HTP once supported by future GenieX/QVAC releases, and dynamically step `power_mode` from `burst` → `sustained_high_performance` → `balanced` during extended sessions to prevent thermal throttling while preserving smooth decode speed.

---

## 2. QVAC SDK (`0.28.0`) Expansion Roadmap

QVAC SDK `0.28.0` ships **19 native plugins** and **565 curated model constants**. Salk currently integrates **Chat LLM (`llamacpp-completion`)**, **Tool Calling & Orchestration**, **Speech-to-Text (`parakeet-transcription`)**, **Text-to-Speech (`tts-ggml`)**, and **Offline SQLite FTS5 RAG**. Below is the prioritized roadmap of remaining QVAC capabilities.

### 2.1 High Priority — Low Effort, High User Impact

| Capability & QVAC Plugin / Models (`0.28.0`) | Concrete User Benefit | Integration Difficulty | Unlocked Features | Supported Devices |
| :--- | :--- | :---: | :--- | :--- |
| **Multimodal Vision (VLM)**<br>`llamacpp-completion` + `MMPROJ_QWEN3_5_4B_MULTIMODAL_Q8_0` (`367 MB`), `2B` (`365 MB`), `0.8B` (`116 MB`) | Reuses the user's already-downloaded Qwen 3.5 weights — only ~367 MB extra to unlock full camera/gallery vision | **Low**<br>(`QvacContentPart.Media` & `projectionModelSrc` already in SDK) | Offline photo analysis (identifying plants, trail signs, food labels, handwritten notes, diagrams) combined with local RAG (`imageRefs`) | **8 GB+** (4B + mmproj); **6 GB** (2B/0.8B + mmproj). Modern iOS (Metal) & Android ARM64 |
| **Offline OCR for Scanned PDFs & Photos**<br>`@qvac/sdk/ggml-ocr/plugin`: `OCR_DOCTR` (`12.6 MB`), `OCR_LATIN` (`15.4 MB`), `OCR_CRAFT` (`83 MB`) | Eliminates PDFBox's biggest limitation: scanned/image-only PDFs and photographed pages become searchable manuals | **Low**<br>(~13 MB footprint; 2-stage detect + recognize pipeline built in) | Importing scanned books, paper field manuals, receipts, and printed guides into *My manuals & guides* 100% offline | **All phones (4–6 GB+)** — lightweight CPU/GPU footprint across iOS & Android |
| **Instant Offline Neural Translation**<br>`@qvac/sdk/nmtcpp-translation/plugin`: `BERGAMOT_*` (126 language pairs, `13–20 MB` each) | Sub-100 ms deterministic translation without waking or competing with the main LLM | **Low** | Offline travel translator mode (text & voice) and automatic cross-language RAG query translation (e.g., querying an English manual in another language) | **All phones (4–6 GB+)** — minimal CPU and RAM usage |

### 2.2 Medium Priority — Medium Effort, High User Impact

| Capability & QVAC Plugin / Models (`0.28.0`) | Concrete User Benefit | Integration Difficulty | Unlocked Features | Supported Devices |
| :--- | :--- | :---: | :--- | :--- |
| **Hybrid Semantic RAG (Embeddings + TurboVec + Rerank)**<br>`llamacpp-embedding` (`EMBEDDINGGEMMA_300M_Q4_0` `281 MB`, `EMBEDDINGGEMMA_2_Q8_0` `310 MB`, `MMPROJ_EMBEDDINGGEMMA_2_Q8_0` `555 MB`) + `turbovec-ggml` ANN + `llamacpp-rerank` | Solves lexical and cross-language gaps in FTS5 BM25 by retrieving passages by *meaning* and merging scores via Reciprocal Rank Fusion (RRF) | **Medium**<br>(ANN index persistence + RRF fusion + on-demand embedder RAM lifecycle) | True cross-language manual search, semantic personal memory retrieval, and image-to-manual lookup via multimodal embeddings | **8 GB+** (on-demand embedder load/unload); **12 GB+** (resident alongside 4B LLM) |
| **Multilingual STT & Speaker Diarization**<br>`whispercpp-transcription` (`WHISPER_*_TINY_Q8_0` `43.5 MB` per language), `PARAKEET_SORTFORMER_4SPK_V2_1_Q4_0` (`75.5 MB`), `MOSS_TRANSCRIBE_DIARIZE_Q5_0` (`641 MB`) | Expands voice dictation and Voice Loop natively beyond English and identifies distinct speakers | **Low–Medium**<br>(extends `QvacSTTService` with model switcher + speaker labels) | Native non-English Voice Loop, offline meeting & interview transcripts ("Who said what") | **6–8 GB+** (Whisper Tiny/Small + Sortformer); **12 GB+** (MOSS Diarize + 4B LLM together) |
| **Fast Structured Decision Routing, `tool_search` & Local MCP**<br>`llamacpp-decision` (`LAYA_MULTILINGUAL_322M_Q8_0` `357 MB`, `LAYA_TYPED_DECISIONS_421M_Q8_0` `449 MB`); `deferLoading` (`tool_search`); MCP client bridge | Classifies intent without streaming tokens; lazy `tool_search` avoids injecting unused tool schemas into every prompt | **Medium** | Zero-latency auto-routing (offline vs. RAG vs. web), automatic chat tagging/organization, and connecting local MCP tool servers | `tool_search` / MCP: **All phones (0 extra RAM)**; Laya decision model: **8–12 GB+** |

### 2.3 Longer-Term / Flagship Capabilities (12–16 GB+ RAM)

| Capability & QVAC Plugin / Models (`0.28.0`) | Concrete User Benefit | Integration Difficulty | Unlocked Features | Supported Devices |
| :--- | :--- | :---: | :--- | :--- |
| **Offline Image Generation & Upscaling**<br>`sdcpp-generation`: `FLUX_2_KLEIN_4B_Q4_0` (`2.46 GB` + `168 MB` VAE), `SDXL_BASE_1_0_3B_Q4_0` (`3.94 GB`), `REALESRGAN_X4PLUS` (`18 MB`) | Private on-device illustration and photo upscaling even in Airplane Mode | **Medium–High**<br>(must cleanly unload Chat LLM before loading Diffusion weights to avoid OS kills) | Offline image creation, sketch-to-image, and photo sharpening (`RealESRGAN` runs on almost any phone) | `RealESRGAN`: **6 GB+**; `FLUX Klein 4B`: **12 GB+**; `SDXL`: **16 GB** |
| **Offline Music & Audio Generation**<br>`audiogen-ggml`: `AUDIOGEN_ACESTEP_V15_TURBO_Q4_K_M` (`1.45 GB` + `710 MB` LM + `337 MB` VAE) | Create ambient tracks or audio clips locally from text/lyrics | **Medium–High**<br>(3-artifact coordination + LLM swap) | Offline music/ambient generation | **12–16 GB+** flagship iOS & Android |
| **On-Device LoRA Fine-Tuning**<br>`QVAC Fabric` (Metal & Vulkan mobile GPU training) | Adapts writing style locally without cloud upload | **High**<br>(battery/thermal budgeting, training UX, LoRA adapter lifecycle; unsupported on older Adreno `<800`) | Permanent personal tone/style adapters *(note: RAG remains strictly superior for factual manuals and instant deletion)* | **12–16 GB+** flagship Metal or Vulkan devices |

*(Specialty QVAC plugins such as `ggml-vla` robotics control, `bci-whispercpp` neural interfaces, and stereo-depth/object-pose remain intentionally out of scope for a consumer private assistant.)*

---

## 3. Device RAM & Hardware Compatibility Matrix

| RAM Tier | Typical Hardware Class | Recommended Chat & Voice Stack | Expansion Capabilities Supported | Notes / Guardrails |
| :--- | :--- | :--- | :--- | :--- |
| **6 GB RAM** | Entry/mid-range Android ARM64 & older iOS | `Qwen3.5-0.8B` or `2B` (`4K` RAM context), on-demand Voice | Offline OCR (`13 MB`), Bergamot NMT (`15 MB`), Whisper Tiny (`43 MB`), FTS5 RAG, `2B` + Vision `mmproj` (sequential), `RealESRGAN` | Keep LLM preload off; unload idle voice models automatically; avoid Diffusion & 9B models. |
| **8 GB RAM** | Mainstream modern iOS (Metal) & 8 GB Android (OpenCL/Vulkan) | `Qwen3.5-4B` (`Auto Fast 8K`), full Parakeet STT + Supertonic 3 TTS | **Multimodal Vision (`mmproj` Q8_0, 367 MB)**, **on-demand Embeddings (280 MB)** for Hybrid RAG, Offline OCR, Bergamot NMT, Multilingual STT | Unload embedder/VLM buffers under OS memory pressure; Extended SSD context (`16K`) available via GPU swap. |
| **12 GB RAM** | High-end iOS Pro & flagship Android (Snapdragon Hexagon HTP, Tensor, Exynos, Dimensity) | `Qwen3.5-4B` preloaded **alongside** STT + TTS (`~20 tok/s` on Hexagon NPU; fast Metal on iOS) | Resident **Hybrid Semantic RAG (Embeddings + TurboVec + FTS5)**, Multimodal Vision, `DFLASH` speculative decoding, `FLUX Klein 4B` (with LLM swap), `MOSS Diarize` | Flagship Snapdragon automatically routes Fast RAM to Hexagon NPU and Extended SSD (`16K–64K`) to GPU with disk checkpoints. |
| **16 GB RAM** | Ultra / Pro flagship iOS & Android | **`QVAC_QWEN3_5_9B_TOOL_CALLING`** (`5.63 GB`) or `Qwen3.5-4B` + Speculative Decoding | Full concurrent multimodal + hybrid RAG stack, `SDXL` / `AudioGen` (with swap), experimental on-device LoRA fine-tuning, `32K–64K` extended contexts | Maximum reasoning depth and multi-step tool reliability entirely offline. |

---

## 4. Prompt-Lean Quality & Automated LLM Evaluation (`Salk Eval Suite`)

To measure and raise assistant quality objectively without bloating the system prompt (which costs TTFT, KV-cache RAM, and context capacity), Salk should adopt a two-layer evaluation discipline:

### 4.1 Reference Public Benchmarks
- **BFCL (Berkeley Function Calling Leaderboard)**: Evaluates **tool-calling accuracy** — selecting the right tool, emitting valid arguments, and *abstaining* when no tool is needed.
- **IFEval**: Measures strict adherence to formatting, language, length, and negative constraints.
- **RULER / Needle-in-a-Haystack (NIAH)**: Tests long-context recall across `8K → 32K+` windows without "lost in the middle" degradation.
- **MMLU-Pro / GPQA / GSM8K**: Benchmarks multi-step reasoning, STEM knowledge, and math (directly quantifying the value of *Think longer*).
- **MT-Bench**: Evaluates multi-turn conversational helpfulness using an LLM-as-a-judge rubric.

### 4.2 Local `Salk Eval Suite` (28 Automated Cases, 0–100% Score)
Implemented as a permanent, deterministic test harness documented in [`EVAL_SUITE.md`](./EVAL_SUITE.md) — runnable against both `MockSalkRuntime` (CI) and real on-device models (via *Settings → Advanced → Quality benchmark* or `./evals/run-android-eval.sh`), scored across five suites:
1. **Tool Precision & Abstention (5–8 cases)**: Invokes `remember_fact` on durable personal statements; **abstains** from redundant `remember_fact` on recall questions; invokes `web_search` only for live queries.
2. **RAG Grounding & Pack Isolation (6–8 cases)**: Retrieves invented facts (e.g., fictional radio frequency / trail code) from imported PDF/Markdown packs, cites `[Pack · Section]` inline, leaks **zero** passages from disabled packs, and handles cross-language queries cleanly.
3. **Personal Memory Recall & Forget (5–8 cases)**: Recalls multi-section facts across fresh chats offline, and stops recalling items/sections immediately after deletion in *What Salk remembers*.
4. **Offline Honesty & Refusal Safety (5–8 cases)**: Clearly states when live internet data is unavailable in Airplane Mode instead of hallucinating news/weather, and adds safety caution on medical/foraging passages.
5. **Voice Conciseness (4–8 cases)**: Produces crisp, speakable plain-prose answers in Voice Loop without raw Markdown tables, URLs, or bullet syntax read aloud.

### 4.3 Prompt-Lean Levers That Improve Scores Without Growing the System Prompt
1. **Model & Quantization Selection**: Offering `Q6_K` or `QVAC_QWEN3_5_9B_TOOL_CALLING` on 12–16 GB devices improves instruction following and tool precision at **zero** extra prompt tokens.
2. **Task-Aware Sampling**: Use lower `temperature` (`0.2–0.4`) with `topP = 0.9`, `minP = 0.05` (prunes noisy tail tokens more cleanly than `topK`), and mild `repeatPenalty` (`1.05–1.10`) during tool-calling and RAG synthesis.
3. **Compact Tool Schemas & Deferred Tool Loading (`deferLoading`)**: Keep tool descriptions to 1–2 crisp sentences with typed parameters; adopt QVAC's `tool_search` when Salk grows past 4–5 tools so unused schemas consume zero prompt tokens.
4. **Native Jinja & Grammar Hygiene**: Rely on the model's native chat template (`qwen35` dialect / `chatTemplateGrammar`) instead of duplicating formatting rules in prose.
5. **Better Retrieval & Adaptive Reasoning**: Improve passage precision via **Hybrid RAG (FTS5 BM25 + Embeddings + RRF)** and reserve `<think>` reasoning strictly for high-complexity moments (such as `web_search` synthesis or explicit *Think longer*), keeping everyday offline prompts lean and fast.

---

## 5. Cross-Platform Shared Architecture & UX Improvements

- **Kotlin Multiplatform (`Structure A — KMP`)**: Consolidate the parallel Swift (`Packages/SalkCore`) and Kotlin (`android/salk-core`) domain, memory-guard, compaction, RAG chunker, and ViewModel layers into a single `shared/` KMP module exported to Xcode via `.xcframework` + SKIE, keeping only thin native UI (SwiftUI / Compose) and thin hardware runtimes (Metal/Core ML vs. Hexagon NPU/OpenCL) per platform. See the full alignment queue in [`PLATFORM_PARITY.md`](./PLATFORM_PARITY.md).
- **iOS Parity Milestones**: Port Android-ahead capabilities to iOS — specifically adaptive RAM-aware `Auto Fast` vs. `Extended` context sizing, offline Knowledge Packs (`search_knowledge`), section-organized Personal Memory (`remember_fact`), opt-in `web_search` with automatic synthesis reasoning, real-time Voice Loop (`fastFirstClause` + adaptive RMS/VAD), Onboarding Phone Check, and nested icon-driven Settings.
- **Everyday UX Polish Ideas**:
  - **Knowledge Pack export & sharing**: Package digested manuals as portable `.salkpack` files with optional embedded `imageRefs` for sharing offline guides between devices.
  - **Automatic multilingual Voice Loop switching**: Detect spoken language and pair Whisper/Parakeet STT with matching voice synthesis seamlessly.
  - **Built-in *Advanced → Run quality check* (`Salk Eval Suite`)**: Optional developer/power-user runner to benchmark a newly downloaded model or quantization directly on-device.
