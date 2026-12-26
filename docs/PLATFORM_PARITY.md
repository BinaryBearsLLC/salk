# Salk Platform Parity Tracker (iOS vs Android)

> **Living Document**: Every feature, bug fix, runtime capability, or UX change that lands on either iOS or Android MUST be reflected here in the same PR/commit. When a capability is added to one platform first, log it in the **Manual Alignment Queue** below so the other platform can be aligned cleanly without drift.

**Last updated**: `feat/android` (QVAC SDK `0.28.0`) · See also [`FUTURE_IMPROVEMENTS.md`](./FUTURE_IMPROVEMENTS.md) for planned NPU/QVAC SDK upgrades, RAM compatibility tiers, and the LLM evaluation roadmap.

## Approved Cross-Platform Architecture Roadmap (Structure A — KMP)

> **Architectural Decision**: To keep iOS and Android permanently aligned without manually porting every feature twice, Salk will adopt **Structure A — Kotlin Multiplatform (KMP)** as its target cross-platform architecture (planned next milestone, not yet refactored):
> - **Shared `shared/` KMP module (~70–75% of codebase)**: Single source of truth for `ModelCatalog`, `AppPreferences`, `MemoryBudgetGuard`, `KVCachePolicy`, `ConversationCompactor`, `StreamingMarkdownParser`, `DitheredSun`, `VoiceLoopStateMachine`, `UserMemoryFormatter`, `WebSearchService`, local SQLite persistence, and shared ViewModels (`AppViewModel`, `ChatViewModel`, `ModelManagerViewModel`, `VoiceLoopViewModel`), exported to Xcode as an `.xcframework` (with SKIE for idiomatic Swift `async/await` & `AsyncSequence`).
> - **Thin Native OS / Hardware Runtime Layer (~15%)**: Platform-specific QVAC bindings, GPU/NPU acceleration, audio sessions, and permissions remain 100% native (`qvac-sdk-swift` + Metal + Core ML/ANE on iOS; `qvac-sdk-android` + OpenCL + `:qvac_worker` + VPN check on Android).
> - **Thin Native UI Layer (~15%)**: SwiftUI (+ iOS 26/27+ Liquid Glass) on iOS and Jetpack Compose on Android observe the exact same shared state flows.

## Status Legend

| Badge | Meaning |
| :--- | :--- |
| **Synced** | Feature exists on both iOS and Android with equivalent behavior and UX. |
| **Android ahead** | Implemented and verified on Android; needs porting or verification on iOS. |
| **iOS ahead** | Implemented on iOS; needs porting or evaluation on Android. |
| **Platform-specific** | Intentional OS/hardware difference (e.g. Metal/Core ML vs OpenCL/Vulkan, SwiftData vs SQLite). |

---

## 1. Core Runtime & QVAC SDK (`0.28.0`)

| Feature | iOS (`App/`, `Packages/SalkCore/`) | Android (`android/app/`, `android/salk-core/`) | Status | Notes / Code References |
| :--- | :--- | :--- | :---: | :--- |
| QVAC SDK pinned to `0.28.0` | `qvac-sdk-swift@0.28.0` (`QvacSDK`, `QvacBareKit`, `QvacWorkerAll`) | `qvac-sdk-android-0.28.0` (`qvac-sdk-android`, `qvac-sdk-kotlin`) | **Synced** | `project.yml`, `android/scripts/fetch-qvac-sdk.sh` |
| Worker execution architecture | In-process `.allInOne` Bare worker (`QvacRuntimeActor.swift`) | Isolated `:qvac_worker` Android service process via `AndroidServiceTransport` (`QvacRuntimeManager.kt`) | **Platform-specific** | Android isolates native inference memory/crashes from the UI process. |
| GPU / NPU acceleration backend | Apple Metal + Core ML / ANE (`QvacLLMService.swift`, `QvacSTTService.swift`) | **Single universal APK** with automatic runtime hardware detection (`NpuBackendFactory.kt`): **Qualcomm Hexagon NPU (HTP)** via `GenieXNpuLLMService.kt` when Qualcomm + `libcdsprpc.so` are present (`~19–20 tok/s` decode, `~2,100–2,565 tok/s` prefill, `~80–315 ms` TTFT, full parity across `remember_fact`, `search_knowledge`, `web_search` + auto-reasoning, `Think longer`, and Voice Loop), falling back seamlessly to **QVAC OpenCL GPU** (`~12 tok/s`) → **Vulkan FP16** → **multi-core CPU** (`QvacLLMService.kt`) | **Platform-specific** | Zero build-flavor split; Hexagon NPU uses fast RAM-only KV, while QVAC GPU provides SSD disk checkpoints (`16K–64K`). Non-Snapdragon phones, emulators, and Robolectric tests fall back cleanly to QVAC GPU/CPU with zero crash or overhead. |
| Processing engine selector & RAM-safe backend router | Automatic Metal selection (`QvacLLMService.swift`) | Persisted `HardwareBackendMode` (`AUTO`, `NPU`, `GPU`, `CPU`) + `RoutingLLMService.kt` + `QvacComputePreference` (`AUTO_GPU`, `GPU`, `CPU`) surfaced in *Settings → AI & Speed → Processing engine*. **`Automatic`** runs on **Hexagon NPU** in *Fast & responsive* RAM mode and automatically unloads NPU before switching to **QVAC OpenCL GPU** (`isDiskAssistedMemory = true`) when **Extended (SSD)** context (`16K–64K`) is active | **Android ahead** | Strict single-model RAM safety: always cancels and unloads the previously active engine before loading another so two ~3 GB models never coexist in memory. Hides *AI Chip (NPU)* on non-Snapdragon devices. |
| Background / Foreground lifecycle | `scenePhase` cancels generation, deactivates `AVAudioSession`, calls `client.system.pause()` / `resume()` (`SalkApp.swift`) | `ProcessLifecycleOwner` + optional `SalkBackgroundService` (`shortService`) lets in-flight replies finish in background and sends a local `Reply ready` notification (`SalkBackgroundService.kt`, `AppViewModel.kt`) | **Android ahead** | Toggleable in *Settings → Background replies & notifications*. |
| Pure shared domain logic | `Packages/SalkCore` (Swift 6, Foundation-only) | `android/salk-core` (Pure Kotlin JVM) | **Synced** | Parallel 1:1 modules (`Catalog`, `Domain`, `Memory`, `Downloads`, `Markdown`, `Sun`, `Voice`, `Protocols`). |

