# Handoff Brief: Android 11+ (`minSdk = 30`) & Jetpack Modernization Pass

**Date:** 2026-11-09  
**Baseline:** `minSdk = 30` (Android 11+), `compileSdk = 37` / `targetSdk = 37`, AGP `9.1.0`, Kotlin `2.3.20`, Compose `1.13.0-rc01`, Navigation 3 `1.2.1`  
**Status:** Audited & ready for implementation (no source code changed yet)

---

## 1. Context & Architectural Invariants (Do Not Change)

FrogPond targets **Android 11+ (`minSdk = 30`)** across phones, foldables, tablets, and Googlebooks. During the 2026-11-09 codebase and build review, we verified which mechanisms are already optimal for Android 11+ and **must be preserved** to avoid regressions:

1. **Keep `packaging.jniLibs.useLegacyPackaging = true` in `:app` and `:lilypond-compiler`:**
   - Android's SELinux `W^X` enforcement applies across Android 11–17 (`API 30–37`) and blocks `execve()` from writable `context.filesDir`.
   - Compressed/in-APK `.so` loading (`useLegacyPackaging = false`) only works for JNI shared libraries mapped via `dlopen()` into the *same* process—not standalone executables launched via `ProcessBuilder`. Keeping `useLegacyPackaging = true` ensures `PackageManager` extracts `liblilypond.so` to read-only `applicationInfo.nativeLibraryDir` with `+x` permissions while preserving `0 MB` idle compiler RAM.
2. **Keep Platform `android.media.MediaPlayer` Over Jetpack `Media3` for MIDI:**
   - Jetpack `Media3` (`ExoPlayer`) does not bundle a zero-footprint Standard MIDI synthesizer out of the box, whereas Android 11+'s platform `MediaPlayer` synthesizes `.midi` natively with `0 KB` APK overhead. Refactor its lifecycle out of the Composable rather than replacing it with `Media3`.
3. **Keep `Build.VERSION.SDK_INT >= Build.VERSION_CODES.S` in `Theme.kt`:**
   - `minSdk = 30` is Android 11 (`R`), while Material You dynamic color (`dynamicDarkColorScheme` / `dynamicLightColorScheme`) requires Android 12 (`S`, API 31).
4. **Keep Navigation 3 & Compose 1.13 Adaptive Primitives:**
   - `ComponentActivity` + `enableEdgeToEdge()`, `androidx.navigation3` custom multi-pane `SceneStrategy` implementations (`FrogPondListDetailSceneStrategy`, `FrogPondWorkspaceSceneStrategy`), `NavigationSuiteScaffold`, and Compose `1.13` `mediaQuery`, `Grid`, and `FlexBox` are already lean and free of legacy `Fragment`/`AppCompat` dependencies.

---

## 2. Prioritized Implementation Tasks

### Task 1: Eliminate Subprocess Pipe Buffer Deadlock in `LilyPondCompilerService`
- **Target file:** `lilypond-compiler/src/main/kotlin/com/frogpond/compiler/LilyPondCompilerService.kt` (lines 217–254)
- **Root cause:** `process.waitFor(timeoutSeconds, TimeUnit.SECONDS)` is called *before* reading `process.inputStream`. On Linux/Android, OS pipe buffers default to `64 KB`. If `liblilypond.so` emits `> 64 KB` of verbose warnings or Scheme tracebacks on merged `stdout`/`stderr`, the child process blocks on `write()` until the 15-second timeout forcibly kills it.
- **Implementation:**
  1. Redirect merged process output directly to a file (e.g., `File(scoreDir, "$scoreSlug.compile.log")`) using `ProcessBuilder.Redirect.to(logFile)` before calling `pb.start()`.
  2. Call `process.waitFor(timeoutSeconds, TimeUnit.SECONDS)` (killing with `destroyForcibly()` on timeout).
  3. Read `outputText = if (logFile.isFile) logFile.readText() else ""` after exit and delete (or overwrite on next run) the temporary log file.
- **Test coverage:** Add a test case in `lilypond-compiler/src/test/kotlin/com/frogpond/compiler/LilyPondCompilerServiceTest.kt` verifying large stderr output completes cleanly without stalling `waitFor`.

