#!/usr/bin/env bash
# Task 4: GNU LilyPond 2.24.4 (--enable-cairo-backend, GUILE_FLAVOR=guile-3.0) for Android (API 30+).
#
# Three phases (mirroring upstream release/binaries/lib/lilypond.py + 30-guile.sh):
#   1. Host LilyPond (cached in $HOST_PREFIX/lilypond-<ver>):
#      Builds native x86_64 LilyPond 2.24.4 against our cached host Guile 3.0.11 ($HOST_PREFIX),
#      running `make all`, `make bytecode`, `make install`, and `make install-bytecode`.
#      Why:
#        - `scm/GNUmakefile`'s `bytecode` target executes `$(LILYPOND_BINARY) compile.ly` with
#          `GUILE_AUTO_COMPILE=1` (because LilyPond's Scheme modules expand macros registered by
#          C++ `ly_c_init_guile()`). Because x86_64-linux-gnu and aarch64/x86_64-linux-android are
#          both 64-bit little-endian on exact Guile 3.0.11, the resulting `ccache/lily/*.go` files
#          are architecture-identical for Android.
#        - Also generates all platform-independent Emmentaler OTF music fonts (`mf/*.otf`),
#          `font-encodings.scm`, `ly/`, `scm/`, and `ps/` once across all target ABIs.
#   2. Target Android LilyPond ($SYSROOT/bin/lilypond):
#      Cross-compiles `flower/out/library.a` and `lily/out/lilypond` with Android NDK Clang++
#      (`--enable-cairo-backend`, `GUILE_FLAVOR=guile-3.0`, `-static-libstdc++`, `-fPIE -pie`,
#      16 KB LOAD segment alignment, zero Ghostscript dependency).
#   3. Always ($DIST_DIR):
#      - Strips `$SYSROOT/bin/lilypond` -> `$DIST_DIR/liblilypond.so` (verifying Bionic + >= 16 KB
#        alignment and zero non-system DT_NEEDED libraries; NEVER strips `.go` files).
#      - Packages `$DIST_DIR/lilypond-runtime.tar.gz` (`etc/fonts/fonts.conf`, `etc/relocate/*.reloc`,
#        `share/lilypond/<ver>/{ly,scm,ps,fonts}`, `share/guile/3.0`, `lib/lilypond/<ver>/ccache`,
#        `lib/guile/3.0/ccache`, plus URW Base35 + TeX Gyre OTF text fonts) with `.go` mtimes
#        strictly newer than `.scm` mtimes and `share/` ordered before `lib/` in the tar stream.
#      - Enforces size budgets (< 50 MiB compressed archive, < 120 MiB installed runtime + binary)
#        and writes `$DIST_DIR/lilypond-build-info.txt`.
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
# shellcheck source=common.sh
source "$SCRIPT_DIR/common.sh"

setup_ndk_toolchain

STEP="40-lilypond"
GUILE_EFFECTIVE="${GUILE_VERSION%.*}"
ARCHIVE="lilypond-${LILYPOND_VERSION}.tar.gz"
WORK_DIR="$BUILD_WORK/$STEP"
HOST_STAMP_DIR="$HOST_PREFIX/.stamps"
HOST_LILYPOND_PREFIX="$HOST_PREFIX/lilypond-${LILYPOND_VERSION}"
HOST_LILYPOND_BIN="$HOST_LILYPOND_PREFIX/bin/lilypond"
mkdir -p "$WORK_DIR" "$HOST_STAMP_DIR"

# Prerequisite sanity check: Task 3 must have populated both host Guile and target Guile in $SYSROOT.
if [[ ! -x "$HOST_PREFIX/bin/guile" ]]; then
  echo "Error: host Guile not found at $HOST_PREFIX/bin/guile (run 30-guile.sh first)" >&2
  exit 1
fi
if [[ ! -f "$SYSROOT/lib/libguile-${GUILE_EFFECTIVE}.a" ]]; then
  echo "Error: target libguile-${GUILE_EFFECTIVE}.a not found in $SYSROOT/lib (run 30-guile.sh first)" >&2
  exit 1
