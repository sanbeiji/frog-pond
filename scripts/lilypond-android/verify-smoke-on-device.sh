#!/usr/bin/env bash
# Pushes the downloaded Task 1 NDK smoke-test binary to a connected Android device via adb
# and verifies native Bionic execution.
set -euo pipefail

BIN_PATH="${1:-build/lilypond-android/dist/arm64-v8a/ndk-smoke-test}"
ADB_BIN="${ADB_BIN:-adb}"

if [[ ! -f "$BIN_PATH" ]]; then
  echo "Error: Smoke-test binary not found at $BIN_PATH" >&2
  exit 1
fi

echo "==> Pushing $BIN_PATH to /data/local/tmp/ndk-smoke-test..."
"$ADB_BIN" push "$BIN_PATH" /data/local/tmp/ndk-smoke-test
"$ADB_BIN" shell "chmod 0755 /data/local/tmp/ndk-smoke-test && /data/local/tmp/ndk-smoke-test --verify-task1"
