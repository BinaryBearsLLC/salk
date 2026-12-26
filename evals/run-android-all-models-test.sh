#!/usr/bin/env bash
set -euo pipefail

# Salk Android — Repeatable All-Models & Core Systems Verification Helper
# Checks connected device, installs universal app-debug.apk (optional), verifies
# installed models, checks cold-launch runtime logs (NPU/GPU/CPU + TTS + STT),
# and optionally runs the full 28-case Salk Eval Suite v1.0.0.

APP_PACKAGE="com.binarybears.salk"
MAIN_ACTIVITY="${APP_PACKAGE}/.MainActivity"
APK_PATH="android/app/build/outputs/apk/debug/app-debug.apk"

SERIAL=""
INSTALL_APK=false
RUN_EVAL=false
EVAL_ENGINE="auto"

usage() {
  cat <<'EOF'
Usage: ./evals/run-android-all-models-test.sh [options]

Options:
  --serial <id>         Target a specific ADB device serial or host:port
  --install             Build/install android/app/build/outputs/apk/debug/app-debug.apk first
  --run-eval            Also execute the full 28-case Salk Eval Suite via run-android-eval.sh
  --engine <mode>       Engine for --run-eval: auto | npu | gpu | cpu (default: auto)
  -h, --help            Show this help message
EOF
}

while [[ $# -gt 0 ]]; do
  case "$1" in
    --serial)
      [[ $# -ge 2 ]] || { echo "Error: --serial requires a value" >&2; exit 2; }
      SERIAL="$2"
      shift 2
      ;;
    --install)
      INSTALL_APK=true
      shift
      ;;
    --run-eval)
      RUN_EVAL=true
      shift
      ;;
    --engine)
      [[ $# -ge 2 ]] || { echo "Error: --engine requires a value" >&2; exit 2; }
      EVAL_ENGINE="$2"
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

if ! command -v adb >/dev/null 2>&1; then
  echo "Error: 'adb' not found on PATH." >&2
  exit 1
fi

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

echo "================================================================"
echo " Salk Android — All-Models & Core Systems Verification"
echo "================================================================"

# 1. Verify screen state
LOCKED="$("${ADB[@]}" shell "dumpsys window | grep -m1 isKeyguardShowing" | tr -d '\r' || true)"
echo "[1/5] Lockscreen check: ${LOCKED:-unknown}"

# 2. Optional APK install
if [[ "$INSTALL_APK" == true ]]; then
  if [[ ! -f "$APK_PATH" ]]; then
    echo "Error: APK not found at $APK_PATH. Run './gradlew :app:assembleDebug' in android/ first." >&2
    exit 1
  fi
  echo "[2/5] Installing $APK_PATH..."
  "${ADB[@]}" install -r "$APK_PATH"
else
  echo "[2/5] Skipping APK install (pass --install to install $APK_PATH)."
fi

# 3. Inventory installed built-in & custom models on device
echo "[3/5] Installed model files on device:"
"${ADB[@]}" shell "run-as ${APP_PACKAGE} sh -c 'ls -lh files/.qvac/models/ 2>/dev/null || echo \"(none)\"'"
echo "      Installed custom GGUF models:"
"${ADB[@]}" shell "run-as ${APP_PACKAGE} sh -c 'ls -lh files/models/custom/ 2>/dev/null || echo \"(none)\"'"

# 4. Cold-launch runtime verification (Hexagon NPU / GPU / CPU + TTS + STT preload)
echo "[4/5] Verifying cold-launch preload (LLM + STT + TTS)..."
"${ADB[@]}" shell am force-stop "$APP_PACKAGE"
"${ADB[@]}" logcat -c >/dev/null 2>&1 || true
"${ADB[@]}" shell am start -W -n "$MAIN_ACTIVITY" >/dev/null
sleep 10
"${ADB[@]}" logcat -d -s SalkNPU SalkLLM SalkRouter SalkSTT SalkTTS SalkAudio SalkCustomModel | tail -n 40

# 5. Optional full 28-case Eval Suite run
if [[ "$RUN_EVAL" == true ]]; then
  echo "[5/5] Running 28-case Salk Eval Suite v1.0.0 (--engine ${EVAL_ENGINE})..."
  ./evals/run-android-eval.sh --serial "$SERIAL" --engine "$EVAL_ENGINE"
else
  echo "[5/5] Skipping 28-case Eval Suite (pass --run-eval to execute full benchmark)."
fi

echo "================================================================"
echo " Verification complete. Follow docs/DEVICE_TEST_MATRIX.md for"
echo " interactive UI checks (0.8B/2B/4B, Custom GGUF, .salkpack, Voice)."
echo "================================================================"
