# Salk All-Models & Cross-Platform Device Test Matrix

> **Purpose**: Repeatable, hardware-grounded verification checklist covering every built-in AI model, experimental custom GGUF model, offline Knowledge Pack / `.salkpack` pipeline, Voice Loop engine, and shared KMP (`SalkShared`) feature across both **Android** and **iOS**.

For automated LLM accuracy and speed regression scoring (28 deterministic cases), see [`EVAL_SUITE.md`](./EVAL_SUITE.md). For platform capability status, see [`PLATFORM_PARITY.md`](./PLATFORM_PARITY.md).

---

## 1. Automated Pre-Device Verification Gates

Run these checks locally or in CI before testing on physical hardware:

### 1.1 Kotlin Multiplatform (`SalkShared`) & Android
```bash
cd android
./gradlew :salk-core:jvmTest :salk-core:iosSimulatorArm64Test :salk-core:assembleSalkSharedXCFramework
./gradlew :app:testDebugUnitTest :app:checkDebugBuild :app:assembleDebug
cd ..
./scripts/build-ios-shared.sh
```
- **Expected**: 100% green unit & Compose UI tests, single universal `android/app/build/outputs/apk/debug/app-debug.apk`, and `ios-shared/SalkShared.xcframework` containing both `ios-arm64` and `ios-arm64-simulator` slices.

### 1.2 iOS Build & Simulator Suite
```bash
./scripts/build-ios-shared.sh
swift test --package-path Packages/SalkCore
xcodegen generate
xcodebuild test \
  -project Salk.xcodeproj \
  -scheme Salk \
  -destination 'platform=iOS Simulator,name=iPhone 16 Pro' \
  CODE_SIGNING_ALLOWED=NO
```
- **Expected**: All SwiftPM core tests and `SalkTests` simulator tests pass with zero cloud/analytics dependencies.

---

## 2. Full Model Verification Matrix (Android & iOS)

Every model listed in `ModelCatalog` plus the experimental Custom GGUF loader must be verified end-to-end on physical hardware.

### 2.1 Built-In Chat LLMs (Qwen 3.5 Family)

| Model | Quant / Size | Test Steps | Pass Criteria |
| :--- | :--- | :--- | :--- |
| **Compact (`Qwen 3.5 0.8B`)** | `Q4_K_M` (~530 MB) | Download in *Models* → Select as active chat model → Open fresh chat → Send factual prompt → Check `SalkLLM` / `SalkNPU` logs | SHA-256 passes; loads cleanly without OOM; coherent answer; high `tok/s`; zero crash when switching away. |
| **Balanced (`Qwen 3.5 2B`)** | `Q4_K_M` (~1.3 GB) | Download in *Models* → Switch from `0.8B` → Send multi-step prompt → Verify previous model unloaded before load | Previous model cleanly unloaded (never two LLMs in RAM); coherent reply; clean KV cache reset. |
| **Full Salk (`Qwen 3.5 4B`)** | `Q4_K_M` (~2.7 GB) | Switch back to `4B` → Verify default accelerator (`Hexagon NPU` on flagship Snapdragon, `Metal` on iOS, `OpenCL GPU` elsewhere) → Run *Think longer* + tool calls | Loads cleanly (`<6 s` on Hexagon NPU); `~19–20 tok/s` decode / `>1,800 tok/s` prefill on HTP; `<think>` disclosure renders; leave `4B` active for daily use. |

### 2.2 Experimental Custom GGUF Models (*Settings → Advanced → Custom model (Experimental)*)

| Test Case | Test Steps | Pass Criteria |
| :--- | :--- | :--- |
| **Mandatory Warning Gate** | Tap *Custom model (Experimental)* → Verify warning modal appears first → Tap **Cancel** → Re-open → Tap **I understand, continue** | Sheet NEVER opens before user confirms warning; Cancel cleanly dismisses. |
| **Negative URL Pre-Check** | Enter a non-GGUF HTTPS URL (e.g. an HTML page or text file) → Tap **Check compatibility** | Rejected cleanly as `INCOMPATIBLE` (`hasGgufHeader = false`); Install button remains disabled. |
| **Valid Local / URL GGUF Pre-Check & Run** | Pick a valid small `.gguf` file or verified Hugging Face `.gguf` link → Check pre-check card (GGUF magic ✓, size, quant, RAM fit badge) → Download/Import → Verify it appears in *Models* with **Experimental** badge → Select & generate a real chat reply → Delete cleanly | GGUF magic header validated before download/import; runs cleanly on Hexagon NPU / Metal / GPU; **Delete** removes file from disk and restores built-in active model cleanly. |

