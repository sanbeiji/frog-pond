#!/usr/bin/env bash
# Task 2 (Checkpoint 2A): Cross-compiles static zlib (libz.a) + libpng (libpng16.a)
# and builds the combined Checkpoint 2A device smoke test binary ($DIST_DIR/checkpoint-2a-smoke-test).
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
# shellcheck source=common.sh
source "$SCRIPT_DIR/common.sh"

setup_ndk_toolchain

STEP="16-zlib-libpng"
ZLIB_VER="1.3.1"
ZLIB_ARCHIVE="zlib-${ZLIB_VER}.tar.xz"
PNG_VER="1.6.44"
PNG_ARCHIVE="libpng-${PNG_VER}.tar.gz"
WORK_DIR="$BUILD_WORK/$STEP"
mkdir -p "$WORK_DIR"

if ! is_step_done "$STEP" || [[ ! -f "$SYSROOT/lib/libpng16.a" || ! -f "$SYSROOT/lib/libz.a" ]]; then
  fetch_source "16-zlib" \
    "https://github.com/madler/zlib/releases/download/v${ZLIB_VER}/${ZLIB_ARCHIVE}" \
    "$ZLIB_ARCHIVE" \
    "https://zlib.net/fossils/zlib-${ZLIB_VER}.tar.gz"

  extract_source "$SRC_CACHE/$ZLIB_ARCHIVE" "$WORK_DIR/zlib-src"
  pushd "$WORK_DIR/zlib-src" >/dev/null
  # zlib uses a custom configure script (not GNU Autoconf) driven by CHOST + --static.
  CHOST="$TARGET_TRIPLE" \
  CC="$CC" \
  AR="$AR" \
  RANLIB="$RANLIB" \
  CFLAGS="$COMMON_CFLAGS" \
    env -u ABI ./configure --prefix="$SYSROOT" --static
  make -j"$NPROC"
  make install
  popd >/dev/null

  fetch_source "16-libpng" \
    "https://github.com/pnggroup/libpng/archive/refs/tags/v${PNG_VER}.tar.gz" \
    "$PNG_ARCHIVE" \
    "https://download.sourceforge.net/libpng/libpng-${PNG_VER}.tar.xz"

  extract_source "$SRC_CACHE/$PNG_ARCHIVE" "$WORK_DIR/libpng-src"
  pushd "$WORK_DIR/libpng-src" >/dev/null
  if [[ ! -x ./configure ]]; then
    autoreconf -fi
  fi
  LIBS="-lz -lm" run_autotools_configure \
    --with-pic \
    --with-zlib-prefix="$SYSROOT"
  make -j"$NPROC"
  make install
  popd >/dev/null

  clean_libtool_la_files
  mark_step_done "$STEP"
else
  echo "==> [$STEP] Already built in $SYSROOT, reusing cached static archives."
fi

# Always emit the combined Checkpoint 2A smoke binary into $DIST_DIR (which is uncached across CI runs).
COMBO_SRC="$WORK_DIR/checkpoint_2a_smoke.c"
cat > "$COMBO_SRC" << 'EOF'
#include <expat.h>
#include <ffi.h>
#include <gc.h>
#include <gmp.h>
#include <iconv.h>
#include <png.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <unicase.h>
#include <zlib.h>

static int mul_pair(int x, int y) { return x * y; }

static int xml_hits = 0;
static void XMLCALL on_start(void *ud, const XML_Char *name, const XML_Char **atts) {
    (void)ud;
    (void)atts;
    if (strcmp(name, "score") == 0) xml_hits++;
}

int main(void) {
    /* 1. Boehm GC */
    GC_INIT();
    char *gc_buf = (char *)GC_MALLOC(128);
    if (!gc_buf) return 10;
    strcpy(gc_buf, "gc-ok");

    /* 2. GMP */
    mpz_t pow2;
    mpz_init(pow2);
    mpz_ui_pow_ui(pow2, 2UL, 64UL);
    char *gmp_str = mpz_get_str(NULL, 10, pow2);
    int gmp_ok = (gmp_str && strcmp(gmp_str, "18446744073709551616") == 0);
    mpz_clear(pow2);
    if (!gmp_ok) return 11;

    /* 3. GNU libiconv (LATIN1 -> UTF-8 required by Guile 3.0) */
    iconv_t cd = iconv_open("UTF-8", "LATIN1");
    if (cd == (iconv_t)-1) return 12;
    char latin1[] = { 'C', 'a', 'f', (char)0xe9, 0 };
    char utf8[16] = {0};
    char *pin = latin1;
    char *pout = utf8;
    size_t inleft = 4, outleft = sizeof(utf8) - 1;
    if (iconv(cd, &pin, &inleft, &pout, &outleft) == (size_t)-1) return 13;
    iconv_close(cd);
    if (strcmp(utf8, "Caf\xc3\xa9") != 0) return 14;

    /* 4. GNU libunistring */
    const uint8_t uni_in[] = "frogpond";
    size_t uni_len = 0;
    uint8_t *uni_out = u8_toupper(uni_in, 8, NULL, NULL, NULL, &uni_len);
    if (!uni_out || uni_len != 8 || memcmp(uni_out, "FROGPOND", 8) != 0) return 15;
    free(uni_out);

    /* 5. libffi */
    ffi_cif cif;
    ffi_type *fargs[2] = { &ffi_type_sint, &ffi_type_sint };
    if (ffi_prep_cif(&cif, FFI_DEFAULT_ABI, 2, &ffi_type_sint, fargs) != FFI_OK) return 16;
    int a = 6, b = 7;
    ffi_arg frc = 0;
    void *fvals[2] = { &a, &b };
    ffi_call(&cif, FFI_FN(mul_pair), &frc, fvals);
    if ((int)frc != 42) return 17;

    /* 6. Expat */
    XML_Parser xp = XML_ParserCreate("UTF-8");
    if (!xp) return 18;
    XML_SetElementHandler(xp, on_start, NULL);
    const char *doc = "<score part='violin'/>";
    if (XML_Parse(xp, doc, (int)strlen(doc), XML_TRUE) != XML_STATUS_OK || xml_hits != 1) return 19;
    XML_ParserFree(xp);

    /* 7. zlib + libpng */
    png_uint_32 png_ver = png_access_version_number();
    const char *z_ver = zlibVersion();
    if (png_ver < 10600 || !z_ver) return 20;

    printf("Checkpoint 2A Smoke OK | gmp=%s | iconv=%s | ffi=%d | gc=%s | expat=%s | png=%lu | zlib=%s\n",
           gmp_version, utf8, (int)frc, gc_buf, XML_ExpatVersion(), (unsigned long)png_ver, z_ver);
    return 0;
}
EOF

OUT_SMOKE="$DIST_DIR/checkpoint-2a-smoke-test"
echo "==> [$STEP] Linking combined Checkpoint 2A Bionic smoke binary..."
"$CC" $CFLAGS -fPIE -pie "$COMBO_SRC" $LDFLAGS \
  -lunistring -liconv -lcharset -lgmp -lffi -lgc -lexpat -lpng16 -lz -lm \
  -o "$OUT_SMOKE"
"$STRIP" --strip-unneeded "$OUT_SMOKE"
chmod 0755 "$OUT_SMOKE"
verify_elf_bionic_and_16k "$OUT_SMOKE"

ls -lh "$OUT_SMOKE"
echo "==> [$STEP] Checkpoint 2A sysroot & combined smoke binary complete: $OUT_SMOKE"
