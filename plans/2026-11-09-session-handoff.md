# FrogPond Session Handoff Brief (2026-11-09 Evening)

**Last Updated:** 2026-11-09
**Branch:** `main`
**Active Plan:** [`plans/2026-11-09-upstream-lilypond-crossbuild.md`](./2026-11-09-upstream-lilypond-crossbuild.md) (Master design plan: [`plans/frogpond-design-plan.md`](./frogpond-design-plan.md))

---

## 1. Current Project Status

### Completed & Verified on Hardware (`Samsung Galaxy Tab S8 Ultra`, `SM_X900`)
- **Phase 1 (Foundation & Multi-Module Architecture):**
  - `:app` and `:lilypond-compiler` modules on **AGP 9.1.0**, **Kotlin 2.2.10**, `compileSdk = 37 (minorApiLevel = 0)`, `minSdk = 30` (Android 11+).
  - Jetpack Compose BOM `2026.03.00` (Compose UI `1.13.x`, Material 3 `1.5.x`), Navigation 3 `1.1.0-rc01`, Koin `4.2.0`, Coroutines `1.10.2`.
  - Custom Navigation 3 multi-pane scenes (`FrogPondListDetailSceneStrategy`, `FrogPondWorkspaceSceneStrategy`) and Compose 1.13 `mediaQuery`, `Grid`, and `FlexBox` layouts.
- **Phase 2 (Native Compiler Subprocess Contract & Stand-In Driver):**
  - `LilyPondCompilerService` executes `liblilypond.so` directly from `applicationInfo.nativeLibraryDir` (`useLegacyPackaging = true`) for Android 11+ `W^X` / SELinux compliance.
  - Redirects combined stdout/stderr directly to `<slug>.compile.log` via `ProcessBuilder.Redirect.to(logFile)` before `waitFor(15, TimeUnit.SECONDS)` so verbose (>64 KB) compiler output never deadlocks on OS pipe buffers.
  - Native `liblilypond.so` binaries (`arm64-v8a` and `x86_64`) are linked with `-Wl,-z,max-page-size=16384` (16 KB page alignment verified via `objdump -p` / `llvm-readelf`).
- **Phase 3 (Syntax-Highlighted Editor & Local-First Score Storage) + Android 11/Jetpack Modernization (`67b6164`):**
  - **Syntax Tokenizer & Validator (`LilyPondSyntax.kt`):** Single-pass `LilyPondTokenizer` and brace/comment/Scheme-aware `LilyPondSyntaxValidator`.
  - **Compose 1.13 State-Based Editor (`CodeEditor.kt`, `WorkspaceEditorPane.kt`):** Built on non-deprecated `BasicTextField(state = TextFieldState, outputTransformation = OutputTransformation, ...)` with synchronized line-number gutter, diagnostic underlines, Point-and-Click line scrolling, and caret-aware `QuickSymbol` insertion.
  - **Debounced Validation & Auto-Save (`MainScreenViewModel.kt`, `ScoreStorage.kt`):** Immediate UI text state updates, `300 ms` debounced syntax validation on `Dispatchers.Default`, `1,000 ms` debounced atomic disk auto-save on `Dispatchers.IO`, and immediate `flushPendingSaves()` on `Lifecycle.Event.ON_PAUSE` and `Ctrl+S`.
  - **Test Suite:** All **45 unit tests** (`:lilypond-compiler:testDebugUnitTest` and `:app:testDebugUnitTest`) and `:app:assembleDebug` pass with **zero compiler or manifest warnings**.

---

## 2. Active Workstream: Upstream GNU LilyPond 2.24.4 NDK Cross-Build

Detailed task breakdown and Decision Record live in [`plans/2026-11-09-upstream-lilypond-crossbuild.md`](./2026-11-09-upstream-lilypond-crossbuild.md).