---

## 2. Model Catalog & Downloads

| Feature | iOS | Android | Status | Notes / Code References |
| :--- | :--- | :--- | :---: | :--- |
| Curated Qwen 3.5 Chat models (`4B`, `2B`, `0.8B` `Q4_K_M`) | Yes (`ModelCatalog.swift`) | Yes (`ModelCatalog.kt`) | **Synced** | Same pinned upstream GGUF artifacts and sizes. |
| Curated Voice models (`TranscribePsy-250M-EU`, `TranscribePsy2-250M`, `Supertonic 3 Q8_0 / Q4_0`) | Yes (`ModelCatalog.swift`) | Yes (`ModelCatalog.kt`) | **Synced** | iOS also exposes Core ML encoder/decoder metadata for Parakeet. |
| On-device download with SHA-256 verification | Yes (`QvacModelStore.swift`) | Yes (`QvacModelStore.kt`) | **Synced** | Disk-truth reconciliation + stall watchdog + free-space guards. |
| Pause / Resume / Retry / Delete models | Yes (`ModelManagerView.swift`, `ModelManagerViewModel.swift`) | Yes (`ModelManagerScreen.kt`, `ModelManagerViewModel.kt`) | **Synced** | Automatic resume across app restarts via pending IDs. |
| Wi-Fi / Mobile data download guard | Yes (`OnboardingView.swift`, `ModelManagerViewModel.swift`) | Yes (`OnboardingScreen.kt`, `ModelManagerViewModel.kt`) | **Synced** | Prompts before downloading large packs over metered cellular data. |

---

## 3. Memory, Context Window, KV Cache & Disk-Assisted Mode

| Feature | iOS | Android | Status | Notes / Code References |
| :--- | :--- | :--- | :---: | :--- |
| Adaptive RAM-aware `Auto` context window | Fixed `8K` default (`AppPreferences.contextWindowTokens = 8192`) | **`Auto` (`0`)** dynamically sizes context from live available RAM + physical RAM tier (`2K`–`32K`), user-overridable in Settings (`MemoryBudgetGuard.kt`, `SettingsScreen.kt`) | **Android ahead** | See Manual Alignment Queue (`Android → iOS`). |
| Automatic RAM saturation step-down fallback | No automatic context step-down ladder on load | Automatic fallback ladder (`32K → 16K → 8K → 4K → 2K`) when RAM is tight or load fails (`QvacLLMService.kt`) | **Android ahead** | Surfaces active effective context in Diagnostics and syncs compactor budget. |
| Disk-assisted memory mode (`mmap` + disk checkpoints) | Uses `cacheCheckpointStorage: .disk`, `cacheRamMib: 0`, `loadMode: .mmap` silently (`QvacLLMService.swift`) | Defaults to **`Auto Fast (RAM)`** (`diskAssistedContext = false`) for max `tok/s`; interactive choice between **`Auto Fast (RAM)`** and **`Extended Context (SSD)`** in Feature Tour + crystal-clear 3-mode **Settings → Advanced → Context window** picker (`Auto Fast (RAM)` / `Auto Extended (SSD)` / Manual presets with SSD speed-tradeoff badges) + Diagnostics row (`FeatureTourScreen.kt`, `MemoryBudgetGuard.kt`, `QvacLLMService.kt`, `SettingsScreen.kt`, `DiagnosticsScreen.kt`) | **Android ahead** | `--tensor-read-lazy` is omitted on Android; full-GPU offload (`gpuLayers=999`, `kvOffload=true`, `fit=false`) prevents silent CPU layer spills. |
| Resilient KV-cache compression ladder | `KVCachePolicy` (`tbq4_0` → `q8_0` → `q4_0` → `f16` + Flash Attention) | `KVCachePolicy` + OpenCL Adreno fast-path that immediately jumps to `f16/f16` when backend rejects quantized KV cache (`QvacLLMService.kt`) | **Android ahead** | Avoids redundant retry latency on Adreno OpenCL. |
| Exact `calcTokens` budget & automatic conversation compaction | `ConversationCompactor.swift` + `ChatViewModel.swift` (compacts at 78%, offers long-chat choice) | `ConversationCompactor.kt` + `ChatViewModel.kt`, dynamically synced to `llmRuntime.activeContextSize()` | **Synced** | Android dynamically tracks active fallback context size during compaction. |
| Multi-stage OS memory pressure recovery | `DeviceMemoryObserver.swift` + `increased-memory-limit` entitlement | `DeviceMemoryObserver.kt` (`ComponentCallbacks2`) + `ActivityManager.MemoryInfo` | **Platform-specific** | Both progressively unload idle STT/TTS and clear KV caches before dropping LLM weights. |

