#!/usr/bin/env bash
# Task 2 (Checkpoint 2B): Cross-compiles static Cairo 1.18 (libcairo.a + libcairo-gobject.a)
# with PDF, PS, SVG, PNG, FreeType, FontConfig, and GLib/GObject enabled.
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
# shellcheck source=common.sh
source "$SCRIPT_DIR/common.sh"

setup_ndk_toolchain

STEP="22-cairo"
# Cairo 1.18.4 includes MR !595 ("cff: Don't fail if no local subs", Cairo #870), fixing
# CAIRO_STATUS_NO_MEMORY when subsetting CFF OpenType fonts without LocalSubrs such as
# LilyPond's `emmentaler-brace.otf` (used by PianoStaff curly braces).
CAIRO_VER="1.18.4"
ARCHIVE="cairo-${CAIRO_VER}.tar.xz"
WORK_DIR="$BUILD_WORK/$STEP"

if is_step_done "$STEP" \
  && [[ "$(cat "$STAMP_DIR/${STEP}.version" 2>/dev/null || true)" == "$CAIRO_VER" ]] \
  && [[ -f "$SYSROOT/lib/libcairo.a" && -f "$SYSROOT/lib/libcairo-gobject.a" ]]; then
  echo "==> [$STEP] Cairo ${CAIRO_VER} already built in $SYSROOT, skipping."
  exit 0
fi

# Invalidate downstream static-link consumers so Pango and LilyPond relink against the updated libcairo.a.
rm -f "$STAMP_DIR/23-pango.done" "$STAMP_DIR/40-lilypond.done"

fetch_source "$STEP" \
  "https://www.cairographics.org/releases/${ARCHIVE}" \
  "$ARCHIVE" \
  "https://gitlab.freedesktop.org/cairo/cairo/-/archive/${CAIRO_VER}/cairo-${CAIRO_VER}.tar.gz"

rm -rf "$WORK_DIR/src" "$WORK_DIR/build"
extract_source "$SRC_CACHE/$ARCHIVE" "$WORK_DIR/src"

# In Cairo 1.18+, PDF/PS/SVG surfaces are automatically built whenever zlib + freetype are enabled.
run_meson_setup "$WORK_DIR/build" "$WORK_DIR/src" \
  -Dzlib=enabled \
  -Dpng=enabled \
  -Dfreetype=enabled \
  -Dfontconfig=enabled \
  -Dglib=enabled \
  -Dlzo=disabled \
  -Ddwrite=disabled \
  -Dtee=disabled \
  -Dxlib=disabled \
  -Dxlib-xcb=disabled \
  -Dxcb=disabled \
  -Dquartz=disabled \
  -Dgtk_doc=false \
  -Dtests=disabled \
  -Dspectre=disabled \
  -Dsymbol-lookup=disabled

ninja -C "$WORK_DIR/build" -j"$NPROC"
ninja -C "$WORK_DIR/build" install
clean_libtool_la_files

for header in cairo.h cairo-pdf.h cairo-ps.h cairo-svg.h cairo-ft.h cairo-gobject.h; do
  if [[ ! -f "$SYSROOT/include/cairo/$header" ]]; then
    echo "Error: Expected Cairo header $SYSROOT/include/cairo/$header missing!" >&2
    exit 1
  fi
done

SMOKE_SRC="$WORK_DIR/cairo_smoke.c"
cat > "$SMOKE_SRC" << 'EOF'
#include <cairo.h>
#include <cairo-pdf.h>
#include <stdio.h>
#include <string.h>

struct PdfBuf {
    char data[16384];
    size_t len;
};

static cairo_status_t write_cb(void *closure, const unsigned char *data, unsigned int length) {
    struct PdfBuf *b = (struct PdfBuf *)closure;
    if (b->len + length < sizeof(b->data)) {
        memcpy(b->data + b->len, data, length);
        b->len += length;
    }
    return CAIRO_STATUS_SUCCESS;
}

int main(void) {
    struct PdfBuf buf;
    memset(&buf, 0, sizeof(buf));
    cairo_surface_t *surf = cairo_pdf_surface_create_for_stream(write_cb, &buf, 595.0, 842.0);
    cairo_t *cr = cairo_create(surf);
    cairo_tag_begin(cr, CAIRO_TAG_LINK, "uri='textedit://score.ly:10:2:2'");
    cairo_rectangle(cr, 72.0, 72.0, 24.0, 12.0);
    cairo_fill(cr);
    cairo_tag_end(cr, CAIRO_TAG_LINK);
    cairo_show_page(cr);
    cairo_destroy(cr);
    cairo_surface_finish(surf);
    cairo_surface_destroy(surf);
    int has_header = (buf.len > 64 && strncmp(buf.data, "%PDF-1.", 7) == 0);
    printf("cairo=%s pdf_bytes=%zu\n", cairo_version_string(), buf.len);
    return has_header ? 0 : 1;
}
EOF

CAIRO_FLAGS="$($PKG_CONFIG --cflags --libs cairo-gobject cairo-pdf cairo fontconfig freetype2 pixman-1 libpng16 zlib expat gobject-2.0 glib-2.0)"
# shellcheck disable=SC2086
compile_and_verify_c_smoke "$STEP" "$SMOKE_SRC" $CAIRO_FLAGS -liconv -lcharset -lintl -lm
echo "$CAIRO_VER" > "$STAMP_DIR/${STEP}.version"
mark_step_done "$STEP"
echo "==> [$STEP] Static libcairo.a + libcairo-gobject.a (${CAIRO_VER}) installed to $SYSROOT/lib"