| Task | Status | Summary |
|---|---|---|
| **Task 0: Research & Decision Record** | **Done (`acf9bad`)** | Confirmed stable **GNU LilyPond 2.24.4** (`lilypond-2.24.4.tar.gz`) includes `lily/cairo.cc` (`-dbackend=cairo`) when configured with `--enable-cairo-backend`. Selected **GNU Guile 3.0.11** with `--disable-jit` + `GUILE_FLAVOR=guile-3.0` (using Termux's `packages/guile` Bionic patchset + `GUILE_FOR_BUILD` host bootstrap and GNU `libiconv` to avoid Bionic's `LATIN1` encoding failure). Selected static `.a` sysroot linking into a single 16 KB aligned `liblilypond.so`. |
| **Task 1: Build Infrastructure & NDK Smoke Test** | **Scripts & CI Committed (`bcd6815`), Verify Artifact Next** | Added `.github/workflows/lilypond-android.yml` and `scripts/lilypond-android/{common.sh,00-ndk-smoke-test.sh,build-all.sh,verify-smoke-on-device.sh,README.md}`. Preserved stand-in C++ driver build in `scripts/build-standin-driver.sh`. |
| **Task 2: Dependency Sysroot (`10`..`23`)** | **Next Up** | Implement `10-gmp.sh` through `23-pango.sh` under `scripts/lilypond-android/` producing static `.a` libraries into `build/lilypond-android/sysroot/<abi>` + Cairo one-page PDF smoke test. |
| **Task 3: Guile (Host + Target)** | Pending | Implement `30-guile.sh` (host `guile-3.0.11` for `GUILE_FOR_BUILD` + cross `libguile-3.0.a` with `--disable-jit` and `.go` precompilation). |
| **Task 4: LilyPond 2.24.4** | Pending | Implement `40-lilypond.sh` (`--enable-cairo-backend`, `make bytecode && make install-bytecode`, package `lilypond-runtime.tar.gz` with Emmentaler & TeX Gyre OTF fonts). |
| **Task 5: App Integration** | Pending | Wire `LILYPOND_DATADIR`, `GUILE_LOAD_PATH`, `GUILE_LOAD_COMPILED_PATH`, `FONTCONFIG_FILE` in `LilyPondCompilerService.kt` and add on-device `androidTest` benchmarks. |
| **Task 6: Real PDF Point-and-Click** | Pending | Parse `textedit://file:line:char:col` PDF link annotations emitted by `lily/cairo.cc` (`CAIRO_TAG_LINK`) and connect to Phase 4's zoomable PDF viewer. |

---

## 3. Exact Steps to Resume Tomorrow Morning

1. **Pull latest `main`:**
   ```bash
   git pull origin main
   ```
2. **Close out Task 1 verification:**
   - Check the GitHub Actions run for **LilyPond Android NDK Build (`arm64-v8a / smoke`)** triggered by commit `bcd6815`.
   - Download the `lilypond-android-arm64-v8a-smoke` artifact (or, if working on an `x86_64` Linux machine or Docker, you can also run `./scripts/lilypond-android/build-all.sh smoke` locally).
   - Run the smoke test binary on a connected Android device/emulator:
     ```bash
     ./scripts/lilypond-android/verify-smoke-on-device.sh path/to/ndk-smoke-test
     ```
   - Mark Task 1 `[x]` complete in [`plans/2026-11-09-upstream-lilypond-crossbuild.md`](./2026-11-09-upstream-lilypond-crossbuild.md).
3. **Start Task 2 (Dependency Sysroot):**
   - Implement the per-library scripts (`10-gmp.sh` .. `23-pango.sh`) in `scripts/lilypond-android/` and run `./scripts/lilypond-android/build-all.sh sysroot` (locally on `x86_64` Linux/Docker or via GitHub Actions `stage=sysroot`).

---

## 4. Machine Portability Notes

### If resuming on an `x86_64` Machine (Linux, macOS, or Windows x64)
- **Gradle & Android SDK:** Standard `./gradlew testDebugUnitTest assembleDebug` works out of the box with a normal Android SDK (`ANDROID_HOME`); no custom `aapt2` override is needed.
- **Android Emulator:** Hardware-accelerated `x86_64` Android Virtual Devices (Pixel Tablet / Desktop AVD, API 30–35) work natively.
- **NDK Cross-Build (`scripts/lilypond-android/`):**
  - On **`x86_64` Linux** (or inside `docker build -f docker/lilypond-ndk/Dockerfile .` on macOS/Windows with Docker Desktop), `scripts/lilypond-android/build-all.sh` runs **locally and natively** without waiting on GitHub Actions!
  - You can also still use `.github/workflows/lilypond-android.yml` on GitHub Actions.

### If resuming on the ARM64 Laptop (Snapdragon X Elite Windows + WSL2 `aarch64`)
- Keep `~/.gradle/gradle.properties` with the `scripts/aapt2` wrapper (`android.aapt2FromMavenOverride=/home/joelewis/Code/frog-pond/scripts/aapt2`) and `org.gradle.java.home=/home/joelewis/.local/jdk-17`.
- Run NDK cross-builds via `.github/workflows/lilypond-android.yml` on GitHub Actions (`x86_64` runner) and verify on the USB-connected Galaxy Tab S8 Ultra (`R52T209LR3D`).
