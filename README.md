# Salk

[![iOS CI](https://github.com/BinaryBearsLLC/salk/actions/workflows/ios-ci.yml/badge.svg)](https://github.com/BinaryBearsLLC/salk/actions/workflows/ios-ci.yml)
[![License](https://img.shields.io/badge/License-Apache_2.0-blue.svg)](LICENSE)

**Free, Private, Offline AI for iPhone.**

Named after **Jonas Salk**, who declined to patent the polio vaccine so humanity could own it freely: personal intelligence shouldn't be gatekept, metered, or trapped in someone else's cloud. Run it on your own silicon.

---

## Core Guarantees

- **100% On-Device Inference** — Chat, speech-to-text, and text-to-speech execute completely locally inside Tether's Apache-2.0 [`qvac-sdk-swift`](https://github.com/tetherto/qvac-sdk-swift) (`0.28.0`) runtime via Apple Metal and Core ML / Apple Neural Engine.
- **Zero Cloud, Zero Telemetry, Zero iCloud Sync** — No cloud inference APIs, no third-party analytics or crash SDKs, no Apple Intelligence / `FoundationModels` dependencies, and explicit local-only SwiftData persistence (`cloudKitDatabase: .none`).
- **True Airplane Mode Operation** — Once models are downloaded and SHA-256 verified, Salk cold-starts, chats, dictates, and speaks with zero network access.
- **Modern iPhone Experience (iOS 18.0 – 27+)** — Built with Swift 6 strict concurrency, SwiftUI, and progressive enhancement targeting iPhone 16 / 17+ hardware (8 GB+ RAM) with adaptive iOS 26/27+ Liquid Glass surfaces and crisp iOS 18+ material fallbacks.

---

## Curated Local Model Stack

All models are downloaded directly on-device with live progress, pause/resume support, free-space guards, and automatic SHA-256 verification.

| Role | Model | Quantization | On-Disk Size | Accelerator / Engine |
| :--- | :--- | :---: | :---: | :--- |
| **Chat LLM (Default)** | **Qwen3.5-4B** | `Q4_K_M` GGUF | ~2.74 GB | Metal (`llamacpp-completion`, 3:1 hybrid DeltaNet + Attention) |
| **Chat LLM (Light)** | **Qwen3.5-2B** | `Q4_K_M` GGUF | ~1.28 GB | Metal (`llamacpp-completion`, ideal for tighter RAM budgets) |
| **Chat LLM (Ultra-Light)** | **Qwen3.5-0.8B** | `Q4_K_M` GGUF | ~533 MB | Metal (`llamacpp-completion`, minimal memory footprint) |
| **Speech-to-Text (Default)** | **TranscribePsy-250M-EU** | `Q8_0` + Core ML | ~307 MB | Core ML ANE + Metal (`parakeet-transcription`, iOS 18+) |
| **Speech-to-Text (Optional)** | **TranscribePsy2-250M** | `Q8_0` GGUF | ~305 MB | Metal (`parakeet-transcription`, 2nd-gen lower English WER) |
| **Text-to-Speech (Default)** | **Supertonic 3** | `Q8_0` GGUF | ~127 MB | Local `tts-ggml` (sentence streaming, built-in English voices) |
| **Text-to-Speech (Light)** | **Supertonic 3** | `Q4_0` GGUF | ~85 MB | Local `tts-ggml` (compact storage footprint) |

---

## Architecture

Salk separates pure domain logic from the native QVAC runtime and SwiftUI presentation layer:

```text
salk/
├── project.yml                         # XcodeGen specification (Salk app + SalkTests)
├── .github/workflows/ios-ci.yml        # macOS CI: privacy gate, SalkCore tests, simulator build & tests
├── Packages/SalkCore/                  # Pure Foundation Swift 6 package (fast unit-tested core)
│   ├── Sources/SalkCore/
│   │   ├── Catalog/                    # Pinned QVAC 0.28.0 model definitions & SHA-256 checksums
│   │   ├── Domain/                     # Sendable chat, preference, memory & diagnostics models
│   │   ├── Memory/                     # KVCachePolicy (TurboQuant -> Metal Q8/Q4) & MemoryBudgetGuard
│   │   ├── Downloads/                  # DownloadStateMachine, ETA & verification helpers
│   │   ├── Markdown/                   # Zero-dep incremental StreamingMarkdownParser
│   │   ├── Voice/                      # VoiceLoopStateMachine & streaming SentenceChunker
│   │   └── Protocols/                  # Runtime protocols + deterministic MockSalkRuntime
│   └── Tests/SalkCoreTests/            # Fast deterministic SwiftPM unit tests
├── App/
│   ├── SalkApp.swift                   # Entry point, local SwiftData container, scenePhase pause/resume
│   ├── Info.plist                      # Microphone usage description, strict ATS defaults
│   ├── Salk.entitlements               # com.apple.developer.kernel.increased-memory-limit
│   ├── PrivacyInfo.xcprivacy           # Zero tracking, zero collected data, required-reason APIs
│   ├── Persistence/                    # SwiftData ConversationEntity & ChatMessageEntity (cloudKitDatabase: .none)
│   ├── Runtime/                        # QvacRuntimeActor (.allInOne), LLM/STT/TTS/ModelStore & AudioPipelineService
│   ├── ViewModels/                     # @MainActor @Observable App, Chat, ModelManager & VoiceLoop ViewModels
│   └── Views/                          # Adaptive iOS 18–27+ SwiftUI interface (Chat, Voice Loop, Models, Settings)
└── Tests/SalkTests/                    # iOS Simulator integration tests (SwiftData + ViewModels + MockSalkRuntime)
```

### Memory & Context Engineering (iPhone 16+ / 8 GB RAM)

- **Resilient KV-Cache Compression**: `KVCachePolicy` defaults to `.auto`, attempting TurboQuant (`tbq4_0` / `pq4_0` + Flash Attention) when supported and seamlessly falling back to Metal-accelerated `q8_0` / `q4_0` + Flash Attention with zero crashes.
- **Disk-Backed Hybrid Checkpoints**: Qwen3.5's 3:1 Gated DeltaNet architecture is configured with disk-backed checkpoints (`cacheCheckpointStorage: .disk`, `cacheRamMib: 0`) so 8K–16K contexts remain comfortable on 8 GB iPhones.
- **Live Context Budget & Trimming**: Preflight token accounting (`calcTokens`) surfaces live context usage in the composer, warns at 80%, and safely trims oldest turns before hitting context overflow.
- **Multi-Stage Memory Pressure Recovery**: Listens to iOS memory warnings and kernel pressure sources to progressively unload idle STT/TTS engines, clear auto KV caches, and gracefully release LLM weights instead of crashing under Jetsam.
- **App Lifecycle Hygiene**: Moving to background cancels in-flight generation/voice turns, deactivates `AVAudioSession`, and calls `client.system.pause()`; returning to foreground calls `client.system.resume()`.

---

## Requirements & Building Locally

### Hardware & Toolchain

- **Device**: iPhone 16, iPhone 16 Pro, iPhone 17, or newer (8 GB+ RAM strongly recommended; 6 GB devices receive a warning recommending `Qwen3.5-2B`)
- **iOS**: iOS 18.0+ (optimized with progressive enhancements for iOS 26/27+)
- **macOS & Xcode**: Xcode 16.3+ (Swift 6.1+ toolchain required by `qvac-sdk-swift@0.28.0`)
- **XcodeGen**: `brew install xcodegen`

### Generate & Open the Xcode Project

`Salk.xcodeproj` is generated deterministically from [`project.yml`](project.yml) and intentionally gitignored:

```bash
brew install xcodegen
xcodegen generate
open Salk.xcodeproj
```

### Command-Line Build & Tests

```bash
# 1. Run pure Swift core unit tests (fast, zero model weights required)
swift test --package-path Packages/SalkCore

# 2. Build the iOS app for Simulator (no signing required)
xcodebuild build \
  -project Salk.xcodeproj \
  -scheme Salk \
  -destination 'generic/platform=iOS Simulator' \
  -derivedDataPath .derivedData \
  CODE_SIGNING_ALLOWED=NO

# 3. Run app-level unit tests on an iPhone Simulator
xcodebuild test \
  -project Salk.xcodeproj \
  -scheme Salk \
  -destination 'platform=iOS Simulator,name=iPhone 16 Pro' \
  -derivedDataPath .derivedData \
  CODE_SIGNING_ALLOWED=NO
```

### Installing on a Physical iPhone (`increased-memory-limit` Entitlement)

Salk ships with [`App/Salk.entitlements`](App/Salk.entitlements) declaring:

```xml
<key>com.apple.developer.kernel.increased-memory-limit</key>
<true/>
```

This entitlement unlocks higher Jetsam headroom (~5.5–6.0 GB on 8 GB iPhones) so `Qwen3.5-4B` can run smoothly alongside on-demand `TranscribePsy-250M-EU` STT and `Supertonic 3` TTS.

To install on a physical device:
1. Open `Salk.xcodeproj` in Xcode and select the **Salk** target → **Signing & Capabilities**.
2. Set your own Apple Developer **Team** and unique **Bundle Identifier** (default: `com.binarybears.salk`).
3. Ensure the **Increased Memory Limit** capability is enabled on your App ID / provisioning profile (note: free personal Apple IDs may require removing this entitlement from `App/Salk.entitlements` and using `Qwen3.5-2B` or `Qwen3.5-0.8B` if Xcode reports a provisioning error).

---

## Continuous Integration

Every push to `main`, pull request, and manual `workflow_dispatch` runs [`.github/workflows/ios-ci.yml`](.github/workflows/ios-ci.yml) on `macos-26-intel` by default (configurable to `macos-15-intel` or `macos-latest` via `workflow_dispatch`):

1. **Xcode Toolchain Selection** — Selects Xcode 16.3+ (or newest installed Xcode) and logs SDK/simulator diagnostics.
2. **Static Privacy & Zero-Cloud Guardrail** — Fails the build if any Apple Intelligence / `FoundationModels`, analytics/tracking SDKs, or non-`.none` CloudKit APIs appear in `App/`, `Packages/`, or `project.yml`, and verifies [`App/PrivacyInfo.xcprivacy`](App/PrivacyInfo.xcprivacy) and [`App/Salk.entitlements`](App/Salk.entitlements).
3. **Core Unit Tests** — Runs `swift test --package-path Packages/SalkCore`.
4. **XcodeGen & Simulator Build** — Generates `Salk.xcodeproj` and builds `Salk` against `tetherto/qvac-sdk-swift@0.28.0` (`QvacSDK`, `QvacBareKit`, `QvacWorkerAll`).
5. **Simulator Test Suite** — Dynamically picks the newest available iPhone 16 / 17 / Pro simulator and runs `SalkTests` using `MockSalkRuntime` and local SwiftData stores.

---

## Cross-Platform Parity & Roadmap (iOS & Android)

Salk is built for both iOS (root directory) and Android ([`android/`](android/README.md)). We maintain a living feature-parity and manual alignment tracker in [`docs/PLATFORM_PARITY.md`](docs/PLATFORM_PARITY.md) so capabilities added on one platform stay cleanly tracked and aligned on the other, track upcoming hardware, QVAC SDK, and evaluation improvements in [`docs/FUTURE_IMPROVEMENTS.md`](docs/FUTURE_IMPROVEMENTS.md), and publish our deterministic on-device benchmark methodology in [`docs/EVAL_SUITE.md`](docs/EVAL_SUITE.md).

---

## License

Licensed under the [Apache License 2.0](LICENSE).