---

### Task 2: Remove `runBlocking`, Cache Regexes, Debounce Validation & Prune Template Dead Code
- **Target files:**
  - `app/src/main/kotlin/com/frogpond/editor/data/DataRepository.kt`
  - `app/src/main/kotlin/com/frogpond/editor/ui/main/MainScreenViewModel.kt`
  - `app/src/main/kotlin/com/frogpond/editor/ui/main/MainScreen.kt`
  - `app/src/test/kotlin/com/frogpond/editor/ui/main/MainScreenViewModelTest.kt`
  - `app/src/androidTest/kotlin/com/frogpond/editor/ui/main/MainScreenTest.kt`
- **Root causes:**
  1. `DefaultDataRepository.updateScoreSource` runs `validateLilyPondSyntax` and `extractNoteBoxes` synchronously on the UI thread on **every keystroke**.
  2. `extractNoteBoxes` instantiates `Regex("""\b([a-g](?:is|es)?[',]*\d*\.?)""")` on every call, and `createScoreFromTemplate` instantiates `Regex("[^a-z0-9]+")` on every call.
  3. `DefaultDataRepository.compileScore` wraps `compileScoreAsync` in `runBlocking { ... }`, creating an ANR hazard if invoked on the main thread.
  4. Leftover project-template scaffolding (`DataRepository.data: Flow<List<String>>`, `MainScreenUiState` / `uiState` in `MainScreenViewModel`, `internal fun MainScreen(data: List<String>)`, and `Greeting` at the bottom of `MainScreen.kt`) duplicates `scores: StateFlow<List<ScoreProject>>`.
- **Implementation:**
  1. Hoist `NOTE_REGEX` and `SLUG_SANITIZE_REGEX` to `private val` constants inside `DefaultDataRepository.Companion`.
  2. Remove synchronous `compileScore()` and `runBlocking`, keeping `suspend fun compileScore(scoreId: String, enablePointAndClick: Boolean = true): ScoreProject?` as the single compilation API.
  3. Keep raw text updates immediate in `updateScoreSource`, and debounce `validateLilyPondSyntax` + fallback `extractNoteBoxes` (e.g., `300 ms` on `Dispatchers.Default` in `MainScreenViewModel`, aligned with the planned `1,000 ms` local disk auto-save).
  4. Remove `data: Flow<List<String>>`, `MainScreenUiState` (or back it directly with `List<ScoreProject>`), `MainScreen(data: List<String>)`, and `Greeting`, and update `MainScreenViewModelTest.kt` + `MainScreenTest.kt` to test `ScoreLibraryListPane` / `scores` directly.

---

### Task 3: Build, Manifest, Material3 `SliderState` & 16 KB Page-Size Modernization
- **Target files:**
  - `app/src/main/AndroidManifest.xml` (line 7)
  - `lilypond-compiler/src/main/AndroidManifest.xml` (line 3)
  - `app/build.gradle.kts` (line 9)
  - `lilypond-compiler/build.gradle.kts` (line 8)
  - `scripts/build-lilypond-ndk.sh` (lines 25–32) & `lilypond-compiler/src/main/jniLibs/x86_64/liblilypond.so`
  - `app/src/main/kotlin/com/frogpond/editor/ui/main/MainScreen.kt` (line 989)
  - `gradlew`
