# FrogPond Android NDK Cross-Build Scripts (`scripts/lilypond-android/`)

This directory contains the modular, per-dependency Android NDK (`r27c`, `minSdk = 30`) cross-compilation pipeline for **GNU LilyPond 2.24.4** (`--enable-cairo-backend`) and **GNU Guile 3.0.11** (`--disable-jit`).

## Directory & Script Layout

| Script | Task | Purpose & Smoke Test |
|---|---|---|
| `common.sh` | Task 1 | Configures Android NDK `r27c` (`aarch64-linux-android30` / `x86_64-linux-android30`), static sysroot paths (`build/lilypond-android/sysroot/<abi>`), Meson cross-file generator, and ELF Bionic + 16 KB (`0x4000`) alignment verifier. |
| `00-ndk-smoke-test.sh` | Task 1 | Compiles `ndk_smoke_test.c` against Bionic `<sys/system_properties.h>` into `$DIST_DIR/ndk-smoke-test` (`libndk_smoke_test.so`) and verifies 16 KB page alignment. |
| `10-gmp.sh` | Task 2 | Builds static `libgmp.a` + big-integer arithmetic smoke test. |
| `11-libiconv.sh` | Task 2 | Builds static GNU `libiconv.a` + `libcharset.a` + `LATIN1` -> `UTF-8` conversion smoke test. |
| `12-libunistring.sh` | Task 2 | Builds static `libunistring.a` linked against GNU `libiconv` + Unicode casing smoke test. |
| `13-libffi.sh` | Task 2 | Builds static `libffi.a` + `ffi_call` smoke test. |
| `14-bdwgc.sh` | Task 2 | Builds static Boehm GC (`libgc.a`) + `GC_INIT()` / `GC_MALLOC()` smoke test. |
| `15-expat.sh` | Task 2 | Builds static `libexpat.a` + XML parser smoke test. |
| `16-zlib-libpng.sh` | Task 2 | Builds static `libz.a` and `libpng16.a` + PNG header smoke test. |
| `17-freetype.sh` | Task 2 | Builds static `libfreetype.a` + `FT_Init_FreeType` smoke test. |
| `18-harfbuzz.sh` | Task 2 | Builds static `libharfbuzz.a` (with FreeType support) + `hb_buffer_create` smoke test. |
| `19-fontconfig.sh` | Task 2 | Builds static `libfontconfig.a` (with Expat & FreeType) + `FcInit` smoke test. |
| `20-pixman.sh` | Task 2 | Builds static `libpixman-1.a` + image compositing smoke test. |
| `21-cairo.sh` | Task 2 | Builds static `libcairo.a` (PDF, SVG, PS, PNG, FreeType, FontConfig) + one-page PDF smoke test. |
| `22-gettext-glib.sh` | Task 2 | Builds static `libintl.a`, `libpcre2-8.a`, `libglib-2.0.a`, `libgobject-2.0.a`, `libgio-2.0.a` + GObject smoke test. |
| `23-pango.sh` | Task 2 | Builds static `libfribidi.a`, `libpango-1.0.a`, `libpangoft2-1.0.a`, `libpangocairo-1.0.a` + PangoCairo PDF smoke test. |
| `30-guile.sh` | Task 3 | Builds host `guile-3.0.11` (`GUILE_FOR_BUILD`) and cross-compiles target `libguile-3.0.a` (`--disable-jit`) + precompiled `.go` cache. |
| `40-lilypond.sh` | Task 4 | Cross-compiles GNU LilyPond `2.24.4` (`--enable-cairo-backend`, `GUILE_FLAVOR=guile-3.0`), runs `make bytecode && make install-bytecode`, strips `liblilypond.so`, and packages `lilypond-runtime.tar.gz`. |
| `build-all.sh` | All | Entrypoint used by `.github/workflows/lilypond-android.yml` and `docker/lilypond-ndk/Dockerfile`. |
