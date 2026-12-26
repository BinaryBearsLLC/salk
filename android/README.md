# Salk for Android

**Free, Private, 100% Offline AI Chat & Voice for Android** — powered by [QVAC SDK `0.28.0`](https://github.com/tetherto/qvac) running locally on-device with zero cloud inference, zero accounts, and zero telemetry.

## Requirements

- **Device**: Android 10 (API 29) or newer, **ARM64 (`arm64-v8a`)**.
- **RAM**: 8 GB+ recommended for Qwen 3.5 4B + offline voice; 6 GB devices automatically default to Qwen 3.5 2B and a 4K context window.
- **Storage**: ~3.5–4.5 GB free for the full chat + voice pack (one-time SHA-256 verified download).
- **Build machine**: JDK 21 (or 17+), Android SDK Platform 36 (`compileSdk = 36`), and `adb` (`platform-tools`).

## Architecture

- `salk-core/` — Pure Kotlin JVM domain module (model catalog pinned to QVAC `0.28.0`, KV-cache fallback policy, RAM/disk budget guard, auto-compaction, download state machine, streaming Markdown parser, 4×4 Bayer `DitheredSun` math, voice sentence chunker & voice loop state machine, offline Knowledge Pack chunking & prompt indexing, runtime protocols + `MockSalkRuntime`).
- `app/` — Single universal Android APK with automatic on-device hardware acceleration (**Hexagon NPU → OpenCL GPU → Vulkan GPU → CPU**):
  - `persistence/` — Strictly local SQLite (`salk_local.db` for chats & personal memory + `salk_knowledge.db` with FTS5 BM25 full-text search for Knowledge Packs; WAL mode, `allowBackup="false"`, excluded from cloud & device transfer) + local `SharedPreferences`.
  - `runtime/` — `NpuBackendFactory` + `GenieXNpuLLMService` (automatic Qualcomm Hexagon HTP NPU detection via `libcdsprpc.so` with full Qwen 3.5 tool calling, `Think longer`, Voice Loop, and web auto-reasoning, seamlessly falling back to QVAC on non-Snapdragon devices), `RoutingLLMService` (RAM-safe `Automatic / AI Chip (NPU) / Graphics (GPU) / Processor (CPU)` router that unloads the active engine before switching and automatically moves from Hexagon NPU to QVAC GPU whenever Extended SSD disk checkpoints are enabled), `QvacRuntimeManager` hosting QVAC's isolated `:qvac_worker` process (`AndroidServiceTransport`), `QvacModelStore` (disk-truth reconciliation + stall watchdog), `QvacLLMService` (full-GPU OpenCL → Vulkan → CPU fallback ladder with explicit GPU/CPU compute preference, RAM-aware `Auto Fast` vs `Extended` SSD context windows, and tool orchestration for offline `search_knowledge`, local `remember_fact`, and opt-in `web_search`), `DeviceBenchmarkService` (fast local compute/memory/accelerator check powering onboarding & Settings recommendations), `DocumentImporter` & `KnowledgeService` (100% offline PDF/MD/TXT/JSON extraction via `pdfbox-android` + FTS5 indexing), `WebSearchService` (privacy-first, zero-API-key HTTPS search with persistent `Ask / Always allow / Off` permission policy), `QvacSTTService` (Parakeet 250M single-shot & adaptive RMS+VAD real-time streaming), `QvacTTSService` (Supertonic 3 Q8/Q4 6-step flow-matching with concurrent sentence-streaming), and `AudioPipelineService` (half-duplex `VOICE_RECOGNITION` capture + zero-underrun `USAGE_MEDIA` loudspeaker playback).
  - `viewmodel/` — Pure Kotlin `StateFlow` ViewModels (`AppViewModel`, `ChatViewModel`, `ModelManagerViewModel`, `VoiceLoopViewModel`).
  - `ui/` — Jetpack Compose Solar UI (Obsidian dark / Bone light palette, 24 fps `SunView`, Solar Onboarding with automatic Phone Check & Airplane Mode proof, interactive Feature Tour, Streaming Chat with `<think>` reasoning & Read Aloud, Real-Time Voice Loop, Model Manager, Sidebar, nested icon-driven Settings, Memory Inspector, Knowledge Packs & Diagnostics).

## Quick Start & USB Device Testing

### 1. Pull the branch & fetch QVAC Android SDK `0.28.0`

```bash
git fetch origin
git checkout feat/android
./android/scripts/fetch-qvac-sdk.sh
```

`fetch-qvac-sdk.sh` downloads `qvac-sdk-android-0.28.0-maven.zip` from `tetherto/qvac`, verifies its SHA-256 checksum, and unpacks it into the gitignored `android/.qvac-maven/` local Maven repository.

### 2. Run unit tests & build the Debug APK

```bash
cd android
./gradlew :salk-core:test :app:testDebugUnitTest :app:checkDebugBuild :app:assembleDebug
```

### 3. Install & debug on a physical Android phone over USB

1. On your Android phone, enable **Developer Options** (*Settings → About phone → tap Build number 7 times*) and turn on **USB debugging**.
2. Connect the phone via USB and accept the **Allow USB debugging** prompt on the phone.
3. Verify the phone is visible and install Salk:

```bash
adb devices
cd android
./gradlew :app:installDebug
adb shell am start -n com.binarybears.salk/.MainActivity
```

4. Stream live logs from both the UI process and the isolated `:qvac_worker` inference process while testing:

```bash
adb logcat -v time | grep -iE "salk|qvac|bare|llama|opencl|vulkan|AndroidRuntime"
```

### 4. Device Test Checklist

- **Solar Onboarding**: Run through *Welcome → Phone check → Move → Sunrise → Ready*; toggle Airplane Mode in Android Quick Settings on the *Ready* screen and verify the live indicator flips to offline.
- **Offline Chat & Reasoning**: With Airplane Mode still enabled, send a message, toggle **Think longer**, verify streaming Markdown/code blocks/tables, Copy, and **Read aloud** with paragraph highlighting.
- **Voice, Preview & Dictation**: Open *Settings → Voice & Speech → Salk's voice* to test the circular **Play** preview icons, then test Push-to-Talk microphone dictation and the full-screen Hands-Free Voice Loop (including tapping the sun for instant barge-in and toggling speaker/mic mute).
- **Opt-In Live Web Search**: Ask a real-time question while online to trigger the `web_search` confirmation pop-up (*Allow once*, *Always allow*, or *Keep offline*), verify automatic reasoning on live web results, check persistent mode control in *Settings → Privacy & Connections → Internet lookup*, and verify zero network requests when offline or set to *Off*.
- **Local Personal Memory**: Ask Salk to remember personal preferences or projects, verify the strictly local `remember_fact` tool saves them into sections without network access, open *Settings → Memory & Manuals → What Salk remembers* to verify section/item deletion, and confirm recall in a new chat.
- **Local Knowledge Packs**: Open *Settings → Memory & Manuals → My manuals & guides*, import a local `.pdf`, `.md`, or `.txt` manual offline, inspect its digested sections, toggle it on/off, and ask a question in Airplane Mode to verify Qwen 3.5 calls `search_knowledge` locally and cites `[Pack · Section]`.
- **Processing Engine & Diagnostics**: Open *Settings → AI & Speed* to run **Phone check**, switch between **Processing engine** modes (*Automatic*, *AI Chip (NPU)*, *Graphics (GPU)*, *Processor (CPU)*) and *Fast & responsive* vs *Extra-long chats* (Extended SSD), then open *Settings → Advanced → Diagnostics* to confirm active hardware acceleration (**Hexagon NPU (HTP)** in fast RAM mode on supported Snapdragon devices, automatically switching to **OpenCL GPU** with SSD disk checkpoints when Extended memory is active, or falling back cleanly to **Vulkan GPU → CPU**), KV cache format, RAM profile, Internet lookup mode, Knowledge packs status, and opt-in answer speed (`tok/s`).

## Cross-Platform Parity & Roadmap

- See [`docs/PLATFORM_PARITY.md`](../docs/PLATFORM_PARITY.md) for the living iOS vs Android feature matrix and manual alignment queue.
- See [`docs/FUTURE_IMPROVEMENTS.md`](../docs/FUTURE_IMPROVEMENTS.md) for planned NPU/QVAC SDK upgrades, device RAM compatibility tiers, and automated evaluation roadmap.
