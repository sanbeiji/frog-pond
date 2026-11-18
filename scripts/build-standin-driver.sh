#!/usr/bin/env bash
# Compiles the FrogPond stand-in C++ driver (lilypond_cairo_driver.cpp) as a host JVM unit-test
# fixture under lilypond-compiler/src/test/fixtures/standin/.
#
# Note: Production Android builds ship real upstream GNU LilyPond 2.24.4 + Guile 3.0.11 in
# lilypond-compiler/src/main/jniLibs/<abi>/liblilypond.so and src/main/assets/lilypond-runtime.tar.gz
# (built via .github/workflows/lilypond-android.yml). Never overwrite src/main/ from this script.
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
PROJECT_ROOT="$(cd "$SCRIPT_DIR/.." && pwd)"
MODULE_DIR="$PROJECT_ROOT/lilypond-compiler"
NATIVE_SRC="$MODULE_DIR/native/lilypond_cairo_driver.cpp"
FIXTURE_ARM64="$MODULE_DIR/src/test/fixtures/standin/linux-arm64"
FIXTURE_X86_64="$MODULE_DIR/src/test/fixtures/standin/linux-x86_64"

mkdir -p "$FIXTURE_ARM64" "$FIXTURE_X86_64"

ZIG_BIN="${ZIG_BIN:-/home/joelewis/.local/zig/zig}"

if [[ ! -x "$ZIG_BIN" ]]; then
  echo "Error: Zig C/C++ cross-compiler not found at $ZIG_BIN" >&2
  exit 1
fi

echo "==> Cross-compiling Linux arm64 stand-in test fixture..."
"$ZIG_BIN" c++ -target aarch64-linux-musl -std=c++17 -O2 -static -s \
  -Wl,-z,max-page-size=16384 \
  "$NATIVE_SRC" -o "$FIXTURE_ARM64/lilypond-standin"
chmod 0755 "$FIXTURE_ARM64/lilypond-standin"

echo "==> Cross-compiling Linux x86_64 stand-in test fixture..."
"$ZIG_BIN" c++ -target x86_64-linux-musl -std=c++17 -O2 -static -s \
  -Wl,-z,max-page-size=16384 \
  "$NATIVE_SRC" -o "$FIXTURE_X86_64/lilypond-standin"
chmod 0755 "$FIXTURE_X86_64/lilypond-standin"

ls -lh "$FIXTURE_ARM64/lilypond-standin" "$FIXTURE_X86_64/lilypond-standin"
echo "==> Stand-in unit-test fixtures updated."
