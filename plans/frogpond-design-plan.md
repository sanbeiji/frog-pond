# FrogPond: Native Android & Googlebook LilyPond Sheet Music Editor

## Problem Definition
Musicians, composers, and arrangers lack a modern, offline-capable LilyPond sheet music IDE for Android devices—especially large-screen form factors like **Googlebooks**, tablets, and foldables—that combines fast native engraving, interactive Point-and-Click score preview, in-app MIDI playback, AI-assisted composition, and seamless GitHub cloud synchronization.

**FrogPond** solves this by embedding a cross-compiled native **GNU LilyPond (Cairo backend)** toolchain inside a modern adaptive Jetpack Compose Android application (`minSdk = 30`, Android 11+), paired with an optional self-correcting **Gemini AI composition assistant** and atomic **GitHub (`FrogPondScores`)** project synchronization.

---

## Guardrails
- **100% Offline Core Parity:** Creating scores from starter templates, editing `.ly` files, compiling to PDF and MIDI, Point-and-Click score navigation, and in-app MIDI playback must work completely offline (Airplane Mode). Online features (Gemini AI assistant and GitHub sync) must degrade gracefully and disable their UI controls when offline.
- **Native Compiler Process Isolation & Zero Idle RAM:** LilyPond (`liblilypond.so`) must execute in an isolated child process per compilation so the OS kernel immediately reclaims 100% of Guile Scheme and Cairo native heaps upon process exit, leaving **0 MB** of resident compiler memory while editing.
- **Compile Time & Runaway Protection:** Standard 1–2 page scores must compile in **< 3 seconds** on modern `arm64-v8a` / `x86_64` devices. Any compilation exceeding a hard **15-second timeout** is automatically terminated to prevent infinite Scheme/repeat loops from hanging or crashing the app.
- **Bounded UI Memory (< 150 MB Idle / < 350 MB Peak):** High-DPI PDF previews must use `androidx.pdf` / `PdfRenderer` with a bounded LRU page bitmap cache (rendering only visible pages + 1 adjacent page) to avoid `OutOfMemoryError` in multi-window Googlebook environments.
- **Lean Storage Footprint (< 50 MB Compressed Download / < 120 MB Installed):** Strip all debug symbols (`llvm-strip --strip-unneeded`), exclude Ghostscript, Python utilities, and documentation, and bundle only the Cairo-enabled native libraries, core `.scm`/`.ly` runtime scripts, Emmentaler notation fonts, and 3 base text fonts (Serif, Sans, Mono).
- **Local Auto-Save vs. Intentional Cloud Commit:** Local file edits auto-save automatically (debounced at 1,000 ms and on lifecycle/window pause) to prevent data loss. Committing to the user's `FrogPondScores` GitHub repository (`main` branch) is always an explicit, user-triggered action.
- **Non-Destructive, Verified AI Edits:** AI-generated LilyPond code must never overwrite the user's buffer directly. All AI outputs must first pass a silent background native compile check (with up to 3 automatic self-correction retries using compiler `stderr` diagnostics) and then be presented in a **Diff View (Accept / Reject)** alongside a live candidate PDF/MIDI preview.
- **Bring-Your-Own-Key (BYOK) Security:** User-supplied API keys (starting with Gemini, extensible to other providers) and GitHub OAuth/PAT tokens must be encrypted at rest using **Jetpack DataStore + Android Keystore** (`AES/GCM/NoPadding` key held in the Keystore, or Tink). Do not use `EncryptedSharedPreferences` (`androidx.security:security-crypto`), which is deprecated.

---

## Evaluation/Verification Criteria
- **Native Compilation Benchmark:** Compiling each of the 6 built-in starter templates (*Blank*, *Solo Instrument*, *Solo Instrument + Piano*, *Piano Grand Staff*, *SATB Choir*, *String Quartet/Quintet*) succeeds offline in **< 3.0 seconds** on both `arm64-v8a` and `x86_64` targets and produces valid `.pdf` and `.midi` files.
- **Point-and-Click Accuracy:** Tapping any notehead in the `androidx.pdf` preview pane resolves its `textedit://file.ly:line:char:col` PDF link annotation and places the code editor cursor at the exact line and column within **< 50 ms**.
- **Export Hygiene:** Exporting a final PDF runs with `-dno-point-and-click` so shared/printed scores do not contain embedded `textedit://` URI link boxes.
- **Adaptive & Googlebook Ergonomics:**
  - Resizing the app window on a Googlebook, tablet, or foldable dynamically transitions between a side-by-side multi-pane layout (Editor + PDF Preview + AI Drawer) and a single-pane tabbed layout on compact phone screens using **Jetpack Navigation 3** (`SupportingPaneSceneStrategy` / `ListDetailSceneStrategy`) and **`MediaQuery`**.
  - Attaching or using a physical keyboard (`MediaQuery` pointer/keyboard detection) auto-hides the touch Quick-Symbol Toolbar and activates hardware shortcuts (`Ctrl+Enter` to Preview, `Ctrl+Shift+G` to Commit to GitHub, `Ctrl+I` for AI Prompt).
