#!/usr/bin/env bash
# Task 2 (Checkpoint 2B): Builds static proxy-libintl (libintl.a), PCRE2 (libpcre2-8.a),
# and GLib / GObject / GIO (libglib-2.0.a, libgobject-2.0.a, libgio-2.0.a).
# Built before HarfBuzz and Cairo so cairo-gobject and harfbuzz-gobject build in a single pass.
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
# shellcheck source=common.sh
source "$SCRIPT_DIR/common.sh"

setup_ndk_toolchain

STEP="17-gettext-glib"
PCRE2_VER="10.44"
PCRE2_ARCHIVE="pcre2-${PCRE2_VER}.tar.bz2"
GLIB_MAJOR_MINOR="2.80"
GLIB_VER="2.80.5"
GLIB_ARCHIVE="glib-${GLIB_VER}.tar.xz"
WORK_DIR="$BUILD_WORK/$STEP"
mkdir -p "$WORK_DIR"

if is_step_done "$STEP" && [[ -f "$SYSROOT/lib/libglib-2.0.a" && -f "$SYSROOT/lib/libgobject-2.0.a" ]]; then
  echo "==> [$STEP] Already built in $SYSROOT, skipping."
  exit 0
fi

# 1. Build lightweight static proxy-libintl (libintl.a + libintl.h + intl.pc) and iconv.pc
echo "==> [$STEP] Building static proxy-libintl (libintl.a)..."
INTL_DIR="$WORK_DIR/proxy-libintl"
mkdir -p "$INTL_DIR"

cat > "$SYSROOT/include/libintl.h" << 'EOF'
#ifndef _LIBINTL_H
#define _LIBINTL_H 1

#if defined(__GNUC__) || defined(__clang__)
# define _INTL_FORMAT_ARG(n) __attribute__((__format_arg__(n)))
#else
# define _INTL_FORMAT_ARG(n)
#endif

#ifdef __cplusplus
extern "C" {
#endif

char *gettext(const char *msgid) _INTL_FORMAT_ARG(1);
char *dgettext(const char *domainname, const char *msgid) _INTL_FORMAT_ARG(2);
char *dcgettext(const char *domainname, const char *msgid, int category) _INTL_FORMAT_ARG(2);
char *ngettext(const char *msgid1, const char *msgid2, unsigned long int n) _INTL_FORMAT_ARG(1) _INTL_FORMAT_ARG(2);
char *dngettext(const char *domainname, const char *msgid1, const char *msgid2, unsigned long int n) _INTL_FORMAT_ARG(2) _INTL_FORMAT_ARG(3);
char *dcngettext(const char *domainname, const char *msgid1, const char *msgid2, unsigned long int n, int category) _INTL_FORMAT_ARG(2) _INTL_FORMAT_ARG(3);
char *textdomain(const char *domainname);
char *bindtextdomain(const char *domainname, const char *dirname);
char *bind_textdomain_codeset(const char *domainname, const char *codeset);

char *libintl_gettext(const char *msgid) _INTL_FORMAT_ARG(1);
char *libintl_dgettext(const char *domainname, const char *msgid) _INTL_FORMAT_ARG(2);
char *libintl_dcgettext(const char *domainname, const char *msgid, int category) _INTL_FORMAT_ARG(2);
char *libintl_ngettext(const char *msgid1, const char *msgid2, unsigned long int n) _INTL_FORMAT_ARG(1) _INTL_FORMAT_ARG(2);
char *libintl_dngettext(const char *domainname, const char *msgid1, const char *msgid2, unsigned long int n) _INTL_FORMAT_ARG(2) _INTL_FORMAT_ARG(3);
char *libintl_dcngettext(const char *domainname, const char *msgid1, const char *msgid2, unsigned long int n, int category) _INTL_FORMAT_ARG(2) _INTL_FORMAT_ARG(3);
char *libintl_textdomain(const char *domainname);
char *libintl_bindtextdomain(const char *domainname, const char *dirname);
char *libintl_bind_textdomain_codeset(const char *domainname, const char *codeset);

#ifdef __cplusplus
}
#endif

#endif /* _LIBINTL_H */
EOF

cat > "$INTL_DIR/libintl.c" << 'EOF'
#include "libintl.h"

char *gettext(const char *msgid) { return (char *)msgid; }
char *dgettext(const char *domainname, const char *msgid) { (void)domainname; return (char *)msgid; }
char *dcgettext(const char *domainname, const char *msgid, int category) { (void)domainname; (void)category; return (char *)msgid; }
char *ngettext(const char *msgid1, const char *msgid2, unsigned long int n) { return (char *)((n == 1UL) ? msgid1 : msgid2); }
char *dngettext(const char *domainname, const char *msgid1, const char *msgid2, unsigned long int n) { (void)domainname; return ngettext(msgid1, msgid2, n); }
char *dcngettext(const char *domainname, const char *msgid1, const char *msgid2, unsigned long int n, int category) { (void)domainname; (void)category; return ngettext(msgid1, msgid2, n); }
char *textdomain(const char *domainname) { return (char *)(domainname ? domainname : "messages"); }
char *bindtextdomain(const char *domainname, const char *dirname) { (void)domainname; return (char *)(dirname ? dirname : "/"); }
char *bind_textdomain_codeset(const char *domainname, const char *codeset) { (void)domainname; return (char *)codeset; }

