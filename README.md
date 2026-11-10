# FrogPond

**FrogPond** is an offline-first, native **GNU LilyPond** sheet music authoring studio for Android (`minSdk = 30`, Android 11+), purpose-built for large-screen devices—including **Googlebooks**, tablets, and foldables—while scaling down cleanly to compact phones.

It pairs an adaptive multi-pane Jetpack Compose workspace with an isolated native LilyPond compiler (`:lilypond-compiler`) that generates engraved vector PDFs, interactive **Point-and-Click** notehead mappings, and multi-track MIDI files locally on-device.

---

## Project Goals

1. **100% Offline Core Authoring Parity**
   - Creating scores from starter templates, editing `.ly` source files (including multi-file scores using `parts/*.ly` via `\include`), compiling to PDF and MIDI in **< 3 seconds**, navigating via Point-and-Click, and playing back synthesized MIDI must work completely offline (Airplane Mode).
   - Connected features—the **Gemini AI composition assistant** and **GitHub (`FrogPondScores`) synchronization**—are optional and degrade gracefully when offline.
2. **Desktop-Class Adaptive Ergonomics on Googlebooks & Tablets**
   - Dynamically scale from single-pane phone navigation up to two-pane (`Score Library` + `Project Overview`) and three-pane (`Code Editor` + `Sheet Music & MIDI Preview` + `AI Assistant`) workspaces as windows resize or foldables open.
   - Support full physical keyboard shortcuts, mouse/trackpad hover cursors, and touch-first symbol entry that gets out of the way when a hardware keyboard is attached.
3. **Strict Resource & Security Guardrails**
   - **Zero Idle Compiler RAM:** Reclaim 100% of native compiler heap memory immediately after each build (`0 MB` idle native footprint while editing).
   - **Runaway Loop Protection:** Enforce a hard **15-second compilation timeout** so malformed syntax or infinite Scheme/repeat loops never hang the UI.
   - **Lean Storage & Bounded UI Memory:** Target `< 50 MB` compressed download (`< 120 MB` installed) by eliminating Ghostscript and stripping debug symbols, while keeping UI memory bounded (`< 150 MB` idle / `< 350 MB` peak) in multi-window environments.
   - **Bring-Your-Own-Key (BYOK) Security:** Store user-supplied Gemini API keys and GitHub OAuth/PAT tokens encrypted at rest via Android Keystore.
4. **Non-Destructive AI Composition & Intentional Cloud Sync**
   - Never allow AI-generated LilyPond code to overwrite the user's buffer directly; verify candidate code silently via the native compiler first and present an **Accept / Reject Diff View** alongside candidate previews.
   - Auto-save local edits continuously while keeping commits to the user's `FrogPondScores` GitHub repository (`main` branch) explicit and atomic.

---

## Key Engineering Challenges

Building a responsive, self-contained LilyPond IDE on modern Android presents several platform and domain constraints:

- **Making GNU LilyPond Turnkey on Android (Prior Art vs. Single-APK Bundling):** Running LilyPond on Android *has* been done before—most notably via **Termux** (`termux-packages`), Linux PRoot/chroot environments, or remote cloud-compile servers—but none of those paths give musicians a turnkey, offline-ready app. Terminal and container setups require manual package installation, CLI workflows, and moving files across Android's scoped storage boundaries, while cloud compilers fail without connectivity. Packaging LilyPond into a zero-setup Android APK requires solving three toolchain hurdles simultaneously:
  - **Cross-Compiling the C++ / Guile Scheme / Text-Shaping Graph on Bionic:** LilyPond couples a C++ engraving engine to **Guile Scheme** (`libguile`, Boehm GC, `libffi`, `gmp`, `libunistring`) and a full font/layout stack (`Fontconfig`, `FreeType`, `HarfBuzz`, `Pango`, `Cairo`) that must be cross-compiled against Android's **Bionic `libc`** across `arm64-v8a` and `x86_64` (including host-vs-target Guile bytecode bootstrapping).
  - **Relocating Hardcoded Unix Filesystem Paths:** Desktop and Termux builds assume fixed prefixes (`/usr/share/lilypond/...` or Termux `$PREFIX`), whereas a bundled Android app must unpack `.scm` scripts, `.ly` init files, `fonts.conf`, and Emmentaler `.otf` notation fonts into app-private storage (`filesDir/lilypond-runtime/`) and relocate all lookups dynamically at runtime.
  - **Eliminating Ghostscript & Toolchain Bloat:** Traditional LilyPond pipelines emit PostScript and spawn Ghostscript (`gs`) as a secondary binary to produce PDFs, alongside Python scripts and documentation—easily exceeding hundreds of megabytes and doubling cross-compilation and subprocess complexity.