fi

# Both GNU libiconv.a / libcharset.a (localcharset.o) and libguile-3.0.a (libgnu_la-localcharset.o)
# define `locale_charset`, while Guile also requires `environ_locale_charset` from its own
# localcharset.o (see upstream release/binaries/lib/dependencies.py). Weaken `locale_charset` in
# libiconv.a and libcharset.a so ld.lld cleanly selects Guile's strong (STB_GLOBAL) `locale_charset`
# regardless of archive order or literal archive paths in `.pc` files, while keeping standalone
# libiconv links working.
weaken_locale_charset_in_archive() {
  local archive="$1"
  [[ -f "$archive" ]] || return 0
  if "$NM" "$archive" 2>/dev/null | grep -q ' T locale_charset$'; then
    local tmpdir
    tmpdir="$(mktemp -d)"
    pushd "$tmpdir" >/dev/null
    "$AR" x "$archive" localcharset.o
    "$OBJCOPY" --weaken-symbol=locale_charset localcharset.o
    "$AR" r "$archive" localcharset.o
    "$RANLIB" "$archive"
    popd >/dev/null
    rm -rf "$tmpdir"
    echo "==> [$STEP] Weakened duplicate symbol locale_charset in $archive"
  fi
}
weaken_locale_charset_in_archive "$SYSROOT/lib/libiconv.a"
weaken_locale_charset_in_archive "$SYSROOT/lib/libcharset.a"
# Ensure libpng.pc symlink exists alongside libpng16.pc for `PKG_CHECK_MODULES(LIBPNG, libpng >= 1.6.0)`.
if [[ ! -e "$SYSROOT/lib/pkgconfig/libpng.pc" && -f "$SYSROOT/lib/pkgconfig/libpng16.pc" ]]; then
  ln -sf libpng16.pc "$SYSROOT/lib/pkgconfig/libpng.pc"
fi

fetch_source "$STEP" \
  "https://lilypond.org/download/sources/v${LILYPOND_VERSION%.*}/${ARCHIVE}" \
  "$ARCHIVE" \
  "https://gitlab.com/lilypond/lilypond/-/releases/v${LILYPOND_VERSION}/downloads/${ARCHIVE}"
ARCHIVE_SHA256="$(sha256sum "$SRC_CACHE/$ARCHIVE" | cut -d' ' -f1)"
echo "==> [$STEP] LilyPond source: $ARCHIVE (sha256 $ARCHIVE_SHA256)"

# ---------------------------------------------------------------------------------------------
# Phase 1: Native host LilyPond (builds Emmentaler OTFs + Guile 3.0.11 `ccache/lily/*.go` once)
# ---------------------------------------------------------------------------------------------
host_lilypond_complete() {
  [[ -f "$HOST_STAMP_DIR/host-lilypond-${LILYPOND_VERSION}.done" ]] \
    && [[ -x "$HOST_LILYPOND_BIN" ]] \
    && [[ -f "$HOST_LILYPOND_PREFIX/share/lilypond/${LILYPOND_VERSION}/fonts/otf/emmentaler-20.otf" ]] \
    && [[ -f "$HOST_LILYPOND_PREFIX/share/lilypond/${LILYPOND_VERSION}/fonts/otf/emmentaler-brace.otf" ]] \
    && [[ -f "$HOST_LILYPOND_PREFIX/lib/lilypond/${LILYPOND_VERSION}/ccache/lily/lily.go" ]]
}

if host_lilypond_complete; then
  echo "==> [$STEP] Reusing cached native host LilyPond ${LILYPOND_VERSION}: $HOST_LILYPOND_BIN"