- **AI Self-Correction Verification:** Given the three reference prompts (*"Harmonize lines 32–34 up a third"*, *"Fill in counterpoint for tenor and alto given soprano and bass"*, and *"Orchestrate this score (PDF, LilyPond) for string quintet"*), the agentic compile-verify loop catches injected syntax/barcheck errors and delivers a syntactically valid, compilable candidate preview and diff.
- **GitHub Atomic Sync:** Authenticating via GitHub OAuth Device Flow creates the `FrogPondScores` repository (if absent) and commits `<score-slug>/<score-slug>.ly`, optional `parts/*.ly`, `<score-slug>.pdf`, and `<score-slug>.midi` to `main` in a single atomic Git Trees API commit.

---

## Proposed Technical Plan

### Phase 1: Project Scaffolding & Adaptive Googlebook UI Foundation
1. **Android CLI & Adaptive Skill Setup:**
   - Initialize the Android project (`minSdk = 30`, `targetSdk = 35`, Kotlin + Jetpack Compose) and install the official Android Adaptive skill (`android skills add`) to enforce Googlebook and large-screen best practices.
2. **Modern Jetpack Adaptive Architecture:**
   - Integrate **Jetpack Navigation 3 (`androidx.navigation3`)** with `ListDetailSceneStrategy` (Score Library -> Workspace) and `SupportingPaneSceneStrategy` (Code Editor + Sheet Music Preview + AI Diff/Prompt pane).
   - Use **`MediaQuery`** to observe window dimensions, posture, pointer precision (mouse/trackpad hover states), and hardware keyboard availability.
   - Use **`Grid`** for the Score Library and Starter Template gallery, and **`Flexbox`** for responsive toolbars and the touch Quick-Symbol bar.

### Phase 2: Native LilyPond NDK Cross-Compilation & Packaging (`:lilypond-compiler` module)
1. **Dockerized Cross-Compilation Pipeline (`arm64-v8a` & `x86_64`):**
   - Adapt `termux-packages`-style NDK cross-compilation to build **GNU LilyPond** with `-dbackend=cairo` (**unverified assumptions, see [`2026-11-09-upstream-lilypond-crossbuild.md`](2026-11-09-upstream-lilypond-crossbuild.md): no Termux LilyPond recipe was found, only Guile; and the Cairo backend appears to exist only in the 2.25.x development series, not stable 2.24**) and its core native dependencies (`libguile`, `libcairo`, `libpango`, `libfontconfig`, `libfreetype`, `libharfbuzz`, `libglib`) against the Android NDK.
   - Strip unneeded symbols (`llvm-strip --strip-unneeded`) and package the executable as `liblilypond.so` along with dependent `.so` files inside `jniLibs/arm64-v8a/` and `jniLibs/x86_64/` with `android:extractNativeLibs="true"` in `AndroidManifest.xml` (complying with Android 10+ `W^X` security enforcement).
2. **Runtime Asset Extractor & Subprocess Runner (`LilyPondCompilerService`):**
   - Bundle a compressed archive (`lilypond-data.tar.zst`) in APK `assets/` containing Emmentaler `.otf` notation fonts, base text fonts, `.scm` scripts, and `.ly` init files; unpack once on first launch (or version upgrade) into `context.filesDir/lilypond-runtime/`.
   - Execute `liblilypond.so` via `ProcessBuilder` with working directory set to the score's local folder (`filesDir/FrogPondScores/<score-slug>/`) and environment variables (`LILYPOND_DATADIR`, `GUILE_LOAD_PATH`, `FONTCONFIG_FILE`, `LD_LIBRARY_PATH`).
   - Parse `stderr` output matching `^([^:]+):(\d+):(\d+): (error|warning): (.+)$` into structured `CompilerDiagnostic` objects for inline editor highlighting.

