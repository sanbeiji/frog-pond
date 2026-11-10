# Plan: Replace the stand-in compiler with real GNU LilyPond (Android NDK build)

**Date:** 2026-11-09
**Status:** Task 0 complete; Task 1 scripts & workflow committed (`d10bca8`), awaiting `git push` + tablet verification.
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
- **Progress (2026-11-09):**
  - Created `.github/workflows/lilypond-android.yml` (`ubuntu-24.04` x86_64 runner, Android NDK `r27c`, sysroot/host/source cache, `workflow_dispatch` + `push` trigger).
  - Created `scripts/lilypond-android/common.sh`, `scripts/lilypond-android/00-ndk-smoke-test.sh` (compiles Bionic `<sys/system_properties.h>` smoke test + verifies `/system/bin/linker64` and `0x4000` 16 KB LOAD alignment via `llvm-readelf`), `scripts/lilypond-android/build-all.sh`, `scripts/lilypond-android/verify-smoke-on-device.sh`, and `scripts/lilypond-android/README.md`.
  - Preserved the Zig C++ stand-in driver build in `scripts/build-standin-driver.sh` (`scripts/build-lilypond-ndk.sh --standin`) for JVM host unit tests.
  - **Next step to close Task 1:** Push `main` to GitHub (triggers the `smoke` workflow automatically), download the `lilypond-android-arm64-v8a-smoke` artifact, and run `ndk-smoke-test` on the connected Galaxy Tab S8 Ultra.

### Task 2: Dependency sysroot (one script and smoke test per library, may be split across sessions)
Build order: GMP, libunistring, libffi, libiconv (if bionic needs it), bdwgc (libgc), expat, zlib/libpng, FreeType, HarfBuzz, FontConfig, Pixman, Cairo, GLib (+ gettext as needed), Pango.
- **Deliverable:** `sysroot/arm64-v8a/{lib,include}` as a CI artifact.
- **Done when:** a small test program links Cairo and writes a one-page PDF on the device.
- Watch: FontConfig needs a writable cache dir and its own `fonts.conf` (set `FONTCONFIG_FILE`, `XDG_CACHE_HOME`/`HOME` to app storage).

### Task 3: Guile (host and target)
- [ ] Build **host Guile** (same version as target; the ARM64 CI/host can build it natively for the build machine) and **cross Guile** for Android.
- [ ] Pre-compile `.go` files; ship them with the runtime data (`GUILE_LOAD_COMPILED_PATH`).
- **Done when:** on the tablet, `guile -c '(display (+ 1 2))'` prints `3` and loads a precompiled module.

### Task 4: LilyPond itself
- [ ] Configure/make LilyPond with docs, Python tooling and Ghostscript disabled; install to a staging dir; strip (`llvm-strip --strip-unneeded`).
- [ ] Package runtime data (`scm/`, `ly/`, `ps/` if needed, Emmentaler + a text font) into `lilypond-runtime.tar.gz`; check size against the budget (< 50 MB compressed download, < 120 MB installed).
- **Done when:** `lilypond -dbackend=cairo` compiles each of the 6 starter templates to a PDF + MIDI on the tablet in < 3 s (the design plan's benchmark).

### Task 5: Integrate into the app
- [ ] Drop the real binary into `lilypond-compiler/src/main/jniLibs/arm64-v8a/liblilypond.so` and the new archive into `assets/`.
- [ ] Update `LilyPondCompilerService` environment: `LILYPOND_DATADIR`, `GUILE_LOAD_PATH`, `GUILE_LOAD_COMPILED_PATH`, `FONTCONFIG_FILE`, writable `HOME`/`XDG_CACHE_HOME`; keep the 15 s timeout and log-file redirect.
- [ ] **Test strategy change:** the real binary links bionic and cannot run in JVM unit tests on the glibc/musl host. Keep the stand-in driver for host-side unit tests (rename it as a test fixture), and add `androidTest` instrumented tests (run on the tablet) for the real compile benchmark, Point-and-Click, `-dno-point-and-click` hygiene and the > 64 KB stderr case.
- **Done when:** instrumented tests pass on the tablet and the app previews a real engraving (beams on `fis8[ e]`).

### Task 6: Point-and-Click on real output (touches Phase 4)
- Real LilyPond embeds `textedit://file:line:char:col` links in the PDF; the stand-in wrote a `.notes.tsv` side file instead. The app currently hit-tests with that TSV.
- Android's platform `PdfRenderer` only exposes link rectangles from API 35, while `minSdk = 30`. Options: Jetpack `androidx.pdf` (`PdfRendererPreV`) or parse link annotations from the PDF ourselves.
- **Done when:** tapping a notehead in the real PDF moves the editor caret to the right file/line/column.

---

## Risks to watch
- Guile bootstrap during cross-compilation (host/target version match, `.go` generation) is the most likely time sink.
- Bionic differences (iconv/locale, missing symbols) in Guile and GLib; expect small patches.
- Binary size vs. the APK budget; GLib/Pango/Cairo are large.
- Each task's CI iteration is slow; keep scripts idempotent and cache the sysroot between runs.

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