### 2.3 Audio Models (STT & TTS)

| Model | Test Steps | Pass Criteria |
| :--- | :--- | :--- |
| **Parakeet STT (`TranscribePsy 250M EU`)** | Open *Settings → Voice & Speech* → Test **Listening pause** (`Quick` 750 ms / `Balanced` 1150 ms / `Patient` 1750 ms) → Open Voice Loop → Confirm `AudioRecord` (16 kHz) / `AVAudioEngine` + streaming STT session starts with updated `endOfTurnSilenceMs` → Speak or verify live listening state → End voice chat | Clean mic capture without earpiece routing; `endOfTurnSilenceMs` reflects chosen tolerance; zero crash alongside loaded LLM. |
| **Supertonic 3 TTS (`Q8_0`)** | Open *Settings → Voice & Speech → Salk's voice* → Verify circular **Play** preview icons on all 10 voices (`Clara`–`Arthur`) → Preview 2 voices back-to-back (e.g. Clara & Jonas) without closing sheet → Switch **Speaking speed** (`Relaxed` 0.88× / `Normal` 1.00× / `Brisk` 1.15×) → Trigger **Read Aloud** on a chat reply | `steps=6` (no metallic artifacts); `underruns=0`, `stopped=true`, clean `peakAbs`/`rms` (no clipping); speed reloads cleanly; sheet stays open during preview; restore `Normal` (1.00×) and `Balanced`. |

---

## 3. Core Systems Verification Checklist

| System | Android Verification | iOS Verification |
| :--- | :--- | :--- |
| **KMP Shared Logic (`SalkShared`)** | `:salk-core:jvmTest` + `:salk-core:iosSimulatorArm64Test` green | `SalkShared.xcframework` linked; Starter Prompts, `.salkpack` codec, Custom GGUF validator, and Eval Suite consume `SalkSharedBridge` |
| **Knowledge Packs & `.salkpack` Round-Trip** | Import PDF/MD via SAF → Inspect sections → Tap **Share** (`.salkpack` exported via `FileProvider`) → Delete pack → Re-import `.salkpack` → Query offline via `search_knowledge` with citation | Import PDF/MD via Files → Inspect sections → Tap **Share** (`.salkpack` via Share Sheet) → Delete → Re-import `.salkpack` → Query offline via `search_knowledge` |
| **Personal Memory (`remember_fact`)** | Save multi-section facts → Recall in new chat offline (0 redundant saves on recall) → Delete 1 item (`×`) + 1 section → Verify forgotten → Toggle OFF/ON → Clear | Same flow in *Settings → Memory & Manuals → What Salk remembers* |
| **Opt-In Web Search + Auto-Reasoning** | *Internet lookup* = `Ask each time`, *Think longer* OFF → Ask live query → Tap **Allow once** → Confirm automatic `<think>` synthesis + grounded reply | Same flow in *Settings → Privacy & Connections → Internet lookup* |
| **Processing Engine & Extended SSD Routing** | *Settings → AI & Speed → Processing engine*: verify `Automatic` + `Fast & responsive` (Hexagon NPU), `Automatic` + `Extra-long chats` (auto-switch to GPU + `diskAssisted=true` + top-bar disk icon), explicit `GPU`, explicit `CPU`, clean return to `Automatic` | *Settings → AI & Speed → Processing engine*: verify `Automatic` / `Graphics (GPU)` (Metal) / `Processor (CPU)` + `Fast & responsive` vs `Extra-long chats` |
| **Salk Eval Suite (`v1.0.0`)** | Run `./evals/run-android-eval.sh --engine auto` (28 cases) + inspect *Settings → Advanced → Quality benchmark* | Run *Settings → Advanced → Quality benchmark* (28 cases) + verify JSON/Markdown export |
| **Privacy & Device Cleanliness** | Airplane Mode works offline; `allowBackup="false"`; 0 personal/device leaks in logs or exported eval JSON; restore `svc power stayon false` & auto-rotation | Airplane Mode works offline; `PrivacyInfo.xcprivacy` clean; `cloudKitDatabase: .none`; 0 telemetry/analytics |

---

## 4. Automated Android Helper Script

Run the repeatable Android all-models verification helper against a connected Android phone (USB or Wireless ADB):

```bash
./evals/run-android-all-models-test.sh [--serial <adb-serial>] [--run-eval]
```

See [`evals/README.md`](../evals/README.md) for CLI eval runner flags and baseline archiving instructions.
