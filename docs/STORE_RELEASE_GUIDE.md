# Salk Store Release Guide

This guide documents the complete, reproducible production release workflow for publishing **Salk** (`com.binarybears.salk`) to both the **Google Play Store** (Android) and the **Apple App Store & TestFlight** (iOS).

All signing material, API keys, and release credentials stay strictly outside the repository and are injected only at release time via encrypted CI secrets or local ephemeral environment variables.

---

## Table of Contents

1. [Shared Pre-Release Checklist](#shared-pre-release-checklist)
2. [Google Play Store (Android)](#google-play-store-android)
   - [Play App Signing & Upload Keystore Creation](#1-play-app-signing--upload-keystore-creation)
   - [Zero-Secrets CI Signing Configuration](#2-zero-secrets-ci-signing-configuration)
   - [Building & Verifying the Signed App Bundle (`.aab`)](#3-building--verifying-the-signed-app-bundle-aab)
   - [16 KB ELF Page-Size & `arm64-v8a` ABI Notes (QVAC 0.28.0 + GenieX)](#4-16-kb-elf-page-size--arm64-v8a-abi-notes-qvac-0280--geniex)
   - [Google Play Data Safety & Permissions Declarations](#5-google-play-data-safety--permissions-declarations)
   - [Release Tracks & Staged Rollout](#6-release-tracks--staged-rollout)
3. [Apple App Store & TestFlight (iOS)](#apple-app-store--testflight-ios)
   - [Bundle ID & `increased-memory-limit` Entitlement Provisioning](#1-bundle-id--increased-memory-limit-entitlement-provisioning)
   - [App Store Connect API Key (`.p8`) & Zero-Password CI Secrets](#2-app-store-connect-api-key-p8--zero-password-ci-secrets)
   - [`PrivacyInfo.xcprivacy`, `Info.plist`, and App Privacy Verification](#3-privacyinfoxcprivacy-infoplist-and-app-privacy-verification)
   - [Building, Archiving & Uploading to TestFlight / App Store](#4-building-archiving--uploading-to-testflight--app-store)
   - [TestFlight Rollout & App Review Notes Template](#5-testflight-rollout--app-review-notes-template)

---

## Shared Pre-Release Checklist

Before cutting a store build on either platform:

1. **Bump version metadata in lockstep**:
   - Android ([`android/app/build.gradle.kts`](../android/app/build.gradle.kts)): increment `versionCode` (monotonic integer) and set `versionName` (e.g., `"1.0.0"`).
   - iOS ([`project.yml`](../project.yml)): increment `CURRENT_PROJECT_VERSION` and set `MARKETING_VERSION` (e.g., `"1.0.0"`).
2. **Confirm all three CI workflows pass on the release commit**:
   - [`.github/workflows/android-ci.yml`](../.github/workflows/android-ci.yml) (KMP JVM tests, Android unit tests, privacy guardrail, APK asset verification)
   - [`.github/workflows/ios-ci.yml`](../.github/workflows/ios-ci.yml) (KMP XCFramework build, iOS privacy guardrail, `SalkCore` SwiftPM tests, Simulator build & `SalkTests`)
   - [`.github/workflows/repo-hygiene.yml`](../.github/workflows/repo-hygiene.yml) (English docs, link integrity, privacy/secrets scan, eval schema validation)
3. **Run an on-device Airplane Mode smoke test** on release builds: download the default model once, enable Airplane Mode, cold-launch Salk, run a multi-turn chat, verify local voice dictation and read-aloud, and confirm zero unexpected network errors.
4. **Tag the release commit** only after both store artifacts are verified (`git tag -s v1.0.0 -m "Release v1.0.0"`).

---

## Google Play Store (Android)

### 1. Play App Signing & Upload Keystore Creation

Google Play requires **Play App Signing** for all new Android App Bundles (`.aab`). Google manages the final **App Signing Key**, while you sign releases with a dedicated **Upload Key**:

- If your upload key is ever lost or rotated, you can reset it through Google Play Console without breaking updates for installed devices.
- Generate a PKCS12 upload keystore offline on a trusted workstation:

```bash
keytool -genkeypair \
  -v \
  -storetype PKCS12 \
  -keystore salk-upload-keystore.p12 \
  -alias salk-upload \
  -keyalg RSA \
  -keysize 4096 \
  -validity 10000 \
  -dname "CN=Salk Release, O=Binary Bears LLC, C=US"
```

Store `salk-upload-keystore.p12` and its passwords in a secure password manager / hardware vault. **Never commit any `.p12`, `.jks`, `.keystore`, or `keystore.properties` file to git.**

To enroll an existing key or register the upload certificate in Play Console (*Setup → App signing*):

```bash
keytool -export -rfc \
  -keystore salk-upload-keystore.p12 \
  -alias salk-upload \
  -file upload_certificate.pem
```

### 2. Zero-Secrets CI Signing Configuration

Encode the upload keystore as a single-line base64 string (without saving plaintext secrets inside the repository):

```bash
base64 -i salk-upload-keystore.p12 | tr -d '\n'
```

Register these four secrets in your GitHub Actions **Release Environment** (protected with required reviewers):

| Secret Name | Description |
| :--- | :--- |
| `KEYSTORE_BASE64` | Base64-encoded PKCS12 upload keystore (`salk-upload-keystore.p12`) |
| `KEYSTORE_PASSWORD` | Keystore password chosen during `keytool -genkeypair` |
| `KEY_ALIAS` | Upload key alias (e.g., `salk-upload`) |
| `KEY_PASSWORD` | Key password (identical to `KEYSTORE_PASSWORD` for standard PKCS12) |

Configure `signingConfigs` in [`android/app/build.gradle.kts`](../android/app/build.gradle.kts) to read strictly from environment variables (falling back cleanly to unsigned local release builds when env vars are absent):

```kotlin
signingConfigs {
    create("release") {
        val keystorePath = System.getenv("KEYSTORE_PATH")
        if (!keystorePath.isNullOrBlank()) {
            storeFile = file(keystorePath)
            storePassword = System.getenv("KEYSTORE_PASSWORD")
            keyAlias = System.getenv("KEY_ALIAS")
            keyPassword = System.getenv("KEY_PASSWORD")
        }
    }
}
```

In your release workflow or local release shell, decode the keystore to a runner-local temporary path, build, and shred/delete the file in a `trap`:

```bash
export KEYSTORE_PATH="$(mktemp -t salk-upload.XXXXXX.p12)"
trap 'rm -f "$KEYSTORE_PATH"' EXIT

printf '%s' "$KEYSTORE_BASE64" | base64 --decode > "$KEYSTORE_PATH"
chmod 600 "$KEYSTORE_PATH"
```

### 3. Building & Verifying the Signed App Bundle (`.aab`)

Ensure QVAC Android SDK `0.28.0` is fetched and SHA-256 verified before invoking Gradle:

```bash
./android/scripts/fetch-qvac-sdk.sh
cd android
./gradlew :salk-core:jvmTest :app:testDebugUnitTest :app:bundleRelease --console=plain
```

The signed bundle is written to:

```text
android/app/build/outputs/bundle/release/app-release.aab
```

Verify the signature and bundle contents before uploading:

```bash
# Confirm upload-key signature is valid
jarsigner -verify -verbose -certs android/app/build/outputs/bundle/release/app-release.aab

# Inspect bundled ABIs and QVAC worker assets
unzip -l android/app/build/outputs/bundle/release/app-release.aab | grep -E "lib/|assets/io/tether/qvac|assets/qvac/"
```

Optional local device test using Google's `bundletool`:

```bash
bundletool build-apks \
  --bundle=android/app/build/outputs/bundle/release/app-release.aab \
  --output=salk-release.apks \
  --ks="$KEYSTORE_PATH" \
  --ks-pass="env:KEYSTORE_PASSWORD" \
  --ks-key-alias="$KEY_ALIAS" \
  --key-pass="env:KEY_PASSWORD" \
  --connected-device

bundletool install-apks --apks=salk-release.apks
```

### 4. 16 KB ELF Page-Size & `arm64-v8a` ABI Notes (QVAC 0.28.0 + GenieX)

Salk's [`android/app/build.gradle.kts`](../android/app/build.gradle.kts) enforces two critical native-packaging settings:

1. **ARM64-only ABI filter (`abiFilters += "arm64-v8a"`)**:
   - QVAC's Bare Kit runtime bundles four ABIs, while QVAC `0.28.0` native inference addons and Qualcomm GenieX ship `arm64-v8a` only.
   - Filtering to `arm64-v8a` prevents Play from serving broken APKs to unsupported 32-bit (`armeabi-v7a`) or x86 emulators and dramatically reduces bundle size.
2. **Extracted native libraries (`jniLibs.useLegacyPackaging = true`)**:
   - Qualcomm Hexagon FastRPC loads signed HTP skeleton `.so` libraries directly from the app's extracted `nativeLibraryDir` on disk.
   - Keeping `useLegacyPackaging = true` enables automatic **Hexagon NPU (HTP)** acceleration on supported Snapdragon devices while preserving seamless fallback to **OpenCL GPU → Vulkan GPU → CPU** inside one universal bundle.
3. **Google Play 16 KB ELF page-size compliance (Android 15+ / API 35+)**:
   - Google Play requires apps targeting Android 15+ (Salk targets `targetSdk = 36`) that ship native `arm64-v8a` `.so` libraries to support **16 KB memory page sizes** (`p_align` of `0x4000` / `2**14` on all `PT_LOAD` ELF segments).
   - Note that `useLegacyPackaging = true` compresses `.so` libraries inside the APK (extracting them on install rather than memory-mapping them directly from the ZIP), which avoids ZIP-offset alignment failures, **but every `.so` binary itself must still have 16 KB-aligned ELF `LOAD` segments** to pass Play Console checks and boot cleanly on 16 KB-page devices.
   - Audit every `arm64-v8a` shared library inside the built `.aab` prior to every release (especially when upgrading QVAC SDK or GenieX):

```bash
python3 - <<'PY'
import subprocess, tempfile, zipfile, os, re, sys

aab = "android/app/build/outputs/bundle/release/app-release.aab"
non_aligned = []
with tempfile.TemporaryDirectory() as tmp:
    with zipfile.ZipFile(aab) as zf:
        so_entries = [n for n in zf.namelist() if n.endswith(".so")]
        for entry in so_entries:
            out = zf.extract(entry, tmp)
            # Uses llvm-objdump (from Android NDK) or readelf
            tool = "readelf"
            out_txt = subprocess.check_output([tool, "-lW", out], text=True)
            for line in out_txt.splitlines():
                if line.strip().startswith("LOAD"):
                    align_hex = line.strip().split()[-1]
                    align = int(align_hex, 16)
                    if align < 0x4000:
                        non_aligned.append((entry, align_hex))
                        break

if non_aligned:
    print("Libraries with < 16 KB ELF alignment:", file=sys.stderr)
    for name, align in non_aligned:
        print(f"  - {name}: {align}", file=sys.stderr)
    sys.exit(1)
print(f"Verified 16 KB ELF alignment for all {len(so_entries)} native libraries.")
PY
```

If any upstream `.so` inside QVAC `0.28.0` or GenieX reports `< 0x4000` alignment, track the SDK upgrade before targeting Play's mandatory 16 KB enforcement deadline and test on an Android 15/16 **16 KB page-size** emulator image.

### 5. Google Play Data Safety & Permissions Declarations

Salk is engineered for zero-cloud privacy (verified automatically by [`.github/workflows/android-ci.yml`](../.github/workflows/android-ci.yml) and [`android/app/src/main/AndroidManifest.xml`](../android/app/src/main/AndroidManifest.xml)):

| Play Console Data Safety Question | Salk Answer | Technical Basis |
| :--- | :--- | :--- |
| Does your app collect or share any of the required user data types? | **No** | All LLM chat, voice STT/TTS, Personal Memory (`salk_local.db`), and Knowledge Packs (`salk_knowledge.db`) stay strictly on-device. Zero analytics, ads, crash reporting, or cloud LLM SDKs are bundled. |
| Are local data backups sent to cloud backup? | **No** | `android:allowBackup="false"` and explicit backup/data-extraction exclusion rules. |
| Is cleartext HTTP traffic permitted? | **No** | `android:usesCleartextTraffic="false"`. |
| Why does the app request `INTERNET`? | **Model downloads & optional user-initiated web search** | One-time HTTPS downloads of user-selected open-weight GGUF models with SHA-256 verification, plus strictly opt-in live web search (`web_search` defaults to explicit per-query user approval and can be disabled to `Off`). |
| Why does the app request `RECORD_AUDIO`? | **On-device speech-to-text** | Local Parakeet STT captures microphone audio solely on-device; audio is never uploaded or stored remotely. |
| Why does the app declare `FOREGROUND_SERVICE` (`shortService`)? | **Completing active local replies** | Allows an already-started on-device generation turn to finish cleanly when the user briefly switches apps (`SalkBackgroundService`). |

> [!NOTE]
> Even though Salk collects and shares zero user data, document the optional user-initiated `web_search` toggle clearly in your Play Console privacy policy URL so reviewers understand that search queries are only sent when the user explicitly opts in while online.

### 6. Release Tracks & Staged Rollout

Follow a strict three-track promotion pipeline in Google Play Console — **never upload a brand-new binary straight to 100% Production**:

1. **Internal testing** (instant rollout, up to 100 testers):
   - Upload `app-release.aab`, inspect Play Console's **App bundle explorer** (ABI split = `arm64-v8a` only, size, 16 KB status), and verify the automated **Pre-launch report** across Firebase Test Lab devices (confirming zero crashes or ANRs).
   - Install from Play Store on at least two physical ARM64 phones (one Snapdragon Hexagon NPU device + one GPU-only device) and run the Airplane Mode smoke test.
2. **Closed testing** (invite-only opt-in track):
   - Promote the verified Internal build directly (same artifact, zero rebuild) to Closed testing.
   - Note: Google Play requires personal developer accounts created after November 2023 to complete closed testing with at least 12 opted-in testers for 14 continuous days before Production access is unlocked.
3. **Production (staged rollout)**:
   - Promote the identical tested bundle from Closed testing to Production using staged rollouts: **5% → 20% → 50% → 100%**.
   - Monitor Play Console **Android Vitals** (crash rate, ANR rate, OOM kills across 6 GB vs 8 GB+ devices) for at least 24–48 hours at each stage before expanding.

---

## Apple App Store & TestFlight (iOS)

### 1. Bundle ID & `increased-memory-limit` Entitlement Provisioning

Salk targets iOS 18.0+ (`arm64`, iPhone-only) with bundle identifier `com.binarybears.salk` defined in [`project.yml`](../project.yml) and entitlements defined in [`App/Salk.entitlements`](../App/Salk.entitlements):

```xml
<key>com.apple.developer.kernel.increased-memory-limit</key>
<true/>
```

This entitlement unlocks higher Jetsam headroom (~5.5–6.0 GB on 8 GB+ iPhones) so `Qwen3.5-4B` can run smoothly alongside on-demand `TranscribePsy-250M-EU` STT and `Supertonic 3` TTS.

**Apple Developer Portal setup:**

1. Navigate to **Certificates, Identifiers & Profiles → Identifiers** and register an Explicit App ID:
   - **Bundle ID**: `com.binarybears.salk`
   - **Capabilities**: enable **Increased Memory Limit** (`com.apple.developer.kernel.increased-memory-limit`).
   - **Explicitly leave disabled**: iCloud, CloudKit, Push Notifications (unless added in a future release), Associated Domains, and Game Center.
2. Under **Certificates**, create an **Apple Distribution** certificate (export as `.p12` protected by a strong passphrase for CI; never commit).
3. Under **Profiles**, create an **App Store Connect** distribution provisioning profile bound to `com.binarybears.salk` and the Apple Distribution certificate. Verify the profile's entitlements include `com.apple.developer.kernel.increased-memory-limit = true`.

### 2. App Store Connect API Key (`.p8`) & Zero-Password CI Secrets

Use an **App Store Connect API Key** instead of an Apple ID username/password or app-specific password. API keys require no interactive 2FA prompts, can be scoped by role, and can be revoked individually:

1. In **App Store Connect → Users and Access → Integrations → App Store Connect API**, generate a new **Team Key** with the **App Manager** (or **Developer**) role.
2. Download the `.p8` private key once (`AuthKey_<KEY_ID>.p8`) and record the **Key ID** and **Issuer ID**.
3. Store all iOS release credentials strictly as encrypted GitHub Actions environment secrets:

| Secret Name | Description |
| :--- | :--- |
| `APP_STORE_CONNECT_API_KEY_ID` | 10-character Key ID from App Store Connect |
| `APP_STORE_CONNECT_ISSUER_ID` | UUID Issuer ID from App Store Connect |
| `APP_STORE_CONNECT_API_PRIVATE_KEY_BASE64` | Base64-encoded contents of `AuthKey_<KEY_ID>.p8` |
| `APPLE_DISTRIBUTION_CERT_BASE64` | Base64-encoded `.p12` Apple Distribution signing certificate |
| `APPLE_DISTRIBUTION_CERT_PASSWORD` | Passphrase protecting the `.p12` certificate |
| `IOS_PROVISIONING_PROFILE_BASE64` | Base64-encoded `.mobileprovision` for `com.binarybears.salk` |
| `APPLE_TEAM_ID` | 10-character Apple Developer Team ID |

At upload time, materialize the `.p8` key into an ephemeral private directory (mode `0600`) and remove it on exit:

```bash
export API_KEY_DIR="$(mktemp -d)"
trap 'rm -rf "$API_KEY_DIR"' EXIT
mkdir -p "$API_KEY_DIR"
printf '%s' "$APP_STORE_CONNECT_API_PRIVATE_KEY_BASE64" | base64 --decode \
  > "$API_KEY_DIR/AuthKey_${APP_STORE_CONNECT_API_KEY_ID}.p8"
chmod 600 "$API_KEY_DIR/AuthKey_${APP_STORE_CONNECT_API_KEY_ID}.p8"
```

### 3. `PrivacyInfo.xcprivacy`, `Info.plist`, and App Privacy Verification

Before archiving, confirm the app's privacy manifest and Info.plist declarations remain intact (these are also enforced on every PR by [`.github/workflows/ios-ci.yml`](../.github/workflows/ios-ci.yml)):

- **[`App/PrivacyInfo.xcprivacy`](../App/PrivacyInfo.xcprivacy)**:
  - `NSPrivacyTracking` = `false`
  - `NSPrivacyTrackingDomains` = `[]`
  - `NSPrivacyCollectedDataTypes` = `[]`
  - `NSPrivacyAccessedAPITypes` declares all required-reason APIs used by Salk and its runtime:
    - `NSPrivacyAccessedAPICategoryUserDefaults` — reason `CA92.1`
    - `NSPrivacyAccessedAPICategoryDiskSpace` — reasons `E174.1`, `85F4.1`
    - `NSPrivacyAccessedAPICategoryFileTimestamp` — reason `C617.1`
- **[`App/Info.plist`](../App/Info.plist)**:
  - `ITSAppUsesNonExemptEncryption` = `false` (Salk uses only standard Apple OS HTTPS/TLS for optional model downloads and SHA-256 integrity checks; no custom/non-exempt encryption).
  - `NSMicrophoneUsageDescription` accurately explains on-device voice-to-text with zero audio upload.
  - `UIRequiredDeviceCapabilities` includes `arm64`.
- **App Store Connect → App Privacy**:
  - Select **"No, we do not collect data from this app"** so the App Store nutrition label accurately displays **Data Not Collected**.
  - Ensure your public privacy policy URL explains both the one-time model weight downloads and any optional user-initiated web search.

### 4. Building, Archiving & Uploading to TestFlight / App Store

Run on an Apple Silicon macOS runner (`macos-15` or newer) with Xcode 16.3+, JDK 21, and XcodeGen installed:

```bash
# 1. Build the shared Kotlin Multiplatform XCFramework
./scripts/build-ios-shared.sh

# 2. Generate Salk.xcodeproj deterministically from project.yml
xcodegen generate

# 3. Archive a Release build for physical iOS devices
xcodebuild archive \
  -project Salk.xcodeproj \
  -scheme Salk \
  -configuration Release \
  -destination 'generic/platform=iOS' \
  -archivePath build/Salk.xcarchive \
  DEVELOPMENT_TEAM="$APPLE_TEAM_ID" \
  CODE_SIGN_STYLE=Manual \
  CODE_SIGN_IDENTITY="Apple Distribution" \
  PROVISIONING_PROFILE_SPECIFIER="Salk App Store"
```

Create a minimal `ExportOptions.plist` (generated dynamically in CI so `teamID` is never hardcoded):

```xml
<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0">
<dict>
    <key>method</key>
    <string>app-store-connect</string>
    <key>teamID</key>
    <string>YOUR_TEAM_ID</string>
    <key>signingStyle</key>
    <string>manual</string>
    <key>provisioningProfiles</key>
    <dict>
        <key>com.binarybears.salk</key>
        <string>Salk App Store</string>
    </dict>
    <key>uploadSymbols</key>
    <true/>
    <key>stripSwiftSymbols</key>
    <true/>
</dict>
</plist>
```

Export the signed `.ipa` and upload it directly to App Store Connect / TestFlight using `xcrun altool` with the `.p8` API key (zero passwords):

```bash
# 4. Export signed .ipa
xcodebuild -exportArchive \
  -archivePath build/Salk.xcarchive \
  -exportOptionsPlist build/ExportOptions.plist \
  -exportPath build/export

# 5. Validate and upload to TestFlight / App Store Connect via API key
#    (Note: xcrun notarytool is for macOS Developer ID distribution; iOS App Store/TestFlight uploads use xcrun altool.)
xcrun altool --validate-app \
  --type ios \
  --file build/export/Salk.ipa \
  --apiKey "$APP_STORE_CONNECT_API_KEY_ID" \
  --apiIssuer "$APP_STORE_CONNECT_ISSUER_ID" \
  --p8-file-path "$API_KEY_DIR/AuthKey_${APP_STORE_CONNECT_API_KEY_ID}.p8"

xcrun altool --upload-app \
  --type ios \
  --file build/export/Salk.ipa \
  --apiKey "$APP_STORE_CONNECT_API_KEY_ID" \
  --apiIssuer "$APP_STORE_CONNECT_ISSUER_ID" \
  --p8-file-path "$API_KEY_DIR/AuthKey_${APP_STORE_CONNECT_API_KEY_ID}.p8"
```

> [!TIP]
> Alternatively, pass `-authenticationKeyPath`, `-authenticationKeyID`, and `-authenticationKeyIssuerID` directly to `xcodebuild -exportArchive` with `<key>destination</key><string>upload</string>` in `ExportOptions.plist` for single-step archive export + upload.

### 5. TestFlight Rollout & App Review Notes Template

1. **Internal TestFlight**: Immediately available once App Store Connect finishes processing the `.ipa`. Verify on a physical iPhone (8 GB+ RAM recommended, plus a 6 GB device to confirm the memory tier warning and `Qwen3.5-2B` path).
2. **External TestFlight**: Submit the build for Beta App Review with clear testing notes, collect feedback across iOS 18 and newer iOS versions, and monitor Xcode Organizer crash logs (Apple's native opt-in diagnostics — zero third-party crash SDKs).
3. **App Store Submission**: Attach the verified TestFlight build, complete screenshots, privacy policy URL, age rating, and paste the **App Review Notes** below into App Store Connect (*App Review Information → Notes*):

```text
Salk is a 100% on-device, offline AI assistant (chat, speech-to-text, and text-to-speech).
No account, sign-in, subscription, or cloud API key is required.

1. First-Launch Model Download (SHA-256 Verified):
   - Salk does not bundle multi-gigabyte model weights inside the app binary.
   - On first launch, the onboarding flow downloads open-weight GGUF models directly to the device
     over HTTPS with live progress, pause/resume, free-space checks, and automatic SHA-256 verification
     (default chat model Qwen3.5-4B Q4_K_M is ~2.74 GB; smaller Qwen3.5-2B ~1.28 GB and
     Qwen3.5-0.8B ~533 MB models are also available in Settings -> Models).
   - Wi-Fi is recommended for the initial download.

2. Offline / Airplane Mode Verification:
   - Once a model finishes downloading and verifying, turn on Airplane Mode.
   - Cold-launch Salk, send a chat prompt, and optionally test microphone dictation and Read Aloud.
   - All inference, voice processing, personal memory, and local document search execute 100% locally
     on Apple Silicon (Metal + Core ML / Neural Engine) with zero network access.

3. Entitlements & Permissions:
   - com.apple.developer.kernel.increased-memory-limit: Required so on-device 4B-parameter LLM weights
     and KV caches run reliably on 8 GB+ iPhones without Jetsam termination.
   - Microphone (NSMicrophoneUsageDescription): Used strictly for local on-device speech-to-text
     (Parakeet); no audio leaves the device.
   - Optional Web Search (if enabled): Off / user-confirmed per query; never runs automatically in
     the background and transmits zero personal history.
```

---

## Related Documentation

- [`README.md`](../README.md) — iOS architecture, requirements, and local XcodeGen build commands
- [`android/README.md`](../android/README.md) — Android architecture, QVAC SDK setup, and USB testing checklist
- [`docs/PLATFORM_PARITY.md`](./PLATFORM_PARITY.md) — Living iOS vs. Android feature parity matrix
- [`docs/EVAL_SUITE.md`](./EVAL_SUITE.md) — Deterministic on-device quality and speed evaluation methodology
