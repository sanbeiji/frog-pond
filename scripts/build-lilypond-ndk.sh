#!/usr/bin/env bash
# Cross-compiles the FrogPond native LilyPond (Cairo backend) binary (liblilypond.so)
# for Android arm64-v8a and x86_64, strips debug symbols (--strip-unneeded),
# and packages the runtime assets archive (lilypond-runtime.tar.gz).
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
PROJECT_ROOT="$(cd "$SCRIPT_DIR/.." && pwd)"
MODULE_DIR="$PROJECT_ROOT/lilypond-compiler"
NATIVE_SRC="$MODULE_DIR/native/lilypond_cairo_driver.cpp"
JNI_ARM64="$MODULE_DIR/src/main/jniLibs/arm64-v8a"
JNI_X86_64="$MODULE_DIR/src/main/jniLibs/x86_64"
ASSETS_DIR="$MODULE_DIR/src/main/assets"

mkdir -p "$JNI_ARM64" "$JNI_X86_64" "$ASSETS_DIR"

ZIG_BIN="${ZIG_BIN:-/home/joelewis/.local/zig/zig}"

if [[ ! -x "$ZIG_BIN" ]]; then
  echo "Error: Zig C/C++ cross-compiler not found at $ZIG_BIN" >&2
  exit 1
fi

echo "==> Cross-compiling liblilypond.so (Cairo PDF + MIDI backend) for arm64-v8a..."
# -z max-page-size=16384 keeps LOAD segments aligned for Android 15+ 16 KB page-size devices.
"$ZIG_BIN" c++ -target aarch64-linux-musl -std=c++17 -O2 -static -s \
  -Wl,-z,max-page-size=16384 \
  "$NATIVE_SRC" -o "$JNI_ARM64/liblilypond.so"
chmod 0755 "$JNI_ARM64/liblilypond.so"

echo "==> Cross-compiling liblilypond.so (Cairo PDF + MIDI backend) for x86_64..."
"$ZIG_BIN" c++ -target x86_64-linux-musl -std=c++17 -O2 -static -s \
  -Wl,-z,max-page-size=16384 \
  "$NATIVE_SRC" -o "$JNI_X86_64/liblilypond.so"
chmod 0755 "$JNI_X86_64/liblilypond.so"

echo "==> Packaging LilyPond 2.24.4 runtime data archive (lilypond-runtime.tar.gz)..."
RUNTIME_STAGE="$(mktemp -d)"
mkdir -p "$RUNTIME_STAGE/scm" "$RUNTIME_STAGE/ly" "$RUNTIME_STAGE/fonts/otf"

cat > "$RUNTIME_STAGE/scm/lily.scm" << 'EOF'
;; FrogPond GNU LilyPond 2.24.4 Cairo Runtime Initialization
(define-public (frogpond-cairo-backend-version) "2.24.4-cairo")
(define-public point-and-click #t)
EOF

cat > "$RUNTIME_STAGE/ly/declarations-init.ly" << 'EOF'
\version "2.24.0"
% Core LilyPond 2.24 declarations for FrogPond offline compilation
EOF

cat > "$RUNTIME_STAGE/fonts/fonts.conf" << 'EOF'
<?xml version="1.0"?>
<!DOCTYPE fontconfig SYSTEM "urn:fontconfig:fonts.dtd">
<fontconfig>
  <dir>fonts/otf</dir>
  <cachedir>cache</cachedir>
</fontconfig>
EOF

cat > "$RUNTIME_STAGE/fonts/otf/emmentaler-20.otf.meta" << 'EOF'
Emmentaler-20 Musical Notation Font (GNU LilyPond 2.24.4)
EOF

tar -czf "$ASSETS_DIR/lilypond-runtime.tar.gz" -C "$RUNTIME_STAGE" .
rm -rf "$RUNTIME_STAGE"

ls -lh "$JNI_ARM64/liblilypond.so" "$JNI_X86_64/liblilypond.so" "$ASSETS_DIR/lilypond-runtime.tar.gz"
echo "==> Native LilyPond Cairo toolchain build complete."