---

## 4. Chat, Reasoning, Markdown & Live Web Search

| Feature | iOS | Android | Status | Notes / Code References |
| :--- | :--- | :--- | :---: | :--- |
| Multi-turn streaming chat with throttled UI flushing | Yes (`ChatViewModel.swift`) | Yes (`ChatViewModel.kt`) | **Synced** | Smooth ~40 Hz token batching, Stop & Regenerate support. |
| "Think longer" (`<think>`) reasoning toggle & disclosure | Yes (`ThinkingDisclosureView.swift`) | Yes (`ThinkingDisclosure.kt`) | **Synced** | Collapsible reasoning panel with elapsed thinking time. |
| Streaming Markdown (headings, lists, blockquotes, fenced code, copy) | Yes (`StreamingMarkdownView.swift`, `CodeBlockView.swift`) | Yes (`StreamingMarkdown.kt`, `CodeBlock.kt`) | **Synced** | Both use zero-dep incremental `StreamingMarkdownParser`. |
| Aligned Markdown tables & wrapping message action bar | Table rendering in `StreamingMarkdownView.swift` | Column-aligned horizontal-scroll tables (`StreamingMarkdown.kt`) + `FlowRow` action bar preventing `tok/s` label wrapping (`MessageRow.kt`) + auto-scroll tracking long streaming answers (`ChatScreen.kt`) | **Android ahead** | Verify table alignment and action-bar wrapping on compact iPhone widths. |
| Lean offline system prompt | Minimal offline system prompt (`ChatViewModel.swift`) | Minimal offline system prompt in both chat and voice (`ChatViewModel.kt`, `VoiceLoopViewModel.kt`) with zero unconditional date/time headers; date context is only included inside the opt-in `web_search` tool block when internet lookup is enabled | **Synced** | Keeps context budget lean and avoids extra offline prompt tokens. |
| **Opt-in Live Web Search tool call (`web_search`)** | Not yet implemented | Native QVAC `orchestrate` + `QvacTool("web_search")` (`toolDialect = "qwen35"`), zero-API-key HTTPS `WebSearchService` (DuckDuckGo HTML → Instant Answer → Wikipedia fallbacks), **persistent 3-mode permission policy** (`Ask each time` / `Always allow` / `Off (strictly offline)`), confirmation pop-up (`Allow once` / `Always allow` / `Keep offline`), **automatic reasoning (`Think longer`) on web search results** even when normal offline thinking is off, Settings picker, Diagnostics row, automatic offline bypass (`ChatViewModel.kt`, `QvacLLMService.kt`, `GenieXNpuLLMService.kt`, `WebSearchService.kt`, `ChatScreen.kt`, `SettingsScreen.kt`) | **Android ahead** | High-priority item in Manual Alignment Queue (`Android → iOS`). |
| **Section-organized Local Personal Memory (`remember_fact` + Inspect memory)** | Not yet implemented | 100% local SQLite `user_memory` table (`salk_local.db` v2), native `QvacTool("remember_fact")` so the LLM automatically creates sections & durable facts across chats and voice mode, read/delete-only **Inspect memory** UI (`MemoryInspectorScreen.kt`) to delete individual items, entire sections, or clear all memory (no manual text editing), Settings toggle + Diagnostics row | **Android ahead** | High-priority item in Manual Alignment Queue (`Android → iOS`). |
| **Local Knowledge Packs (PDF/MD/TXT ingestion + FTS5 BM25 + `search_knowledge`)** | Not yet implemented | 100% offline local manual library (`salk_knowledge.db` SQLite FTS5 + BM25), offline PDF/MD/TXT/JSON extraction (`pdfbox-android` + `DocumentImporter`), compact system-prompt pack directory, strictly local `QvacTool("search_knowledge")` with `[Pack · Section]` citations, and **Settings → Knowledge packs** SAF import, enable/disable toggle, section inspector & Diagnostics row (`KnowledgeModels.kt`, `KnowledgeStore.kt`, `DocumentImporter.kt`, `KnowledgeService.kt`, `KnowledgePacksScreen.kt`, `ChatViewModel.kt`, `AppViewModel.kt`) | **Android ahead** | High-priority item in Manual Alignment Queue (`Android → iOS`). Works 100% in Airplane Mode. |