### Phase 3: LilyPond Code Editor & Local-First Project Storage (`:feature-editor` module)
1. **Local Project Structure & Starter Templates:**
   - Manage scores under `filesDir/FrogPondScores/<score-slug>/` with `<score-slug>.ly` as the default single-file entry point and seamless support for optional `parts/*.ly` files via `\include`.
   - Ship 6 offline starter templates:
     1. *Blank Score*
     2. *Solo Instrument*
     3. *Solo Instrument + Piano*
     4. *Piano Grand Staff*
     5. *SATB Choir*
     6. *String Quartet / Quintet*
   - Implement debounced automatic local saving (1,000 ms after last keystroke + lifecycle pause hooks).
2. **Syntax-Highlighted Editor & Ergonomics:**
   - Build a fast incremental LilyPond lexer highlighting `\commands`, pitch names (`a`–`g` with `is`/`es` accidentals), octave marks (`'`, `,`), durations (`1`, `2`, `4`, `8`, `16.`, `\breve`), strings, `%` comments, and `#(...)` embedded Scheme blocks.
   - Add line numbers, auto-matching braces `{ }` / `< >` / `<< >>`, inline red/amber underlines for `CompilerDiagnostic` lines, and a docked **Quick-Symbol Toolbar** (`\`, `{`, `}`, `<`, `>`, `'`, `,`, `|`, `~`, `[`, `]`, `4`, `8`, `16`) that automatically hides when a Googlebook/tablet physical keyboard is active.

### Phase 4: Sheet Music Preview (`Point-and-Click`), MIDI Player & Export (`:feature-preview` module)
1. **Interactive PDF Preview (`androidx.pdf`):**
   - Render compiled PDFs using `androidx.pdf` / `PdfRenderer` with pinch-to-zoom, smooth scrolling, and an LRU page bitmap cache.
   - Extract `textedit://file.ly:line:char:col` link annotations and bounding rectangles from each rendered page (`getLinkContents()` / `/Annots` link table). When the user taps or clicks a notehead, highlight the bounding box and jump the editor cursor to the corresponding file, line, and column.
2. **In-App MIDI Player:**
   - Integrate an in-app transport bar (Play/Pause, seek scrubber, elapsed/total duration) backed by Android's `MediaPlayer` targeting the compiled `<score-slug>.midi` file.
3. **Export Pipeline:**
   - Provide Android `StorageAccessFramework` (`CreateDocument`) and Share Sheet (`FileProvider`) actions to export clean PDFs (compiled with `-dno-point-and-click`) and `.midi` files.

### MVP Completion: Local-First LilyPond Studio (See [`2026-11-19-mvp-local-studio-plan.md`](2026-11-19-mvp-local-studio-plan.md))
1. **Focused Local-First Surface:**
   - Gate Post-MVP AI and Cloud Sync controls behind `FrogPondFeatureFlags` so the MVP UI focuses purely on offline local authoring, engraving, playback, and file management.
2. **Project Naming, Lifecycle & Multi-File Parts:**
   - Prompt for **Title** and optional **Composer** on score creation with a live `FrogPondScores/<slug>/<slug>.ly` preview and automatic `\header` injection; support atomic **Rename**, **Duplicate**, and **Delete** score operations; and manage `parts/*.ly` tabs (**Add**, **Rename**, **Delete**) with `\include` updates.
3. **Core Editor Polish & Android `DocumentsProvider`:**
   - Add **Undo / Redo** (`TextFieldState.undoState` + `Ctrl+Z` / `Ctrl+Shift+Z`), smart **auto-indent on `Enter`**, and **auto-closing pairs** (`{ }`, `< >`, `<< >>`, `" "`).
   - Expose `filesDir/FrogPondScores/` directly to the Android / Googlebook **Files** app via a custom `DocumentsProvider` while preserving fast POSIX file paths for native `liblilypond.so` builds.

---

## Post-MVP Roadmap

### Post-MVP Phase 2: Self-Correcting AI Composition Assistant (`:feature-ai` module)
1. **BYOK Provider Architecture (`AiComposerService`):**
   - Implement an extensible `AiComposerService` interface with a default **Gemini API** implementation configured via an optional API key in Settings (stored in Jetpack DataStore, encrypted with an Android Keystore key).
   - Observe network state via `ConnectivityManager` to automatically disable/grey out AI actions when offline.
2. **Three Core Composition Modes:**
   - **Range / Selection Transform:** Sends the full score for musical context (key, time signature, `\relative` base octave) along with the target line numbers (e.g., *"Harmonize lines 32–34 up a third"*) and replaces only the target span.
   - **Multi-Voice Completion:** Parses multi-staff variables (e.g., filling in `alto` and `tenor` counterpoint given `soprano` and `bass`).
   - **Multimodal Score Orchestration:** Accepts either the current `.ly` score or an imported **PDF score** (sent as native multimodal `application/pdf` inline data to Gemini) to orchestrate a complete multi-instrument arrangement (e.g., *String Quintet: 2 violins, viola, cello, double bass*).
3. **Agentic Background Compile-Verify Loop & Diff Review:**
   - Write the AI's proposed `.ly` output to a temporary sandbox directory and run `LilyPondCompilerService` silently in the background.
   - If compilation fails or produces bar-check warnings, automatically send the compiler `stderr` diagnostics back to Gemini (up to 3 retries) to self-correct syntax and rhythm errors.
   - Once verified, present an inline **Diff View (Accept / Reject)** in the editor and load the candidate `.pdf` and `.midi` into the preview pane so the user can visually inspect and listen to the AI changes before accepting.

### Post-MVP Phase 3: `ABI=x86_64` NDK Rollout (Intel/AMD Googlebooks & `x86_64` Emulators)
1. **Multi-ABI Native Packaging:**
   - ARM-based Googlebooks, Android tablets, foldables, and phones already run natively on the completed `arm64-v8a` GNU LilyPond 2.24.4 build.
   - Run the existing GitHub Actions cross-compilation pipeline (`scripts/lilypond-android/`, `stage=lilypond`, `abi=x86_64`) to package `jniLibs/x86_64/liblilypond.so` for **Intel/AMD** Googlebooks/Chromebooks and `x86_64` Android Studio emulators.

### Post-MVP Phase 4: Off-Device Storage, Cloud Sync & Sharing (Socratic Design + Implementation)
1. **Socratic Architecture Session (`socratic` skill):**
   - Conduct a dedicated Socratic exploration using the `socratic` skill to rethink how users move scores off-device (and bring external projects onto the device), synchronize across devices, back up work, and collaborate/share scores—evaluating provider-agnostic models (e.g., cloud-backed folders, portable project bundles, share links, WebDAV/Drive/SAF sync) alongside Git/GitHub rather than coupling exclusively to GitHub upfront.
2. **GitHub Integration Candidate (`FrogPondScores`):**
   - Keep GitHub (OAuth Device Flow / PAT + atomic Git Trees commits for `<slug>.ly`, `parts/*.ly`, `.pdf`, `.midi`, and atomic rename delete+add commits) as a first-class option within the broader Post-MVP Phase 4 cloud & sharing architecture.

### Post-MVP Phase 5: Complex Multi-Movement `\include` Projects & Score Ingestion (Mutopia, GitHub & `.zip`)
*Reference real-world benchmark:* [Mutopia #890 — J.S. Bach, *Suite No. 3 in C Major, BWV 1009*](https://www.mutopiaproject.org/cgibin/piece-info.cgi?id=890) (multi-movement suite stitched together via `\include` across movement and header files).
1. **Arbitrary Multi-File & Multi-Movement Project Layouts:**
   - Expand `ScoreStorage` and Workspace file navigation beyond `parts/*.ly` to support arbitrary relative project trees: root-level sibling movement files (`1-prelude.ly`, `2-allemande.ly`, …), nested subfolders (`common/`, `movements/`), and `.ily` / `.scm` include files.
   - Pass `-I` (`--include`) search paths to `LilyPondCompilerService` for project subdirectories and resolve Point-and-Click `textedit://` jumps across any `.ly` / `.ily` file in the tree.
   - Support **selectable build targets** within a project (e.g., compiling the master `\book` score vs. compiling a single movement or instrument part on its own), plus configurable/extended compile timeouts for large multi-page suites.
   - Handle legacy LilyPond `\version` editions common on Mutopia (e.g. `2.14`–`2.22`) via rule-based `convert-ly`-style syntax upgrades (or optional Post-MVP Phase 2 AI-assisted migration to `2.24.4`).
2. **External Score Ingestion Pipeline (Mutopia Project, GitHub & Archives):**
   - **Local `.ly` & `.zip` Bundle Import (SAF / Share-to-FrogPond):** Safely unpack multi-file `.zip` bundles (such as Mutopia `*-lys.zip` downloads, with zip-slip confinement), auto-detect the root entry `.ly` file (the file containing `\book` / `\score` that `\include`s sibling files, or prompt if multiple entry points exist), and populate `project.json` from `\header` metadata (`title`, `composer`, `mutopiatitle`, license/attribution).
   - **Direct URL / Catalog Ingestion (Mutopia & GitHub):** Allow pasting a Mutopia piece URL (e.g. `mutopiaproject.org/cgibin/piece-info.cgi?id=890`), direct `.ly` / `-lys.zip` URL, or public GitHub repository/subfolder URL to fetch the complete multi-file score directly into `FrogPondScores/<slug>/` for offline editing and compilation.
