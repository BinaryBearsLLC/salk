# Salk

[![Android CI](https://github.com/BinaryBearsLLC/salk/actions/workflows/android-ci.yml/badge.svg)](https://github.com/BinaryBearsLLC/salk/actions/workflows/android-ci.yml)
[![iOS CI](https://github.com/BinaryBearsLLC/salk/actions/workflows/ios-ci.yml/badge.svg)](https://github.com/BinaryBearsLLC/salk/actions/workflows/ios-ci.yml)
[![Repo Hygiene](https://github.com/BinaryBearsLLC/salk/actions/workflows/repo-hygiene.yml/badge.svg)](https://github.com/BinaryBearsLLC/salk/actions/workflows/repo-hygiene.yml)
[![KMP Shared Core](https://img.shields.io/badge/Shared_Core-Kotlin_Multiplatform-7F52FF.svg)](android/salk-core)
[![License](https://img.shields.io/badge/License-Apache_2.0-blue.svg)](LICENSE)

**Free, Private, 100% Offline AI for iOS and Android.**

Named after **Jonas Salk**, who declined to patent the polio vaccine so humanity could own it freely: personal intelligence should never be metered, tracked, or trapped in someone else's cloud. Salk runs local chat LLMs, speech-to-text, text-to-speech, offline PDF/Markdown RAG knowledge packs (`.salkpack`), and personal memory directly on your phone's silicon — with zero accounts, zero telemetry, and full airplane-mode operation.

---

## Why Salk

- **100% On-Device Inference** — Local LLMs (`Qwen 3.5` `0.8B` / `2B` / `4B` + experimental custom GGUF), `Parakeet` speech-to-text, and `Supertonic 3` text-to-speech via Tether's Apache-2.0 QVAC SDK (`0.28.0`) on Apple Metal / Core ML ANE, Android GPU / CPU, and Qualcomm Hexagon NPU (GenieX).
- **Zero Cloud & Zero Tracking** — No cloud inference APIs, no analytics or crash SDKs, no Apple Intelligence / `FoundationModels`, no iCloud/Google cloud backup of chats (`cloudKitDatabase: .none`, `allowBackup="false"`). Optional DuckDuckGo web search is strictly opt-in.
- **Offline Knowledge Packs (`.salkpack`) & Memory** — Import PDFs, Markdown, or text files locally into an on-device SQLite FTS5 index, share portable `.salkpack` bundles offline, and keep editable personal memory strictly on-device.
- **Smart Hardware Auto-Calibration** — Onboarding **Phone Check** benchmarks RAM, storage, and accelerator class via shared KMP logic to tune chat model selection, KV-cache compression, reasoning/response token budgets, and 8 GB anti-crash voice preload defaults.

---

## Real 4-Device Benchmarks (`Salk Eval Suite v1.0.0`)

Measured live on physical hardware with **`Qwen 3.5 4B (Q4_K_M)`** across our deterministic 28-case offline suite (`schemaVersion = "1.2"` thermal & speed telemetry). Browse the interactive multi-device SVG showcase in [`evals/website/index.html`](evals/website/index.html) or inspect raw baselines in [`evals/results/`](evals/results).

| Physical Device & Active Engine | Eval Score | Cool → Sustained (`4B`) | Retention | Prefill / TTFT | Cold `0.8B / 2B / 4B` | TTS / STT (`RT`) | Auto Budgets |
| :--- | :---: | :---: | :---: | :---: | :---: | :---: | :---: |
| **Samsung Galaxy S25 Ultra** · Snapdragon 8 Elite *(12 GB · **Hexagon NPU**\*)* | **89.3%** *(25/28)* | **19.0 → 14.2 tok/s** | 74.7% *(45.6 °C)* | **666.4 tok/s** / **301 ms** | `86.0 / 42.0 / 19.9` | `8.5×` / `9.2×` | `1536 / 2560` |
| **iPhone 17** · Apple A19 *(8 GB · Metal GPU + ANE)* | **89.3%** *(25/28)* | **19.3 → 12.2 tok/s** | 63.2% *(SERIOUS)* | `194.4 tok/s` / `981 ms` | **`93.3 / 42.4 / 18.8`** | **`26.5×` / `24.6×`** | `1024 / 2048` |
| **iPhone 15 Pro Max** · Apple A17 Pro *(8 GB · Metal GPU + ANE)* | **92.9%** *(26/28)* | `10.6 → 7.7 tok/s` | 72.6% *(SERIOUS)* | `58.4 tok/s` / `3,316 ms` | `66.8 / 31.3 / 14.9` | `16.4×` / `17.0×` | `1024 / 2048` |
| **Samsung Galaxy A55 5G** · Exynos 1480 *(8 GB · Xclipse 530 GPU)* | **78.6%** *(22/28)* | `3.9 → 4.1 tok/s` | **105.1%** *(37.4 °C)* | `11.5 tok/s` / `20.2 s` | `16.1 / 8.7 / 4.1` | `1.4×` / `4-thr CPU` | `1024 / 2048` |

<sub>*Note: Samsung Galaxy S25 Ultra was benchmarked on its dedicated Qualcomm **Hexagon NPU** (GenieX); a dedicated Snapdragon Adreno GPU comparison run is planned in a future pass. Both 8 GB iPhones also verified **16K Extended SSD** (`Q4_0 Metal FA`) at `19.4 tok/s` (iPhone 17) and `14.8 tok/s` (iPhone 15 Pro Max) with zero Jetsam crashes; Galaxy A55 5G verified `TurboQuant TBQ4/PQ4 (FA)` at 8K with zero thermal throttling across 32 minutes.*</sub>

---

## Curated Local Model Stack

All built-in models download directly on-device with pause/resume, free-space guards, and automatic SHA-256 verification.

| Role | Default Model | Additional Built-In Options | Engine / Runtime |
| :--- | :--- | :--- | :--- |
| **Chat LLM** | **Qwen 3.5 4B** (`Q4_K_M`, ~2.7 GB) | `Qwen 3.5 2B` (~1.3 GB), `Qwen 3.5 0.8B` (~533 MB), Custom GGUF *(Experimental)* | QVAC `0.28.0` (`Metal` / `OpenCL` / `Vulkan` / `CPU`) + Hexagon NPU (`GenieX`) |
| **Speech-to-Text** | **TranscribePsy-250M-EU** (`Parakeet`, ~307 MB) | `TranscribePsy2-250M` (`Q8_0`, ~305 MB) | Core ML ANE + Metal (iOS) / QVAC GGML (Android) |
| **Text-to-Speech** | **Supertonic 3** (`Q8_0`, ~127 MB, 10 voices) | `Supertonic 3 Q4_0` (~85 MB) | Local `tts-ggml` (`steps=6`, streaming sentences) |

---

## Architecture (KMP Shared Core + Native UI)

Salk uses **Kotlin Multiplatform (Structure A)** to share pure domain logic across iOS and Android while keeping 100% native UI and hardware runtimes on each platform:

```text
salk/
├── android/
│   ├── salk-core/              # KMP shared core (models, prompts, chunker, .salkpack, Phone Check, Eval Suite)
│   └── app/                    # Native Jetpack Compose Android app + QVAC 0.28.0 + GenieX Hexagon NPU
├── scripts/build-ios-shared.sh # Builds ios-shared/SalkShared.xcframework (arm64 + simulator arm64)
├── Packages/SalkCore/          # Pure Swift 6 domain, KV-cache policy, memory guard & deterministic mocks
├── App/                        # Native SwiftUI iOS app (iOS 18–27+), SwiftData local store, PDFKit, QVAC 0.28.0
├── Tests/SalkTests/            # iOS Simulator & opt-in live-device integration tests
├── evals/                      # Salk Eval Suite v1.0.0 runners, v1.2 baselines & SVG comparison site generator
└── docs/                       # Parity tracker, eval methodology, device matrix, roadmap & store release guide
```

---

## Quick Start

### 1. KMP Shared Core & Android

Requires **JDK 17+** and **Android SDK (API 35+)** (see [`android/README.md`](android/README.md) for details):

```bash
cd android

# Run KMP shared unit tests (JVM + iOS Simulator) and Android unit tests
./gradlew :salk-core:jvmTest :app:testDebugUnitTest

# Build the universal Android APK (auto-detects Hexagon NPU on Snapdragon, GPU/CPU elsewhere)
./gradlew :app:assembleDebug
```

### 2. iOS (iOS 18.0+ / Xcode 16.3+)

Requires **macOS**, **Xcode 16.3+ (Swift 6.1+)**, and **XcodeGen** (`brew install xcodegen`):

```bash
# Build the shared KMP XCFramework (optional if already built locally)
./scripts/build-ios-shared.sh

# Generate Salk.xcodeproj (gitignored) and run pure Swift unit tests
xcodegen generate
swift test --package-path Packages/SalkCore

# Build and test on iOS Simulator (no code signing required)
xcodebuild test \
  -project Salk.xcodeproj \
  -scheme Salk \
  -destination 'platform=iOS Simulator,name=iPhone 17' \
  -derivedDataPath .derivedData \
  CODE_SIGNING_ALLOWED=NO
```

For physical iPhone installs with `com.apple.developer.kernel.increased-memory-limit`, open `Salk.xcodeproj` in Xcode, select your Team and unique Bundle Identifier under **Signing & Capabilities**, or follow [`docs/STORE_RELEASE_GUIDE.md`](docs/STORE_RELEASE_GUIDE.md).

### 3. On-Device Eval Suite & Comparison Site

```bash
# Run the 28-case Salk Eval Suite v1.0.0 on a connected Android device
./evals/run-android-eval.sh --engine auto

# Regenerate the self-contained multi-device SVG comparison site
python3 evals/build-comparison-site.py
```

---

## Documentation Index

| Document | Purpose |
| :--- | :--- |
| [`docs/PLATFORM_PARITY.md`](docs/PLATFORM_PARITY.md) | Live feature-parity matrix across iOS, Android, and KMP shared core |
| [`docs/EVAL_SUITE.md`](docs/EVAL_SUITE.md) | Salk Eval Suite v1.0.0 methodology, 28 cases, v1.2 thermal schema & scoring rules |
| [`docs/DEVICE_TEST_MATRIX.md`](docs/DEVICE_TEST_MATRIX.md) | Verified physical devices, memory tiers, KV-cache & audio test records |
| [`docs/FUTURE_IMPROVEMENTS.md`](docs/FUTURE_IMPROVEMENTS.md) | Roadmap for upcoming QVAC SDK, NPU/GPU, RAG, and model improvements |
| [`docs/STORE_RELEASE_GUIDE.md`](docs/STORE_RELEASE_GUIDE.md) | End-to-end App Store, TestFlight, and Google Play release checklist |
| [`android/README.md`](android/README.md) | Android build setup, NPU auto-detection, and ADB helper commands |
| [`evals/README.md`](evals/README.md) | How to run benchmarks and submit community `v1.2` device baselines |
| [`CONTRIBUTING.md`](CONTRIBUTING.md) | Development workflow, coding standards, testing & PR checklist |
| [`SECURITY.md`](SECURITY.md) | Threat model, zero-cloud privacy invariants & vulnerability reporting |
| [`CODE_OF_CONDUCT.md`](CODE_OF_CONDUCT.md) | Community guidelines and standards |

---

## License

Licensed under the [Apache License 2.0](LICENSE).
