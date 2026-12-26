#!/usr/bin/env bash
set -euo pipefail

# Salk Eval Suite v1.0.0 — Headless Android CLI Runner
# Triggers the on-device deterministic eval suite via ADB, streams live progress
# from logcat, pulls sanitized JSON & Markdown reports, and prints the summary.

APP_PACKAGE="com.binarybears.salk"
MAIN_ACTIVITY="${APP_PACKAGE}/.MainActivity"
EVAL_EXTRA_KEY="salk_run_eval"
LOGCAT_TAG="SalkEval"

ENGINE="auto"
OUTPUT_DIR="evals/results"
SERIAL=""
TIMEOUT_SEC=900

usage() {
  cat <<'EOF'
Usage: ./evals/run-android-eval.sh [options]

Options:
  --engine <mode>       Compute engine override: auto | npu | gpu | cpu (default: auto)
  --output-dir <dir>    Directory to store pulled JSON & Markdown reports (default: evals/results)
  --serial <id>         Target a specific ADB device serial or host:port
  --timeout <seconds>   Maximum wait time in seconds before aborting (default: 900)
  -h, --help            Show this help message
EOF
}

while [[ $# -gt 0 ]]; do
  case "$1" in
    --engine)
      [[ $# -ge 2 ]] || { echo "Error: --engine requires a value" >&2; exit 2; }
      ENGINE="$2"
      shift 2
      ;;
    --output-dir)
      [[ $# -ge 2 ]] || { echo "Error: --output-dir requires a value" >&2; exit 2; }
      OUTPUT_DIR="$2"
      shift 2
      ;;
    --serial)
      [[ $# -ge 2 ]] || { echo "Error: --serial requires a value" >&2; exit 2; }
      SERIAL="$2"
      shift 2
      ;;
    --timeout)
      [[ $# -ge 2 ]] || { echo "Error: --timeout requires a value" >&2; exit 2; }
      TIMEOUT_SEC="$2"
      shift 2
      ;;
    -h|--help)
      usage
      exit 0
      ;;
    *)
      echo "Error: unknown argument '$1'" >&2
      usage >&2
      exit 2
      ;;
  esac
done

case "$ENGINE" in
  auto|npu|gpu|cpu) ;;
  *)
    echo "Error: invalid --engine '$ENGINE' (expected: auto, npu, gpu, or cpu)" >&2
    exit 2
    ;;
esac

if ! [[ "$TIMEOUT_SEC" =~ ^[0-9]+$ ]] || [[ "$TIMEOUT_SEC" -lt 30 ]]; then
  echo "Error: --timeout must be an integer >= 30" >&2
  exit 2
fi

if ! command -v adb >/dev/null 2>&1; then
  echo "Error: 'adb' not found on PATH. Install Android platform-tools first." >&2
  exit 1
fi

# Auto-detect a single connected ADB device when --serial is not provided.
if [[ -z "$SERIAL" ]]; then
  DEVICES=()
  while IFS= read -r line; do
    [[ -n "$line" ]] && DEVICES+=("$line")
  done < <(adb devices | awk 'NR>1 && $2=="device" {print $1}')

  if [[ "${#DEVICES[@]}" -eq 0 ]]; then
    echo "Error: no connected Android devices found via 'adb devices'." >&2
    exit 1
  elif [[ "${#DEVICES[@]}" -gt 1 ]]; then
    echo "Error: multiple Android devices connected (${DEVICES[*]}). Pass --serial <id>." >&2
    exit 1
  fi
  SERIAL="${DEVICES[0]}"
fi

ADB=(adb -s "$SERIAL")

if ! "${ADB[@]}" shell pm path "$APP_PACKAGE" >/dev/null 2>&1; then
  echo "Error: package '$APP_PACKAGE' is not installed on target device." >&2
  exit 1
fi

mkdir -p "$OUTPUT_DIR"

echo "================================================================"
echo " Salk Eval Suite — Android Headless Runner"
echo " Engine:     $ENGINE"
echo " Output dir: $OUTPUT_DIR"
echo " Timeout:    ${TIMEOUT_SEC}s"
echo "================================================================"

# Clear prior logcat entries so we never match a stale COMPLETED/FAILED line.
"${ADB[@]}" logcat -c >/dev/null 2>&1 || true

# Start logcat reader in background feeding a FIFO so we can enforce a portable timeout.
TMP_DIR="$(mktemp -d)"
FIFO_PATH="${TMP_DIR}/logcat.fifo"
mkfifo "$FIFO_PATH"

LOGCAT_PID=""
WATCHDOG_PID=""

cleanup() {
  if [[ -n "$WATCHDOG_PID" ]]; then
    kill "$WATCHDOG_PID" >/dev/null 2>&1 || true
  fi
  if [[ -n "$LOGCAT_PID" ]]; then
    kill "$LOGCAT_PID" >/dev/null 2>&1 || true
  fi
  rm -rf "$TMP_DIR"
}
trap cleanup EXIT INT TERM

"${ADB[@]}" logcat -v raw -s "${LOGCAT_TAG}:I" > "$FIFO_PATH" 2>/dev/null &
LOGCAT_PID=$!

# Launch MainActivity with headless eval trigger extra.
echo "[eval] Launching ${MAIN_ACTIVITY} (--es ${EVAL_EXTRA_KEY} ${ENGINE})..."
if ! "${ADB[@]}" shell am start -W -n "$MAIN_ACTIVITY" --es "$EVAL_EXTRA_KEY" "$ENGINE" >/dev/null; then
  echo "Error: failed to launch ${MAIN_ACTIVITY}. Ensure the device screen is awake/unlocked." >&2
  exit 1
fi

# Portable timeout watchdog (works on both macOS and Linux without GNU coreutils).
(
  sleep "$TIMEOUT_SEC"
  echo "__SALK_EVAL_TIMEOUT__" > "$FIFO_PATH" 2>/dev/null || true
) &
WATCHDOG_PID=$!

STATUS="UNKNOWN"
FAIL_REASON=""

while IFS= read -r raw_line; do
  line="${raw_line%$'\r'}"
  if [[ "$line" == "__SALK_EVAL_TIMEOUT__" ]]; then
    STATUS="TIMEOUT"
    break
  fi

  case "$line" in
    STARTED*)
      echo "[eval] $line"
      ;;
    CASE*)
      echo "[eval] $line"
      ;;
    COMPLETED*)
      echo "[eval] $line"
      STATUS="COMPLETED"
      break
      ;;
    FAILED*)
      echo "[eval] $line" >&2
      STATUS="FAILED"
      FAIL_REASON="$line"
      break
      ;;
    CANCELLED*)
      echo "[eval] $line" >&2
      STATUS="CANCELLED"
      break
      ;;
  esac
