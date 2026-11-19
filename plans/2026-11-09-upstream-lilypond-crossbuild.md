# Plan: Replace the stand-in compiler with real GNU LilyPond (Android NDK build)

**Date:** 2026-11-09
**Status:** Tasks 0–3 complete & verified on `emulator-5554`; Task 4 (`40-lilypond.sh` + `verify-lilypond-on-device.sh`) implemented, awaiting CI `stage=lilypond` run + `emulator-5554` verification.
**Why:** `lilypond-compiler/native/lilypond_cairo_driver.cpp` (the current `liblilypond.so`) is a small C++ stand-in. It draws notes/stems/barlines only: no beaming (`[ ]` is ignored), slurs, ties, dynamics, key signatures or chords, and its MIDI/PDF are approximations. The app architecture (subprocess contract, asset unpacker, diagnostics parsing, Point-and-Click) was built so the real binary can drop into the same slot.

Each task below is self-contained: it states its deliverable and how to know it is done, so work can stop and resume (or change models) between tasks. **Update the checkbox and the "Findings" notes under a task when finishing it.**

---

## Corrections to earlier assumptions (verified in Task 0)

| Earlier claim (design plan / README) | Verification finding | Status |
|---|---|---|
| "Proven `termux-packages` recipes exist for LilyPond" | `termux/termux-packages` has **no** `packages/lilypond` recipe. However, it **does** maintain production Android/Bionic recipes and patchsets for every library in LilyPond's dependency stack (`packages/guile` 3.0.11 with `TERMUX_PKG_HOSTBUILD=true`, `cairo`, `pango`, `fontconfig`, `harfbuzz`, `freetype`, `glib`, `libgc`, `libunistring`, `libffi`, `libgmp`, `libiconv`, `libandroid-spawn`). | **Confirmed** (no `lilypond` recipe in Termux; reuse Termux's `guile` + dependency recipes/patches). |
| "LilyPond 2.24+ with `-dbackend=cairo`" (vs. suspicion that Cairo was 2.25.x-only) | **Stable LilyPond 2.24.4 already includes the Cairo backend** (`lily/cairo.cc` and `scm/lily/framework-cairo.scm`, added in 2.23.4–2.23.12). In 2.24's `configure.ac`, `CAIRO_BACKEND` defaults to `no` unless `./configure --enable-cairo-backend` is passed (which is why some distro packages lacked it and threw `compiled without CAIRO_BACKEND`). In 2.25.x it was enabled by default and expanded for SVG. | **Refuted dev-only suspicion / Confirmed 2.24 support** (use stable **LilyPond 2.24.4** with `--enable-cairo-backend`). |
| Guile version & host bootstrap | LilyPond 2.24.4 supports both Guile 2.2 (default) and Guile 3.0 (`GUILE_FLAVOR=guile-3.0`). Cross-compiling either version requires a **matching host Guile (`GUILE_FOR_BUILD`)** to run `guild compile` during Guile's own build and during LilyPond's `make bytecode && make install-bytecode`. | **Confirmed** (use Guile 3.0.11 with `--disable-jit` + `GUILE_FLAVOR=guile-3.0`, matching Termux's Bionic patchset). |

Because stable **LilyPond 2.24.4** includes `lily/cairo.cc` behind `--enable-cairo-backend` (supporting direct PDF/PNG/SVG rendering via `cairo_pdf_surface_create` and `textedit://` Point-and-Click links via `cairo_tag_begin(cr, CAIRO_TAG_LINK, ...)`), we get both a **stable release** and **zero Ghostscript dependency** within our < 50 MB size budget.

## Environment facts any model must know

- **Dev host is ARM64 Windows + WSL2 Ubuntu (`aarch64`), no `/dev/kvm`.** The Android NDK only ships x86_64 Linux host toolchains, so **do not plan to run the NDK inside this WSL**. Recommended: build in **GitHub Actions on an x86_64 Ubuntu runner** and publish the artifacts (see Task 1). This repo is already on GitHub.
- Tool invocations: `wsl ...` and `adb.exe` need the sandbox bypassed on this machine (they fail with `Wsl/E_ACCESSDENIED` / `Cannot mkdir ...\.android` otherwise).
- Windows `adb.exe` lives at `C:\Users\joele\.gemini\antigravity\brain\<conversation-id>\scratch\android-sdk\platform-tools\adb.exe` (Linux `adb` can't run on aarch64 WSL). Test device: Galaxy Tab S8 Ultra, serial `R52T209LR3D`.
- Gradle build: `wsl -e /home/joelewis/Code/frog-pond/gradlew -p /home/joelewis/Code/frog-pond testDebugUnitTest assembleDebug`. Uses a QEMU-wrapped x86 `aapt2` (`scripts/aapt2`, git-ignored) and JDK 17 at `~/.local/jdk-17`, configured via `~/.gradle/gradle.properties`.
- Kotlin gotcha: never write `parts/*.ly` inside a KDoc/`/** */` comment; `/*` opens a nested comment and breaks the build.
- Android constraint: executables must live in `nativeLibraryDir` (packaged as `lib*.so`, `useLegacyPackaging = true`) because of W^X; see the 2026-11-09 handoff brief.
- Native binaries must keep **16 KB page alignment** (`-Wl,-z,max-page-size=16384`).

---

## Tasks

### Task 0: Research and decision record (no code)
- [x] Confirm which LilyPond version has `-dbackend=cairo` and what Guile it needs (lilypond.org NEWS / source `configure.ac`).
- [x] Check whether anyone has already built LilyPond for Android/bionic (search GitHub, termux-packages issues/PRs, other Android LilyPond apps) and reuse their patches.
- [x] Decide: LilyPond version, Guile version (disable Guile's JIT with `--disable-jit` if W^X is a concern), shared vs static dependency linking, and whether the first milestone ships `arm64-v8a` only (covers the Galaxy Tab; `x86_64` can follow).
- **Deliverable:** a "Decision record" section appended to this file (versions, rationale, links).
- **Done when:** every row of the corrections table above is marked confirmed or refuted.
- **Findings (completed 2026-11-09):**
  - Stable **LilyPond 2.24.4** (`lilypond-2.24.4.tar.gz`) contains `lily/cairo.cc` and `scm/lily/framework-cairo.scm`, gated in `configure.ac` behind `--enable-cairo-backend` (`CAIRO_BACKEND=no` by default in 2.24, which explained why default distro builds threw `compiled without CAIRO_BACKEND`).
  - `termux/termux-packages` has no `lilypond` package, but ships production Bionic recipes & patches for `packages/guile` (3.0.11, `TERMUX_PKG_HOSTBUILD=true`) and every library in LilyPond's Cairo/Pango/FontConfig stack.
  - Full architectural decisions are recorded in the **Decision Record** section at the bottom of this document.

### Task 1: Build infrastructure
- [x] Add `.github/workflows/lilypond-android.yml` (x86_64 runner, Android NDK r27c, `workflow_dispatch`), producing artifacts per ABI.
- [x] Replace the placeholder `docker/lilypond-ndk/Dockerfile` / `scripts/build-lilypond-ndk.sh` with a layout of one script per dependency under `scripts/lilypond-android/`, each emitting into a shared sysroot and each with a smoke test.
- **Deliverable:** a workflow run that builds a trivial C program for `aarch64-linux-android` (API 30) and uploads it.
- **Done when:** the artifact downloads and `adb shell` runs it on the tablet from an app-owned dir that allows exec (or via a debug build's `nativeLibraryDir`).
- **Findings (completed 2026-11-10):**
  - Created `.github/workflows/lilypond-android.yml` (`ubuntu-24.04` x86_64 runner, Android NDK `r27c`, sysroot/host/source cache, `workflow_dispatch` + `push` trigger).
  - Created `scripts/lilypond-android/common.sh`, `scripts/lilypond-android/00-ndk-smoke-test.sh` (compiles Bionic `<sys/system_properties.h>` smoke test + verifies `/system/bin/linker64` and `0x4000` 16 KB LOAD alignment via `llvm-readelf`), `scripts/lilypond-android/build-all.sh`, `scripts/lilypond-android/verify-smoke-on-device.sh`, and `scripts/lilypond-android/README.md`.
  - Preserved the Zig C++ stand-in driver build in `scripts/build-standin-driver.sh` (`scripts/build-lilypond-ndk.sh --standin`) for JVM host unit tests.
  - **Verified end-to-end (2026-11-10):** GitHub Actions Run #1 (`bcd6815`, `arm64-v8a / smoke`) succeeded in 21s; downloaded `lilypond-android-arm64-v8a-smoke.zip`, confirmed `LOAD align 2**14` (16 KB) + Bionic `libc.so`/`libdl.so` linkage via `objdump -p`, pushed `ndk-smoke-test` to `emulator-5554` (`Pixel Tablet`), and verified clean execution: `FrogPond NDK Smoke Test OK | ABI=arm64-v8a | Bionic_API=30 | Device_SDK=35 | Model=Pixel Tablet | PageSize=4096`.

### Task 2: Dependency sysroot (split into two CI-cached checkpoints)
Reordered so `glib`/`gobject` builds *before* `harfbuzz` and `cairo`, enabling `cairo-gobject` and `harfbuzz-gobject` in a single pass for Pango:
- **Checkpoint 2A — Core & Guile Foundations (`10`–`16`):**
  - [x] Harden `common.sh` (`PKG_CONFIG="pkg-config --static"`, `env -u ABI` Autotools helper, Libtool `.la` cleanup, `-static-libstdc++`) and `verify-smoke-on-device.sh` (`--device` support).
  - [x] Implement `10-gmp.sh` (`6.3.0`), `11-libiconv.sh` (`1.17`, `LATIN1` -> `UTF-8`), `12-libunistring.sh` (`1.2`), `13-libffi.sh` (`3.4.6`), `14-bdwgc.sh` (`8.2.8`), `15-expat.sh` (`2.6.4`), and `16-zlib-libpng.sh` (`zlib 1.3.1` + `libpng 1.6.44` + combined `$DIST_DIR/checkpoint-2a-smoke-test`).
  - [x] Push to GitHub, run `workflow_dispatch` (`stage=sysroot`, `abi=arm64-v8a`), download `checkpoint-2a-smoke-test`, and verify execution on `emulator-5554`.
  - **Findings (completed 2026-11-15):** GitHub Actions Run #3 (`f44f311`, `arm64-v8a / sysroot`) succeeded on the first run in `2m 34s`. Downloaded `lilypond-android-arm64-v8a-sysroot.zip`, verified `checkpoint-2a-smoke-test` (`1.5 MB` stripped, `LOAD align 2**14` 16 KB aligned, `NEEDED libm.so, libdl.so, libc.so`), and executed on `emulator-5554`: `Checkpoint 2A Smoke OK | gmp=6.3.0 | iconv=Café | ffi=42 | gc=gc-ok | expat=expat_2.6.4 | png=10644 | zlib=1.3.1`.
- **Checkpoint 2B — GObject, Font Shaping, Cairo & Pango (`17`–`23`):**
  - [x] Implement `17-gettext-glib.sh` (`proxy-libintl` + `pcre2` + `glib`), `18-freetype.sh` (`-Dharfbuzz=disabled`), `19-harfbuzz.sh`, `20-fontconfig.sh`, `21-pixman.sh`, `22-cairo.sh` (`-Dglib=enabled`), and `23-pango.sh` (`fribidi` + `pango` + `$DIST_DIR/cairo-pango-smoke-test` + `$DIST_DIR/sysroot-arm64-v8a.tar.zst`).
  - [x] Run `stage=sysroot` on GitHub Actions and verify `cairo-pango-smoke-test` writes a valid 1-page PDF on `emulator-5554`.
  - **Findings (completed 2026-11-16):**
    - GitHub Actions Run #11 (`23a5ad1`, `arm64-v8a / sysroot`) succeeded in `7m 13s`, producing `lilypond-android-arm64-v8a-sysroot.zip` (`13.5 MB`, containing `sysroot-arm64-v8a.tar.zst` at `9.5 MB` and `cairo-pango-smoke-test` at `6.6 MB` stripped).
    - Verified `cairo-pango-smoke-test` ELF headers (`elf64-littleaarch64`, all 4 `LOAD` segments `align 2**14` = 16 KB, only Bionic `libc.so`, `libdl.so`, `libm.so` in `DT_NEEDED`).
    - Executed `cairo-pango-smoke-test` on `emulator-5554` (`Pixel Tablet`), pulled `/data/local/tmp/frogpond-task2-smoke.pdf` (`5,672 bytes`), visually verified rendered PangoCairo text (`"FrogPond Task 2 Cairo + Pango PDF Smoke"`) + 5-line vector staff + notehead, and decompressed PDF 1.7 `/ObjStm` object `12 0 obj` confirming Cairo 1.18.2 emitted `<< /Type /Annot /Subtype /Link /Rect [ 135 673 145 683 ] /A << /Type /Action /S /URI /URI (textedit://task2.ly:12:4:4) >> >>`. (Note for Task 6: Cairo 1.18 defaults to PDF 1.7 `FlateDecode`-compressed `/ObjStm` streams for `/Annot` objects unless `CAIRO_PDF_VERSION_1_4` is set, so Task 6's PDF link reader should either use `androidx.pdf` `getLinkContents()` or inflate `/ObjStm` streams.)
- **Deliverable:** `sysroot-arm64-v8a.tar.zst` (`sysroot/arm64-v8a/{lib,include}`) + `cairo-pango-smoke-test` as CI artifacts.
- **Done when:** a small test program links Cairo + Pango and writes a one-page PDF on the device/emulator.
- Watch: FontConfig needs a writable cache dir and its own `fonts.conf` (set `FONTCONFIG_FILE`, `XDG_CACHE_HOME`/`HOME` to app storage).

### Task 3: Guile (host and target)
- [x] Build **host Guile** (same version as target; the ARM64 CI/host can build it natively for the build machine) and **cross Guile** for Android.
- [x] Pre-compile `.go` files; ship them with the runtime data (`GUILE_LOAD_COMPILED_PATH`).
- [x] Run `workflow_dispatch` (`stage=guile`, `abi=arm64-v8a`), download `lilypond-android-arm64-v8a-guile`, and run `verify-guile-on-device.sh --device emulator-5554`.
- **Done when:** on the tablet, `guile -c '(display (+ 1 2))'` prints `3` and loads a precompiled module.
- **Implementation & Verification Findings (completed 2026-11-17, `30-guile.sh`, commits `345e34b`, `1bd7c63`, `c4b3c9b`):**
  - **Research inputs & NDK r27c Gnulib `timezone_t` fix:** Guile 3.0.11 was released 2025-12-01. Termux's `packages/guile` builds 3.0.11 with configure cache overrides (`ac_cv_func_posix_spawn{,p}=yes`, `gl_cv_func_posix_spawn_works=yes`, `gl_cv_func_posix_spawnp_secure_exec=yes`, `ac_cv_type_complex_double=no`, `ac_cv_func_GC_move_disappearing_link=yes`, `ac_cv_func_GC_is_heap_ptr=yes`), relying on Termux's global `ndk-patches/time.h.patch`. Against vanilla Android NDK r27c targeting `API 30`, Bionic's `<time.h>` unconditionally defines `typedef struct __timezone_t* timezone_t;` while guarding `tzalloc`/`tzfree`/`localtime_rz`/`mktime_z` behind `__ANDROID_API__ >= 35`, causing Guile 3.0.11's bundled Gnulib (`m4/time_rz.m4`) to skip `lib/time_rz.c` and fail in `lib/nstrftime.c` with undeclared `mktime_z`. Fixed cleanly in `30-guile.sh` by patching `target-src/lib/time.in.h` to namespace Gnulib's replacement type/functions (`rpl_timezone_t`, `rpl_tzalloc`, `rpl_tzfree`, `rpl_localtime_rz`, `rpl_mktime_z`) and passing `ac_cv_type_timezone_t=no`, `--disable-lto` (avoiding Clang 18 fat-LTO bitcode in `libguile-3.0.a`), `OBJCOPY=llvm-objcopy` in `common.sh`, and `ac_cv_search_clock_getcpuclockid=no` + `ac_cv_func_clock_getcpuclockid=no` (avoiding SELinux `EPERM` on `clock_getcpuclockid` under `untrusted_app`).
  - **Phase 1 – host Guile:** native `guile-3.0.11` is configured/built in a pristine environment (`run_host_env`: `env -i`, no NDK `CC`/`CFLAGS`/`PKG_CONFIG_*`/`ABI` leakage) into `build/lilypond-android/host` (~42 min one-time build in Run #13, thereafter restored from CI cache in 2s; JIT left on to speed up compiling the target's `.go` files). A `guile-for-build` wrapper (sets `LD_LIBRARY_PATH`) is the `GUILE_FOR_BUILD`; `$HOST_PREFIX/bin/guild` is available for Task 4.
  - **Phase 2 – target Guile:** `--host=aarch64-linux-android --disable-shared --enable-static --with-pic --disable-jit --disable-lto --disable-nls --with-lib{gmp,unistring,iconv}-prefix=$SYSROOT`, `CC_FOR_BUILD=gcc` (for `gen-scmconfig`), and Clang 16+ type-mismatch diagnostics demoted from errors. Installs `libguile-3.0.a`, `guile-3.0.pc`, `include/guile/3.0`, `bin/guile`, `share/guile/3.0/*.scm` and `lib/guile/3.0/ccache/*.go` into the sysroot.
  - **Phase 3 – verified CI artifacts (GitHub Actions Run #17 `44151557256` on `c4b3c9b`, succeeded in `8m 24s`):**
    - `libguile-3.0.a`: `3,823,184` bytes (`3.65 MiB`).
    - `guile` (stripped Bionic PIE, 16 KB `LOAD` aligned, static `libguile`/`libgc`/`libgmp`/`libffi`/`libunistring`/`libiconv`): `3,532,496` bytes (`3.37 MiB`).
    - `guile-embed-smoke-test` (linked via `pkg-config --static guile-3.0`, calls `scm_with_guile` + `scm_c_eval_string` + `(ice-9 regex)`): `3,531,960` bytes (`3.37 MiB`).
    - `guile-runtime-arm64-v8a.tar.gz` (`bin/guile` + `359` `.scm` files at `5,430,943` B + `343` `.go` files at `48,949,723` B, `--hard-dereference`, `.go` mtime pinned strictly newer than `.scm`): **`12,504,294` bytes (`11.93 MiB` compressed)**—well within our `< 50 MB` download / `< 120 MB` installed budget!
  - **Verified end-to-end on `emulator-5554` (`Pixel Tablet`, API 35, 2026-11-17):** `verify-guile-on-device.sh --device emulator-5554 build/lilypond-android/dist/arm64-v8a` passed all 5 checks with `< 10 ms` (`0m00.00s real`) cold-start pure-`.go` boot:
    1. `guile --version` -> `guile (GNU Guile) 3.0.11` (`PASS`)
    2. `guile -c '(display (+ 1 2))'` -> `3` (`PASS`)
    3. Precompiled modules (`ice-9 regex`, `srfi-1`, `srfi-13`, `system vm program`) with `.scm` sources -> `FrogPond Guile Smoke OK | version=3.0.11 | (+ 1 2)=3 | regex=2024 | srfi-1 fold=55 | srfi-13=LILYPOND | match:substring compiled from ice-9/regex.scm | scm-sources-on-load-path=yes` (`PASS`)
    4. Pure `.go` bytecode boot (no `.scm` on `%load-path`) -> `scm-sources-on-load-path=no (pure .go)` (`PASS`)
    5. C `libguile-3.0.a` embedding (`guile-embed-smoke-test`) -> `Guile embed smoke OK | libguile=3.0.11 | (+ 1 2)=3 | regex=2244` (`PASS`)
- **Runtime contract (on device / Task 5):** `GUILE_LOAD_COMPILED_PATH=<runtime>/lib/guile/3.0/ccache`, optional `GUILE_LOAD_PATH=<runtime>/share/guile/3.0`, `GUILE_AUTO_COMPILE=0`, `LANG=C.UTF-8`, writable `HOME` and `XDG_CACHE_HOME`.
- **Implications for Tasks 4 and 5 (from this task's research):**
  - **Never strip `.go` files.** They are ELF containers for Guile bytecode; Termux shipped a broken Guile when its packaging step stripped them (termux-packages #14806). AGP's `stripDebugDebugSymbols` only touches `jniLibs/*.so`, so `.go` files inside the assets tarball are safe.
  - **Guile skips stale `.go` files.** With `GUILE_AUTO_COMPILE=0`, a `.go` older than its `.scm` is ignored and the source is *interpreted* (very slow). `LilyPondCompilerService.extractTarStream` currently does not restore tar mtimes. Task 5 must restore mtimes from the tar header, or ship **`.go`-only** runtimes (Guile loads compiled files directly when no source is on the load path; `verify-guile-on-device.sh` checks this "pure `.go`" mode, which also roughly halves runtime size).
  - The app's tar extractor only handles regular files and directories; runtime tarballs are therefore built with `--hard-dereference` and contain no links.
  - `.go` bytecode depends only on word size and endianness, which is why upstream ships one `prebuilt/64-bit-little-endian` set for all such CPUs. If LilyPond's `make bytecode` needs to *run* `lilypond` (impossible for an Android binary on the CI host), Task 4 can compile LilyPond's `.go` files with a host-native build and ship them unchanged for `arm64-v8a`.
  - JIT stays disabled for now (decision record). If Task 4 benchmarks miss the `< 3 s` target, re-evaluate `--enable-jit` once in-app (`untrusted_app`) behavior can be measured.

### Task 4: LilyPond itself
- [x] Configure/make LilyPond with docs, Python tooling and Ghostscript disabled; install to a staging dir; strip (`llvm-strip --strip-unneeded`).
- [x] Package runtime data (`scm/`, `ly/`, `ps/` if needed, Emmentaler + a text font) into `lilypond-runtime.tar.gz`; check size against the budget (< 50 MB compressed download, < 120 MB installed).
- [x] Run `workflow_dispatch` (`stage=lilypond`, `abi=arm64-v8a`), download `lilypond-android-arm64-v8a-lilypond`, and run `verify-lilypond-on-device.sh --device emulator-5554`.
- **Done when:** `lilypond -dbackend=cairo` compiles each of the 6 starter templates to a PDF + MIDI on the tablet in < 3 s (the design plan's benchmark).
- **Verified results (CI Run #27 `44352734013` on `a5589d3`, 2026-11-18):**
  - **Measured artifact & size metrics (`lilypond-build-info.txt`, `arm64-v8a`):**
    - Stripped 16 KB page-aligned `liblilypond.so`: **`11,501,744` B (`10.97 MiB`)** (only Bionic `libc.so`, `libm.so`, `libdl.so` in `DT_NEEDED`).
    - Compressed `lilypond-runtime.tar.gz`: **`15,203,627` B (`14.50 MiB`)** (budget: `< 50 MiB`).
    - Uncompressed runtime (`etc/` + `share/` + `lib/`): **`71,486,072` B (`68.17 MiB`)**.
    - Total installed (`liblilypond.so` + runtime): **`82,987,816` B (`79.14 MiB`)** (budget: `< 120 MiB`).
    - Bundled contents: `33` `.otf` fonts (`9` Emmentaler + `24` URW Base35 / TeX Gyre), `87` LilyPond `.scm` + `72` LilyPond `.go`, `359` Guile `.scm` + `343` Guile `.go`.
  - **Key cross-build & Cairo fixes resolved during Task 4:**
    - Installed `libfl-dev` on Ubuntu 24.04 for `/usr/include/FlexLexer.h` (staged in isolation via `--with-flexlexer-dir`).
    - Weakened duplicate `locale_charset` in `libiconv.a` and `libcharset.a` (`llvm-objcopy --weaken-symbol=locale_charset`) so `ld.lld` deterministically selects Guile's `STB_GLOBAL` `locale_charset` + `environ_locale_charset`.
    - Upgraded Cairo from `1.18.2` to **`1.18.4`** (`22-cairo.sh`, upstream MR `!595` / Cairo `#870`: *"cff: Don't fail if no local subs"*), fixing `CAIRO_STATUS_NO_MEMORY` when subsetting `emmentaler-brace.otf` (the sole bundled CFF font with `LocalSubrs` omitted) in `PianoStaff` scores.
  - **On-device benchmarks on `emulator-5554` (`Pixel Tablet`, `arm64-v8a`, API 35 — all `< 3,000 ms`):**
    - `liblilypond.so --version` -> `GNU LilyPond 2.24.4 (running Guile 3.0)` (`PASS`).
    - Cold FontConfig cache warm-up (`$LILYPOND_DATADIR/fontconfig`): **`315 ms`** (`EXIT=0`).
    - `blank.ly`: **`289 ms`** (`16,310` B PDF, `224` B MIDI, `12` `textedit://` links) — `PASS`.
    - `solo-instrument.ly` (with beamed `fis8[ e]`): **`316 ms`** (`34,736` B PDF, `321` B MIDI, `27` `textedit://` links) — `PASS`.
    - `solo-plus-piano.ly` (`PianoStaff` + `Emmentaler-Brace`): **`354 ms`** (`29,536` B PDF, `546` B MIDI, `49` `textedit://` links) — `PASS`.
    - `piano-grand-staff.ly` (`PianoStaff` + `Emmentaler-Brace`): **`310 ms`** (`40,761` B PDF, `479` B MIDI, `42` `textedit://` links) — `PASS`.
    - `satb-choir.ly`: **`335 ms`** (`33,239` B PDF, `490` B MIDI, `38` `textedit://` links) — `PASS`.
    - `string-quintet.ly`: **`336 ms`** (`26,565` B PDF, `631` B MIDI, `52` `textedit://` links) — `PASS`.
    - `-dno-point-and-click` export (`solo-export.pdf`): `32,790` B PDF, `321` B MIDI, **`0` `textedit://` links** — `PASS`.
- **Implementation notes (`40-lilypond.sh` & `verify-lilypond-on-device.sh`):**
  - **Two-phase host + target build (mirroring upstream `release/binaries/lib/lilypond.py`):**
    1. **Phase 1 (CI-cached in `$HOST_PREFIX/lilypond-2.24.4`):** Builds native `x86_64` LilyPond 2.24.4 linked against our cached host Guile 3.0.11, running `make all`, `make bytecode` (`GUILE_AUTO_COMPILE=1 $(LILYPOND_BINARY) compile.ly`), and `make install install-bytecode`. Generates all platform-independent Emmentaler OTF music fonts (`mf/out/emmentaler-*.otf`) and Guile 3.0.11 `ccache/lily/*.go` bytecode (64-bit little-endian `.go` files are identical for `x86_64` and `arm64-v8a`).
    2. **Phase 2 (Android NDK cross-build):** Stages host `FlexLexer.h` alone (`--with-flexlexer-dir`), configures with `--enable-cairo-backend --disable-documentation --disable-debugging --without-extractpdfmark GUILE_FLAVOR=guile-3.0` and `-static-libstdc++ -fPIE -pie` (avoiding `--enable-static-gxx`, which hardcodes GCC's `libstdc++.a`), and builds `flower` + `lily/out/lilypond` (`AR=$AR RANLIB=$RANLIB`).
    3. **Phase 3 (artifacts + budgets):** Strips `liblilypond.so` (verifying Bionic + 16 KB `LOAD` alignment + zero non-system `DT_NEEDED`), bundles `share/lilypond/2.24.4/{ly,scm,ps,fonts}`, 24 URW Base35 + TeX Gyre text OTFs, Guile `3.0` `.scm` + `.go`, self-contained `etc/fonts/fonts.conf` (`<cachedir prefix="xdg">fontconfig</cachedir>` -> `$LILYPOND_DATADIR/fontconfig` via `setup_guile_env()`), and `etc/relocate/*.reloc` into `lilypond-runtime.tar.gz` (`etc share lib` tar order + `.go` mtime > `.scm` mtime), enforcing `< 50 MiB` compressed and `< 120 MiB` installed budgets.
  - **Runtime env contract note for Task 5:** When `liblilypond.so` lives in `nativeLibraryDir` separate from `filesDir/lilypond-runtime`, set **both** `LILYPOND_DATADIR=$RUNTIME_DIR/share/lilypond/2.24.4` and `LILYPOND_LIBDIR=$RUNTIME_DIR/lib/lilypond/2.24.4` alongside `GUILE_LOAD_PATH`, `GUILE_LOAD_COMPILED_PATH`, `GUILE_AUTO_COMPILE=0`, `FONTCONFIG_FILE`, and `FONTCONFIG_PATH` (`lily/relocate.cc` derives `lilypond_libdir` from `LILYPOND_LIBDIR`).

### Task 5: Integrate into the app
- [x] Drop the real binary into `lilypond-compiler/src/main/jniLibs/arm64-v8a/liblilypond.so` and the new archive into `assets/` (`lilypond-runtime.tgz`).
- [x] Update `LilyPondCompilerService` environment: `LILYPOND_DATADIR`, `LILYPOND_LIBDIR`, `GUILE_LOAD_PATH`, `GUILE_LOAD_COMPILED_PATH`, `GUILE_AUTO_COMPILE=0`, `FONTCONFIG_FILE`, `FONTCONFIG_PATH`, writable `HOME`/`XDG_CACHE_HOME`/`TMPDIR`, `LANG=C.UTF-8`; keep the 15 s timeout and log-file redirect.
- [x] **Test strategy change:** the real binary links bionic and cannot run in JVM unit tests on the glibc/musl/macOS host. Keep the stand-in driver for host-side unit tests (moved under `lilypond-compiler/src/test/fixtures/standin/`), and add `androidTest` instrumented tests (run on the tablet) for the real compile benchmark, Point-and-Click, `-dno-point-and-click` hygiene and the > 64 KB stderr case.
- **Done when:** instrumented tests pass on the tablet and the app previews a real engraving (beams on `fis8[ e]`).
- **Verified results (2026-11-18):**
  - **`aapt2` `.gz` packaging fix (`lilypond-runtime.tgz`):** Android's `aapt2` automatically gunzips and strips any asset ending in `.gz` (`lilypond-runtime.tar.gz` -> `72.3 MB` uncompressed `lilypond-runtime.tar`), breaking `assets.open(...)` and inflating the APK. Renaming the asset to `lilypond-runtime.tgz` (`noCompress += "tgz"` + `keepDebugSymbols += "**/liblilypond.so"`) preserves the `15,203,627` B (`14.50 MiB`) archive untouched; combined with APK-deflated `liblilypond.so` (`5.29 MiB`), the total APK LilyPond payload is **`19.79 MiB`** (`< 50 MiB` budget).
  - **Tar `mtime` & header support (`LilyPondCompilerService.extractTarStream`):** Restores POSIX octal `mtime`s (`136..148`), USTAR `prefix`, and GNU `LongLink` records so `.go` bytecode files (`@1767225660`) remain strictly newer than `.scm` files (`@1767225600`) after on-device extraction, plus `extractTexteditUrisFromPdf` inflating Cairo 1.18 PDF 1.7 `FlateDecode` `/ObjStm` streams.
  - **Test suites (100% green):**
    - `./gradlew testDebugUnitTest`: **48/48 JVM unit tests passing** across `:lilypond-compiler` (`7`) and `:app` (`41`).
    - `./gradlew connectedDebugAndroidTest` on `emulator-5554` (`Pixel Tablet`, `untrusted_app` SELinux context): **8/8 instrumented tests passing** (`5` in `LilyPondCompilerInstrumentedTest` + `3` in `:app` including `LiveEngravingPreviewTest`).
    - **In-app `untrusted_app` benchmarks (`FrogPondBenchmark` logcat, all `< 3,000 ms`):** `blank` = `402 ms`, `solo-instrument` (`fis8[ e]`) = `304 ms`, `solo-plus-piano` = `408 ms`, `piano-grand-staff` = `996 ms`, `satb-choir` = `1,771 ms`, `string-quintet` = `1,870 ms`.
    - **Live app UI verification:** Installed `app-debug.apk` on `emulator-5554`, opened `Solo Instrument (solo-instrument.ly)` in the split-screen Workspace, and verified live `PdfRenderer` display of real GNU LilyPond 2.24.4 engraving (beams on `fis8[ e]`, `Allegretto`, `mf`, 12s MIDI loaded in `MediaPlayer`).
  - **Milestone 2 follow-up (`ABI=x86_64`):** Run `.github/workflows/lilypond-android.yml` (`stage=lilypond`, `abi=x86_64`) in CI whenever ready to populate `lilypond-compiler/src/main/jniLibs/x86_64/liblilypond.so` alongside `arm64-v8a`.

### Task 6: Point-and-Click on real output + Phase 4 Preview & Clean Export
- [x] Parse real `textedit://file:line:char:col` `/Link` annotations and `/QuadPoints` / `/Rect` bounding rectangles from Cairo PDF 1.4–1.7 files (including `FlateDecode`-compressed `/Type /ObjStm` object streams and multi-page `/Pages` trees) across all Android 11+ (`minSdk = 30`) devices (`PdfPointAndClickParser.kt`).
- [x] Upgrade `SheetMusicPreviewSupportingPane` to a multi-page, pinch- and button-zoomable (`100%`–`300%`) `PdfRenderer` viewer backed by a 48 MiB bounded `LruCache` (`PdfScorePreview.kt`) and notehead-over-slur area-aware hit-testing (`PdfHitTester`, `< 1 ms` per tap).
- [x] Wire isolated `-dno-point-and-click` clean export (`compileCleanExport` in `exports/<slug>/`, leaving the open preview's Point-and-Click PDF intact) with Android Storage Access Framework (`CreateDocument` for `.pdf` and `.midi`) and `FileProvider` Share Sheet (`Intent.ACTION_SEND`).
- **Done when:** tapping a notehead in the real PDF moves the editor caret to the right file/line/column.
- **Verified results (2026-11-18):**
  - **0-based `charIndex` -> 1-based `column` accuracy:** Confirmed in upstream `lily/source-file.cc` & `lily/cairo.cc` (`Input::get_counts`) that `textedit://file:line:char:col` writes 1-based `line` and 0-based `char`; `PdfPointAndClickParser` converts `column = charIndex + 1`, percent-decodes paths, relativizes `parts/*.ly` against `scoreDir` (`canonicalFile`), filters out LilyPond stdlib `init.ly` links, and resolves the musical token (`fis8`, `\tempo`, `<d f a>`, etc.) + measure number.
  - **Test suites (100% green):**
    - `./gradlew testDebugUnitTest`: **52/52 JVM unit tests passing** (`PdfPointAndClickParserTest`, `PdfHitTesterTest`, `LilyPondCompilerServiceTest`, `LilyPondSyntaxTest`, `MainScreenViewModelTest`).
    - `./gradlew connectedDebugAndroidTest` on `emulator-5554` (`Pixel Tablet`): **9/9 instrumented tests passing** (`6` in `LilyPondCompilerInstrumentedTest` including 2-page `\pageBreak` + `compileCleanExport`, and `3` in `:app` including `LiveEngravingPreviewTest` tapping the real engraved `fis8` notehead and verifying caret jump to `Ln 14, Col 18` + `100% -> 125% -> 100%` zoom).

---

## Risks to watch
- Guile bootstrap during cross-compilation (host/target version match, `.go` generation) is the most likely time sink.
- The first `stage=guile` CI run is long (estimate 30–60 min on a 2-vCPU private-repo runner: native host Guile build plus cross-compiling ~1,000 modules to `.go`). Later runs reuse the cached host Guile and the installed target Guile.
- Bionic differences (iconv/locale, missing symbols) in Guile and GLib; expect small patches.
- Binary size vs. the APK budget; GLib/Pango/Cairo are large. The full Guile runtime (`.scm` + `.go`) is several tens of MB uncompressed; plan to ship `.go`-only and prune unused modules (`guile-build-info.txt` records the real numbers).
- Each task's CI iteration is slow; keep scripts idempotent and cache the sysroot between runs.

---

## Model & Effort Recommendations by Checkpoint / Phase

Available options: **Gemini Argon 4 (`Low` / `Medium` / `High`)** and **Claude Opus 5.5 (`Low` / `Medium` / `High` / `Max`)**.

| Step / Milestone | Recommended Model & Tier | Rationale |
|---|---|---|
| **Checkpoint 2A CI Run & Emulator Verification** (push -> `stage=sysroot` -> `emulator-5554` smoke run) | **Gemini Argon 4 (`Medium`)** *(escalate to `High` only if CI hits a linker/configure failure)* | Primarily multi-tool orchestration (GitHub Actions browser trigger, artifact download, `adb` verification). |
| **Task 2 — Checkpoint 2B (`17-gettext-glib.sh` .. `23-pango.sh` + Cairo/Pango PDF Smoke)** | **Claude Opus 5.5 (`High`)** or **Gemini Argon 4 (`High`)** | Dense Meson cross-file properties (`glib` on Bionic), static `.pc` `Libs.private` link ordering, and FontConfig/Pango/Cairo static archive composition. |
| **Task 3 — GNU Guile 3.0.11 (`30-guile.sh`: Host `GUILE_FOR_BUILD` + Cross Bionic + `.go` Cache)** | **Claude Opus 5.5 (`High` / `Max`)** | Highest cross-compilation complexity in the project: porting Termux's Bionic `packages/guile` patchset, matching host/target `guild compile` bytecode, and ensuring zero `W^X` `execmem` faults. |
| **Task 4 — GNU LilyPond 2.24.4 (`40-lilypond.sh`: `stepmake`, `make bytecode`, `< 50 MB` Runtime Archive)** | **Claude Opus 5.5 (`High`)** or **Gemini Argon 4 (`High`)** | Non-standard `stepmake` build rules, cross `GUILE_FOR_BUILD` invocation during `make bytecode`, static link flag ordering, and font/asset size pruning. |
| **Task 5 — App Integration & Instrumented `androidTest` Benchmarks (+ `x86_64` CI Matrix)** | **Gemini Argon 4 (`High`)** *(or `Medium` for `x86_64` matrix rollout)* | Android/Kotlin/Gradle + `adb` + emulator/tablet instrumentation (`GUILE_LOAD_COMPILED_PATH`, `FONTCONFIG_FILE`, test fixture split). |
| **Task 6 + Phase 4 — Real PDF Point-and-Click (`androidx.pdf` / `PdfRendererPreV`), Zoom & SAF Export** | **Gemini Argon 4 (`High`)** | Modern Jetpack `androidx.pdf` (`getLinkContents()`), PDF-to-Compose viewport coordinate math, LRU bitmap caching, and live emulator UI verification. |
| **Phase 5 — Self-Correcting Gemini BYOK Assistant (Multimodal PDF/`.ly` + 3-Retry Loop + Diff View)** | **Gemini Argon 4 (`High`)** | Gemini multimodal (`application/pdf`) API integration, Jetpack `DataStore` + Android Keystore `AES/GCM/NoPadding`, and Compose diff state machines. |
| **Phase 6 — GitHub Cloud Sync (`FrogPondScores`: OAuth Device Flow + Atomic Git Trees + Rename)** | **Gemini Argon 4 (`Medium`)** for OAuth/REST; **Claude Opus 5.5 (`High`)** or **Gemini Argon 4 (`High`)** for atomic rename/tree edge cases | Straightforward REST/OAuth wiring paired with careful Git Trees API path-rename invariants. |

---

## Decision Record (Task 0 Deliverable — 2026-11-09)

### 1. Upstream GNU LilyPond Version & Cairo Backend
- **Chosen Version:** **GNU LilyPond 2.24.4 (Stable)**
  - **Source Tarball:** `https://lilypond.org/download/sources/v2.24/lilypond-2.24.4.tar.gz` (GitLab release tag [`v2.24.4`](https://gitlab.com/lilypond/lilypond/-/releases/v2.24.4)).
- **Cairo Backend Verification:**
  - `lily/cairo.cc` and `scm/lily/framework-cairo.scm` were introduced in the 2.23 development cycle (2.23.4–2.23.12) and are present in stable **LilyPond 2.24.4**.
  - In 2.24.4's `configure.ac`, `CAIRO_BACKEND` defaults to `no` unless explicitly enabled:
    ```autoconf
    CAIRO_BACKEND=no
    AC_ARG_ENABLE(cairo-backend,
      [AS_HELP_STRING([--enable-cairo-backend], [compile with Cairo backend support])],
      [CAIRO_BACKEND=$enableval])
    ```
  - Passing `./configure --enable-cairo-backend` compiles `lily/cairo.cc` against `libcairo >= 1.16.0` (`cairo-pdf.h`, `cairo-svg.h`, `cairo-ps.h`), enabling `lilypond -dbackend=cairo` to emit PDF, PNG, and SVG directly **without Ghostscript**.
  - Point-and-Click (`textedit://file:line:char:col`) hyperlinks are natively emitted by `lily/cairo.cc` into the PDF via `cairo_tag_begin(cr, CAIRO_TAG_LINK, ...)`.

### 2. GNU Guile Version, Host Bootstrap & Android `W^X` Compliance
- **Chosen Version:** **GNU Guile 3.0.11** (configured with `--disable-jit`, paired with LilyPond `./configure GUILE_FLAVOR=guile-3.0`).
  - **Source Tarball:** `https://ftpmirror.gnu.org/gnu/guile/guile-3.0.11.tar.xz`
  - **Reference Recipe & Bionic Patches:** [`termux/termux-packages/tree/master/packages/guile`](https://github.com/termux/termux-packages/tree/master/packages/guile)
- **Rationale:**
  1. **Proven Android Bionic Patchset:** `termux-packages` actively maintains patches and configure overrides for Guile 3.0.11 against Android NDK / Bionic (`TERMUX_PKG_HOSTBUILD=true`, `malloc.h` shim, `libandroid-spawn` / `posix_spawn` handling, and GNU `libiconv` linkage).
  2. **Android 11+ `W^X` / SELinux Safety (`--disable-jit`):** Passing `--disable-jit` disables `liblightening` native machine-code generation so Guile executes strictly on its bytecode VM interpreter (`libguile/vm.c`), guaranteeing zero anonymous `PROT_WRITE | PROT_EXEC` (`execmem`) violations on Android 11+.
  3. **Host-Build Bootstrap (`GUILE_FOR_BUILD`) & Pre-compiled `.go` Bytecode:**
     - During Task 3, the GitHub Actions `x86_64` runner first builds native host `guile-3.0.11` (`--prefix=$HOST_PREFIX --disable-jit`) and sets `GUILE_FOR_BUILD=$HOST_PREFIX/bin/guile`.
     - During Task 4, we run `make bytecode && make install-bytecode` so all LilyPond `.scm` files are pre-compiled into `.go` bytecode files under `lib/lilypond/2.24.4/ccache/` and shipped in `lilypond-runtime.tar.gz` (loaded via `GUILE_LOAD_COMPILED_PATH` with `GUILE_AUTO_COMPILE=0` at runtime).
  4. **Encoding / `LATIN1` Bionic Pitfall Mitigation:** Guile on Bionic fails at startup with `In procedure open_iconv_descriptors: invalid or unknown character encoding LATIN1` if built against Bionic's minimal built-in `iconv`. Both `libunistring` and `guile` MUST be built against standalone GNU **`libiconv`** (`--with-libiconv-prefix=$SYSROOT`).

### 3. Static vs. Shared Dependency Linking Strategy
- **Chosen Strategy:** **Static archive (`.a`) dependency sysroot linked into a single self-contained PIE `liblilypond.so` executable.**
- **Rationale:**
  1. **Android Packaging Constraint (`aapt2`):** Android's APK packager extracts only files matching `lib*.so` into `nativeLibraryDir`; it strips or rejects versioned shared library symlinks (`libguile-3.0.so.1`, `libcairo.so.2`). Dynamic linking across 15+ libraries would require rewriting every library's `SONAME` and `DT_NEEDED` entry via `patchelf` and managing `LD_LIBRARY_PATH`.
  2. **Dead-Code Elimination & Size Budget:** Building all sysroot libraries (`gmp`, `unistring`, `ffi`, `iconv`, `gc`, `expat`, `z`, `png`, `freetype`, `harfbuzz`, `fontconfig`, `pixman-1`, `cairo`, `glib-2.0`, `intl`, `pango-1.0`, `pangocairo-1.0`, `pangoft2-1.0`, `guile-3.0`) with `--enable-static --disable-shared -fPIC -ffunction-sections -fdata-sections` (or `-Ddefault_library=static` for Meson packages: `glib`, `pango`, `cairo`, `harfbuzz`, `freetype`, `pixman`) and linking `liblilypond.so` with `-Wl,--gc-sections -Wl,-z,max-page-size=16384` followed by `llvm-strip --strip-unneeded` drops all unused GLib/Pango/Cairo symbols, keeping `liblilypond.so` to a single 16 KB page-aligned binary in `jniLibs/<abi>/liblilypond.so` that depends only on Android NDK system libraries (`libc.so`, `libm.so`, `libdl.so`, `liblog.so`, `libc++_shared.so` or `-static-libstdc++`).

### 4. Target ABI Rollout Strategy
- **Milestone 1 (Tasks 1–5): `arm64-v8a` (`aarch64-linux-android30`) first.**
  - Cuts CI build wall-clock time in half while iterating on the 15-library sysroot, Guile bootstrap, and LilyPond packaging, and runs natively on the connected **Samsung Galaxy Tab S8 Ultra (`R52T209LR3D`)** as well as all modern ARM64 Android tablets, foldables, phones, and ARM Googlebooks.
- **Milestone 2 (Follow-up after Task 5 verification): Add `x86_64` (`x86_64-linux-android30`) to the CI matrix.**
  - Uses the exact same build scripts in `.github/workflows/lilypond-android.yml` with `ABI=x86_64` (`TARGET_TRIPLE=x86_64-linux-android30`) to populate `jniLibs/x86_64/liblilypond.so` for Intel/AMD Googlebooks, Chromebooks, and `x86_64` Android emulators.

### 5. Runtime Environment & Asset Layout Contract (`lilypond-runtime.tar.gz`)
- Extracted once per version under `context.filesDir/lilypond-runtime/`:
  - `share/lilypond/2.24.4/{ly,scm,ps,fonts/otf,fonts/svg}/` — upstream LilyPond `.ly` includes, `.scm` modules, and **Emmentaler** + TeX Gyre (New Century Schoolbook / Nimbus) OTF fonts.
  - `lib/lilypond/2.24.4/ccache/` — pre-compiled Guile `.go` bytecode for LilyPond's `.scm` files.
  - `share/guile/3.0/` & `lib/guile/3.0/ccache/` — Guile 3.0 standard library `.scm` and pre-compiled `.go` files.
  - `etc/fonts/fonts.conf` — self-contained FontConfig configuration pointing `<dir>` at `$RUNTIME_DIR/share/lilypond/2.24.4/fonts/otf` and `<cachedir>` at `$FILES_DIR/fontconfig-cache`.
- Environment variables set by `LilyPondCompilerService` before spawning `liblilypond.so`:
  - `LILYPOND_DATADIR=$RUNTIME_DIR/share/lilypond/2.24.4`
  - `GUILE_LOAD_PATH=$RUNTIME_DIR/share/lilypond/2.24.4/scm:$RUNTIME_DIR/share/guile/3.0`
  - `GUILE_LOAD_COMPILED_PATH=$RUNTIME_DIR/lib/lilypond/2.24.4/ccache:$RUNTIME_DIR/lib/guile/3.0/ccache`
  - `GUILE_AUTO_COMPILE=0`
  - `FONTCONFIG_FILE=$RUNTIME_DIR/etc/fonts/fonts.conf`
  - `FONTCONFIG_PATH=$RUNTIME_DIR/etc/fonts`
  - `XDG_CACHE_HOME=$FILES_DIR/cache` and `HOME=$FILES_DIR`

