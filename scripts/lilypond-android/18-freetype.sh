#!/usr/bin/env bash
# Task 2 (Checkpoint 2B): Cross-compiles static FreeType 2 (libfreetype.a) without HarfBuzz
# to avoid circular bootstrap dependency before 19-harfbuzz.sh runs.
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
# shellcheck source=common.sh
source "$SCRIPT_DIR/common.sh"

setup_ndk_toolchain

STEP="18-freetype"
FT_VER="2.13.3"
ARCHIVE="freetype-${FT_VER}.tar.xz"
WORK_DIR="$BUILD_WORK/$STEP"

if is_step_done "$STEP" && [[ -f "$SYSROOT/lib/libfreetype.a" ]]; then
  echo "==> [$STEP] Already built in $SYSROOT, skipping."
  exit 0
fi

fetch_source "$STEP" \
  "https://download.savannah.gnu.org/releases/freetype/${ARCHIVE}" \
  "$ARCHIVE" \
  "https://downloads.sourceforge.net/project/freetype/freetype2/${FT_VER}/${ARCHIVE}"

extract_source "$SRC_CACHE/$ARCHIVE" "$WORK_DIR/src"

run_meson_setup "$WORK_DIR/build" "$WORK_DIR/src" \
  -Dzlib=enabled \
  -Dpng=enabled \
  -Dharfbuzz=disabled \
  -Dbzip2=disabled \
  -Dbrotli=disabled \
  -Dtests=disabled

ninja -C "$WORK_DIR/build" -j"$NPROC"
ninja -C "$WORK_DIR/build" install
clean_libtool_la_files

SMOKE_SRC="$WORK_DIR/ft_smoke.c"
cat > "$SMOKE_SRC" << 'EOF'
#include <ft2build.h>
#include FT_FREETYPE_H
#include <stdio.h>

int main(void) {
    FT_Library lib;
    if (FT_Init_FreeType(&lib) != 0) return 1;
    FT_Int maj = 0, min = 0, pat = 0;
    FT_Library_Version(lib, &maj, &min, &pat);
    FT_Done_FreeType(lib);
    printf("freetype=%d.%d.%d\n", maj, min, pat);
    return (maj == 2) ? 0 : 2;
}
EOF

FT_FLAGS="$($PKG_CONFIG --cflags --libs freetype2)"
# shellcheck disable=SC2086
compile_and_verify_c_smoke "$STEP" "$SMOKE_SRC" $FT_FLAGS -lm
mark_step_done "$STEP"
echo "==> [$STEP] Static libfreetype.a installed to $SYSROOT/lib/libfreetype.a"