char *libintl_gettext(const char *msgid) { return gettext(msgid); }
char *libintl_dgettext(const char *domainname, const char *msgid) { return dgettext(domainname, msgid); }
char *libintl_dcgettext(const char *domainname, const char *msgid, int category) { return dcgettext(domainname, msgid, category); }
char *libintl_ngettext(const char *msgid1, const char *msgid2, unsigned long int n) { return ngettext(msgid1, msgid2, n); }
char *libintl_dngettext(const char *domainname, const char *msgid1, const char *msgid2, unsigned long int n) { return dngettext(domainname, msgid1, msgid2, n); }
char *libintl_dcngettext(const char *domainname, const char *msgid1, const char *msgid2, unsigned long int n, int category) { return dcngettext(domainname, msgid1, msgid2, n, category); }
char *libintl_textdomain(const char *domainname) { return textdomain(domainname); }
char *libintl_bindtextdomain(const char *domainname, const char *dirname) { return bindtextdomain(domainname, dirname); }
char *libintl_bind_textdomain_codeset(const char *domainname, const char *codeset) { return bind_textdomain_codeset(domainname, codeset); }
EOF

"$CC" $CFLAGS -c "$INTL_DIR/libintl.c" -o "$INTL_DIR/libintl.o"
rm -f "$SYSROOT/lib/libintl.a"
"$AR" rcs "$SYSROOT/lib/libintl.a" "$INTL_DIR/libintl.o"
"$RANLIB" "$SYSROOT/lib/libintl.a"

cat > "$SYSROOT/lib/pkgconfig/intl.pc" <<EOF
prefix=$SYSROOT
exec_prefix=\${prefix}
libdir=\${exec_prefix}/lib
includedir=\${prefix}/include

Name: intl
Description: proxy-libintl static stub for Android Bionic
Version: 0.4
Libs: -L\${libdir} -lintl
Cflags: -I\${includedir}
EOF

cat > "$SYSROOT/lib/pkgconfig/iconv.pc" <<EOF
prefix=$SYSROOT
exec_prefix=\${prefix}
libdir=\${exec_prefix}/lib
includedir=\${prefix}/include

Name: iconv
Description: GNU libiconv static archive for Android Bionic
Version: 1.17
Libs: -L\${libdir} -liconv -lcharset
Cflags: -I\${includedir}
EOF

# 2. Build static PCRE2 (libpcre2-8.a) with JIT disabled for Android W^X compliance
if [[ ! -f "$SYSROOT/lib/libpcre2-8.a" ]]; then
  fetch_source "17-pcre2" \
    "https://github.com/PCRE2Project/pcre2/releases/download/pcre2-${PCRE2_VER}/${PCRE2_ARCHIVE}" \
    "$PCRE2_ARCHIVE"

  extract_source "$SRC_CACHE/$PCRE2_ARCHIVE" "$WORK_DIR/pcre2-src"
  pushd "$WORK_DIR/pcre2-src" >/dev/null
  run_autotools_configure \
    --with-pic \
    --enable-pcre2-8 \
    --disable-pcre2-16 \
    --disable-pcre2-32 \
    --disable-jit \
    --disable-docs
  make -j"$NPROC"
  make install
  popd >/dev/null
  clean_libtool_la_files
fi

# 3. Build static GLib / GObject / GIO via Meson
fetch_source "17-glib" \
  "https://download.gnome.org/sources/glib/${GLIB_MAJOR_MINOR}/${GLIB_ARCHIVE}" \
  "$GLIB_ARCHIVE"

extract_source "$SRC_CACHE/$GLIB_ARCHIVE" "$WORK_DIR/glib-src"
run_meson_setup "$WORK_DIR/glib-build" "$WORK_DIR/glib-src" \
  -Dtests=false \
  -Dglib_debug=disabled \
  -Dglib_assert=false \
  -Dglib_checks=false \
  -Dlibmount=disabled \
  -Dselinux=disabled \
  -Dxattr=false \
  -Dnls=disabled \
  -Dman-pages=disabled \
  -Ddtrace=false \
  -Dsystemtap=false \
  -Dsysprof=disabled \
  -Dintrospection=disabled \
  -Dlibelf=disabled

ninja -C "$WORK_DIR/glib-build" -j"$NPROC"
ninja -C "$WORK_DIR/glib-build" install
clean_libtool_la_files

SMOKE_SRC="$WORK_DIR/glib_smoke.c"
cat > "$SMOKE_SRC" << 'EOF'
#include <glib.h>
#include <glib-object.h>
#include <stdio.h>
#include <string.h>

int main(void) {
    GString *str = g_string_new("frogpond");
    g_string_ascii_up(str);
    GObject *obj = g_object_new(G_TYPE_OBJECT, NULL);
    int ok = (str != NULL && strcmp(str->str, "FROGPOND") == 0 && G_IS_OBJECT(obj));
    printf("glib=%u.%u.%u str=%s\n", glib_major_version, glib_minor_version, glib_micro_version, str->str);
    g_object_unref(obj);
    g_string_free(str, TRUE);
    return ok ? 0 : 1;
}
EOF

GLIB_FLAGS="$($PKG_CONFIG --cflags --libs gobject-2.0 glib-2.0)"
# shellcheck disable=SC2086
compile_and_verify_c_smoke "$STEP" "$SMOKE_SRC" $GLIB_FLAGS -liconv -lcharset -lintl -lm
mark_step_done "$STEP"
echo "==> [$STEP] Static libglib-2.0.a + libgobject-2.0.a + libgio-2.0.a installed to $SYSROOT/lib"