- **Android `W^X` Execution Restrictions (Android 11+ / `minSdk = 30`):** Android 11+ strictly enforces SELinux Write-XOR-Execute (`W^X`), preventing apps from unpacking executables into writable app storage (`filesDir`) and invoking `execve()`. Executing a native compiler subprocess requires packaging it so Android's `PackageManager` extracts and marks it executable inside read-only `nativeLibraryDir`.
- **Native Memory Leaks in Long-Lived Processes:** Embedding a C++/Guile compiler directly into the Android app process via JNI risks native heap fragmentation, leaked global state across compilations, and full-app crashes if the compiler aborts.
- **Point-and-Click Interactivity vs. Export Hygiene:** Authoring requires fast (`< 50 ms`) bidirectional mapping between engraved noteheads in the PDF preview (`textedit://file.ly:line:char:col`) and cursor positions in the code editor, whereas exported PDFs for printing or sharing must be stripped of internal `textedit://` URI link boxes.
- **Multi-Pane Scene Coordination & Input Modality Shifts:** Transitioning smoothly between 1-, 2-, and 3-pane scenes across window resizes and posture changes in Jetpack Navigation 3 can trigger transition-state conflicts if multiple scenes share a single `SeekableTransitionState`. Simultaneously, touch users need quick access to LilyPond's punctuation-heavy syntax (`\`, `{ }`, `< >`, `'`, `,`, `~`), while Googlebook keyboard users need maximum vertical editor space.
- **LLM Syntax Fragility in Musical Engraving:** Generative models frequently introduce subtle LilyPond errors (unclosed braces, relative-octave drift, failed bar checks) when harmonizing or orchestrating multi-staff scores.

---

## Architectural Approaches

### 1. Turnkey Bundled Toolchain & `W^X`-Compliant Subprocess Compiler (`:lilypond-compiler`)

- **Proven Cross-Compilation Recipes + Ghostscript-Free Cairo Backend:** Instead of reinventing Android Bionic patches from scratch or requiring users to install Termux, FrogPond adapts the proven `termux-packages` NDK cross-compilation approach (`docker/lilypond-ndk/Dockerfile`) paired with LilyPond 2.24+'s **Cairo backend (`-dbackend=cairo`)**. Emitting vector PDFs directly through Cairo eliminates Ghostscript completely, keeping single-APK bundling lean and self-contained.
- **Relocatable Runtime Asset Unpacker & Staged Binary Slot:** APK `assets/lilypond-runtime.tar.gz` bundles the runtime `.scm` scripts, `.ly` declarations, `fonts.conf`, and Emmentaler font assets, unpacking once per version into `filesDir/lilypond-runtime/` (with canonical-path zip-slip checks) and wiring `LILYPOND_DATADIR`, `GUILE_LOAD_PATH`, `FONTCONFIG_FILE`, and `LD_LIBRARY_PATH` dynamically at compile time. Establishing this turnkey APK packaging, path relocation, and subprocess contract first—currently backed by a fast, zero-dependency C++17 Cairo-compatible native driver (`lilypond_cairo_driver.cpp` & `scripts/build-lilypond-ndk.sh`, ~512 KB stripped per ABI)—lets the full upstream GNU LilyPond + Guile/Cairo/Pango NDK build drop into the exact same binary slot without changing the app architecture. The current native driver resolves `\include` hierarchies (up to depth 8), validates `{ }` / `<< >>` balance and `\version` headers, parses `\relative` pitches, accidentals (`is`/`es`), durations, dots, ties, clefs, and time signatures, and emits:
  1. **Vector PDF 1.4 sheet music** (`<slug>.pdf`) with engraved staves, clefs, ledger lines, noteheads, stems, flags, barlines, and headers.
  2. **Multi-track Standard MIDI Files** (`<slug>.midi`, Format 0/1, 480 TPQN) with automatic General MIDI program assignment (Piano, Violin, Viola, Cello, Contrabass, Choir Aahs).
  3. **Structured Diagnostics** on `stderr` (`file:line:col: error|warning: message`), parsed by `LilyPondCompilerService` into `NativeCompilerDiagnostic` models.
- **`W^X`-Compliant Executable Packaging as `liblilypond.so`:** Both `:app` and `:lilypond-compiler` configure `packaging.jniLibs.useLegacyPackaging = true` and `android:extractNativeLibs="true"` in `AndroidManifest.xml`. Prebuilt stripped binaries for `arm64-v8a` and `x86_64` are shipped as `liblilypond.so`, which Android extracts to `applicationInfo.nativeLibraryDir` with `+x` permissions.
- **Process-Isolated Execution (`LilyPondCompilerService`):** Each compilation runs in a short-lived child process via `ProcessBuilder` with its working directory set to `filesDir/FrogPondScores/<score-slug>/`. When the process exits—or is terminated by `destroyForcibly()` after the 15-second timeout—the Linux kernel reclaims 100% of its native heap memory (`0 MB` idle compiler footprint).

### 2. Interactive Point-and-Click Preview & In-App MIDI Transport

- **Dual Annotation & Hygiene Modes:**
  - In preview mode (`-dpoint-and-click`), the native compiler embeds standard PDF `/Annot /Subtype /Link` objects (`textedit://file.ly:line:col:col`) and writes normalized notehead bounding boxes to `<slug>.notes.tsv`.
  - In clean export mode (`-dno-point-and-click`), `/Annots` link dictionaries and `.notes.tsv` are omitted so exported scores contain zero `textedit://` metadata.
