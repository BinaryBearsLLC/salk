# Contributing to Salk

Thank you for helping build free, private, 100% offline AI for everyone.

## Core Principles

Every contribution must preserve Salk's non-negotiable guarantees:

1. **Zero Cloud & Zero Telemetry** — Never add cloud inference endpoints, analytics/crash SDKs, advertising frameworks, Apple Intelligence / `FoundationModels`, or automatic cloud backups (`cloudKitDatabase: .none` on iOS, `android:allowBackup="false"` on Android).
2. **Strict Open-Source Privacy** — Never commit personal names, device serial numbers, Apple UDIDs, Signing Team IDs, LAN IPs, API keys, or local home-directory filesystem paths.
3. **100% English Repository** — Keep all code, comments, commit messages, issues, PRs, and repository documentation in clear English.
4. **Cross-Platform Parity** — Put pure shared logic in Kotlin Multiplatform (`android/salk-core`) whenever practical, and update [`docs/PLATFORM_PARITY.md`](docs/PLATFORM_PARITY.md) when adding user-facing features.

## Local Development Setup

### KMP Shared Core & Android

- Install **JDK 17+** and **Android SDK (API 35+)**.
- Build and test from `android/`:

```bash
cd android
./gradlew :salk-core:jvmTest :app:testDebugUnitTest :app:checkDebugBuild
./gradlew :app:assembleDebug
```

### iOS (iOS 18.0+ / Swift 6)

- Install **Xcode 16.3+** and **XcodeGen** (`brew install xcodegen`).
- If you changed `android/salk-core`, rebuild the shared XCFramework first:

```bash
./scripts/build-ios-shared.sh
```

- Generate the Xcode project and run tests:

```bash
xcodegen generate
swift test --package-path Packages/SalkCore
xcodebuild test \
  -project Salk.xcodeproj \
  -scheme Salk \
  -destination 'platform=iOS Simulator,name=iPhone 17' \
  -derivedDataPath .derivedData \
  CODE_SIGNING_ALLOWED=NO
```

Do **not** commit `Salk.xcodeproj`, `ios-shared/SalkShared.xcframework`, or local signing settings in `project.yml`.

## Running the Eval Suite

To validate prompt, tool, RAG, memory, or runtime changes against real on-device behavior, run **Salk Eval Suite v1.0.0** (see [`docs/EVAL_SUITE.md`](docs/EVAL_SUITE.md) and [`evals/README.md`](evals/README.md)):

```bash
./evals/run-android-eval.sh --engine auto
python3 evals/build-comparison-site.py
```

## Pull Request Workflow

1. Fork the repository and create a focused branch from `main` (for example, `feat/your-change` or `fix/your-bug`).
2. Keep changes scoped and include deterministic unit tests (`SalkCoreTests`, `:salk-core:jvmTest`, `:app:testDebugUnitTest`, or `SalkTests`).
3. Verify CI checks pass locally, including link/privacy/schema hygiene (see [`.github/workflows/repo-hygiene.yml`](.github/workflows/repo-hygiene.yml)).
4. Open a pull request using the PR template and summarize what changed and how it was verified.
