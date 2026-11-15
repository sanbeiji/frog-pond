#!/usr/bin/env bash
# Pushes a cross-compiled NDK smoke-test binary to a connected Android device/emulator via adb
# and verifies native Bionic execution.
#
# Usage:
#   ./scripts/lilypond-android/verify-smoke-on-device.sh [--device <serial>] [path/to/binary] [args...]
set -euo pipefail

ADB_BIN="${ADB_BIN:-adb}"
DEVICE_SERIAL="${ANDROID_SERIAL:-}"

if [[ "${1:-}" == "--device" || "${1:-}" == "-s" ]]; then
  if [[ $# -lt 2 ]]; then
    echo "Error: --device requires a serial argument (e.g. emulator-5554)" >&2
    exit 1
  fi
  DEVICE_SERIAL="$2"
  shift 2
fi

BIN_PATH="${1:-build/lilypond-android/dist/arm64-v8a/ndk-smoke-test}"
if [[ $# -ge 1 ]]; then
  shift
fi

if [[ $# -eq 0 ]]; then
  set -- "--verify-smoke"
fi

if [[ ! -f "$BIN_PATH" ]]; then
  echo "Error: Smoke-test binary not found at $BIN_PATH" >&2
  exit 1
fi

ADB_CMD=("$ADB_BIN")
if [[ -n "$DEVICE_SERIAL" ]]; then
  ADB_CMD+=("-s" "$DEVICE_SERIAL")
fi

REMOTE_BIN="/data/local/tmp/$(basename "$BIN_PATH")"
echo "==> Pushing $BIN_PATH to ${DEVICE_SERIAL:-default-device}:$REMOTE_BIN..."
"${ADB_CMD[@]}" push "$BIN_PATH" "$REMOTE_BIN"
"${ADB_CMD[@]}" shell "chmod 0755 '$REMOTE_BIN' && '$REMOTE_BIN' $*"