- **High-DPI Rendering & Hit-Testing (`SheetMusicPreviewSupportingPane`):** Renders the compiled PDF via Android's `PdfRenderer` at 2x display resolution with a Compose `Canvas` overlay that highlights the active notehead and maps tap coordinates (`detectTapGestures`) to the nearest `ScoreNoteBox`, jumping the editor cursor to the exact line and column. Before the first native render completes, `EngravedScoreCanvasFallback` provides an interactive vector fallback.
- **Lifecycle-Scoped MIDI Player:** Binds an Android `MediaPlayer` (`DisposableEffect`) to the compiled `<slug>.midi` file with play/pause, rewind, elapsed/total time display, and scrub-seeking.

### 3. Adaptive Navigation 3 Scenes & Compose 1.13 Primitives (`:app`)

- **Custom Multi-Pane Scene Strategies (`Navigation.kt`):** Built on `androidx.navigation3` (`NavDisplay` + `NavigationSuiteScaffold`) using two custom `SceneStrategy` implementations that avoid sharing a single `SeekableTransitionState` across scenes:
  - **`FrogPondListDetailSceneStrategy`:** Displays the Score Library (`44%`) and Project Overview (`56%`) side-by-side when window width reaches `WIDTH_DP_MEDIUM_LOWER_BOUND` (`600.dp`), with an empty-state template launcher when no score is selected.
  - **`FrogPondWorkspaceSceneStrategy`:** Dynamically proportions the Code Editor, Sheet Music Preview, and AI Assistant panes (`50% / 50%` for two panes; `38% / 34% / 28%` when all three panes are open). Rotating or unfolding to a wide window automatically attaches the Preview supporting pane, and pressing `Back`/`Esc` closes the AI extra pane first before exiting the workspace.
