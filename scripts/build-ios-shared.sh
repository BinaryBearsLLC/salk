#!/usr/bin/env bash
set -euo pipefail

REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
ANDROID_DIR="$REPO_ROOT/android"
OUT_DIR="$REPO_ROOT/ios-shared"
BUILD_XCF="$ANDROID_DIR/salk-core/build/XCFrameworks/release/SalkShared.xcframework"
TARGET_XCF="$OUT_DIR/SalkShared.xcframework"

echo "Building KMP SalkShared.xcframework (iosArm64 + iosSimulatorArm64)..."
cd "$ANDROID_DIR"
./gradlew :salk-core:assembleSalkSharedReleaseXCFramework

if [[ ! -d "$BUILD_XCF" ]]; then
    echo "Error: expected XCFramework not found at $BUILD_XCF" >&2
    exit 1
fi

mkdir -p "$OUT_DIR"
rm -rf "$TARGET_XCF"
cp -R "$BUILD_XCF" "$TARGET_XCF"

echo "Ready: $TARGET_XCF"
