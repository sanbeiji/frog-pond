# FrogPond Workspace UI Polish (Tablet & Phone) — 2026-12-06

## Problem Definition
On tablets and phones, FrogPond’s Workspace currently loses valuable vertical and horizontal editing space to stacked toolbars, wide Material 3 button pills (`minWidth = 58 dp` causing `⋮` to wrap onto its own row), an always-visible navigation rail during editing, and a fixed `50/50` split pane. In addition, zooming into the engraved PDF locks horizontal scrolling to the left edge (`maxValue == 0`), and the app has no user-facing appearance/dark-mode setting despite already having dark color and syntax palettes.

## Guardrails
- **Editor Real Estate First:** Neither the Editor header nor the PDF preview header may wrap controls onto an extra line when resized; secondary controls progressively overflow into `⋮` as pane width narrows.
- **Zero-Reflow Navigation in Workspace (Tablet/Wide):** Entering the Workspace hides the permanent rail and exposes a top-left `☰` button that opens navigation as a modal overlay drawer (dismissible via scrim tap or `Esc`) without shifting the split-pane layout; Scores and Settings keep the permanent rail on wide screens, and compact phones keep the existing bottom navigation bar (auto-hidden when the soft keyboard is visible).
- **Safe Resizable Split Pane:** The draggable divider between Editor and PDF preview is clamped to `25%–75%` and a minimum of `260 dp` per pane so neither side can become unusable; double-tapping the handle snaps back to `50/50`.
- **Exact Point-and-Click & Bounded Memory Under 2D Zoom/Pan:** Free 2D panning, pinch/button zoom (`50%–300%`), and **Fit page** must preserve sub-pixel-accurate `textedit://` hit-testing and stay within the existing `48 MiB` LRU bitmap cache and single-page pixel cap.
- **Faithful Paper by Default + Accessible Dark Mode:** Appearance defaults to **System** with explicit **Light** / **Dark** overrides that also sync Android edge-to-edge status/navigation bar icon contrast; sheet music pages render as white paper on a theme-aware backdrop by default, with an opt-in **Invert sheet music in dark mode** toggle in Settings.
- **Persistent User Preferences:** Theme mode, dark-mode sheet music inversion, editor toggles (auto-indent, auto-close pairs), and tablet split-pane ratio persist across app restarts via `SharedPreferences`.

## Evaluation/Verification Criteria
- **JVM Unit Tests (`./gradlew testDebugUnitTest`):**
  - All existing 70 unit tests pass, plus new tests covering:
    - Split-pane ratio clamping (`25%–75%` and `260 dp` min width) and double-tap reset math.
    - 2D zoom/pan offset clamping, focal-point zoom math, **Fit page** scale calculation, and `PdfHitTester` coordinate mapping under zoomed/panned transforms.
    - `UserPreferences` persistence & default values (`ThemeMode`, `invertSheetMusicInDarkMode`, `autoIndentEnabled`, `autoClosePairsEnabled`, `workspaceSplitRatio`).
- **Live Emulator Verification (`emulator-5556` Pixel Tablet & `emulator-5554` Phone):**
  - Tablet Workspace hides the left rail by default, opens/closes the modal navigation drawer cleanly via `☰` / scrim / `Esc`, and keeps Scores/Settings with the standard rail.
  - Editor uses Layout A (2 slim top rows + bottom IDE status footer) and PDF preview uses a single-row header; dragging the divider narrow triggers progressive overflow into `⋮` with zero wrapping, and double-tapping resets to `50/50`.
  - Zooming in (`150%–300%`) allows smooth 2D dragging to reach the left/right edges and across pages; **Fit page** shows a full page; tapping a notehead while zoomed & panned still jumps to the exact `Ln:Col`.
  - Toggling **System / Light / Dark** and **Invert sheet music in dark mode** in Settings immediately updates UI, syntax highlighting, status-bar icon contrast, and PDF appearance, and persists across force-stop + relaunch.

## Proposed Technical Plan