---

## 5. Voice (Dictation, Read Aloud & Hands-Free Voice Loop)

| Feature | iOS | Android | Status | Notes / Code References |
| :--- | :--- | :--- | :---: | :--- |
| Push-to-Talk dictation (Parakeet 250M STT) | Yes (`VoiceLoopViewModel.swift`, `QvacSTTService.swift`) | Yes (`VoiceLoopViewModel.kt`, `QvacSTTService.kt`) | **Synced** | 16 kHz mono PCM capture + live RMS audio level. |
| Core ML / ANE STT acceleration diagnostics | Yes (`sttEncoderUsedCoreML` / `sttDecoderUsedCoreML`) | N/A (CPU/GPU runtime on Android) | **Platform-specific** | iOS-only hardware telemetry. |
| Hands-Free Voice Loop (`listening → transcribing → thinking → speaking → listening`) | Yes (`VoiceLoopSheetView.swift`, `VoiceLoopStateMachine.swift`) | Yes (`VoiceLoopScreen.kt`, `VoiceLoopStateMachine.kt`) | **Synced** | Includes instant tap-to-barge-in, speaker mute, and mic mute. |
| Breath-tolerant STT end-of-turn detection | Relies directly on `frame.endOfTurn` / `vad.speaking` (`QvacSTTService.swift`) | **Adaptive RMS + VAD coroutine silence watchdog** (`600ms` on terminal punctuation / `endOfTurn`, `1150ms` on open clauses) with noise-floor tracking and WAV single-shot fallback so pausing reliably triggers replies (`QvacSTTService.kt`, `VoiceLoopViewModel.kt`) | **Android ahead** | Eliminates both premature cutoffs during breaths and stalled turns after silence. |
| Supertonic 3 TTS Read Aloud & Voice Loop speech | Passes `QvacVoiceOptions(voice:, pace:)` per request (`QvacTTSService.swift`) | Configures `voice`, `ttsSpeed`, and **6-step flow-matching (`SUPERTONIC_INFERENCE_STEPS = 6L`)** in Supertonic config (reload on change, no mid-phoneme token cuts), **fast first-clause chunking** + **concurrent producer/consumer sentence-streaming TTS pipeline** over **0-underrun `USAGE_MEDIA` `AudioTrack`** playback (clean `track.stop()` drain, pre-fill, soft-clamp), and **circular `PlayArrow` Voice Preview buttons** in *Settings → Voice & Speech → Salk's voice* (`QvacTTSService.kt`, `SentenceChunker.kt`, `AudioPipelineService.kt`, `SettingsScreen.kt`) | **Android ahead** | QVAC `0.28.0` Supertonic 3 rejects per-request `voice`/`pace` on Android; **verify iOS TTS behavior on real device** and align if needed. |
| Sentence-chunked TTS streaming & paragraph highlight | Yes (`SentenceChunker.swift`, `SpeechSegments.swift`) | Yes (`SentenceChunker.kt`, `SpeechSegments.kt`) | **Synced** | Highlights active paragraph during Read Aloud. |
| Read Aloud yellow `Loading` state before audio starts | Switches directly to `Stop reading` while TTS loads | Shows yellow **`Loading`** pill with spinner on the button while TTS loads/synthesizes the first chunk, switching to **`Stop reading`** only once audio actually plays (`ChatViewModel.kt`, `MessageRow.kt`) | **Android ahead** | Eliminates perceived lag when tapping Read Aloud cold. |
| Customizable Startup Preload with Solar `SunView` warm-up | Lazy on-demand model loading only | Configurable **Settings → Startup preload** toggles defaulting to **all 3 local engines (TTS + STT + LLM)** with automatic `<8 GB` RAM / low-memory guard for LLM and animated Solar `SunView` warm-up screen + non-blocking *Open chat now* (`AppViewModel.kt`, `RootScreen.kt`, `SettingsScreen.kt`) | **Android ahead** | Makes Voice Loop, Read Aloud, and first chat reply immediately ready on launch. |

---

## 6. Privacy, Offline Detection & Persistence

