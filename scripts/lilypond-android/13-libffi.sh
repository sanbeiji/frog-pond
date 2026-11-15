#!/usr/bin/env bash
# Task 2 (Checkpoint 2A): Cross-compiles static libffi (libffi.a) for Android Bionic (API 30+).
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
# shellcheck source=common.sh
source "$SCRIPT_DIR/common.sh"

setup_ndk_toolchain

STEP="13-libffi"
FFI_VER="3.4.6"
ARCHIVE="libffi-${FFI_VER}.tar.gz"

if is_step_done "$STEP" && [[ -f "$SYSROOT/lib/libffi.a" ]]; then
  echo "==> [$STEP] Already built in $SYSROOT, skipping."
  exit 0
fi

fetch_source "$STEP" \
  "https://github.com/libffi/libffi/releases/download/v${FFI_VER}/${ARCHIVE}" \
  "$ARCHIVE"

WORK_DIR="$BUILD_WORK/$STEP"
extract_source "$SRC_CACHE/$ARCHIVE" "$WORK_DIR/src"

pushd "$WORK_DIR/src" >/dev/null
run_autotools_configure \
  --with-pic \
  --disable-docs \
  --disable-multi-os-directory

make -j"$NPROC"
make install
popd >/dev/null

clean_libtool_la_files

SMOKE_SRC="$WORK_DIR/ffi_smoke.c"
cat > "$SMOKE_SRC" << 'EOF'
#include <ffi.h>
#include <stdio.h>

static int add_ints(int a, int b) { return a + b; }

int main(void) {
    ffi_cif cif;
    ffi_type *args[2] = { &ffi_type_sint, &ffi_type_sint };
    if (ffi_prep_cif(&cif, FFI_DEFAULT_ABI, 2, &ffi_type_sint, args) != FFI_OK) {
        return 1;
    }
    int a = 19, b = 23;
    ffi_arg rc = 0;
    void *values[2] = { &a, &b };
    ffi_call(&cif, FFI_FN(add_ints), &rc, values);
    printf("libffi sum=%d\n", (int)rc);
    return ((int)rc == 42) ? 0 : 2;
}
EOF

compile_and_verify_c_smoke "$STEP" "$SMOKE_SRC" -lffi
mark_step_done "$STEP"
echo "==> [$STEP] Static libffi.a installed to $SYSROOT/lib/libffi.a"
