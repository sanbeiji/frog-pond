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

### Phase 5: Self-Correcting AI Composition Assistant (`:feature-ai` module)
1. **BYOK Provider Architecture (`AiComposerService`):**
   - Implement an extensible `AiComposerService` interface with a default **Gemini API** implementation (`com.google.ai.client.generativeai` / REST client) configured via an optional API key in Settings (stored in Jetpack DataStore, encrypted with an Android Keystore key).
   - Observe network state via `ConnectivityManager` to automatically disable/grey out AI actions when offline.
2. **Three Core Composition Modes:**
   - **Range / Selection Transform:** Sends the full score for musical context (key, time signature, `\relative` base octave) along with the target line numbers (e.g., *"Harmonize lines 32–34 up a third"*) and replaces only the target span.
   - **Multi-Voice Completion:** Parses multi-staff variables (e.g., filling in `alto` and `tenor` counterpoint given `soprano` and `bass`).
   - **Multimodal Score Orchestration:** Accepts either the current `.ly` score or an imported **PDF score** (sent as native multimodal `application/pdf` inline data to Gemini) to orchestrate a complete multi-instrument arrangement (e.g., *String Quintet: 2 violins, viola, cello, double bass*).
3. **Agentic Background Compile-Verify Loop & Diff Review:**
   - Write the AI's proposed `.ly` output to a temporary sandbox directory and run `LilyPondCompilerService` silently in the background.
   - If compilation fails or produces bar-check warnings, automatically send the compiler `stderr` diagnostics back to Gemini (up to 3 retries) to self-correct syntax and rhythm errors.
   - Once verified, present an inline **Diff View (Accept / Reject)** in the editor and load the candidate `.pdf` and `.midi` into the preview pane so the user can visually inspect and listen to the AI changes before accepting.

### Phase 6: GitHub Cloud Sync (`FrogPondScores` — `:feature-github` module)
1. **Authentication (OAuth Device Flow + PAT Fallback):**
   - Implement **GitHub OAuth Device Flow** (`POST https://github.com/login/device/code` -> auto-copy 8-character user code -> open Chrome Custom Tab to `https://github.com/login/device` -> poll for access token) for a zero-backend, friction-free login experience, plus an optional Personal Access Token (PAT) input in Settings.
2. **Repository Provisioning & Atomic Commits:**
   - Check for `FrogPondScores` on the authenticated user's GitHub account; if missing, offer one-tap creation (`POST /user/repos`).
   - When the user triggers **"Commit to GitHub"**, upload blobs for `<score-slug>/<score-slug>.ly`, any `parts/*.ly` files, `<score-slug>.pdf`, and `<score-slug>.midi`, create a Git Tree (`POST /repos/{owner}/FrogPondScores/git/trees`), create a commit (`POST /git/commits`), and fast-forward `refs/heads/main` in a single atomic operation.
   - Support listing and pulling existing score folders from `FrogPondScores` onto a new device.


---

## Backlog (Unscheduled)

Items raised during testing that are deliberately not in a phase yet. Pull them into a phase when scheduling.

- **Rename a score (best done alongside Phase 6).** Renaming must update, together: the score folder (`FrogPondScores/<slug>/`), the main `<slug>.ly` file name, the generated `<slug>.pdf` / `<slug>.midi`, `project.json` (`mainFileName`; `id` stays stable), and any `\include` paths in parts that name the main file. Reject slugs that collide with an existing score. Once GitHub sync exists, a rename must be committed as a delete of the old path plus an add of the new one in the same Git Trees commit so history is not orphaned. Touch points: `ScoreStorage`, `DefaultDataRepository`, the Library/Workspace UI.
- **Auto-close brackets as you type.** Phase 3 listed auto-matching braces; only the Quick-Symbol pairs (`{`, `<`, `<<`, wrap-selection) exist so far.
- **Beaming and richer engraving in the preview** (beams, slurs, ties, dynamics, key signatures, chords) come for free with the upstream LilyPond build; do not add them to the stand-in `lilypond_cairo_driver.cpp`.