else
  echo "==> [$STEP] Building native host LilyPond ${LILYPOND_VERSION} (fonts + .go bytecode, cached)..."
  host_start=$SECONDS
  rm -rf "$HOST_LILYPOND_PREFIX" "$HOST_STAMP_DIR"/host-lilypond-*.done

  HOST_SRC="$WORK_DIR/host-src"
  HOST_BUILD="$WORK_DIR/host-build"
  extract_source "$SRC_CACHE/$ARCHIVE" "$HOST_SRC"
  rm -rf "$HOST_BUILD"
  mkdir -p "$HOST_BUILD"

  pushd "$HOST_BUILD" >/dev/null
  # Link against our cached host Guile 3.0.11 ($HOST_PREFIX) with an embedded RPATH so
  # `$(LILYPOND_BINARY) compile.ly` during `make bytecode` finds libguile-3.0.so automatically.
  if ! run_host_env \
      PKG_CONFIG_PATH="$HOST_PREFIX/lib/pkgconfig" \
      LD_LIBRARY_PATH="$HOST_PREFIX/lib" \
      GUILE="$HOST_PREFIX/bin/guile" \
      "$HOST_SRC/configure" \
      --prefix="$HOST_LILYPOND_PREFIX" \
      --disable-documentation \
      --disable-debugging \
      --without-extractpdfmark \
      --enable-cairo-backend \
      GUILE_FLAVOR="guile-${GUILE_EFFECTIVE}" \
      LDFLAGS="-Wl,-rpath,$HOST_PREFIX/lib"; then
    dump_config_log "$HOST_BUILD/config.log"
    exit 1
  fi

  run_make_with_serial_retry "host LilyPond" \
    run_host_env LD_LIBRARY_PATH="$HOST_PREFIX/lib" make all
  # Ensure cached host Guile .go files are strictly newer than .scm files (cache tar restore can reorder
  # share/ after lib/) so GUILE_AUTO_COMPILE=1 compiles ONLY LilyPond's scm/*.scm modules.
  find "$HOST_PREFIX/share/guile" -type f -exec touch -d "@1767225600" {} +
  find "$HOST_PREFIX/lib/guile" -type f -name '*.go' -exec touch -d "@1767225660" {} +
  run_host_env \
    LD_LIBRARY_PATH="$HOST_PREFIX/lib" \
    GUILE_LOAD_PATH="$HOST_PREFIX/share/guile/${GUILE_EFFECTIVE}" \
    GUILE_LOAD_COMPILED_PATH="$HOST_PREFIX/lib/guile/${GUILE_EFFECTIVE}/ccache" \
    make bytecode
  run_host_env LD_LIBRARY_PATH="$HOST_PREFIX/lib" make install install-bytecode
  popd >/dev/null

  HOST_GO_COUNT="$(find "$HOST_LILYPOND_PREFIX/lib/lilypond/${LILYPOND_VERSION}/ccache/lily" -maxdepth 1 -type f -name '*.go' | wc -l | tr -d ' ')"
  if [[ "$HOST_GO_COUNT" -lt 50 ]]; then
    echo "Error: expected >= 50 compiled LilyPond .go files, found $HOST_GO_COUNT" >&2
    exit 1
  fi

  date -u +"%Y-%m-%dT%H:%M:%SZ" > "$HOST_STAMP_DIR/host-lilypond-${LILYPOND_VERSION}.done"
  rm -rf "$HOST_SRC" "$HOST_BUILD"
  echo "==> [$STEP] Host LilyPond ${LILYPOND_VERSION} ready in $(( (SECONDS - host_start) / 60 )) min ($HOST_GO_COUNT .go modules)."
fi

# ---------------------------------------------------------------------------------------------
# Phase 2: Target Android NDK cross-build ($SYSROOT/bin/lilypond)
# ---------------------------------------------------------------------------------------------
CAIRO_INSTALLED_VER="$($PKG_CONFIG --modversion cairo)"
TARGET_LILY_STAMP_KEY="${LILYPOND_VERSION}-cairo-${CAIRO_INSTALLED_VER}"

target_lilypond_complete() {
  is_step_done "$STEP" \
    && [[ "$(cat "$STAMP_DIR/${STEP}.version" 2>/dev/null || true)" == "$TARGET_LILY_STAMP_KEY" ]] \
    && [[ -x "$SYSROOT/bin/lilypond" ]]
}

if target_lilypond_complete; then
  echo "==> [$STEP] Target LilyPond ${LILYPOND_VERSION} already installed in $SYSROOT/bin/lilypond, skipping cross compile."
