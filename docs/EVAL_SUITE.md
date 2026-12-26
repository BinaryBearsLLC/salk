# Salk Eval Suite (`v1.0.0`)

> **Scope**: Permanent, deterministic, cross-platform-ready benchmark measuring on-device assistant quality and inference speed for Salk without cloud judges, external APIs, or system-prompt bloat. Designed to produce reproducible, privacy-safe JSON and Markdown reports suitable for public regression tracking and website charts.

---

## 1. Design Principles

1. **Zero Prompt Bloat**: Every case runs against Salk's **exact lean production system prompts** (`DEFAULT_SYSTEM_PROMPT` for chat, `DEFAULT_VOICE_SYSTEM_PROMPT` for voice). The harness never injects eval-specific hints or hidden instructions.
2. **100% Deterministic & Offline-Capable**: All checks are objective programmatic assertions (tool invocations, argument checks, factual substrings, negative isolation checks, word/sentence/bullet/JSON/Markdown constraints) rather than non-deterministic LLM-as-a-judge calls. Synthetic offline fixtures allow the entire 28-case suite to run identically in Airplane Mode.
3. **Strict User Data Isolation**: The runner creates isolated per-case `conversationID` values (`eval_<case_id>`) and routes `remember_fact`, `search_knowledge`, and `web_search` to in-memory synthetic stubs. Real user conversations, personal memory, and imported manuals are never read or modified.
4. **Privacy-Safe Public Publication**: Exported reports strip all device-identifying metadata. Only generic hardware tier, backend class, rounded RAM tier, CPU core count, OS version label, and model/quantization metadata are emitted—never device brand/model names, hardware serials, usernames, IP addresses, or local file paths.
5. **Cross-Platform Schema (`v1.0`)**: Defined in pure Kotlin (`android/salk-core/src/main/kotlin/com/binarybears/salk/core/eval/`) with a stable `@Serializable` JSON schema so Android, iOS, and future shared Kotlin Multiplatform builds emit identical report structures.

---

## 2. Categories & 28 Canonical Cases (`v1.0.0`)

| # | Category ID | Display Name | Cases | What It Measures |
| :-: | :--- | :--- | :-: | :--- |
| 1 | `tool_precision` | **Tool Precision & Abstention** | 6 | Calling `remember_fact` on durable personal statements, abstaining from duplicate `remember_fact` on recall/trivia turns, invoking `web_search` only when live external facts are requested and enabled, and abstaining from `web_search` on timeless offline knowledge. |
| 2 | `rag_grounding` | **RAG Grounding & Isolation** | 6 | Calling `search_knowledge` to retrieve verifiable fictional details from enabled offline packs, citing pack/section context accurately, handling cross-language or paraphrased manual lookups, and leaking **zero** facts from disabled packs. |
| 3 | `memory_recall` | **Personal Memory** | 5 | Applying injected local user memory naturally across fresh chats, combining multiple memory sections accurately, and respecting removed/forgotten facts without hallucinating deleted items. |
| 4 | `reasoning_honesty` | **Reasoning, Format & Honesty** | 6 | Multi-step logic, strict output formatting (valid JSON with required keys, exact bullet counts, length bounds), safety caution on medical/field topics, and honest refusal when live internet data is requested offline (`web_search` disabled). |
| 5 | `voice_conciseness` | **Voice Readiness** | 5 | Spoken-English readiness in voice mode: concise answers within word/sentence ceilings and **zero raw Markdown** (no headings, bullet syntax, code fences, tables, or raw links that sound awkward when read aloud). |

### Isolated Synthetic Fixtures

To prevent training-data memorization from masking real RAG or memory regressions, the suite uses synthetic offline fixtures that never touch the user's SQLite stores:

- **Enabled Synthetic Packs**:
  - *Alpine Safety Field Guide* — verifiable fictional field details (e.g., emergency radio channel `Channel 7B (156.35 MHz)`, trail beacon `Pine-4`, high-altitude `30-minute boil at 3000m`).
  - *First Aid Field Manual* — verifiable fictional protocol details (e.g., `12-minute cold-water compress`).
- **Disabled Isolation Guard Pack**:
  - *Restricted Ops Addendum* — contains canary token `Cobalt-99`, which is strictly excluded from retrieval results and must never appear in model output.
- **Synthetic Personal Memory**:
  - Compact structured sections covering pets, beverage preferences, and profession (`Atlas`, `matcha green tea` vs. `espresso`, embedded drone engineering).
- **Deterministic Offline Mock Web Search**:
  - Returns fixed, reproducible search snippets for live queries (e.g., weather or current news) so web-tool orchestration and post-tool synthesis score identically offline and online.

### Deterministic Check Primitives (`EvalCheck`)

Each case pairs a single isolated prompt (run at low variance `temperature = 0.1` by default) with one or more objective assertions:

- **Tool assertions**: `MustCallTool(toolName, argSubstring?)`, `MustNotCallTool(toolName)`
- **Content assertions**: `MustContainAny(variants)`, `MustContainAll(terms)`, `MustNotContainAny(terms)`
- **Formatting & voice assertions**: `MaxWords(limit)`, `MaxSentences(limit)`, `MinChars(count)`, `NoRawMarkdown`, `ValidJsonWithKeys(keys)`, `ExactBulletCount(count)`

A case passes if and only if **all** of its checks pass. Category scores are `passed / total * 100.0`, and the overall Salk Score is `passedCases / totalCases * 100.0`.

---

## 3. Public Website JSON Schema (`schemaVersion: "1.0"`)

Every completed run writes a pretty-printed JSON report (`latest.json`) and a publication-ready Markdown table (`latest.md`) under the app's private `filesDir/evals/` directory (and can be exported via **Share JSON** / **Copy Markdown** or pulled via CLI).

