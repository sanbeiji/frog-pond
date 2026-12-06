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

- **Real Upstream GNU LilyPond 2.24.4 + Guile 3.0.11 + Cairo 1.18.4 (`arm64-v8a`):** Built via `scripts/lilypond-android/` and `.github/workflows/lilypond-android.yml` against Android NDK r27c with `--enable-cairo-backend` and static dependency linking. Emitting vector PDFs directly through Cairo eliminates Ghostscript completely (`19.79 MiB` APK payload). *(An `x86_64` NDK build is queued in Post-MVP Phase 3, while host JVM tests use a fixture stand-in under `lilypond-compiler/src/test/fixtures/standin/`.)*
- **Relocatable Runtime Asset Unpacker:** APK `assets/lilypond-runtime.tgz` bundles Emmentaler `.otf` notation fonts, base text fonts, LilyPond `.scm`/`.ly` runtime scripts, precompiled Guile `.go` bytecode, and `fonts.conf`, unpacking once per version into `filesDir/lilypond-runtime/` (preserving tar `mtime`s with canonical-path zip-slip checks) and wiring `LILYPOND_DATADIR`, `LILYPOND_LIBDIR`, `GUILE_LOAD_PATH`, `GUILE_LOAD_COMPILED_PATH`, `FONTCONFIG_FILE`, and `FONTCONFIG_PATH` dynamically.
- **`W^X`-Compliant Executable Packaging as `liblilypond.so`:** Both `:app` and `:lilypond-compiler` configure `packaging.jniLibs.useLegacyPackaging = true` and `android:extractNativeLibs="true"` in `AndroidManifest.xml`, so Android extracts `liblilypond.so` (16 KB ELF page-aligned) to `applicationInfo.nativeLibraryDir` with `+x` permissions.
- **Process-Isolated Execution (`LilyPondCompilerService`):** Each compilation runs in a short-lived child process via `ProcessBuilder` with its working directory set to `filesDir/FrogPondScores/<score-slug>/`, combined log redirection, and a 15-second runaway timeout (`0 MB` idle compiler memory). Structured `stderr` diagnostics (`file:line:col: error|warning: message`) map directly to inline editor underlines and clickable diagnostic jumps.

### 2. Interactive Point-and-Click 2D Preview & In-App MIDI Transport

- **Dual Annotation & Hygiene Modes:**
  - In preview mode (`-dpoint-and-click`), LilyPond emits `textedit://file.ly:line:char:col` PDF link annotations (including Cairo 1.18 `FlateDecode` `/ObjStm` streams), parsed by `PdfPointAndClickParser` into exact 1-based cursor jumps.
  - In clean export mode (`-dno-point-and-click`), `/Annots` link dictionaries are omitted so exported PDFs contain zero `textedit://` metadata.
- **2D Zoom/Pan, Fit Page & Dark-Mode Paper Inversion (`PdfScorePreview.kt`, `PdfViewportMath.kt`):** Renders compiled multi-page PDFs via Android's `PdfRenderer` backed by a `48 MiB` bounded `LruCache`, supporting `50%–300%` pinch/button zoom anchored around the focal point, **Fit page**, free 2D drag panning, mouse-wheel scrolling, and optional **Invert sheet music in dark mode** charcoal paper rendering. `PdfHitTester` resolves taps to the tightest notehead bounding box under any zoom/pan offset.
- **Lifecycle-Scoped MIDI Player:** Binds an Android `MediaPlayer` (`DisposableEffect`) to the compiled `<score-slug>.midi` file with play/pause, rewind, elapsed/total time display, and scrub-seeking.

### 3. Adaptive Navigation 3 Scenes, Resizable Workspace & Dark Mode (`:app`)

- **Custom Multi-Pane Scene Strategies (`Navigation.kt`):** Built on `androidx.navigation3` (`NavDisplay` + `NavigationSuiteScaffold`) using two custom `SceneStrategy` implementations:
  - **`FrogPondListDetailSceneStrategy`:** Displays the Score Library (`44%`) and Project Overview (`56%`) side-by-side when window width reaches `WIDTH_DP_MEDIUM_LOWER_BOUND` (`600.dp`).
  - **`FrogPondWorkspaceSceneStrategy`:** Supports a persistent collapsible navigation layout across **Scores**, **Workspace**, and **Settings** (`‹` / inline top-left `›` on tablets/wide screens; slim `⌄`/`⌃` bottom toggle bar on phones; `Ctrl+B`), and pairs the editor and PDF preview with a **`ResizableSplitDivider`** (`25%–75%` and `>= 260 dp` per pane, double-tap to snap back to `50/50`, ratio persisted across restarts).
- **Compact Workspace Chrome & Progressive Overflow (`WorkspaceEditorPane.kt`, `MainScreen.kt`):** Uses a slim 2-row top header + bottom IDE status footer (`Ln X, Col Y` + save status) on the editor and a single-row header on the PDF preview; secondary controls (Undo/Redo, `Fit`, zoom buttons) automatically fold into `⋮` as a pane narrows so headers never wrap onto extra lines.
- **Persisted User Preferences & Dark Mode (`UserPreferences.kt`, `MainActivity.kt`):** Persists **System / Light / Dark** appearance (syncing edge-to-edge system bar icon contrast), **Invert sheet music in dark mode**, editor ergonomics toggles (smart auto-indent & auto-closing pairs), and the tablet split ratio.
- **Compose 1.13 `MediaQuery`, `Grid`, & `FlexBox`:** `mediaQuery` inspects `KeyboardKind.Physical` and `PointerPrecision.Fine` to adapt pointer hover cursors and swap the touch **Quick-Symbol Toolbar** for a compact `⌨ {}` toggle chip when a physical keyboard is attached.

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

