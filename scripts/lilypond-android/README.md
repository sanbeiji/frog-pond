# FrogPond Android NDK Cross-Build Scripts (`scripts/lilypond-android/`)

This directory contains the modular, per-dependency Android NDK (`r27c`, `minSdk = 30`) cross-compilation pipeline for **GNU LilyPond 2.24.4** (`--enable-cairo-backend`) and **GNU Guile 3.0.11** (`--disable-jit`).

## Directory & Script Layout

| Script | Checkpoint / Task | Purpose & Smoke Test |
|---|---|---|
| `common.sh` | Task 1 / 2A | Configures Android NDK `r27c` (`aarch64-linux-android30` / `x86_64-linux-android30`), `PKG_CONFIG="pkg-config --static"`, `env -u ABI` Autotools helper, `.la` cleanup, Meson cross-file generator, and ELF Bionic + >= 16 KB (`0x4000`) alignment verifier. |
| `00-ndk-smoke-test.sh` | Task 1 (Done) | Compiles `ndk_smoke_test.c` against Bionic `<sys/system_properties.h>` into `$DIST_DIR/ndk-smoke-test` (`libndk_smoke_test.so`) and verifies 16 KB page alignment. |
| `10-gmp.sh` | Task 2 — Checkpoint 2A | Builds static `libgmp.a` (`6.3.0`, host `CC_FOR_BUILD=gcc`) + `2^64` arithmetic smoke test. |
| `11-libiconv.sh` | Task 2 — Checkpoint 2A | Builds static GNU `libiconv.a` + `libcharset.a` (`1.17`) + `LATIN1` -> `UTF-8` conversion smoke test. |
| `12-libunistring.sh` | Task 2 — Checkpoint 2A | Builds static `libunistring.a` (`1.2`) linked against GNU `libiconv` + UTF-8 casing smoke test. |
| `13-libffi.sh` | Task 2 — Checkpoint 2A | Builds static `libffi.a` (`3.4.6`, `--disable-multi-os-directory`) + `ffi_call` smoke test. |
| `14-bdwgc.sh` | Task 2 — Checkpoint 2A | Builds static Boehm GC (`libgc.a`, `8.2.8`, POSIX threads + Clang C11 atomics) + `GC_MALLOC` smoke test. |
| `15-expat.sh` | Task 2 — Checkpoint 2A | Builds static `libexpat.a` (`2.6.4`) + XML parser smoke test. |
| `16-zlib-libpng.sh` | Task 2 — Checkpoint 2A | Builds static `libz.a` (`1.3.1`) and `libpng16.a` (`1.6.44`) + combined `$DIST_DIR/checkpoint-2a-smoke-test` exercising all 7 Checkpoint 2A libraries. |
| `17-gettext-glib.sh` | Task 2 — Checkpoint 2B | Builds static `proxy-libintl` (`libintl.a`), `libpcre2-8.a`, `libglib-2.0.a`, `libgobject-2.0.a`, `libgio-2.0.a` (built *before* HarfBuzz & Cairo so `gobject` integrations build in one pass). |
| `18-freetype.sh` | Task 2 — Checkpoint 2B | Builds static `libfreetype.a` (`-Dharfbuzz=disabled`) + `FT_Init_FreeType` smoke test. |
| `19-harfbuzz.sh` | Task 2 — Checkpoint 2B | Builds static `libharfbuzz.a` (with FreeType + GLib/GObject) + `hb_buffer_create` smoke test. |
| `20-fontconfig.sh` | Task 2 — Checkpoint 2B | Builds static `libfontconfig.a` (with Expat & FreeType) + `FcInit` smoke test. |
| `21-pixman.sh` | Task 2 — Checkpoint 2B | Builds static `libpixman-1.a` + image compositing smoke test. |
| `22-cairo.sh` | Task 2 — Checkpoint 2B | Builds static `libcairo.a` + `libcairo-gobject.a` (PDF, SVG, PS, PNG, FreeType, FontConfig, GLib) + one-page PDF smoke test. |
| `23-pango.sh` | Task 2 — Checkpoint 2B | Builds static `libfribidi.a`, `libpango-1.0.a`, `libpangoft2-1.0.a`, `libpangocairo-1.0.a` + `$DIST_DIR/cairo-pango-smoke-test` + `$DIST_DIR/sysroot-<abi>.tar.zst`. |
| `30-guile.sh` | Task 3 | Builds host `guile-3.0.11` (`GUILE_FOR_BUILD`) and cross-compiles target `libguile-3.0.a` (`--disable-jit`) + precompiled `.go` cache. |
| `40-lilypond.sh` | Task 4 | Cross-compiles GNU LilyPond `2.24.4` (`--enable-cairo-backend`, `GUILE_FLAVOR=guile-3.0`), runs `make bytecode && make install-bytecode`, strips `liblilypond.so`, and packages `lilypond-runtime.tar.gz`. |
| `build-all.sh` | All | Entrypoint used by `.github/workflows/lilypond-android.yml` and `docker/lilypond-ndk/Dockerfile`. |