- **Compose 1.13 `MediaQuery`, `Grid`, & `FlexBox`:**
  - `FrogPondApplication` enables `ComposeUiFlags.isMediaQueryIntegrationEnabled = true`.
  - `mediaQuery` inspects `UiMediaScope.KeyboardKind.Physical` and `PointerPrecision.Fine` to update contextual shortcut hints, set pointer hover icons (`Hand`, `Text`, `Crosshair`), and automatically hide the touch **Quick-Symbol Toolbar** (`\`, `{`, `}`, `<`, `>`, `'`, `,`, `|`, `~`, `[`, `]`, `\relative`, `\score`, `4`, `8`, `16`) when a physical keyboard is connected (with a manual toggle chip).
  - Compose 1.13's non-lazy `Grid` adapts the 6 offline starter templates between `2x3` (`< 800.dp`) and `3x2` (`>= 800.dp`), while `FlexBox` handles wrapping workspace action bars and multi-file (`parts/*.ly`) chip strips.

| Shortcut | Action |
| :--- | :--- |
| `Ctrl+1` / `Ctrl+2` / `Ctrl+3` | Switch to **Scores**, **Workspace**, or **Settings** |
| `Ctrl+N` | Create new score from template and open in Workspace |
| `Ctrl+Enter` | Compile via native Cairo backend and open PDF & MIDI preview |
| `Ctrl+I` | Toggle Gemini AI Composition Assistant pane |
| `Ctrl+Shift+G` | Commit score project (`.ly`, `.pdf`, `.midi`) to GitHub `FrogPondScores` |
| `Ctrl+S` | Trigger local save confirmation |
| `Esc` | Dismiss top pane / navigate back |

### 4. Local-First Project Model & Starter Templates

Scores follow a consistent `FrogPondScores/<score-slug>/` directory convention (`<score-slug>.ly` entry point, optional `parts/*.ly` includes, `<score-slug>.pdf`, and `<score-slug>.midi`) and ship with **6 offline LilyPond 2.24+ starter templates** (`ScoreTemplate`):
1. **Blank Score** — Minimal single-staff skeleton
2. **Solo Instrument** — Melody staff with tempo and dynamics
3. **Solo Instrument + Piano** — Solo staff over a `PianoStaff` grand staff
4. **Piano Grand Staff** — Expressive 6/8 treble/bass `PianoStaff`
5. **SATB Choir** — Four-voice `ChoirStaff` (`soprano`, `alto`, `tenor`, `bass`)
6. **String Quartet / Quintet** — Five-part `StaffGroup` (`2 Violins`, `Viola`, `Cello`, `Double Bass`)

---

## Implementation Status & Roadmap

FrogPond is structured as a 6-phase engineering plan (see [`plans/frogpond-design-plan.md`](plans/frogpond-design-plan.md)):

- **Phase 1 — Project Scaffolding & Adaptive Googlebook UI (Implemented):** Multi-module Gradle setup (`:app`, `:lilypond-compiler`), Navigation 3 custom multi-pane scenes, `NavigationSuiteScaffold`, Compose 1.13 `MediaQuery`/`Grid`/`FlexBox` layouts, hardware keyboard shortcuts, pointer hover states, and all 6 starter templates.
- **Phase 2 — Native LilyPond Subprocess Pipeline & Cairo Driver (Implemented):** `W^X`-compliant `liblilypond.so` packaging (`arm64-v8a` & `x86_64`), runtime `.tar.gz` asset extraction, isolated `ProcessBuilder` runner with 15s timeout (`LilyPondCompilerService`), standalone C++17 vector PDF 1.4 + Standard MIDI compiler (`lilypond_cairo_driver.cpp`) with Point-and-Click annotations and `-dno-point-and-click` hygiene, and Dockerized NDK cross-build scaffolding (`docker/lilypond-ndk/Dockerfile`).
- **Phase 3 — Full Upstream LilyPond Cross-Build & Rich Editor Ergonomics (In Progress / Planned):** Complete upstream GNU LilyPond 2.24.4 + Guile/Cairo/Pango NDK build inside `docker/lilypond-ndk` (plugging into the existing `LilyPondCompilerService` binary contract), persistent disk-backed `1,000 ms` debounced auto-save, incremental LilyPond syntax highlighting, inline error underlines, and editable `parts/*.ly` buffer switching.
- **Phase 4 — Multi-Page `androidx.pdf` Viewport & SAF Export (Planned):** Pinch-to-zoom multi-page LRU bitmap caching via `androidx.pdf` and Android Storage Access Framework / Share Sheet export actions running `-dno-point-and-click`.
- **Phase 5 — Self-Correcting Gemini BYOK Assistant (UI Scaffolded / Backend Planned):** Wire the existing `AiAssistantExtraPane` workflow presets (*Harmonize range*, *Counterpoint completion*, *Multimodal PDF/LilyPond String Quintet orchestration*) and candidate Diff View to live Gemini API calls backed by Android Keystore encryption and up to 3 automatic background compile-verify retries.
- **Phase 6 — GitHub Cloud Sync via OAuth Device Flow (UI Scaffolded / Backend Planned):** Wire GitHub OAuth Device Flow + PAT fallback and atomic Git Trees API commits (`POST /git/trees` -> `POST /git/commits` -> `refs/heads/main`) for `FrogPondScores`.

---

## Repository Structure

```text
frog-pond/
├── app/                          # Adaptive Jetpack Compose UI (:app)
│   └── src/main/kotlin/com/frogpond/editor/
│       ├── FrogPondApplication.kt
│       ├── MainActivity.kt
│       ├── Navigation.kt         # Navigation 3 ListDetail & Workspace multi-pane scenes
│       ├── NavigationKeys.kt     # Serializable NavKey destinations
│       ├── data/DataRepository.kt
│       ├── model/ScoreModels.kt  # 6 ScoreTemplates, ScoreProject, diagnostics & note boxes
│       └── ui/main/MainScreen.kt # Library, Editor, PDF/MIDI Preview, AI Diff & Settings panes
├── lilypond-compiler/            # Isolated native compiler library (:lilypond-compiler)
│   ├── native/lilypond_cairo_driver.cpp  # Standalone C++17 Cairo vector PDF 1.4 + MIDI compiler
│   └── src/main/
│       ├── assets/lilypond-runtime.tar.gz
│       ├── jniLibs/{arm64-v8a,x86_64}/liblilypond.so
│       └── kotlin/com/frogpond/compiler/LilyPondCompilerService.kt
├── docker/lilypond-ndk/          # Ubuntu 24.04 + Android NDK r27c cross-compilation container
├── scripts/build-lilypond-ndk.sh # Cross-compiles stripped liblilypond.so & runtime archive
└── plans/                        # Design plan & dated engineering handoff briefs
    ├── frogpond-design-plan.md
    └── 2026-11-09-android11-jetpack-handoff.md
```

---

## Building & Running Tests

### Prerequisites
- **JDK 17** (configured via Gradle toolchains in `app/build.gradle.kts`)
- **Android SDK** (`compileSdk = 37`, `minSdk = 30`)
- *(Optional, for rebuilding `liblilypond.so`)* **Zig** C++ cross-compiler (`ZIG_BIN=/path/to/zig`) or Docker (`docker/lilypond-ndk/Dockerfile`); prebuilt `arm64-v8a` and `x86_64` binaries are already checked into `lilypond-compiler/src/main/jniLibs/`.

### Commands

```bash
# Run unit & native compiler benchmark tests (< 3s compile check, Point-and-Click & export hygiene)
./gradlew test

# Assemble the debug APK
./gradlew :app:assembleDebug

# Rebuild the stripped arm64-v8a & x86_64 liblilypond.so binaries and runtime archive
ZIG_BIN=$(which zig) ./scripts/build-lilypond-ndk.sh
```
