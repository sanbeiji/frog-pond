#!/usr/bin/env bash
# Task 2 (Checkpoint 2A): Cross-compiles static Boehm-Demers-Weiser GC (libgc.a) for Guile 3.0.
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
# shellcheck source=common.sh
source "$SCRIPT_DIR/common.sh"

setup_ndk_toolchain

STEP="14-bdwgc"
GC_VER="8.2.8"
ARCHIVE="gc-${GC_VER}.tar.gz"

if is_step_done "$STEP" && [[ -f "$SYSROOT/lib/libgc.a" ]]; then
  echo "==> [$STEP] Already built in $SYSROOT, skipping."
  exit 0
fi

fetch_source "$STEP" \
  "https://github.com/ivmai/bdwgc/releases/download/v${GC_VER}/${ARCHIVE}" \
  "$ARCHIVE"

WORK_DIR="$BUILD_WORK/$STEP"
extract_source "$SRC_CACHE/$ARCHIVE" "$WORK_DIR/src"

pushd "$WORK_DIR/src" >/dev/null
# --with-libatomic-ops=none uses Clang's built-in C11 __atomic_* intrinsics on Android Bionic.
run_autotools_configure \
  --with-pic \
  --enable-threads=posix \
  --enable-large-config \
  --disable-docs \
  --disable-cplusplus \
  --with-libatomic-ops=none

make -j"$NPROC"
make install
popd >/dev/null

clean_libtool_la_files

SMOKE_SRC="$WORK_DIR/bdwgc_smoke.c"
cat > "$SMOKE_SRC" << 'EOF'
#include <gc.h>
#include <stdio.h>
#include <string.h>

int main(void) {
    GC_INIT();
    char *buf = (char *)GC_MALLOC(256);
    if (!buf) return 1;
    strcpy(buf, "bdwgc-bionic-ok");
    GC_gcollect();
    printf("bdwgc=%s heap=%zu\n", buf, (size_t)GC_get_heap_size());
    return (strcmp(buf, "bdwgc-bionic-ok") == 0) ? 0 : 2;
}
EOF

compile_and_verify_c_smoke "$STEP" "$SMOKE_SRC" -lgc
mark_step_done "$STEP"
echo "==> [$STEP] Static libgc.a installed to $SYSROOT/lib/libgc.a"
