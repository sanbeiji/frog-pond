#!/usr/bin/env bash
# Task 2 (Checkpoint 2A): Cross-compiles static Expat XML parser (libexpat.a) for FontConfig.
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
# shellcheck source=common.sh
source "$SCRIPT_DIR/common.sh"

setup_ndk_toolchain

STEP="15-expat"
EXPAT_VER="2.6.4"
EXPAT_TAG="R_2_6_4"
ARCHIVE="expat-${EXPAT_VER}.tar.xz"

if is_step_done "$STEP" && [[ -f "$SYSROOT/lib/libexpat.a" ]]; then
  echo "==> [$STEP] Already built in $SYSROOT, skipping."
  exit 0
fi

fetch_source "$STEP" \
  "https://github.com/libexpat/libexpat/releases/download/${EXPAT_TAG}/${ARCHIVE}" \
  "$ARCHIVE"

WORK_DIR="$BUILD_WORK/$STEP"
extract_source "$SRC_CACHE/$ARCHIVE" "$WORK_DIR/src"

pushd "$WORK_DIR/src" >/dev/null
run_autotools_configure \
  --with-pic \
  --without-docbook \
  --without-examples \
  --without-tests \
  --without-xmlwf

make -j"$NPROC"
make install
popd >/dev/null

clean_libtool_la_files

SMOKE_SRC="$WORK_DIR/expat_smoke.c"
cat > "$SMOKE_SRC" << 'EOF'
#include <expat.h>
#include <stdio.h>
#include <string.h>

static int tag_count = 0;
static void XMLCALL start_elem(void *userData, const XML_Char *name, const XML_Char **atts) {
    (void)userData;
    (void)atts;
    if (strcmp(name, "dir") == 0) tag_count++;
}

int main(void) {
    const char *xml = "<fontconfig><dir>/fonts/otf</dir></fontconfig>";
    XML_Parser p = XML_ParserCreate("UTF-8");
    if (!p) return 1;
    XML_SetElementHandler(p, start_elem, NULL);
    int ok = (XML_Parse(p, xml, (int)strlen(xml), XML_TRUE) == XML_STATUS_OK && tag_count == 1);
    XML_ParserFree(p);
    printf("expat=%s tags=%d\n", XML_ExpatVersion(), tag_count);
    return ok ? 0 : 2;
}
EOF

compile_and_verify_c_smoke "$STEP" "$SMOKE_SRC" -lexpat
mark_step_done "$STEP"
echo "==> [$STEP] Static libexpat.a installed to $SYSROOT/lib/libexpat.a"