### 1. Persisted User Preferences & Dark Mode (`UserPreferences.kt`, `MainActivity.kt`, `Theme.kt`, `MainScreen.kt`)
- [x] Add `UserPreferencesRepository` backed by `SharedPreferences` (`frogpond_preferences`) with `StateFlow<UserPreferencesState>` (`ThemeMode`, `invertSheetMusicInDarkMode`, `autoIndentEnabled`, `autoClosePairsEnabled`, `workspaceSplitRatio`).
- [x] Wire `MainActivity` to apply `FrogPondTheme(darkTheme = effectiveDarkTheme)` and update `enableEdgeToEdge(...)` status/navigation bar icon contrast dynamically.
- [x] Add **Appearance** card to `SettingsPane` with `System` / `Light` / `Dark` segmented selector and **Invert sheet music in dark mode** switch, and persist editor toggles.

### 2. Tablet Workspace Modal Navigation Drawer (`Navigation.kt`)
- [x] Hide the permanent `NavigationRail` while `isWideScreen && isWorkspaceActive`, keeping it on Scores & Settings and keeping bottom bar behavior on compact phones.
- [x] Wrap Workspace in Material 3 `ModalNavigationDrawer` (`gesturesEnabled = isWideScreen && isWorkspaceActive`, closed by default, `Esc` dismisses when open) with `☰` trigger in the Workspace top-left header.

### 3. Resizable Split-Pane Workspace Divider (`WorkspaceSplitMath.kt`, `Navigation.kt`)
- [x] Clamp split ratio (`25%–75%` and `>= 260 dp` per pane) via `WorkspaceSplitMath`.
- [x] Replace static `VerticalDivider()` with `ResizableSplitDivider` (`20.dp` touch target, hairline + pill grip, horizontal resize hover cursor, root-coordinate drag-to-resize, double-tap reset to `50/50`, persisted across restarts).

### 4. Compact Editor Chrome & Progressive Overflow (`WorkspaceEditorPane.kt`)
- [x] Layout A Row 1: `[☰]` + `score.title` + compact Undo/Redo + Preview button + `[⋮]` with progressive width overflow (shortening `Preview` label and folding Undo/Redo into `⋮` at narrow widths).
- [x] Layout A Row 2: single-line horizontally scrollable file tabs (`• main.ly`, `parts/*.ly`, `+ Add part`) + compact `⌨ {}` symbol-bar toggle chip replacing `"Physical keyboard active (show symbols)"`.
- [x] Move `Ln X, Col Y • <statusBanner>` and `SaveStatusLabel` into a slim IDE-style bottom footer under the editor.

### 5. Single-Row PDF Preview Header & Progressive Overflow (`MainScreen.kt`, `PdfScorePreview.kt`)
- [x] Strip `(slug.pdf)` and post-compile `Tap a notehead → ...` subtitle; keep single-row `BoxWithConstraints` header with tight `28.dp` min-width controls and `⋮` on the same line.
- [x] Progressively fold title (`Sheet music`), `Fit` button, and `+`/`−`/`100%` zoom buttons into `⋮` as pane width narrows.

### 6. Free 2D PDF Zoom/Pan, Fit Page & Dark-Mode Sheet Music Inversion (`PdfViewportMath.kt`, `PdfScorePreview.kt`)
- [x] Replace broken `.fillMaxSize().horizontalScroll(...)` + `LazyColumn` nesting with unified 2D viewport (`50%–300%` zoom, **Fit page**, focal-point pinch/button zoom, single-finger/mouse 2D pan, mouse wheel scroll, clamped bounds, virtualized visible pages + 1 buffer).
- [x] Preserve exact Point-and-Click tap coordinate mapping and `48 MiB` LRU bitmap cache bounds.
- [x] Apply theme-aware backdrop (`surfaceContainerLow`) and optional dark-mode charcoal paper inversion `ColorFilter` when `isDarkTheme && invertSheetMusicInDarkMode`.

### 7. Verification & `README.md`
- [x] Added unit tests (`WorkspaceSplitMathTest`, `PdfViewportMathTest`, `UserPreferencesTest`) and updated `LiveEngravingPreviewTest` selectors; `./gradlew testDebugUnitTest` passed (**80/80**, 0 failures, 0 skipped) and `./gradlew :app:assembleDebug` built cleanly.
- [x] Deployed and verified interactively on `emulator-5556` (Pixel Tablet) and `emulator-5554` (phone), plus `LiveEngravingPreviewTest` passed (`1/1`) on `emulator-5556`.
- [x] Updated `README.md` with current engine status and Workspace UI polish highlights.