else
  echo "==> [$STEP] Cross-compiling target LilyPond ${LILYPOND_VERSION} for $ABI ($NDK_TRIPLE, -dbackend=cairo)..."
  target_start=$SECONDS

  TARGET_SRC="$WORK_DIR/target-src"
  TARGET_BUILD="$WORK_DIR/target-build"
  FLEXLEXER_DIR="$WORK_DIR/flexlexer"
  extract_source "$SRC_CACHE/$ARCHIVE" "$TARGET_SRC"
  rm -rf "$TARGET_BUILD" "$FLEXLEXER_DIR"
  mkdir -p "$TARGET_BUILD" "$FLEXLEXER_DIR"

  # Mirror upstream release/binaries/lib/lilypond.py: stage FlexLexer.h alone so target NDK Clang++
  # gets Flex's C++ header without adding host /usr/include to target include paths.
  if [[ ! -f /usr/include/FlexLexer.h ]]; then
    echo "Error: /usr/include/FlexLexer.h missing on build host (install libfl-dev)" >&2
    exit 1
  fi
  cp /usr/include/FlexLexer.h "$FLEXLEXER_DIR/FlexLexer.h"

  pushd "$TARGET_BUILD" >/dev/null
  # Note: Do NOT pass --enable-static-gxx (which looks for GCC's libstdc++.a / -static-libgcc);
  # Android NDK Clang++ links LLVM's libc++_static.a + libc++abi.a cleanly via `-static-libstdc++`.
  TARGET_LILY_CFLAGS="$COMMON_CFLAGS -fPIE"
  TARGET_LILY_CXXFLAGS="$COMMON_CXXFLAGS -fPIE -Wno-conversion -Wno-sign-conversion -Wno-float-conversion -Wno-unknown-warning-option"
  TARGET_LILY_LDFLAGS="$COMMON_LDFLAGS $CXX_STATIC_LIBSTDCPP -pie"
  TARGET_LILY_LIBS="-lintl -liconv -lcharset -lz -lm -ldl"

  if ! env -u ABI "$TARGET_SRC/configure" \
      --host="$TARGET_TRIPLE" \
      --build="$BUILD_TRIPLE" \
      --prefix="$SYSROOT" \
      --disable-documentation \
      --disable-debugging \
      --without-extractpdfmark \
      --enable-cairo-backend \
      --with-flexlexer-dir="$FLEXLEXER_DIR" \
      GUILE_FLAVOR="guile-${GUILE_EFFECTIVE}" \
      CFLAGS="$TARGET_LILY_CFLAGS" \
      CXXFLAGS="$TARGET_LILY_CXXFLAGS" \
      LDFLAGS="$TARGET_LILY_LDFLAGS" \
      LIBS="$TARGET_LILY_LIBS"; then
    dump_config_log "$TARGET_BUILD/config.log"
    exit 1
  fi

  # Build only the C++ static support archive (`flower`) and the `lilypond` executable (`lily`).
  # Platform-independent fonts (`mf`), Scheme files (`scm`), and `.go` bytecode come from Phase 1.
  # Explicitly pass AR, RANLIB, CXXFLAGS, and LDFLAGS so environment exports from common.sh don't override them.
  run_make_with_serial_retry "target flower" \
    make -C flower AR="$AR" RANLIB="$RANLIB" CXXFLAGS="$TARGET_LILY_CXXFLAGS" LDFLAGS="$TARGET_LILY_LDFLAGS"
  run_make_with_serial_retry "target lilypond" \
    make -C lily AR="$AR" RANLIB="$RANLIB" CXXFLAGS="$TARGET_LILY_CXXFLAGS" LDFLAGS="$TARGET_LILY_LDFLAGS" out/lilypond

  install -d "$SYSROOT/bin"
  install -m 0755 "$TARGET_BUILD/lily/out/lilypond" "$SYSROOT/bin/lilypond"
  popd >/dev/null

  rm -rf "$TARGET_SRC" "$TARGET_BUILD"
  echo "$TARGET_LILY_STAMP_KEY" > "$STAMP_DIR/${STEP}.version"
  mark_step_done "$STEP"
  echo "==> [$STEP] Target LilyPond ${LILYPOND_VERSION} cross-compiled in $(( SECONDS - target_start ))s."
