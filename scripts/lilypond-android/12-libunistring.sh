#!/usr/bin/env bash
# Task 2 (Checkpoint 2A): Cross-compiles static GNU libunistring (libunistring.a) against GNU libiconv.
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
# shellcheck source=common.sh
source "$SCRIPT_DIR/common.sh"

setup_ndk_toolchain

STEP="12-libunistring"
UNISTRING_VER="1.2"
ARCHIVE="libunistring-${UNISTRING_VER}.tar.xz"

if is_step_done "$STEP" && [[ -f "$SYSROOT/lib/libunistring.a" ]]; then
  echo "==> [$STEP] Already built in $SYSROOT, skipping."
  exit 0
fi

fetch_source "$STEP" \
  "https://ftpmirror.gnu.org/gnu/libunistring/${ARCHIVE}" \
  "$ARCHIVE" \
  "https://ftp.gnu.org/gnu/libunistring/${ARCHIVE}"

WORK_DIR="$BUILD_WORK/$STEP"
extract_source "$SRC_CACHE/$ARCHIVE" "$WORK_DIR/src"

pushd "$WORK_DIR/src" >/dev/null
run_autotools_configure \
  --with-pic \
  --with-libiconv-prefix="$SYSROOT" \
  ac_cv_func_malloc_0_nonnull=yes \
  ac_cv_func_realloc_0_nonnull=yes \
  gl_cv_header_working_stdint_h=yes

make -j"$NPROC"
make install
popd >/dev/null

clean_libtool_la_files

SMOKE_SRC="$WORK_DIR/unistring_smoke.c"
cat > "$SMOKE_SRC" << 'EOF'
#include <unicase.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

int main(void) {
    const uint8_t input[] = "lilypond";
    size_t out_len = 0;
    uint8_t *upper = u8_toupper(input, strlen((const char *)input), NULL, NULL, NULL, &out_len);
    if (!upper) return 1;
    int ok = (out_len == 8 && memcmp(upper, "LILYPOND", 8) == 0);
    free(upper);
    return ok ? 0 : 2;
}
EOF

compile_and_verify_c_smoke "$STEP" "$SMOKE_SRC" -lunistring -liconv -lcharset
mark_step_done "$STEP"
echo "==> [$STEP] Static libunistring.a installed to $SYSROOT/lib/libunistring.a"
