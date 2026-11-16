#!/usr/bin/env bash
# Task 2 (Checkpoint 2B): Cross-compiles static Pixman (libpixman-1.a) for Cairo.
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
# shellcheck source=common.sh
source "$SCRIPT_DIR/common.sh"

setup_ndk_toolchain

STEP="21-pixman"
PIXMAN_VER="0.44.2"
ARCHIVE="pixman-${PIXMAN_VER}.tar.gz"
WORK_DIR="$BUILD_WORK/$STEP"

if is_step_done "$STEP" && [[ -f "$SYSROOT/lib/libpixman-1.a" ]]; then
  echo "==> [$STEP] Already built in $SYSROOT, skipping."
  exit 0
fi

fetch_source "$STEP" \
  "https://www.cairographics.org/releases/${ARCHIVE}" \
  "$ARCHIVE" \
  "https://gitlab.freedesktop.org/pixman/pixman/-/archive/pixman-${PIXMAN_VER}/pixman-pixman-${PIXMAN_VER}.tar.gz"

extract_source "$SRC_CACHE/$ARCHIVE" "$WORK_DIR/src"

run_meson_setup "$WORK_DIR/build" "$WORK_DIR/src" \
  -Dtests=disabled \
  -Ddemos=disabled \
  -Dgtk=disabled \
  -Dlibpng=enabled \
  -Dopenmp=disabled

ninja -C "$WORK_DIR/build" -j"$NPROC"
ninja -C "$WORK_DIR/build" install
clean_libtool_la_files

SMOKE_SRC="$WORK_DIR/pixman_smoke.c"
cat > "$SMOKE_SRC" << 'EOF'
#include <pixman.h>
#include <stdio.h>

int main(void) {
    pixman_image_t *img = pixman_image_create_bits(PIXMAN_a8r8g8b8, 16, 16, NULL, 64);
    if (!img) return 1;
    int w = pixman_image_get_width(img);
    pixman_image_unref(img);
    printf("pixman=%s width=%d\n", pixman_version_string(), w);
    return (w == 16) ? 0 : 2;
}
EOF

PIXMAN_FLAGS="$($PKG_CONFIG --cflags --libs pixman-1)"
# shellcheck disable=SC2086
compile_and_verify_c_smoke "$STEP" "$SMOKE_SRC" $PIXMAN_FLAGS -lm
mark_step_done "$STEP"
echo "==> [$STEP] Static libpixman-1.a installed to $SYSROOT/lib/libpixman-1.a"