| Feature | iOS | Android | Status | Notes / Code References |
| :--- | :--- | :--- | :---: | :--- |
| Zero cloud inference, zero accounts, zero telemetry | Enforced by code + CI static privacy gate (`ios-ci.yml`) + `PrivacyInfo.xcprivacy` | Enforced by code + `allowBackup="false"` + `data_extraction_rules.xml` (`no cloud/device transfer`) | **Synced** | Opt-in web search sends only the approved query with zero cookies or chat history. |
| Local-only chat storage | SwiftData with `cloudKitDatabase: .none` (`SalkPersistence.swift`) | Local SQLite (`salk_local.db`, WAL mode) + local `SharedPreferences` (`SalkPersistence.kt`) | **Platform-specific** | Neither platform syncs chats to cloud backups. |
| Accurate offline / Airplane Mode detection (incl. kill-switch VPNs) | `NWPathMonitor` (`SalkApp.swift`) | `ConnectivityManager` requiring a physical transport (Wi-Fi / Cellular / Ethernet) when `TRANSPORT_VPN` is active (`SalkApplication.kt`) | **Android ahead** | Prevents kill-switch VPNs from falsely reporting "online" in Airplane Mode. |

---

## 7. UI, Solar Theme, Onboarding, Settings & Diagnostics

| Feature | iOS | Android | Status | Notes / Code References |
| :--- | :--- | :--- | :---: | :--- |
| Solar Design System (Obsidian dark / Bone light) & 4×4 Bayer `SunView` | `SalkTheme.swift`, `SunView.swift`, `DitheredSun.swift` | `SalkTheme.kt`, `SunView.kt`, `DitheredSun.kt` | **Synced** | 24 fps animated sun reflecting idle / listening / thinking / speaking states. |
| Liquid Glass progressive surfaces (iOS 26/27+) | Adaptive Liquid Glass with iOS 18 material fallback (`SalkComponents.swift`) | Jetpack Compose Material 3 surfaces + Solar palette (`SalkComponents.kt`) | **Platform-specific** | Android uses `Surface(CircleShape)` on icon buttons for Adreno Vulkan HWUI stability. |
| 4-Step Solar Onboarding (*Welcome → Phone check → Move → Sunrise → Ready*) | 4-step Onboarding (`OnboardingView.swift`) | 5-step Onboarding (`OnboardingScreen.kt`) with **automatic local Phone Check** (`DeviceBenchmarkService` + `DeviceRecommender`, friendly zero-jargon recommendation + *Fast & responsive* vs *Extra-long chats* choice) + **6-slide jargon-free Feature Tour** (`FeatureTourScreen.kt`, auto-shown once & replayable from *Settings → App tour*) | **Android ahead** | Includes Airplane Mode live proof, automatic device tier recommendation, animated feature demos, and live speed/length choice synced with Settings. |
| Conversation Sidebar with search, rename/delete & starter prompts | Yes (`ConversationSidebarView.swift`, 3 static starters) | Yes (`ConversationSidebar.kt`) + **Categories/Projects filter strip & long-press Color/Icon tags** (6 Solar colors, 8 minimal icons, SQLite `conversations` v3) + **120 rotating starter prompts** (`StarterPrompts.kt` + *More ideas*) | **Android ahead** | Full-screen overlays use background scrim touch-blocking without interfering with Settings scroll. |
| Settings (Appearance, Model, Context Window, Voice & Speed, Web Search, Diagnostics) | Flat `SettingsView.swift` (missing `Auto` context picker & `Live web search` picker) | **Redesigned nested icon-based Settings** (`SettingsScreen.kt`): clean top-level categories (*AI & Speed* — including **Processing engine**, *Chat speed & length*, *Ready on launch*, and live *Run phone check* — *Voice & Speech*, *Memory & Manuals*, *Privacy & Connections*, *App tour*, *Advanced*) with Solar circular icon badges, plain human language, and all technical controls (`Show answer speed (tok/s)` OFF by default, `Context window`, `KV cache`, `Diagnostics`) tucked cleanly inside *Advanced* | **Android ahead** | See Manual Alignment Queue. |
| Diagnostics screen (Runtime status, Backend, KV cache, Context, Disk assist, Web search, `tok/s`, RAM) | `DiagnosticsView.swift` (includes Core ML ANE rows) | `DiagnosticsScreen.kt` (includes `:qvac_worker`, Disk assist, active/requested context, Live web search mode) | **Synced (minor deltas)** | Keep rows aligned as features port over. |
| Deterministic demo mode harness | `SalkDemo.swift` | Not yet implemented | **iOS ahead** | Optional helper for scripted marketing/demo captures. |

---

## 8. Automated Testing & CI

| Feature | iOS | Android | Status | Notes / Code References |
| :--- | :--- | :--- | :---: | :--- |
| Pure core unit tests (`Catalog`, `Memory`, `Compactor`, `Downloads`, `Markdown`, `Voice`) | `swift test --package-path Packages/SalkCore` | `./gradlew :salk-core:test` | **Synced** | Fast JVM / SwiftPM tests with zero model weights required. |
| App-level ViewModel, persistence & UI tests | `Tests/SalkTests` (Simulator + SwiftData + `MockSalkRuntime`) | `android/app/src/test` (Robolectric 4.16.1 + SQLite + ViewModels + `WebSearchToolTest`) | **Synced** | Android runs cleanly on OpenJDK 25 / JDK 21+. |
| GitHub Actions CI workflow & static privacy gate | `.github/workflows/ios-ci.yml` | Not yet added | **iOS ahead** | Add `.github/workflows/android-ci.yml` when ready to merge `feat/android`. |