- **Implementation:**
  1. **Fix AGP 9.1 Manifest Warning:** Remove `android:extractNativeLibs="true"` from both `app/src/main/AndroidManifest.xml` and `lilypond-compiler/src/main/AndroidManifest.xml`. `packaging.jniLibs.useLegacyPackaging = true` in both `build.gradle.kts` files is AGP's authoritative setting and automatically injects `android:extractNativeLibs="true"` into the merged manifest without emitting warnings.
  2. **Adopt AGP 9 Minor API `compileSdk` DSL:** Replace `compileSdk = 37` in both modules with:
     ```kotlin
     compileSdk {
       version = release(37) {
         minorApiLevel = 0
       }
     }
     ```
     so Gradle resolves `platforms;android-37.0` cleanly on fresh environments without failing to match hash string `'android-37'`.
  3. **Align `x86_64/liblilypond.so` to 16 KB Memory Pages:** `objdump -p` confirmed `arm64-v8a/liblilypond.so` has `LOAD align 2**16` (`64 KB`), whereas `x86_64/liblilypond.so` currently has `LOAD align 2**12` (`4 KB`). Pass `-Wl,-z,max-page-size=16384` (or `-Wl,-z,max-page-size=65536`) to both Zig compile targets in `scripts/build-lilypond-ndk.sh` and rebuild `jniLibs/` so both ABIs satisfy Android 15–17 (`targetSdk = 37`) 16 KB page-size enforcement.
  4. **Migrate Material3 `Slider` to `SliderState`:** Replace the deprecated `Slider(value = midiProgress, onValueChange = ...)` call at `MainScreen.kt:989` with Material3 1.5's `SliderState` overload to eliminate the Kotlin compiler deprecation warning.
  5. **Restore `gradlew` Executable Bit:** Run `chmod +x gradlew` (`git update-index --chmod=+x gradlew`) so `./gradlew` executes directly without `bash gradlew`.

---

### Task 4: Extract Preview / MIDI State Holders & Adopt Jetpack `androidx.pdf` (Phase 4 Bridge)
- **Target files:**
  - `gradle/libs.versions.toml` & `app/build.gradle.kts`
  - `app/src/main/kotlin/com/frogpond/editor/ui/main/MainScreen.kt` (split preview/player controllers out of the 1,405-line file)
- **Why Android 11+ (`minSdk = 30`) unlocks this cleanly:**
  - Jetpack's `androidx.pdf` (`PdfRendererPreV`) backports Android 15 (`API 35`) PDF capabilities—including `getLinkContents()` for reading embedded `textedit://` URI link bounds directly from PDF pages—specifically down to **API 30 (Android 11+)**.
- **Implementation:**
  1. Extract `MediaPlayer` MIDI playback management and PDF page rendering out of `SheetMusicPreviewSupportingPane` into dedicated, lifecycle-aware state holders.
  2. Bound bitmap allocations to viewport dimensions with an LRU page cache (or integrate `androidx.pdf` viewer/document APIs) to stay well within the `< 150 MB` idle / `< 350 MB` peak memory guardrail on multi-window Googlebooks.

---

### Task 5: Standardize Phase 5/6 Secret Storage on Jetpack `DataStore` + Keystore
- **Target file:** `plans/frogpond-design-plan.md` (lines 18 and 79)
- **Implementation:** Remove references to `EncryptedSharedPreferences` (`androidx.security:security-crypto`, which is deprecated) and specify **Jetpack `DataStore` + Android Keystore (`AES/GCM/NoPadding` or Tink)** exclusively for storing Gemini BYOK API keys and GitHub OAuth/PAT tokens.

---

## 3. Verification Checklist

1. **Unit & Benchmark Suite:** `./gradlew test` passes (including `< 3,000 ms` native compile benchmark across all 6 starter templates, Point-and-Click annotation check, `-dno-point-and-click` export hygiene check, and `> 64 KB` stderr non-deadlock test).
2. **Clean Assemble & Merged Manifest Check:** `./gradlew :app:assembleDebug` succeeds with **zero** manifest warnings and **zero** Kotlin deprecation warnings; verify `liblilypond.so` is still extracted to `nativeLibraryDir` with `+x` permissions at install time.
3. **16 KB Page-Size Verification:**
   ```bash
   objdump -p lilypond-compiler/src/main/jniLibs/arm64-v8a/liblilypond.so | grep -A1 LOAD
   objdump -p lilypond-compiler/src/main/jniLibs/x86_64/liblilypond.so | grep -A1 LOAD
   ```
   Confirm all `LOAD` segments on both ABIs show alignment `>= 2**14` (`16 KB`).
4. **Device & Tablet Emulator Smoke Test:**
   - Install and verify two-/three-pane workspace compilation and MIDI playback on `medium_tablet` (`emulator-5554`) and on the connected physical Android device (once USB debugging is authorized via `adb devices -l`).
