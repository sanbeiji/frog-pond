#!/usr/bin/env bash
# Task 2 (Checkpoint 2B): Cross-compiles static FriBidi (libfribidi.a) and Pango
# (libpango-1.0.a, libpangoft2-1.0.a, libpangocairo-1.0.a), emits the Task 2 deliverable
# one-page PDF smoke test ($DIST_DIR/cairo-pango-smoke-test), and packages $DIST_DIR/sysroot-<abi>.tar.zst.
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
# shellcheck source=common.sh
source "$SCRIPT_DIR/common.sh"

setup_ndk_toolchain

STEP="23-pango"
FRIBIDI_VER="1.0.16"
FRIBIDI_ARCHIVE="fribidi-${FRIBIDI_VER}.tar.xz"
PANGO_MAJOR_MINOR="1.54"
PANGO_VER="1.54.0"
PANGO_ARCHIVE="pango-${PANGO_VER}.tar.xz"
WORK_DIR="$BUILD_WORK/$STEP"
mkdir -p "$WORK_DIR"

if ! is_step_done "$STEP" || [[ ! -f "$SYSROOT/lib/libpangocairo-1.0.a" || ! -f "$SYSROOT/lib/libpangoft2-1.0.a" ]]; then
  # 1. Build static FriBidi
  fetch_source "23-fribidi" \
    "https://github.com/fribidi/fribidi/releases/download/v${FRIBIDI_VER}/${FRIBIDI_ARCHIVE}" \
    "$FRIBIDI_ARCHIVE"

  extract_source "$SRC_CACHE/$FRIBIDI_ARCHIVE" "$WORK_DIR/fribidi-src"
  run_meson_setup "$WORK_DIR/fribidi-build" "$WORK_DIR/fribidi-src" \
    -Ddocs=false \
    -Dbin=false \
    -Dtests=false
  ninja -C "$WORK_DIR/fribidi-build" -j"$NPROC"
  ninja -C "$WORK_DIR/fribidi-build" install

  # 2. Build static Pango (pango, pangoft2, pangocairo)
  fetch_source "23-pango" \
    "https://download.gnome.org/sources/pango/${PANGO_MAJOR_MINOR}/${PANGO_ARCHIVE}" \
    "$PANGO_ARCHIVE"

  extract_source "$SRC_CACHE/$PANGO_ARCHIVE" "$WORK_DIR/pango-src"
  run_meson_setup "$WORK_DIR/pango-build" "$WORK_DIR/pango-src" \
    -Dintrospection=disabled \
    -Ddocumentation=false \
    -Dbuild-testsuite=false \
    -Dbuild-examples=false \
    -Dfontconfig=enabled \
    -Dfreetype=enabled \
    -Dcairo=enabled \
    -Dxft=disabled \
    -Dlibthai=disabled
  ninja -C "$WORK_DIR/pango-build" -j"$NPROC"
  ninja -C "$WORK_DIR/pango-build" install

  clean_libtool_la_files
  mark_step_done "$STEP"
else
  echo "==> [$STEP] Already built in $SYSROOT, reusing cached static archives."
fi

# 3. Always emit the combined Task 2 Cairo + Pango + FontConfig one-page PDF smoke test into $DIST_DIR
SMOKE_SRC="$WORK_DIR/cairo_pango_pdf_smoke.c"
cat > "$SMOKE_SRC" << 'EOF'
#include <cairo.h>
#include <cairo-pdf.h>
#include <fontconfig/fontconfig.h>
#include <hb.h>
#include <pango/pangocairo.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/stat.h>

