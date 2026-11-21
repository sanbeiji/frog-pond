# FrogPond MVP Plan: Local-First LilyPond Studio (2026-11-19)

## Overview & Release Roadmap Alignment

With the real upstream **GNU LilyPond 2.24.4 + Guile 3.0.11 + Cairo 1.18.4** `arm64-v8a` engine, multi-page zoomable PDF Point-and-Click preview, MIDI playback, and clean `-dno-point-and-click` SAF/Share export completed (`288eb71`), FrogPond's roadmap is structured into a focused **local-first MVP** followed by three post-MVP phases:

- **MVP (Current Focus) — Local-First LilyPond Studio (`arm64-v8a`):**
  100% offline local project lifecycle, score & part naming/management, core LilyPond code editor ergonomics (auto-indent, auto-closing pairs, undo/redo), Android `DocumentsProvider` integration with the system **Files** app, and clean feature-flagging to hide Post-MVP AI & Cloud Sync UI.
- **Post-MVP Phase 2 — Self-Correcting BYOK AI Composition Assistant:**
  Encrypted API key storage (Jetpack DataStore + Android Keystore), range transforms, multi-voice counterpoint, multimodal PDF/`.ly` orchestration, background 3-retry native compile-verify loop, and Diff View.
- **Post-MVP Phase 3 — `ABI=x86_64` NDK CI Build (Intel/AMD Googlebooks & `x86_64` Emulators):**
  Trigger the existing GitHub Actions cross-build pipeline (`scripts/lilypond-android/`) for `ABI=x86_64` so Intel/AMD Chromebooks/Googlebooks and `x86_64` emulators run natively alongside ARM Googlebooks, tablets, foldables, and phones (`arm64-v8a`).
- **Post-MVP Phase 4 — Socratic Cloud Storage, Sync & Sharing Design + Implementation:**
  A dedicated Socratic design phase (using the `socratic` skill) exploring how scores move off-device (and onto the device), sync across devices, back up, and share with collaborators—evaluating provider-agnostic workflows alongside GitHub (`FrogPondScores`) rather than locking exclusively to GitHub upfront.
- **Post-MVP Phase 5 — Multi-Movement `\include` Projects & External Score Ingestion (Mutopia, GitHub & `.zip`):**
  Support real-world multi-movement/nested `\include` trees (`.ly` + `.ily` siblings/subfolders, `-I` include paths, selectable movement vs. full-`\book` compile targets, legacy `\version` upgrade helpers) and direct score ingestion from `.zip` bundles, Mutopia Project URLs (e.g. Mutopia `#890`, Bach *BWV 1009*), and GitHub repositories.

---

## MVP Implementation Checklist (Complete)

### Workstream 1: Modular Feature Flags & Local Studio Settings Polish
- [x] Create `FrogPondFeatureFlags` (`enableAiAssistant = false`, `enableCloudSync = false`) in `:app`.
- [x] Gate all placeholder AI & GitHub UI surfaces behind `FrogPondFeatureFlags` while keeping underlying data/navigation hooks intact for Post-MVP Phases 2 & 4:
  - Hide `✨ AI Compose` / `✨ AI` buttons, `AiAssistantExtraPane` route/shortcut (`Ctrl+I`), and Settings Gemini card.
  - Hide `Commit to GitHub` buttons, `GitHub ✓` / `Local changes` sync badges, `Ctrl+Shift+G` shortcut, and Settings GitHub card.
- [x] Upgrade `SettingsPane` into a real **MVP Local Studio Settings & Engine Status** screen displaying:
  - Embedded toolchain versions (**GNU LilyPond 2.24.4**, **GNU Guile 3.0.11**, **Cairo 1.18.4**),
  - Local storage path & **Android Files app (`FrogPondScores`)** integration info + **Refresh Scores from Disk**, and
  - Editor ergonomics toggles (smart auto-indent & auto-closing pairs).

### Workstream 2: Score Creation Naming, Rename, Duplicate & Delete
- [x] **Create Score Dialog (Starter Template Flow):**
  - Tapping a Starter Template opens a creation dialog pre-filled with template defaults (**Title** + optional **Composer**).
  - Displays a live preview of the sanitized project folder & main filename: `FrogPondScores/<slug>/<slug>.ly` (automatically disambiguating if `<slug>` already exists).
  - Updates `\header { title = "..." composer = "..." }` inside the generated starter `.ly` source so the engraved score title matches the user's chosen name immediately.
- [x] **Rename Score (Atomic Folder + File + Metadata Rename):**
  - Available from Score Library cards (`⋮`), Score Overview Detail Pane, and Workspace header (`⋮`).
  - Atomically renames `FrogPondScores/<oldSlug>/` -> `FrogPondScores/<newSlug>/`, `<oldSlug>.ly` -> `<newSlug>.ly`, `<oldSlug>.pdf`/`.midi` -> `<newSlug>.pdf`/`.midi`, updates `project.json` (`title`, `composer`, `mainFileName` while keeping `ScoreProject.id` stable), updates self-references, and rejects colliding slugs.