---

## Manual Alignment Queue

Use these checklists when manually syncing features between platforms. Move items out of this queue and mark them **Synced** in the tables above once landed and verified.

### Android → iOS (Port / Verify on iOS)
- [ ] **Nested Icon-Based Settings, Plain-Language UX & Onboarding Phone Check**:
  - Group Settings into clean icon-badged sub-screens (*AI & Speed*, *Voice & Speech*, *Memory & Manuals*, *Privacy & Connections*, *App tour*, *Advanced*), keeping all technical controls (`Show answer speed (tok/s)` OFF by default, `Context window`, `KV cache`, `Diagnostics`) neatly inside *Advanced*.
  - Add a quick automatic local *Phone check* micro-benchmark (`DeviceRecommender`) in Onboarding and *Settings → AI & Speed* that recommends the best chat pack, speed mode (*Fast & responsive* vs *Extra-long chats*), and launch preload in plain human language.
- [ ] **Local Knowledge Packs (PDF/MD/TXT ingestion + FTS5 BM25 + `search_knowledge` tool + Settings management)**:
  - Add `KnowledgePack`, `KnowledgeChunk`, `KnowledgeSearchHit`, `KnowledgeSearchResponse`, `KnowledgeToolOutcome`, `KnowledgeChunker`, and `KnowledgeRuntime` protocol in `Packages/SalkCore`.
  - Persist imported packs & chunks locally with SQLite FTS5 BM25 ranking (`salk_knowledge.db`, zero cloud sync) and extract text page-by-page offline from PDF/MD/TXT/JSON files (`PDFKit` on iOS).
  - Register the strictly offline `QvacTool("search_knowledge")` in `QvacLLMService.swift` and append the compact active pack directory to the system prompt.
  - Build **Settings → Knowledge packs** UI for document import, enable/disable toggle, read-only section inspection, deletion, and a Diagnostics status row.
- [ ] **Opt-in Live Web Search (`web_search` tool call)**:
  - Add `WebSearchPermissionMode` (`ask`, `alwaysAllow`, `off`) to `Packages/SalkCore/Sources/SalkCore/Domain/ChatModels.swift` (`AppPreferences`).
  - Add `WebSearchRuntimeProtocol`, `WebSearchHit`, `WebSearchResponse`, `WebSearchToolOutcome`, and `LLMStreamEvent.toolStatus` to `RuntimeProtocols.swift`.
  - Implement zero-API-key HTTPS `WebSearchService.swift` (DuckDuckGo HTML → Instant Answer → Wikipedia fallbacks, zero cookies/history).
  - Wire QVAC `completion.orchestrate` + `QvacTool("web_search")` (`toolDialect: "qwen35"`) in `App/Runtime/QvacLLMService.swift`.
  - Add confirmation pop-up (*Allow once* / *Always allow* / *Keep offline*) in `ChatView.swift`, persistent picker in `SettingsView.swift`, and status row in `DiagnosticsView.swift`.
  - Automatically enable reasoning (`captureThinking = true`) when synthesizing answers from returned `web_search` results, without slowing down offline chats.
- [ ] **Section-Organized Local Personal Memory (`remember_fact` + Inspect memory)**:
  - Add `UserMemoryItem`, `UserMemorySection`, `UserMemoryFormatter`, `SaveMemoryToolOutcome`, and `AppPreferences.enableUserMemory` in `Packages/SalkCore`.
  - Persist local user memory records in SwiftData (`cloudKitDatabase: .none`) with section-level and item-level deletion (`deleteMemoryItem`, `deleteMemorySection`, `deleteAllMemory`).
  - Register the strictly local `QvacTool("remember_fact")` alongside `web_search` in `QvacLLMService.swift` and inject formatted memory sections into Chat + Voice system prompts.
  - Build read/delete-only `MemoryInspectorView.swift` (*Inspect memory*) accessible from `SettingsView.swift` plus a `Personal memory` toggle and `DiagnosticsView.swift` status row.
- [ ] **Read Aloud Yellow `Loading` State & Customizable Startup Preload**:
  - Track `loadingReadAloudMessageID` in `ChatViewModel.swift` so the Read Aloud button displays a yellow `Loading` state while TTS initializes and synthesizes the first chunk, switching to `Stop reading` only when playback begins.
  - Add `preloadTTSOnLaunch`, `preloadSTTOnLaunch`, `preloadLLMOnLaunch` to `AppPreferences` with a Settings picker, RAM guard, and animated Solar `SunView` startup warm-up overlay.
- [ ] **Chat Categories / Projects & Long-Press Color/Icon Tags**:
  - Add `ChatTagColor` (6 Solar tones) and `ChatTagIcon` (8 minimal icons) plus `projectName` on `ConversationEntity`, sidebar filter strip, and long-press *Organize chat* sheet.