fi

# ---------------------------------------------------------------------------------------------
# Phase 3 (always): strip & verify liblilypond.so + package lilypond-runtime.tar.gz + check budgets
# ---------------------------------------------------------------------------------------------
OUT_LIBLILYPOND="$DIST_DIR/liblilypond.so"
"$STRIP" --strip-unneeded -o "$OUT_LIBLILYPOND" "$SYSROOT/bin/lilypond"
chmod 0755 "$OUT_LIBLILYPOND"
verify_elf_bionic_and_16k "$OUT_LIBLILYPOND"

NEEDED_LIBS="$("$READELF" -d "$OUT_LIBLILYPOND" | grep NEEDED || true)"
echo "==> [$STEP] DT_NEEDED for $OUT_LIBLILYPOND:"
echo "$NEEDED_LIBS"
if grep -Eq 'libc\+\+_shared|libstdc\+\+|libguile|libcairo|libpango|libglib|libgobject|libgio|libgc|libgmp|libffi|libunistring|libiconv|libintl|libfreetype|libharfbuzz|libfontconfig|libpixman|libpng|libz|libexpat|libpcre2|libfribidi' <<<"$NEEDED_LIBS"; then
  echo "Error: $OUT_LIBLILYPOND dynamically references a non-system library; all sysroot + C++ runtime libs must be linked statically!" >&2
  exit 1
fi

# Assemble the self-contained runtime archive (`lilypond-runtime.tar.gz`).
RUNTIME_STAGE="$WORK_DIR/runtime-stage"
rm -rf "$RUNTIME_STAGE"
LILY_SHARE_DST="$RUNTIME_STAGE/share/lilypond/${LILYPOND_VERSION}"
LILY_LIB_DST="$RUNTIME_STAGE/lib/lilypond/${LILYPOND_VERSION}"
mkdir -p \
  "$RUNTIME_STAGE/etc/fonts" \
  "$RUNTIME_STAGE/etc/relocate" \
  "$LILY_SHARE_DST/fonts/otf" \
  "$LILY_LIB_DST" \
  "$RUNTIME_STAGE/share/guile" \
  "$RUNTIME_STAGE/lib/guile/${GUILE_EFFECTIVE}"

# 1. LilyPond data (`ly`, `scm`, `ps`, FontConfig rules, and Emmentaler OTF music fonts) + `.go` bytecode.
HOST_LILY_SHARE="$HOST_LILYPOND_PREFIX/share/lilypond/${LILYPOND_VERSION}"
HOST_LILY_LIB="$HOST_LILYPOND_PREFIX/lib/lilypond/${LILYPOND_VERSION}"
for subdir in ly scm ps; do
  cp -R "$HOST_LILY_SHARE/$subdir" "$LILY_SHARE_DST/"
done
cp "$HOST_LILY_SHARE/fonts/00-lilypond-fonts.conf" "$LILY_SHARE_DST/fonts/"
cp "$HOST_LILY_SHARE/fonts/99-lilypond-fonts.conf" "$LILY_SHARE_DST/fonts/"
cp "$HOST_LILY_SHARE/fonts/otf"/emmentaler-*.otf "$LILY_SHARE_DST/fonts/otf/"
cp -R "$HOST_LILY_LIB/ccache" "$LILY_LIB_DST/"

# 2. Bundle upstream LilyPond's exact 24 text OTFs (URW Base35 + TeX Gyre, matching release/binaries/lib/lilypond.py).
URW_DIR="/usr/share/fonts/opentype/urw-base35"
TEXGYRE_DIR="/usr/share/fonts/opentype/tex-gyre"
if [[ ! -d "$TEXGYRE_DIR" && -d "/usr/share/texmf/fonts/opentype/public/tex-gyre" ]]; then
  TEXGYRE_DIR="/usr/share/texmf/fonts/opentype/public/tex-gyre"