done < "$FIFO_PATH"

if [[ "$STATUS" == "TIMEOUT" ]]; then
  echo "Error: eval run timed out after ${TIMEOUT_SEC}s." >&2
  exit 1
elif [[ "$STATUS" == "FAILED" ]]; then
  echo "Error: eval run failed (${FAIL_REASON})." >&2
  exit 1
elif [[ "$STATUS" == "CANCELLED" ]]; then
  echo "Error: eval run was cancelled." >&2
  exit 1
elif [[ "$STATUS" != "COMPLETED" ]]; then
  echo "Error: logcat stream ended unexpectedly before COMPLETED marker." >&2
  exit 1
fi

# Pull sanitized JSON and Markdown reports from app-private filesDir/evals/.
LATEST_JSON_OUT="${OUTPUT_DIR}/latest.json"
LATEST_MD_OUT="${OUTPUT_DIR}/latest.md"
STAMP="$(date -u +"%Y%m%dT%H%M%SZ")"
STAMPED_JSON_OUT="${OUTPUT_DIR}/salk-eval-${ENGINE}-${STAMP}.json"
STAMPED_MD_OUT="${OUTPUT_DIR}/salk-eval-${ENGINE}-${STAMP}.md"

echo "[eval] Pulling reports from device..."
"${ADB[@]}" exec-out run-as "$APP_PACKAGE" cat files/evals/latest.json > "$LATEST_JSON_OUT"
"${ADB[@]}" exec-out run-as "$APP_PACKAGE" cat files/evals/latest.md > "$LATEST_MD_OUT"

if [[ ! -s "$LATEST_JSON_OUT" ]] || [[ ! -s "$LATEST_MD_OUT" ]]; then
  echo "Error: pulled report files are empty. Ensure debuggable build is installed." >&2
  exit 1
fi

cp "$LATEST_JSON_OUT" "$STAMPED_JSON_OUT"
cp "$LATEST_MD_OUT" "$STAMPED_MD_OUT"

echo ""
echo "[eval] Saved reports:"
echo "  - $LATEST_JSON_OUT"
echo "  - $LATEST_MD_OUT"
echo "  - $STAMPED_JSON_OUT"
echo "  - $STAMPED_MD_OUT"
echo ""
cat "$LATEST_MD_OUT"
echo ""
exit 0
