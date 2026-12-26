## Summary

<!-- Briefly describe what this PR changes and why. -->

## Platform Scope

- [ ] KMP Shared Core (`android/salk-core`)
- [ ] Android (`android/app`)
- [ ] iOS (`App/` / `Packages/SalkCore`)
- [ ] Evals / Benchmarks / Docs

## Verification

<!-- List the exact commands and devices/simulators used to verify this change. -->

- [ ] Unit tests pass (`./gradlew :salk-core:jvmTest :app:testDebugUnitTest` and/or `swift test --package-path Packages/SalkCore`)
- [ ] App builds cleanly (`./gradlew :app:checkDebugBuild` and/or `xcodebuild build`)
- [ ] Physical device verification completed (if touching runtime, audio, KV cache, or hardware detection)

## Checklist

- [ ] Zero cloud inference, analytics, telemetry, or cloud-backup regressions
- [ ] No private data committed (no personal names, serial numbers, UDIDs, Team IDs, LAN IPs, API keys, or local paths)
- [ ] All code, comments, and repository documentation are in English
- [ ] Updated `docs/PLATFORM_PARITY.md` if adding or changing user-facing features
