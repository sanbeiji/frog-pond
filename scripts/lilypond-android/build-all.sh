#!/usr/bin/env bash
# Orchestrates the modular Android NDK cross-compilation pipeline for GNU LilyPond 2.24.4.
# Usage:
#   ABI=arm64-v8a ./scripts/lilypond-android/build-all.sh [smoke|sysroot|guile|lilypond|all]
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
STAGE="${1:-smoke}"

# shellcheck source=common.sh
source "$SCRIPT_DIR/common.sh"

run_stage_scripts() {
  shopt -s nullglob
  local scripts=()
  for pattern in "$@"; do
    for s in "$SCRIPT_DIR"/$pattern; do
      scripts+=("$s")
    done
  done
  shopt -u nullglob

  if [[ ${#scripts[@]} -eq 0 ]]; then
    echo "Error: No scripts matched pattern(s): $*" >&2
    exit 1
  fi

  for script in "${scripts[@]}"; do
    echo "=================================================================="
    echo "==> Executing $(basename "$script") (ABI=$ABI)"
    echo "=================================================================="
    bash "$script"
  done
}

# Later stages re-run the earlier stage scripts too. They skip quickly when their stamps are already
# present in the restored CI cache, and rebuild their prerequisites if the cache was cold.
case "$STAGE" in
  smoke)
    run_stage_scripts "00-ndk-smoke-test.sh"
    ;;
  sysroot)
    run_stage_scripts "00-ndk-smoke-test.sh" "1[0-9]-*.sh" "2[0-9]-*.sh"
    ;;
  guile)
    run_stage_scripts "00-ndk-smoke-test.sh" "1[0-9]-*.sh" "2[0-9]-*.sh" "3[0-9]-*.sh"
    ;;
  lilypond|all)
    run_stage_scripts "00-ndk-smoke-test.sh" "1[0-9]-*.sh" "2[0-9]-*.sh" "3[0-9]-*.sh" "4[0-9]-*.sh"
    ;;
  *)
    echo "Error: Unknown stage '$STAGE' (expected: smoke, sysroot, guile, lilypond, all)" >&2
    exit 1
    ;;
esac

echo "==> Completed stage '$STAGE' for ABI '$ABI'. Artifacts in: $DIST_DIR"