fi
for style in Roman BdIta Bold Italic; do
  cp -L "$URW_DIR/C059-${style}.otf" "$LILY_SHARE_DST/fonts/otf/"
done
for family in NimbusMonoPS NimbusSans; do
  for style in Regular Bold BoldItalic Italic; do
    cp -L "$URW_DIR/${family}-${style}.otf" "$LILY_SHARE_DST/fonts/otf/"
  done
done
for family in cursor heros schola; do
  for style in regular bold bolditalic italic; do
    cp -L "$TEXGYRE_DIR/texgyre${family}-${style}.otf" "$LILY_SHARE_DST/fonts/otf/"
  done
done

# 3. Guile 3.0 standard library `.scm` + pre-compiled `.go` bytecode (NEVER strip `.go` files!).
cp -R "$SYSROOT/share/guile/${GUILE_EFFECTIVE}" "$RUNTIME_STAGE/share/guile/"
rm -f "$RUNTIME_STAGE/share/guile/${GUILE_EFFECTIVE}/guile-procedures.txt"
cp -R "$SYSROOT/lib/guile/${GUILE_EFFECTIVE}/ccache" "$RUNTIME_STAGE/lib/guile/${GUILE_EFFECTIVE}/"

# 4. Self-contained FontConfig `etc/fonts/fonts.conf` & LilyPond relocation files.
#    Note: LilyPond's `setup_guile_env()` sets `XDG_CACHE_HOME=$LILYPOND_DATADIR` before calling
#    `init_fontconfig()`, so `<cachedir prefix="xdg">fontconfig</cachedir>` resolves to a writable
#    app-owned directory (`$LILYPOND_DATADIR/fontconfig`) with zero hardcoded device paths and
#    without scanning Android's 300+ MB `/system/fonts` directory.
cat > "$RUNTIME_STAGE/etc/fonts/fonts.conf" << 'EOF'
<?xml version="1.0"?>
<!DOCTYPE fontconfig SYSTEM "urn:fontconfig:fonts.dtd">
<fontconfig>
  <cachedir prefix="xdg">fontconfig</cachedir>

  <alias>
    <family>serif</family>
    <prefer>
      <family>C059</family>
      <family>TeX Gyre Schola</family>
    </prefer>
  </alias>
  <alias>
    <family>sans-serif</family>
    <prefer>
      <family>Nimbus Sans</family>
      <family>TeX Gyre Heros</family>
    </prefer>
  </alias>
  <alias>
    <family>monospace</family>
    <prefer>
      <family>Nimbus Mono PS</family>
      <family>TeX Gyre Cursor</family>
    </prefer>
  </alias>
</fontconfig>
EOF

cat > "$RUNTIME_STAGE/etc/relocate/fontconfig.reloc" << 'EOF'
set? FONTCONFIG_FILE=$INSTALLER_PREFIX/etc/fonts/fonts.conf
set? FONTCONFIG_PATH=$INSTALLER_PREFIX/etc/fonts
EOF

cat > "$RUNTIME_STAGE/etc/relocate/guile.reloc" << EOF
prependdir GUILE_LOAD_PATH=\$INSTALLER_PREFIX/share/guile/${GUILE_EFFECTIVE}
prependdir GUILE_LOAD_COMPILED_PATH=\$INSTALLER_PREFIX/lib/guile/${GUILE_EFFECTIVE}/ccache
EOF

# 5. Timestamp & archive-order hygiene:
#    - Pin every file under `etc/` and `share/` (`.scm`) strictly older than every `.go` in `lib/`.
#    - Emit `etc` and `share` BEFORE `lib` in the tar stream so even a tar extractor that does not
#      restore mtimes writes `.go` files after `.scm` files.
find "$RUNTIME_STAGE/etc" "$RUNTIME_STAGE/share" -exec touch -d "@1767225600" {} +
find "$RUNTIME_STAGE/lib" -exec touch -d "@1767225660" {} +

