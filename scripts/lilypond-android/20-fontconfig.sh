#!/usr/bin/env bash
# Task 2 (Checkpoint 2B): Cross-compiles static FontConfig (libfontconfig.a) with Expat and FreeType.
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
# shellcheck source=common.sh
source "$SCRIPT_DIR/common.sh"

setup_ndk_toolchain

STEP="20-fontconfig"
FC_VER="2.15.0"
ARCHIVE="fontconfig-${FC_VER}.tar.xz"
WORK_DIR="$BUILD_WORK/$STEP"

if is_step_done "$STEP" && [[ -f "$SYSROOT/lib/libfontconfig.a" ]]; then
  echo "==> [$STEP] Already built in $SYSROOT, skipping."
  exit 0
fi

fetch_source "$STEP" \
  "https://www.freedesktop.org/software/fontconfig/release/${ARCHIVE}" \
  "$ARCHIVE" \
  "https://gitlab.freedesktop.org/fontconfig/fontconfig/-/archive/${FC_VER}/fontconfig-${FC_VER}.tar.gz"

extract_source "$SRC_CACHE/$ARCHIVE" "$WORK_DIR/src"

run_meson_setup "$WORK_DIR/build" "$WORK_DIR/src" \
  -Ddoc=disabled \
  -Dtests=disabled \
  -Dtools=disabled \
  -Dnls=disabled \
  -Dcache-build=disabled

ninja -C "$WORK_DIR/build" -j"$NPROC"
ninja -C "$WORK_DIR/build" install
clean_libtool_la_files

SMOKE_SRC="$WORK_DIR/fc_smoke.c"
cat > "$SMOKE_SRC" << 'EOF'
#include <fontconfig/fontconfig.h>
#include <stdio.h>

int main(void) {
    int ver = FcGetVersion();
    FcPattern *pat = FcPatternCreate();
    if (!pat) return 1;
    FcPatternAddString(pat, FC_FAMILY, (const FcChar8 *)"Emmentaler-20");
    FcPatternDestroy(pat);
    printf("fontconfig=%d\n", ver);
    return (ver >= 21500) ? 0 : 2;
}
EOF

FC_FLAGS="$($PKG_CONFIG --cflags --libs fontconfig freetype2 expat)"
# shellcheck disable=SC2086
compile_and_verify_c_smoke "$STEP" "$SMOKE_SRC" $FC_FLAGS -liconv -lcharset -lintl -lm
mark_step_done "$STEP"
echo "==> [$STEP] Static libfontconfig.a installed to $SYSROOT/lib/libfontconfig.a"
