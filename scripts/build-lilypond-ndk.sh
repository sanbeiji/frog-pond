#!/usr/bin/env bash
# Delegates to the modular Android NDK cross-compilation scripts in scripts/lilypond-android/.
# Pass --standin to rebuild the lightweight C++ stand-in driver used for host JVM unit tests.
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"

if [[ "${1:-}" == "--standin" ]]; then
  shift
  exec "$SCRIPT_DIR/build-standin-driver.sh" "$@"
fi

exec "$SCRIPT_DIR/lilypond-android/build-all.sh" "${1:-smoke}"