- [x] **Duplicate Score:**
  - Clones `<slug>.ly` and all `parts/*.ly` files into a fresh unique project folder with a new `id`.
- [x] **Delete Score:**
  - Confirmation dialog -> deletes `FrogPondScores/<slug>/` recursively from disk, cancels any pending debounce jobs for that `scoreId`, and updates `selectedScoreId` / Navigation back stack cleanly.
- [x] **Storage Persistence Fixes (`ScoreStorage.kt`):**
  - On cold load (`ScoreStorage.load`), parses `interactiveNotes` from existing `<slug>.pdf` via `PdfPointAndClickParser.parse(...)` so persisted scores immediately support Point-and-Click without waiting for a fresh compile.
  - Prunes orphaned files in `parts/` during `ScoreStorage.save(score)` so deleted/renamed parts do not linger on disk.
  - Adopts raw folders with `.ly` files created externally via the Android / Googlebook Files app.

### Workstream 3: Multi-File `parts/*.ly` Management in the Workspace
- [x] **`+ Part` Action in Workspace File Tabs:**
  - Dialog prompting for part name (sanitized to `parts/<part-slug>.ly`, rejecting collisions or path traversal).
  - Creates `parts/<part-slug>.ly` with a clean LilyPond music variable stub (`violinOne = \relative c' { ... }`).
  - Checkbox (enabled by default): **Insert `\include "parts/<part-slug>.ly"` in `<main>.ly`**, placing it cleanly after `\version` / existing `\include` lines and incrementing `externalRevision`.
- [x] **Rename Part & Delete Part Actions:**
  - Dropdown actions on any active `parts/*.ly` tab to **Rename Part…** or **Delete Part…** (with confirmation).
  - Renaming `parts/<old>.ly` -> `parts/<new>.ly` automatically rewrites `\include "parts/<old>.ly"` -> `\include "parts/<new>.ly"` in `<main>.ly` and sibling parts, updates `activeEditorFile`, and prunes the old file on disk.
  - Deleting `parts/<name>.ly` removes the part tab, optionally removes its `\include` line, and switches `activeEditorFile` back to `<main>.ly`.

### Workstream 4: Core LilyPond Code Editor Enhancements (`CodeEditor.kt`, `LilyPondAutoEdit.kt` & `WorkspaceEditorPane.kt`)
- [x] **Undo & Redo (`TextFieldState.undoState`):**
  - Exposed `canUndo`, `canRedo`, `undo()`, and `redo()` on `CodeEditorState`.
  - Added compact **Undo (`↶`)** and **Redo (`↷`)** controls in the Workspace toolbar and wired `Ctrl+Z`, `Ctrl+Shift+Z`, and `Ctrl+Y`.
- [x] **Smart Auto-Indent on `Enter`:**
  - Implemented `LilyPondAutoEdit` + `LilyPondInputTransformation`: preserves leading whitespace, indents `+2` spaces after `{` or `<<`, and expands `{|}` / `<<|>>` into a 3-line aligned block.
- [x] **Smart Auto-Closing Pairs (`{ }`, `< >`, `<< >>`, `" "`):**
  - Auto-closes pairs outside `%` comments and strings without interfering with `\<` crescendo hairpins; upgrades `<|>` -> `<<|>>` on second `<`; steps over closing `}`, `>`, `"`; and cleans up matching closer when backspacing an empty pair.

### Workstream 5: Android `DocumentsProvider` (`FrogPondScores` in System Files App)
- [x] Shared `LilyPondCompilerService`, `ScoreStorage`, and `DefaultDataRepository` via `FrogPondApplication` with `Lifecycle.Event.ON_RESUME` and external write reload hooks.
- [x] Implemented `FrogPondDocumentsProvider` (`${applicationId}.documents`, `MANAGE_DOCUMENTS`, `DOCUMENTS_PROVIDER`) rooted at `filesDir/FrogPondScores/` supporting `queryRoots`, `queryDocument`, `queryChildDocuments`, `isChildDocument`, `openDocument` (read/write), `createDocument`, `renameDocument`, and `deleteDocument` with strict canonical-path confinement.

### Workstream 6: Verification & Regression Suite
- [x] Unit tests (`./gradlew testDebugUnitTest`): **70/70 passing** (`LilyPondAutoEditTest` 8, `LilyPondSyntaxTest` 25, `PdfHitTesterTest` 3, `FrogPondDocumentPathsTest` 5, `MainScreenViewModelTest` 21, `LilyPondCompilerServiceTest` 7, `PdfPointAndClickParserTest` 1).
- [x] Instrumented & live emulator tests (`ANDROID_SERIAL=emulator-5554 ./gradlew connectedDebugAndroidTest`): **11/11 passing** (`:lilypond-compiler` 6/6, `:app` 5/5 including `FrogPondDocumentsProviderTest` 2/2 and updated `LiveEngravingPreviewTest`), plus live `medium_tablet` UI verification and `dumpsys package` provider verification.
