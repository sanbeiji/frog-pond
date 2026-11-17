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
| `30-guile.sh` | Task 3 | (1) Builds a native host `guile-3.0.11` into `build/lilypond-android/host` (`GUILE_FOR_BUILD` wrapper `guile-for-build` + `guild`, CI-cached). (2) Cross-compiles target Guile (`--disable-jit`, Termux Bionic configure overrides) into the sysroot: `libguile-3.0.a`, `guile-3.0.pc`, headers, `bin/guile`, `share/guile/3.0` (`.scm`) and `lib/guile/3.0/ccache` (`.go`). (3) Emits `$DIST_DIR/guile`, `guile-embed-smoke-test` (links via `pkg-config --static guile-3.0`), `guile-runtime-<abi>.tar.gz`, and `guile-build-info.txt`. Never strips `.go` files. |
| `40-lilypond.sh` | Task 4 | (1) Builds native host LilyPond `2.24.4` into `build/lilypond-android/host/lilypond-2.24.4` (`make all`, `make bytecode`, `make install install-bytecode`, CI-cached) to produce Emmentaler OTF fonts and Guile 3.0.11 `ccache/lily/*.go` bytecode. (2) Cross-compiles `flower` + `lily` (`--enable-cairo-backend`, `GUILE_FLAVOR=guile-3.0`, `-static-libstdc++`, `-fPIE -pie`) into `$SYSROOT/bin/lilypond`. (3) Strips `$DIST_DIR/liblilypond.so` (verifying Bionic + 16 KB alignment + static sysroot), packages `$DIST_DIR/lilypond-runtime.tar.gz` with URW Base35 + TeX Gyre OTFs and self-contained `etc/fonts/fonts.conf`, and enforces `< 50 MiB` compressed / `< 120 MiB` installed budgets. |
| `build-all.sh` | All | Entrypoint used by `.github/workflows/lilypond-android.yml` and `docker/lilypond-ndk/Dockerfile`. Later stages also re-run earlier stage scripts, which skip when their stamps are present in the restored cache. |
| `verify-smoke-on-device.sh` | Tasks 1–2 | Pushes a single smoke-test binary to a device (`--device <serial>`) and runs it. |
| `verify-guile-on-device.sh` | Task 3 | Pushes `guile-runtime-<abi>.tar.gz` + `guile-embed-smoke-test` to `/data/local/tmp/frogpond-guile` (`--device <serial>`) and checks `--version`, `(+ 1 2)`, precompiled-module loading, a pure-`.go` boot with no `.scm` on the load path, libguile embedding, and cold-start time. |
| `verify-lilypond-on-device.sh` | Task 4 | Pushes `liblilypond.so` + `lilypond-runtime.tar.gz` to `/data/local/tmp/frogpond-lilypond` (`--device <serial>`), verifies `--version`, benchmarks all 6 FrogPond starter templates (`-dbackend=cairo -dpoint-and-click`, `< 3 s` each, valid PDF + `textedit://` links + `MThd` MIDI), and checks `-dno-point-and-click` hygiene. |