- [ ] **Voice Preview, 120 Rotating Starter Prompts & Interactive Context Mode Choice**:
  - Add inline preview play/loading/stop button next to every voice in *Settings → Voice*.
  - Port the 120-prompt rotating `StarterPrompts` library + *More ideas* button on the empty chat screen.
  - Default to **`Auto Fast (RAM)`** (`diskAssistedContext = false`) and expose the interactive **`Auto Fast (RAM)` vs `Extended Context (SSD)`** choice in the Feature Tour plus the 3-mode *Settings → Advanced → Context window* picker (`Auto Fast (RAM)` / `Auto Extended (SSD)` / Manual presets with SSD speed-tradeoff badges).
- [ ] **Animated Feature Tour, Rich Haptics & Background Reply Notifications**:
  - Add the 5-slide animated Feature Tour (`FeatureTourView.swift`), auto-shown once and replayable from Settings.
  - Allow in-flight local replies to finish briefly in background (`BGTask` / `beginBackgroundTask`) and post a local `UNUserNotificationCenter` reply notification when done.
- [ ] **RAM-Aware `Auto` Context Window & Saturation Fallback Ladder**:
  - Support `contextWindowTokens = 0` (`Auto`) in `MemoryBudgetGuard.swift` based on available/physical RAM, with automatic step-down (`32K → 16K → 8K → 4K → 2K`) on load pressure and synced `ConversationCompactor` budget.
  - Expose `Auto` + manual sizes in `SettingsView.swift` and show effective vs requested context in `DiagnosticsView.swift`.
- [ ] **Discreet Disk-Assisted Memory Indicator**:
  - Track when `QvacLLMService.swift` operates under tight RAM headroom with `mmap` + disk checkpoints and surface the discreet `Disk assist` status pill + Diagnostics row.
- [ ] **Real-Time Voice Loop (Adaptive RMS+VAD Silence Watchdog & Concurrent First-Clause TTS)**:
  - Update `App/Runtime/QvacSTTService.swift` and `App/ViewModels/VoiceLoopViewModel.swift` with an adaptive RMS+VAD coroutine silence watchdog (`600ms` after terminal punctuation / `endOfTurn`, `1150ms` on open clauses) so natural pauses always trigger replies reliably.
  - Add fast first-clause streaming in `SentenceChunker.swift` plus concurrent producer/consumer TTS synthesis so spoken audio begins playing while the LLM is still streaming.
- [ ] **Verify Supertonic 3 TTS `voice` & `pace` on real iOS hardware**:
  - `App/Runtime/QvacTTSService.swift` currently passes `QvacVoiceOptions(voice:, pace:)` per request; verify against QVAC `0.28.0` on physical iPhone and move `voice`/`ttsSpeed` into Supertonic `modelConfig` (with reload on change) if rejected as on Android.
- [ ] **Kill-Switch VPN Offline Detection**:
  - Verify `NWPathMonitor` behavior in Airplane Mode with always-on VPNs on iOS and require a non-loopback/physical interface if needed.

### iOS → Android (Port / Evaluate on Android)
- [ ] **GitHub Actions Android CI (`.github/workflows/android-ci.yml`)**:
  - Run static privacy gate (no analytics/cloud SDKs, `allowBackup="false"`), `./android/scripts/fetch-qvac-sdk.sh`, and `./gradlew :salk-core:test :app:testDebugUnitTest :app:checkDebugBuild :app:assembleDebug`.
- [ ] **Deterministic Demo Harness (`SalkDemo`)**:
  - Optional port of `App/Runtime/SalkDemo.swift` if scripted screenshots / UI demos are needed on Android.

---

## Sync Log

