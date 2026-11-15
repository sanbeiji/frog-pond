#!/usr/bin/env bash
# Task 2 (Checkpoint 2A): Cross-compiles static GNU libiconv (libiconv.a + libcharset.a).
# Required so Guile 3.0 and libunistring support LATIN1 / ISO-8859-1 encodings missing from Bionic.
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
# shellcheck source=common.sh
source "$SCRIPT_DIR/common.sh"

setup_ndk_toolchain

STEP="11-libiconv"
ICONV_VER="1.17"
ARCHIVE="libiconv-${ICONV_VER}.tar.gz"

if is_step_done "$STEP" && [[ -f "$SYSROOT/lib/libiconv.a" ]]; then
  echo "==> [$STEP] Already built in $SYSROOT, skipping."
  exit 0
fi

fetch_source "$STEP" \
  "https://ftpmirror.gnu.org/gnu/libiconv/${ARCHIVE}" \
  "$ARCHIVE" \
  "https://ftp.gnu.org/gnu/libiconv/${ARCHIVE}"

WORK_DIR="$BUILD_WORK/$STEP"
extract_source "$SRC_CACHE/$ARCHIVE" "$WORK_DIR/src"

pushd "$WORK_DIR/src" >/dev/null
run_autotools_configure \
  --with-pic \
  --enable-extra-encodings \
  --disable-nls

make -j"$NPROC"
make install
popd >/dev/null

clean_libtool_la_files

SMOKE_SRC="$WORK_DIR/iconv_smoke.c"
cat > "$SMOKE_SRC" << 'EOF'
#include <iconv.h>
#include <stdio.h>
#include <string.h>

int main(void) {
    iconv_t cd = iconv_open("UTF-8", "LATIN1");
    if (cd == (iconv_t)-1) {
        return 1;
    }
    char inbuf[] = { 'C', 'a', 'f', (char)0xe9, 0 };
    char outbuf[16] = {0};
    char *pin = inbuf;
    char *pout = outbuf;
    size_t inbytes = 4;
    size_t outbytes = sizeof(outbuf) - 1;
    size_t res = iconv(cd, &pin, &inbytes, &pout, &outbytes);
    iconv_close(cd);
    if (res == (size_t)-1 || strcmp(outbuf, "Caf\xc3\xa9") != 0) {
        return 2;
    }
    printf("libiconv LATIN1->UTF-8 OK: %s\n", outbuf);
    return 0;
}
EOF

compile_and_verify_c_smoke "$STEP" "$SMOKE_SRC" -liconv -lcharset
mark_step_done "$STEP"
echo "==> [$STEP] Static libiconv.a + libcharset.a installed to $SYSROOT/lib"
