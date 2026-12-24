#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ANDROID_DIR="$(cd "$SCRIPT_DIR/.." && pwd)"
DEST_DIR="$ANDROID_DIR/.qvac-maven"

QVAC_VERSION="0.28.0"
ARCHIVE_NAME="qvac-sdk-android-${QVAC_VERSION}-maven.zip"
EXPECTED_SHA256="889fd60ffa7325c7e266f7a538abb2baa14991f82119cd1b30ffb945f63158ec"
DOWNLOAD_URL="https://github.com/tetherto/qvac/releases/download/sdk-v${QVAC_VERSION}/${ARCHIVE_NAME}"
MARKER_FILE="$DEST_DIR/.qvac-sdk-${QVAC_VERSION}-${EXPECTED_SHA256}.ready"

if [[ -f "$MARKER_FILE" && -d "$DEST_DIR/io/tether/qvac-sdk-android/${QVAC_VERSION}" ]]; then
  echo "QVAC Android SDK ${QVAC_VERSION} already extracted and verified in ${DEST_DIR}"
  exit 0
fi

TMP_DIR="$(mktemp -d)"
cleanup() {
  rm -rf "$TMP_DIR"
}
trap cleanup EXIT

ARCHIVE_PATH="$TMP_DIR/$ARCHIVE_NAME"

echo "Downloading QVAC Android SDK ${QVAC_VERSION} (${ARCHIVE_NAME})..."
curl -fL --retry 3 --retry-delay 2 "$DOWNLOAD_URL" -o "$ARCHIVE_PATH"

echo "Verifying SHA-256 checksum..."
if command -v sha256sum >/dev/null 2>&1; then
  ACTUAL_SHA256="$(sha256sum "$ARCHIVE_PATH" | awk '{print $1}')"
elif command -v shasum >/dev/null 2>&1; then
  ACTUAL_SHA256="$(shasum -a 256 "$ARCHIVE_PATH" | awk '{print $1}')"
else
  echo "Error: neither sha256sum nor shasum is available." >&2
  exit 1
fi

if [[ "$ACTUAL_SHA256" != "$EXPECTED_SHA256" ]]; then
  echo "SHA-256 mismatch for ${ARCHIVE_NAME}!" >&2
  echo "  Expected: ${EXPECTED_SHA256}" >&2
  echo "  Actual:   ${ACTUAL_SHA256}" >&2
  exit 1
fi

echo "SHA-256 verified: ${ACTUAL_SHA256}"
rm -rf "$DEST_DIR"
mkdir -p "$DEST_DIR"
unzip -q "$ARCHIVE_PATH" -d "$DEST_DIR"
touch "$MARKER_FILE"

echo "QVAC Android SDK ${QVAC_VERSION} ready at ${DEST_DIR}"