int main(int argc, char **argv) {
    const char *out_pdf = "/data/local/tmp/frogpond-task2-smoke.pdf";
    for (int i = 1; i < argc; ++i) {
        if (argv[i][0] == '/' && strstr(argv[i], ".pdf") != NULL) {
            out_pdf = argv[i];
        }
    }

    /* Set up a self-contained writable FontConfig config + cache in /data/local/tmp */
    const char *fc_dir = "/data/local/tmp/frogpond-fc-smoke";
    const char *fc_cache = "/data/local/tmp/frogpond-fc-smoke/cache";
    const char *fc_conf = "/data/local/tmp/frogpond-fc-smoke/fonts.conf";
    mkdir(fc_dir, 0755);
    mkdir(fc_cache, 0755);

    FILE *cf = fopen(fc_conf, "wb");
    if (cf) {
        fprintf(cf,
                "<?xml version=\"1.0\"?>\n"
                "<!DOCTYPE fontconfig SYSTEM \"urn:fontconfig:fonts.dtd\">\n"
                "<fontconfig>\n"
                "  <dir>/system/fonts</dir>\n"
                "  <cachedir>%s</cachedir>\n"
                "</fontconfig>\n",
                fc_cache);
        fclose(cf);
        setenv("FONTCONFIG_FILE", fc_conf, 1);
        setenv("XDG_CACHE_HOME", fc_cache, 1);
    }

    if (!FcInit()) {
        fprintf(stderr, "FcInit failed\n");
        return 10;
    }

    cairo_surface_t *surface = cairo_pdf_surface_create(out_pdf, 595.0, 842.0);
    if (cairo_surface_status(surface) != CAIRO_STATUS_SUCCESS) {
        fprintf(stderr, "cairo_pdf_surface_create failed\n");
        return 11;
    }
    /* Restrict smoke PDF to 1.4 so /Annot /Link dictionaries are written uncompressed (no /ObjStm) */
    cairo_pdf_surface_restrict_to_version(surface, CAIRO_PDF_VERSION_1_4);

    cairo_t *cr = cairo_create(surface);

    /* Render title text via PangoCairo + HarfBuzz + FontConfig + FreeType */
    PangoLayout *layout = pango_cairo_create_layout(cr);
    pango_layout_set_text(layout, "FrogPond Task 2 Cairo + Pango PDF Smoke", -1);
    PangoFontDescription *desc = pango_font_description_from_string("Sans Bold 16");
    pango_layout_set_font_description(layout, desc);
    pango_font_description_free(desc);

    cairo_move_to(cr, 72.0, 72.0);
    pango_cairo_show_layout(cr, layout);
    g_object_unref(layout);

    /* Draw a 5-line musical staff */
    cairo_set_line_width(cr, 1.0);
    for (int i = 0; i < 5; ++i) {
        double y = 140.0 + i * 8.0;
        cairo_move_to(cr, 72.0, y);
        cairo_line_to(cr, 523.0, y);
        cairo_stroke(cr);
    }

    /* Draw a notehead wrapped in a LilyPond-style textedit:// Point-and-Click PDF link tag */
    cairo_tag_begin(cr, CAIRO_TAG_LINK, "uri='textedit://task2.ly:12:4:4'");
    cairo_arc(cr, 140.0, 164.0, 5.0, 0.0, 6.2831853);
    cairo_fill(cr);
    cairo_tag_end(cr, CAIRO_TAG_LINK);

    cairo_show_page(cr);
    cairo_destroy(cr);
    cairo_surface_finish(surface);
    if (cairo_surface_status(surface) != CAIRO_STATUS_SUCCESS) {
        fprintf(stderr, "cairo_surface_finish error\n");
        cairo_surface_destroy(surface);
        return 12;
    }
    cairo_surface_destroy(surface);

    /* Verify the written PDF file on disk */
    FILE *pf = fopen(out_pdf, "rb");
    if (!pf) {
        fprintf(stderr, "Failed to open generated PDF at %s\n", out_pdf);
        return 13;
    }
    fseek(pf, 0, SEEK_END);
    long sz = ftell(pf);
    fseek(pf, 0, SEEK_SET);
    if (sz < 500) {
        fclose(pf);
        fprintf(stderr, "Generated PDF too small: %ld bytes\n", sz);
        return 14;
    }
    char *pdf_bytes = (char *)malloc((size_t)sz + 1);
    if (!pdf_bytes) {
        fclose(pf);
        return 15;
    }
    size_t nread = fread(pdf_bytes, 1, (size_t)sz, pf);
    fclose(pf);
    pdf_bytes[nread] = '\0';

    int header_ok = (strncmp(pdf_bytes, "%PDF-1.", 7) == 0);
    int link_ok = 0;
    for (size_t i = 0; i + 22 < nread; ++i) {
        if (memcmp(pdf_bytes + i, "textedit://task2.ly:12:4:4", 26) == 0) {
            link_ok = 1;
            break;
        }
    }
    free(pdf_bytes);

    if (!header_ok || !link_ok) {
        fprintf(stderr, "PDF validation failed: header_ok=%d link_ok=%d\n", header_ok, link_ok);
        return 16;
    }

    printf("Task 2 Cairo+Pango PDF Smoke OK | pdf=%s | bytes=%ld | textedit_link=verified | cairo=%s | pango=%s | fontconfig=%d | harfbuzz=%s\n",
           out_pdf, sz, cairo_version_string(), pango_version_string(), FcGetVersion(), hb_version_string());
    return 0;
}
EOF

OUT_SMOKE="$DIST_DIR/cairo-pango-smoke-test"
PANGO_CAIRO_FLAGS="$($PKG_CONFIG --cflags --libs pangocairo pangoft2 pango cairo-gobject cairo-pdf cairo fontconfig harfbuzz-gobject harfbuzz freetype2 fribidi pixman-1 libpng16 zlib expat gio-2.0 gobject-2.0 gmodule-2.0 glib-2.0 libpcre2-8)"

echo "==> [$STEP] Linking Task 2 deliverable Cairo + Pango PDF smoke binary..."
# shellcheck disable=SC2086
"$CC" $CFLAGS -fPIE -pie "$SMOKE_SRC" $LDFLAGS \
  $PANGO_CAIRO_FLAGS -liconv -lcharset -lintl -lm \
  -o "$OUT_SMOKE"
"$STRIP" --strip-unneeded "$OUT_SMOKE"
chmod 0755 "$OUT_SMOKE"
verify_elf_bionic_and_16k "$OUT_SMOKE"

# 4. Package sysroot/<abi>/{include,lib,share} into $DIST_DIR/sysroot-<abi>.tar.zst
SYSROOT_TAR="$DIST_DIR/sysroot-${ABI}.tar.zst"
echo "==> [$STEP] Packaging Task 2 static sysroot archive: $SYSROOT_TAR..."
tar --zstd -cf "$SYSROOT_TAR" -C "$SYSROOT" include lib share

ls -lh "$OUT_SMOKE" "$SYSROOT_TAR"
echo "==> [$STEP] Task 2 complete: $OUT_SMOKE and $SYSROOT_TAR"
