# Salk On-Device Evals (`evals/`)

Command-line tooling and archived public baselines for the **Salk Eval Suite (`v1.0.0`)** — 28 deterministic, offline-capable quality and speed tests measuring real on-device models with zero prompt bloat and zero user-data access.

For the full methodology, category breakdown, and JSON schema, see [`docs/EVAL_SUITE.md`](../docs/EVAL_SUITE.md).

---

## Quick Start (Android via ADB)

Prerequisites:
1. A connected Android device (USB or wireless ADB) with the Salk debug APK installed (`com.binarybears.salk`).
2. At least one chat model downloaded inside Salk (default: `Qwen3.5-4B` `Q4_K_M`).
3. Keep the screen unlocked while the run starts so Android permits foreground Activity launch.

Run the full 28-case suite on the default `auto` engine (Hexagon NPU on Snapdragon when available, otherwise OpenCL GPU):

```bash
./evals/run-android-eval.sh --engine auto
```

### Options

```text
Usage: ./evals/run-android-eval.sh [options]

Options:
  --engine <mode>       Compute engine override: auto | npu | gpu | cpu (default: auto)
  --output-dir <dir>    Directory to store pulled JSON & Markdown reports (default: evals/results)
  --serial <id>         Target a specific ADB device serial / host:port
  --timeout <seconds>   Maximum runtime before timeout (default: 900)
  -h, --help            Show help
```

### Examples

```bash
# Benchmark Hexagon NPU directly (falls back to GPU if NPU hardware is absent)
./evals/run-android-eval.sh --engine npu

# Compare OpenCL GPU backend into a custom folder
./evals/run-android-eval.sh --engine gpu --output-dir /tmp/salk-gpu-eval

# Target a specific wireless ADB device
./evals/run-android-eval.sh --serial 192.0.2.10:5555 --engine auto
```

---

## What the CLI Runner Does

1. Detects the connected ADB device (or uses `--serial`) and verifies `com.binarybears.salk` is installed.
2. Clears prior `SalkEval` logcat entries and launches `com.binarybears.salk/.MainActivity` with `--es salk_run_eval "<engine>"`.
3. Streams live `SalkEval` progress lines (`STARTED`, `CASE idx/total ...`, `COMPLETED` / `FAILED`) to stdout.
4. Pulls `files/evals/latest.json` and `files/evals/latest.md` directly from app storage via `adb exec-out run-as com.binarybears.salk cat ...` into `--output-dir` (saved as `latest.json` and `latest.md`, plus a timestamped copy).
5. Prints the clean Markdown summary table to the terminal and exits `0` on completion (non-zero on failure or timeout).

---

## Archived Baselines (`evals/results/`)

Sanitized, privacy-verified baseline reports are stored under `evals/results/` using the naming convention:

```text
baseline-v<suite>-<model>-<quant>-<backend>.json
baseline-v<suite>-<model>-<quant>-<backend>.md
```

Before committing any new report to `evals/results/`, verify that it contains **zero** personal names, device model names, serial numbers, IP addresses, or local file paths.