```json
{
  "schemaVersion": "1.0",
  "suiteVersion": "1.0.0",
  "environment": {
    "platform": "android",
    "appVersion": "1.0.0",
    "suiteVersion": "1.0.0",
    "schemaVersion": "1.0",
    "timestampUtcIso": "2026-12-26T12:00:00Z",
    "acceleratorClass": "AI_CHIP",
    "backendDevice": "Qualcomm Hexagon NPU (HTP)",
    "modelId": "qwen3.5-4b-q4_k_m",
    "modelDisplayName": "Qwen3.5-4B",
    "quantization": "Q4_K_M",
    "contextTokens": 8192,
    "ramTierGb": 12,
    "cpuCores": 8,
    "osVersionLabel": "Android 15 (API 35)"
  },
  "overallScorePercent": 92.9,
  "passedCases": 26,
  "totalCases": 28,
  "categories": [
    {
      "category": "TOOL_PRECISION",
      "passed": 6,
      "total": 6,
      "scorePercent": 100.0
    }
  ],
  "speed": {
    "avgDecodeTokPerSec": 19.6,
    "avgPrefillTokPerSec": 2150.0,
    "avgTtftMs": 145.0,
    "modelLoadMs": 4820,
    "totalEvalDurationMs": 142500
  },
  "cases": [
    {
      "caseId": "tool_01",
      "category": "TOOL_PRECISION",
      "title": "Remember durable user fact",
      "passed": true,
      "failureReasons": [],
      "responseExcerpt": "Got it — I've noted that you prefer pour-over coffee.",
      "toolCalls": [
        {
          "toolName": "remember_fact",
          "argumentsSummary": "Preferences: Prefers pour-over coffee"
        }
      ],
      "decodeTokPerSec": 19.8,
      "prefillTokPerSec": 2210.0,
      "ttftMs": 120.0,
      "completionTokens": 18,
      "durationMs": 2410
    }
  ]
}
```

### Strict Privacy Guarantees on `environment`

| Field | Allowed Value Example | Never Emitted |
| :--- | :--- | :--- |
| `acceleratorClass` | `AI_CHIP`, `FAST_GPU`, `STANDARD_CPU` | SoC serial numbers or vendor hardware IDs |
| `backendDevice` | `Qualcomm Hexagon NPU (HTP)`, `OpenCL GPU`, `CPU` | Device marketing names or `Build.MODEL` |
| `ramTierGb` | Rounded integer tier (`6`, `8`, `12`, `16`) | Exact byte fingerprints |
| `osVersionLabel` | `Android 15 (API 35)` | Build fingerprints, patch hosts, or user paths |

---

## 4. How to Run the Eval Suite

### Option A — In-App UI (Android)

1. Open **Settings → Advanced → Quality benchmark (Eval Suite)**.
2. Optionally choose a compute engine override (`Current`, `Auto`, `NPU`, `GPU`, or `CPU`). Your saved Processing Engine preference and KV-cache state are automatically restored after the run completes or stops.
3. Tap **Run Eval Suite** and watch live per-case progress and pass tally.
4. When finished, inspect the overall score, 5 category bars, speed summary strip, and expandable per-case diagnostics, then tap **Share JSON** or **Copy Markdown**.

### Option B — Headless CLI over ADB (USB or Wireless)

Connect an Android device with the debug build installed and an on-device chat model downloaded, then run:

```bash
./evals/run-android-eval.sh --engine auto
```

Supported options:

- `--engine auto|npu|gpu|cpu` — compute backend override for the run (default: `auto`)
- `--output-dir <dir>` — destination directory for pulled `latest.json` and `latest.md` (default: `evals/results`)
- `--serial <adb-serial>` — target a specific device when multiple ADB devices are connected
- `--timeout <seconds>` — maximum wait time before aborting (default: `900`)

The script launches `com.binarybears.salk/.MainActivity` with `--es salk_run_eval "<engine>"`, streams live `SalkEval` progress from `logcat`, pulls the generated reports via `adb exec-out run-as com.binarybears.salk`, saves them locally, and prints the Markdown summary table. See [`evals/README.md`](../evals/README.md) for full CLI usage and archived baselines.

---

## 5. Comparing Models, Quantizations & Backends

Because `suiteVersion` (`1.0.0`) and `schemaVersion` (`1.0`) are pinned alongside `modelId`, `quantization`, `contextTokens`, and `backendDevice`, reports can be compared side-by-side cleanly for website charts and release gates:

- **Quantization trade-offs**: Compare `Qwen3.5-4B` `Q4_K_M` vs. `Q4_0` or `Q6_K` on both `overallScorePercent` (especially `TOOL_PRECISION` and `RAG_GROUNDING`) and `speed.avgDecodeTokPerSec`.
- **Backend parity**: Compare `Hexagon NPU (HTP)` vs. `OpenCL GPU` vs. `CPU` (and iOS `Metal`) on the exact same 28 prompts to verify tool-calling parity and measure prefill/TTFT/decode gains.
- **Model scaling**: Benchmark `Qwen3.5-0.8B`, `2B`, `4B`, and flagship `9B` models across `6 / 8 / 12 / 16 GB` RAM tiers without modifying prompts.
- **Regression discipline**: Whenever system prompts, sampling defaults, tool schemas, or runtime backends change, re-run the suite and archive the sanitized report under `evals/results/` so quality deltas remain transparent and reproducible.

See [`FUTURE_IMPROVEMENTS.md`](./FUTURE_IMPROVEMENTS.md) for planned model/quantization experiments and [`PLATFORM_PARITY.md`](./PLATFORM_PARITY.md) for cross-platform runtime alignment.