| Date | Platform | Summary of Change |
| :--- | :---: | :--- |
| Initial baseline | Both | Created living parity tracker covering iOS `main` and Android `feat/android` (QVAC SDK `0.28.0`), capturing Android's RAM-aware `Auto` context sizing, Disk-assisted memory indicator, breath-tolerant STT debounce, Supertonic 3 TTS fix, VPN offline fix, and opt-in `web_search` tool calling with persistent permissions. |
| Personal Memory | Android | Added section-organized 100% local Personal Memory (`remember_fact` tool call, SQLite `user_memory` table, cross-chat & voice prompt injection, and read/delete-only **Inspect memory** UI with per-section and per-item deletion). Logged in `Android → iOS` queue. |
| Startup Preload & KMP Roadmap | Android + Docs | Recorded approved **Structure A (KMP)** cross-platform roadmap in `docs/PLATFORM_PARITY.md`; added yellow `Loading` state on Read Aloud and customizable Startup Preload (TTS / STT / LLM) with Solar `SunView` warm-up animation on Android. |
| Chat Organization & Settings Scroll Fix | Android | Fixed `OverlayTouchBlocker` intercepting vertical scroll in Settings (especially when expanding Advanced); added Chat Categories/Projects filter strip and long-press Solar Color/Icon tags persisted in SQLite v3. |
| Voice Preview, 120 Starters & SSD Context | Android | Added inline Voice Preview button in *Salk's voice* sheet, 120 rotating offline starter prompts (`StarterPrompts.kt` + *More ideas*), and explicit *Disk-assisted context (SSD)* toggle unlocking 16K–64K contexts with 1 GB / 16 SSD checkpoints. |
| Feature Tour, Disk Icon, Haptics & Background Replies | Android | Added discreet top-bar disk icon when SSD assist is active, 5-slide animated Feature Tour (startup + *Settings → App tour*), native `SalkHaptics` across controls, and `SalkBackgroundService` (`shortService`) + local reply-ready notifications. |
| Local Knowledge Packs | Android | Added 100% offline Local Knowledge Packs (PDF/MD/TXT/JSON ingestion via `pdfbox-android`, SQLite FTS5 BM25 search in `salk_knowledge.db`, strictly local `search_knowledge` QVAC tool call, compact prompt directory, **Settings → Knowledge packs** SAF import/toggle/inspector UI, Diagnostics row, and Feature Tour copy). Logged in `Android → iOS` queue. |
| Full-GPU LLM Speed, Real-Time Voice Loop, Auto-Reasoning Web Search & Interactive Context Mode | Android | Locked full-GPU offload & backend profiling for max `tok/s`; added automatic reasoning (`Think longer`) when `web_search` returns live results; upgraded Voice Loop with adaptive RMS+VAD silence watchdog, fast first-clause concurrent TTS streaming, Media loudspeaker routing, and full TTS+STT+LLM default startup preload; defaulted to `Auto Fast (RAM)` and added interactive **`Auto Fast (RAM)` vs `Extended Context (SSD)`** choice in Feature Tour + 3-mode Context Window picker in Settings & Diagnostics. |
| Opt-in Snapdragon Hexagon NPU Flavor & Cross-Language RAG / Recall Prompt Tuning | Android | Added opt-in `snapdragonNpu` Gradle flavor (`GenieXNpuLLMService` via `com.qualcomm.qti:geniex-android:0.13.0`) running existing `Qwen3.5-4B-Q4_K_M.gguf` on Hexagon HTP (`19.5–19.9 tok/s` decode, `1,812–2,272 tok/s` prefill, `129–187 ms` TTFT) with full `web_search` (+ auto-reasoning), `remember_fact`, and `search_knowledge` tool parity and automatic fallback to QVAC GPU; kept `standard` flavor default and 100% pure Apache-2.0. Added cross-language keyword guidance on `search_knowledge` and anti-duplicate guard on `remember_fact` recall queries. |
| Single Universal Auto-NPU APK, Onboarding Phone Check & Nested Plain-Language Settings | Android | Unified Android into a single universal APK that auto-detects Qualcomm Hexagon NPU (HTP) vs QVAC OpenCL/Vulkan/CPU at runtime; added automatic local Onboarding Phone Check (`DeviceBenchmarkService` + `DeviceRecommender`); redesigned `SettingsScreen.kt` into clean icon-badged nested sub-screens (*AI & Speed*, *Voice & Speech*, *Memory & Manuals*, *Privacy & Connections*, *App tour*, *Advanced*) with jargon-free human copy and `Show answer speed (tok/s)` hidden inside *Advanced* (OFF by default). |
| Clean 6-Step TTS, Zero-Underrun AudioTrack, `PlayArrow` Voice Preview & Lean Offline Prompt | Android | Restored Supertonic 3 flow-matching to 6 steps and removed mid-phoneme stream chunk limits, fixed idle `AudioTrack` underruns (`track.stop()` drain + pre-fill + soft-clamp → 0 underruns), upgraded Voice Picker rows with circular `PlayArrow` preview buttons, and kept offline chat & voice system prompts lean with no unconditional date/time headers. |
| Processing Engine Selector & RAM-Safe NPU/GPU/CPU Router | Android | Added `HardwareBackendMode` (`AUTO`, `NPU`, `GPU`, `CPU`), `QvacComputePreference`, RAM-safe `RoutingLLMService` (always unloads previous engine before switching; `AUTO + Extended SSD` automatically routes to QVAC GPU with 16K–64K disk checkpoints while `AUTO + Fast RAM` runs on Hexagon NPU), and the casual-friendly **Processing engine** sheet in *Settings → AI & Speed* (hiding `AI Chip (NPU)` on non-Snapdragon devices and surfacing a one-tap switch notice if NPU + Extended SSD are both selected). |
| English Docs Audit & Future Improvements Roadmap | Docs | Standardized all repository Markdown documentation in English, synced `docs/PLATFORM_PARITY.md` with full Hexagon NPU parity, RAM-safe backend routing, 6-step/0-underrun TTS, and lean offline prompts, and cross-linked [`docs/FUTURE_IMPROVEMENTS.md`](./FUTURE_IMPROVEMENTS.md) across `README.md`, `android/README.md`, and `docs/PLATFORM_PARITY.md`. |