FrogPond has completed its **Local-First MVP** and **Workspace UI Polish**, and is now moving into the Post-MVP roadmap (see [`plans/frogpond-design-plan.md`](plans/frogpond-design-plan.md) and [`plans/2026-12-06-workspace-ui-polish-plan.md`](plans/2026-12-06-workspace-ui-polish-plan.md)):

- **Local-First LilyPond Studio MVP (Complete):** Upstream **GNU LilyPond 2.24.4 + Guile 3.0.11 + Cairo 1.18.4** (`arm64-v8a`), multi-page 2D zoom/pan PDF Point-and-Click preview, MIDI playback, clean `-dno-point-and-click` Share/Export, `parts/*.ly` multi-file editing, smart auto-indent & auto-closing pairs, undo/redo, and Android `DocumentsProvider` (`FrogPondScores`) integration with the system Files app.
- **Workspace UI Polish — Tablet & Phone (Complete):** Unified persistent collapsible navigation across all screens (`‹`/`›` on tablet, `⌄`/`⌃` on phone), resizable `25%–75%` (`260 dp` min) split-pane divider with double-tap `50/50` reset, compact Layout A editor headers + bottom IDE status footer, single-row PDF headers with progressive `⋮` overflow, free 2D PDF pan + focal-point zoom + **Fit page**, and persisted **System / Light / Dark** theme with optional dark-mode sheet music inversion.
- **Post-MVP Phase 2 — Self-Correcting BYOK AI Composition Assistant (Scaffolded / Next):** Wire `AiAssistantExtraPane` to live Gemini API calls with Android Keystore key storage, range/counterpoint/multimodal orchestration, 3-retry native compile verification, and Diff View.
- **Post-MVP Phase 3 — `ABI=x86_64` NDK Rollout (Planned):** Run `.github/workflows/lilypond-android.yml` (`stage=lilypond`, `abi=x86_64`) for Intel/AMD Googlebooks and `x86_64` emulators.
- **Post-MVP Phase 4 — Off-Device Storage, Cloud Sync & Sharing (Planned):** Socratic design + provider-agnostic cloud sync/backup alongside GitHub (`FrogPondScores`).
- **Post-MVP Phase 5 — Multi-Movement `\include` Trees & Mutopia/GitHub Ingestion (Planned):** Nested `.ly`/`.ily` trees, `-I` search paths, selectable movement vs. full-`\book` targets, and `.zip`/Mutopia/GitHub URL ingestion.

---

## Repository Structure

```text
frog-pond/
├── app/                          # Adaptive Jetpack Compose UI (:app)
│   └── src/main/kotlin/com/frogpond/editor/
│       ├── FrogPondApplication.kt
│       ├── FrogPondFeatureFlags.kt
│       ├── MainActivity.kt       # Dynamic edge-to-edge & theme mode resolution
│       ├── Navigation.kt         # Navigation 3 scenes, collapsible rail/bar & ResizableSplitDivider
│       ├── NavigationKeys.kt     # Serializable NavKey destinations
│       ├── data/
│       │   ├── DataRepository.kt
│       │   ├── ScoreStorage.kt
│       │   └── UserPreferences.kt
│       ├── editor/               # Syntax highlighter, auto-indent/pairs & CodeEditor
│       ├── model/ScoreModels.kt  # 6 ScoreTemplates, ScoreProject, diagnostics & note boxes
│       ├── preview/
│       │   ├── PdfScorePreview.kt
│       │   └── PdfViewportMath.kt
│       ├── storage/FrogPondDocumentsProvider.kt
│       └── ui/main/              # Library, WorkspaceEditorPane, WorkspaceSplitMath & SettingsPane
├── lilypond-compiler/            # Isolated native compiler library (:lilypond-compiler)
│   └── src/main/
│       ├── assets/lilypond-runtime.tgz
│       ├── jniLibs/arm64-v8a/liblilypond.so
│       └── kotlin/com/frogpond/compiler/
│           ├── LilyPondCompilerService.kt
│           └── PdfPointAndClickParser.kt
├── scripts/lilypond-android/     # Android NDK r27c cross-build scripts (LilyPond 2.24.4 + Guile + Cairo)
├── .github/workflows/lilypond-android.yml
└── plans/                        # Design plan, cross-build log & polish briefs
    ├── frogpond-design-plan.md
    ├── 2026-11-09-upstream-lilypond-crossbuild.md
    ├── 2026-11-19-mvp-local-studio-plan.md
    └── 2026-12-06-workspace-ui-polish-plan.md
```

---

## Building & Running Tests

### Prerequisites
- **JDK 17** (configured via Gradle toolchains in `app/build.gradle.kts`)
- **Android SDK** (`compileSdk = 37`, `minSdk = 30`)

### Commands

```bash
# Run JVM unit tests (80 tests across :app and :lilypond-compiler)
./gradlew testDebugUnitTest

# Assemble the debug APK
./gradlew :app:assembleDebug

# Run on-device instrumented tests (real GNU LilyPond 2.24.4 + Point-and-Click + DocumentsProvider)
./gradlew connectedDebugAndroidTest
```
