# Security Policy

Salk is designed from the ground up as a **100% local, zero-cloud AI assistant**. Security and privacy are first-class engineering requirements.

## Privacy & Threat Model

- **Local-Only Execution**: Chat inference, speech-to-text, text-to-speech, PDF/Markdown parsing, FTS5 indexing, and personal memory execute strictly on-device.
- **No Telemetry or Cloud Sync**: Salk includes no third-party analytics, crash-reporting, or ad SDKs, disables iCloud (`cloudKitDatabase: .none`) and Android cloud backup (`android:allowBackup="false"`), and keeps conversations in app-private storage.
- **Verified Model Integrity**: Curated model downloads are verified via SHA-256 checksums before activation. Experimental custom GGUF imports validate GGUF magic headers and RAM/disk bounds before loading.
- **Explicit Network Boundaries**: Network access is limited to user-initiated model downloads (Hugging Face / QVAC registries) and optional, user-enabled DuckDuckGo web search queries.
- **Zero-Cloud CI Guardrails**: Automated workflows ([`.github/workflows/ios-ci.yml`](.github/workflows/ios-ci.yml), [`.github/workflows/android-ci.yml`](.github/workflows/android-ci.yml), and [`.github/workflows/repo-hygiene.yml`](.github/workflows/repo-hygiene.yml)) enforce privacy and secret checks on every PR.

## Supported Versions

| Branch / Release | Supported |
| :--- | :---: |
| `main` (latest) | Yes |
| Older snapshots / forks | Best effort |

## Reporting a Vulnerability

Please **do not** open a public GitHub issue for security vulnerabilities, memory-corruption exploits, model-verification bypasses, or privacy/data-leakage findings.

Instead, report them privately via **GitHub Security Advisories** on this repository (*Security → Advisories → Report a vulnerability*).

Include:
- Affected platform (`iOS`, `Android`, or `KMP Shared Core`) and commit/version.
- Clear reproduction steps or a minimal proof of concept.
- Potential impact (for example, unintended network egress, sandbox bypass, or unsafe file import).

We aim to acknowledge reports within **72 hours** and coordinate a fix and public disclosure timeline with the reporter.
