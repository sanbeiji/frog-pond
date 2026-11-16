#!/usr/bin/env bash
# Task 2 (Checkpoint 2B): Cross-compiles static HarfBuzz (libharfbuzz.a + libharfbuzz-gobject.a)
# with FreeType and GLib/GObject enabled for Pango and LilyPond music font shaping.
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
# shellcheck source=common.sh
source "$SCRIPT_DIR/common.sh"

setup_ndk_toolchain

STEP="19-harfbuzz"
HB_VER="10.1.0"
ARCHIVE="harfbuzz-${HB_VER}.tar.xz"
WORK_DIR="$BUILD_WORK/$STEP"

if is_step_done "$STEP" && [[ -f "$SYSROOT/lib/libharfbuzz.a" ]]; then
  echo "==> [$STEP] Already built in $SYSROOT, skipping."
  exit 0
fi

fetch_source "$STEP" \
  "https://github.com/harfbuzz/harfbuzz/releases/download/${HB_VER}/${ARCHIVE}" \
  "$ARCHIVE"

extract_source "$SRC_CACHE/$ARCHIVE" "$WORK_DIR/src"

run_meson_setup "$WORK_DIR/build" "$WORK_DIR/src" \
  -Dfreetype=enabled \
  -Dglib=enabled \
  -Dgobject=enabled \
  -Dcairo=disabled \
  -Dicu=disabled \
  -Dtests=disabled \
  -Dintrospection=disabled \
  -Ddocs=disabled \
  -Dbenchmark=disabled \
  -Dutilities=disabled

ninja -C "$WORK_DIR/build" -j"$NPROC"
ninja -C "$WORK_DIR/build" install
clean_libtool_la_files

SMOKE_SRC="$WORK_DIR/hb_smoke.c"
cat > "$SMOKE_SRC" << 'EOF'
#include <hb.h>
#include <stdio.h>

int main(void) {
    hb_buffer_t *buf = hb_buffer_create();
    hb_buffer_add_utf8(buf, "FrogPond", -1, 0, -1);
    hb_buffer_guess_segment_properties(buf);
    unsigned int len = hb_buffer_get_length(buf);
    hb_buffer_destroy(buf);
    printf("harfbuzz=%s len=%u\n", hb_version_string(), len);
    return (len == 8) ? 0 : 1;
}
EOF

HB_FLAGS="$($PKG_CONFIG --cflags --libs harfbuzz-gobject harfbuzz freetype2 gobject-2.0 glib-2.0)"
# shellcheck disable=SC2086
compile_and_verify_c_smoke "$STEP" "$SMOKE_SRC" $HB_FLAGS -liconv -lcharset -lintl -lm
mark_step_done "$STEP"
echo "==> [$STEP] Static libharfbuzz.a + libharfbuzz-gobject.a installed to $SYSROOT/lib"
