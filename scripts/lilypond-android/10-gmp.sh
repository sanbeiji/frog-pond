#!/usr/bin/env bash
# Task 2 (Checkpoint 2A): Cross-compiles static GNU MP (libgmp.a) for Android Bionic (API 30+).
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
# shellcheck source=common.sh
source "$SCRIPT_DIR/common.sh"

setup_ndk_toolchain

STEP="10-gmp"
GMP_VER="6.3.0"
ARCHIVE="gmp-${GMP_VER}.tar.xz"

if is_step_done "$STEP" && [[ -f "$SYSROOT/lib/libgmp.a" ]]; then
  echo "==> [$STEP] Already built in $SYSROOT, skipping."
  exit 0
fi

fetch_source "$STEP" \
  "https://ftpmirror.gnu.org/gnu/gmp/${ARCHIVE}" \
  "$ARCHIVE" \
  "https://ftp.gnu.org/gnu/gmp/${ARCHIVE}"

WORK_DIR="$BUILD_WORK/$STEP"
extract_source "$SRC_CACHE/$ARCHIVE" "$WORK_DIR/src"

pushd "$WORK_DIR/src" >/dev/null
# Pass explicit *_FOR_BUILD so GMP's build-time table generators (gen-fac, gen-fib, etc.)
# compile with host gcc rather than target Android NDK clang.
CC_FOR_BUILD="gcc" \
CPP_FOR_BUILD="gcc -E" \
CFLAGS_FOR_BUILD="-O2" \
CPPFLAGS_FOR_BUILD="" \
LDFLAGS_FOR_BUILD="" \
  run_autotools_configure --with-pic

make -j"$NPROC"
make install
popd >/dev/null

clean_libtool_la_files

SMOKE_SRC="$WORK_DIR/gmp_smoke.c"
cat > "$SMOKE_SRC" << 'EOF'
#include <gmp.h>
#include <stdio.h>
#include <string.h>

int main(void) {
    mpz_t r;
    mpz_init(r);
    mpz_ui_pow_ui(r, 2UL, 64UL);
    char *s = mpz_get_str(NULL, 10, r);
    int ok = (s != NULL && strcmp(s, "18446744073709551616") == 0);
    printf("gmp=%s 2^64=%s\n", gmp_version, s ? s : "null");
    mpz_clear(r);
    return ok ? 0 : 1;
}
EOF

compile_and_verify_c_smoke "$STEP" "$SMOKE_SRC" -lgmp
mark_step_done "$STEP"
echo "==> [$STEP] Static libgmp.a installed to $SYSROOT/lib/libgmp.a"