RUNTIME_TAR="$DIST_DIR/lilypond-runtime.tar.gz"
tar --sort=name --owner=0 --group=0 --numeric-owner --dereference --hard-dereference \
  -czf "$RUNTIME_TAR" -C "$RUNTIME_STAGE" etc share lib

# 6. Collect metrics and enforce Task 4 size budgets (< 50 MiB compressed, < 120 MiB installed).
BIN_BYTES="$(stat -c %s "$OUT_LIBLILYPOND")"
TAR_GZ_BYTES="$(stat -c %s "$RUNTIME_TAR")"
RUNTIME_UNCOMPRESSED_BYTES="$(du -sb "$RUNTIME_STAGE" | cut -f1)"
INSTALLED_TOTAL_BYTES=$(( BIN_BYTES + RUNTIME_UNCOMPRESSED_BYTES ))
LILY_SCM_COUNT="$(find "$LILY_SHARE_DST/scm" -type f -name '*.scm' | wc -l | tr -d ' ')"
LILY_GO_COUNT="$(find "$LILY_LIB_DST/ccache" -type f -name '*.go' | wc -l | tr -d ' ')"
OTF_COUNT="$(find "$LILY_SHARE_DST/fonts/otf" -type f -name '*.otf' | wc -l | tr -d ' ')"
GUILE_SCM_COUNT="$(find "$RUNTIME_STAGE/share/guile" -type f -name '*.scm' | wc -l | tr -d ' ')"
GUILE_GO_COUNT="$(find "$RUNTIME_STAGE/lib/guile" -type f -name '*.go' | wc -l | tr -d ' ')"

MAX_COMPRESSED_BYTES=$(( 50 * 1024 * 1024 ))
MAX_INSTALLED_BYTES=$(( 120 * 1024 * 1024 ))

{
  echo "lilypond_version=$LILYPOND_VERSION"
  echo "lilypond_source_sha256=$ARCHIVE_SHA256"
  echo "guile_version=$GUILE_VERSION"
  echo "cairo_version=$CAIRO_INSTALLED_VER"
  echo "abi=$ABI"
  echo "android_api=$ANDROID_API"
  echo "cairo_backend=enabled"
  echo "ghostscript=disabled"
  echo "liblilypond_stripped_bytes=$BIN_BYTES"
  echo "lilypond_runtime_tar_gz_bytes=$TAR_GZ_BYTES"
  echo "lilypond_runtime_uncompressed_bytes=$RUNTIME_UNCOMPRESSED_BYTES"
  echo "installed_total_bytes=$INSTALLED_TOTAL_BYTES"
  echo "max_compressed_budget_bytes=$MAX_COMPRESSED_BYTES"
  echo "max_installed_budget_bytes=$MAX_INSTALLED_BYTES"
  echo "otf_font_files=$OTF_COUNT"
  echo "lilypond_scm_files=$LILY_SCM_COUNT"
  echo "lilypond_go_files=$LILY_GO_COUNT"
  echo "guile_scm_files=$GUILE_SCM_COUNT"
  echo "guile_go_files=$GUILE_GO_COUNT"
} > "$DIST_DIR/lilypond-build-info.txt"

echo "==> [$STEP] LilyPond build info:"
cat "$DIST_DIR/lilypond-build-info.txt"
ls -lh "$OUT_LIBLILYPOND" "$RUNTIME_TAR"

if (( TAR_GZ_BYTES >= MAX_COMPRESSED_BYTES )); then
  echo "Error: $RUNTIME_TAR ($TAR_GZ_BYTES bytes) exceeds 50 MiB compressed budget ($MAX_COMPRESSED_BYTES bytes)!" >&2
  exit 1
fi
if (( INSTALLED_TOTAL_BYTES >= MAX_INSTALLED_BYTES )); then
  echo "Error: installed total ($INSTALLED_TOTAL_BYTES bytes) exceeds 120 MiB budget ($MAX_INSTALLED_BYTES bytes)!" >&2
  exit 1
fi

echo "==> [$STEP] Task 4 artifacts ready in $DIST_DIR (within < 50 MiB compressed / < 120 MiB installed budgets)."
