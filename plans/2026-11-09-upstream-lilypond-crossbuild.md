# Plan: Replace the stand-in compiler with real GNU LilyPond (Android NDK build)

**Date:** 2026-11-09
**Status:** Planned, no code written. Start at Task 0.
**Why:** `lilypond-compiler/native/lilypond_cairo_driver.cpp` (the current `liblilypond.so`) is a small C++ stand-in. It draws notes/stems/barlines only: no beaming (`[ ]` is ignored), slurs, ties, dynamics, key signatures or chords, and its MIDI/PDF are approximations. The app architecture (subprocess contract, asset unpacker, diagnostics parsing, Point-and-Click) was built so the real binary can drop into the same slot.

Each task below is self-contained: it states its deliverable and how to know it is done, so work can stop and resume (or change models) between tasks. **Update the checkbox and the "Findings" notes under a task when finishing it.**

---

## Corrections to earlier assumptions (verify in Task 0)

| Earlier claim (design plan / README) | What a web search found | Confidence |
|---|---|---|
| "Proven `termux-packages` recipes exist for LilyPond" | No Termux LilyPond package was found, only a Guile recipe (`packages/guile`, 3.0.x, uses a host-build step). LilyPond-on-Termux, if it works, is likely via manual builds or PRoot. | Medium: the search summary hedged; confirm by looking at the termux-packages repo directly. |
| "LilyPond 2.24+ with `-dbackend=cairo`" | The Cairo backend appears to be a **2.25.x development-series** feature, not in stable 2.24. | Medium: confirm against lilypond.org release notes. |
| Guile version | 2.24 builds against Guile 2.2 (and 3.0 with `GUILE_FLAVOR`); 2.25.x leans Guile 3. Cross-compiling needs a **host Guile of the identical version** to run `guild compile` during the build. | Medium. |

If the Cairo backend is dev-only, the choice is between (a) 2.25.x dev with Cairo (no Ghostscript, matches the size budget) or (b) stable 2.24 with its PostScript backend, which needs Ghostscript (large, hard to cross-compile). The design plan's "no Ghostscript, under 50 MB" guardrails point to (a).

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
- [ ] Confirm which LilyPond version has `-dbackend=cairo` and what Guile it needs (lilypond.org NEWS / source `configure.ac`).
- [ ] Check whether anyone has already built LilyPond for Android/bionic (search GitHub, termux-packages issues/PRs, other Android LilyPond apps) and reuse their patches.
- [ ] Decide: LilyPond version, Guile version (disable Guile's JIT with `--disable-jit` if W^X is a concern), shared vs static dependency linking, and whether the first milestone ships `arm64-v8a` only (covers the Galaxy Tab; `x86_64` can follow).
- **Deliverable:** a "Decision record" section appended to this file (versions, rationale, links).
- **Done when:** every row of the corrections table above is marked confirmed or refuted.

### Task 1: Build infrastructure
- [ ] Add `.github/workflows/lilypond-android.yml` (x86_64 runner, Android NDK r27c, `workflow_dispatch`), producing artifacts per ABI.
- [ ] Replace the placeholder `docker/lilypond-ndk/Dockerfile` / `scripts/build-lilypond-ndk.sh` with a layout of one script per dependency under `scripts/lilypond-android/`, each emitting into a shared sysroot and each with a smoke test.
- **Deliverable:** a workflow run that builds a trivial C program for `aarch64-linux-android` (API 30) and uploads it.
- **Done when:** the artifact downloads and `adb shell` runs it on the tablet from an app-owned dir that allows exec (or via a debug build's `nativeLibraryDir`).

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
