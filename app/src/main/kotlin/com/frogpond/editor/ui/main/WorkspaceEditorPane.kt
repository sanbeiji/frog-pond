package com.frogpond.editor.ui.main

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.PlainTooltip
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TooltipAnchorPosition
import androidx.compose.material3.TooltipBox
import androidx.compose.material3.TooltipDefaults
import androidx.compose.material3.rememberTooltipState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ExperimentalMediaQueryApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.UiMediaScope
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.mediaQuery
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.frogpond.editor.FrogPondFeatureFlags
import com.frogpond.editor.editor.CodeEditorState
import com.frogpond.editor.editor.EditorJump
import com.frogpond.editor.editor.LILYPOND_QUICK_SYMBOLS
import com.frogpond.editor.editor.LilyPondCodeEditor
import com.frogpond.editor.model.ScoreProject
import java.io.File
import java.text.DateFormat
import java.util.Date

private const val MAX_DIAGNOSTICS_SHOWN = 50

@OptIn(
  ExperimentalComposeUiApi::class,
  ExperimentalMediaQueryApi::class,
  ExperimentalMaterial3Api::class,
)
@Composable
fun WorkspaceEditorMainPane(
  score: ScoreProject,
  cursorLine: Int,
  cursorColumn: Int,
  statusBanner: String,
  saveStatus: SaveStatus,
  isOnline: Boolean,
  geminiConfigured: Boolean,
  jumpRequest: EditorJump?,
  onSourceChange: (fileName: String, text: String) -> Unit,
  onCursorChange: (line: Int, column: Int) -> Unit,
  onJumpToLocation: (fileName: String?, line: Int, column: Int) -> Unit,
  onJumpConsumed: (nonce: Int) -> Unit,
  onCompileAndPreview: () -> Unit,
  onOpenAiAssistant: () -> Unit,
  onCommitToGitHub: () -> Unit,
  onActiveFileChanged: (String) -> Unit = {},
  onRequestShareSource: (fileName: String) -> Unit = {},
  onRequestRenameScore: () -> Unit = {},
  onRequestDuplicateScore: () -> Unit = {},
  onRequestDeleteScore: () -> Unit = {},
  onAddPartFile: (partNameInput: String, insertInclude: Boolean, onCreated: (String) -> Unit) -> Unit = { _, _, _ -> },
  onRenamePartFile: (oldPartPath: String, newPartNameInput: String, onRenamed: (String) -> Unit) -> Unit = { _, _, _ -> },
  onDeletePartFile: (partPath: String, removeInclude: Boolean, onDeleted: () -> Unit) -> Unit = { _, _, _ -> },
  autoIndentEnabled: Boolean = true,
  autoClosePairsEnabled: Boolean = true,
  isCompactScreen: Boolean = false,
  isImeVisible: Boolean = false,
  onOpenNavigationDrawer: (() -> Unit)? = null,
  modifier: Modifier = Modifier,
) {
  val hasPhysicalKeyboard = mediaQuery { keyboardKind == UiMediaScope.KeyboardKind.Physical }
  val isCompactTyping = isCompactScreen && isImeVisible
  var forceShowTouchToolbar by rememberSaveable { mutableStateOf(false) }
  var selectedFileTab by rememberSaveable(score.id) { mutableStateOf(score.mainFileName) }
  val symbolToolbarScrollState = rememberScrollState()
  val fileTabScrollState = rememberScrollState()

  var scoreMenuExpanded by remember { mutableStateOf(false) }
  var partMenuForPath by remember { mutableStateOf<String?>(null) }
  var showAddPartDialog by remember { mutableStateOf(false) }
  var partToRename by remember { mutableStateOf<String?>(null) }
  var partToDelete by remember { mutableStateOf<String?>(null) }

  val allFiles = score.allFileNames
  val activeFile = if (selectedFileTab in allFiles) selectedFileTab else score.mainFileName
  LaunchedEffect(activeFile) {
    onActiveFileChanged(activeFile)
  }

  // A jump that targets another file switches tabs first; the editor for that file then applies it.
  LaunchedEffect(jumpRequest?.nonce) {
    val jump = jumpRequest ?: return@LaunchedEffect
    val target = jump.fileName ?: return@LaunchedEffect
    val resolvedTab = if (target in allFiles) {
      target
    } else {
      allFiles.firstOrNull { File(it).name == File(target).name }
    }
    if (resolvedTab != null) {
      selectedFileTab = resolvedTab
    } else {
      onJumpConsumed(jump.nonce) // unknown file (e.g. a missing \include): nothing to move to
    }
  }
  val editorJump = jumpRequest?.takeIf { jump ->
    jump.fileName == null || jump.fileName == activeFile || File(jump.fileName).name == File(activeFile).name
  }

  // Editor text is owned by the editor; it only reloads when the file/score changes or an external
  // replacement (part \include update, rename, Files-app edit, AI accept) bumps externalRevision.
  val editorState = remember(score.id, activeFile, score.externalRevision) {
    CodeEditorState(score.sourceOf(activeFile).orEmpty())
  }

  if (showAddPartDialog) {
    AddPartDialog(
      mainFileName = score.mainFileName,
      existingPartPaths = score.partFiles.keys,
      onDismiss = { showAddPartDialog = false },
      onAddPart = { partNameInput, insertInclude ->
        showAddPartDialog = false
        onAddPartFile(partNameInput, insertInclude) { createdPath ->
          selectedFileTab = createdPath
        }
      },
    )
  }

  partToRename?.let { oldPath ->
    RenamePartDialog(
      currentPartPath = oldPath,
      otherPartPaths = score.partFiles.keys - oldPath,
      onDismiss = { partToRename = null },
      onRenamePart = { newPartName ->
        partToRename = null
        onRenamePartFile(oldPath, newPartName) { renamedPath ->
          selectedFileTab = renamedPath
        }
      },
    )
  }

  partToDelete?.let { pathToDelete ->
    DeletePartDialog(
      partPath = pathToDelete,
      mainFileName = score.mainFileName,
      onDismiss = { partToDelete = null },
      onConfirmDelete = { removeInclude ->
        partToDelete = null
        onDeletePartFile(pathToDelete, removeInclude) {
          if (selectedFileTab == pathToDelete) {
            selectedFileTab = score.mainFileName
          }
        }
      },
    )
  }

  Column(
    modifier = modifier
      .fillMaxSize()
      .statusBarsPadding()
      .imePadding()
      .padding(
        start = if (isCompactTyping) 8.dp else 12.dp,
        end = if (isCompactTyping) 8.dp else 12.dp,
        top = if (isCompactTyping) 4.dp else 12.dp,
        bottom = if (isImeVisible) 2.dp else 12.dp,
      )
      .onPreviewKeyEvent { event ->
        if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
        when {
          event.isCtrlPressed && !event.isShiftPressed && event.key == Key.Z -> {
            if (editorState.canUndo) {
              editorState.undo()
              true
            } else {
              false
            }
          }
          event.isCtrlPressed && (
            (event.isShiftPressed && event.key == Key.Z) ||
              (!event.isShiftPressed && event.key == Key.Y)
          ) -> {
            if (editorState.canRedo) {
              editorState.redo()
              true
            } else {
              false
            }
          }
          else -> false
        }
      },
    verticalArrangement = Arrangement.spacedBy(if (isCompactTyping) 4.dp else 6.dp),
  ) {
    // Row 1: Single-line workspace header with progressive overflow into ⋮ as width narrows.
    BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
      val showInlineHistory = maxWidth >= 340.dp
      val showFullPreviewLabel = maxWidth >= 290.dp
      val showInlineFeatureButtons = maxWidth >= 520.dp

      Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        modifier = Modifier.fillMaxWidth(),
      ) {
        if (onOpenNavigationDrawer != null) {
          TooltipBox(
            positionProvider = TooltipDefaults.rememberTooltipPositionProvider(
              positioning = TooltipAnchorPosition.Below,
            ),
            tooltip = { PlainTooltip { Text("Open navigation menu") } },
            state = rememberTooltipState(),
          ) {
            OutlinedButton(
              onClick = onOpenNavigationDrawer,
              border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
              contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
              modifier = Modifier
                .defaultMinSize(minWidth = 32.dp, minHeight = 30.dp)
                .height(30.dp)
                .semantics { contentDescription = "Open navigation menu" }
                .pointerHoverIcon(PointerIcon.Hand),
            ) {
              Text("☰", style = MaterialTheme.typography.titleSmall)
            }
          }
        }

        Text(
          text = score.title,
          style = if (isCompactTyping) MaterialTheme.typography.titleSmall else MaterialTheme.typography.titleMedium,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
          modifier = Modifier.weight(1f),
        )

        if (showInlineHistory) {
          val historyBorderColor = if (editorState.canUndo) {
            MaterialTheme.colorScheme.outline
          } else {
            MaterialTheme.colorScheme.outlineVariant
          }
          val redoBorderColor = if (editorState.canRedo) {
            MaterialTheme.colorScheme.outline
          } else {
            MaterialTheme.colorScheme.outlineVariant
          }
          TooltipBox(
            positionProvider = TooltipDefaults.rememberTooltipPositionProvider(
              positioning = TooltipAnchorPosition.Below,
            ),
            tooltip = { PlainTooltip { Text("Undo (Ctrl+Z)") } },
            state = rememberTooltipState(),
          ) {
            OutlinedButton(
              onClick = { editorState.undo() },
              enabled = editorState.canUndo,
              border = BorderStroke(1.dp, historyBorderColor),
              contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
              modifier = Modifier
                .defaultMinSize(minWidth = 32.dp, minHeight = 30.dp)
                .height(30.dp)
                .semantics { contentDescription = "Undo edit" }
                .pointerHoverIcon(if (editorState.canUndo) PointerIcon.Hand else PointerIcon.Default),
            ) {
              Text(
                text = "↶",
                style = MaterialTheme.typography.titleSmall,
                color = if (editorState.canUndo) {
                  MaterialTheme.colorScheme.onSurface
                } else {
                  MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
                },
              )
            }
          }

          TooltipBox(
            positionProvider = TooltipDefaults.rememberTooltipPositionProvider(
              positioning = TooltipAnchorPosition.Below,
            ),
            tooltip = { PlainTooltip { Text("Redo (Ctrl+Shift+Z)") } },
            state = rememberTooltipState(),
          ) {
            OutlinedButton(
              onClick = { editorState.redo() },
              enabled = editorState.canRedo,
              border = BorderStroke(1.dp, redoBorderColor),
              contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
              modifier = Modifier
                .defaultMinSize(minWidth = 32.dp, minHeight = 30.dp)
                .height(30.dp)
                .semantics { contentDescription = "Redo edit" }
                .pointerHoverIcon(if (editorState.canRedo) PointerIcon.Hand else PointerIcon.Default),
            ) {
              Text(
                text = "↷",
                style = MaterialTheme.typography.titleSmall,
                color = if (editorState.canRedo) {
                  MaterialTheme.colorScheme.onSurface
                } else {
                  MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
                },
              )
            }
          }
        }

        TooltipBox(
          positionProvider = TooltipDefaults.rememberTooltipPositionProvider(
            positioning = TooltipAnchorPosition.Below,
          ),
          tooltip = { PlainTooltip { Text("Compile and preview sheet music (Ctrl+Enter)") } },
          state = rememberTooltipState(),
        ) {
          Button(
            onClick = onCompileAndPreview,
            contentPadding = PaddingValues(
              horizontal = if (showFullPreviewLabel) 12.dp else 8.dp,
              vertical = 0.dp,
            ),
            modifier = Modifier
              .defaultMinSize(minWidth = 36.dp, minHeight = 30.dp)
              .height(30.dp)
              .semantics { contentDescription = "Compile and preview sheet music" }
              .pointerHoverIcon(PointerIcon.Hand),
          ) {
            Text(
              text = if (showFullPreviewLabel) "▶ Preview" else "▶",
              style = MaterialTheme.typography.labelMedium,
            )
          }
        }

        if (FrogPondFeatureFlags.enableAiAssistant && showInlineFeatureButtons) {
          FilledTonalButton(
            onClick = onOpenAiAssistant,
            enabled = isOnline && geminiConfigured,
            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
            modifier = Modifier
              .defaultMinSize(minWidth = 36.dp, minHeight = 30.dp)
              .height(30.dp)
              .pointerHoverIcon(
                if (isOnline && geminiConfigured) PointerIcon.Hand else PointerIcon.Default,
              ),
          ) {
            Text(
              text = if (isOnline) "✨ AI compose" else "✨ AI (offline)",
              style = MaterialTheme.typography.labelMedium,
            )
          }
        }

        if (FrogPondFeatureFlags.enableCloudSync && showInlineFeatureButtons) {
          OutlinedButton(
            onClick = onCommitToGitHub,
            enabled = isOnline,
            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
            modifier = Modifier
              .defaultMinSize(minWidth = 36.dp, minHeight = 30.dp)
              .height(30.dp)
              .pointerHoverIcon(
                if (isOnline) PointerIcon.Hand else PointerIcon.Default,
              ),
          ) {
            Text(
              text = if (score.isSyncedToGitHub) "GitHub ✓" else "Commit to GitHub",
              style = MaterialTheme.typography.labelMedium,
            )
          }
        }

        Box {
          OutlinedButton(
            onClick = { scoreMenuExpanded = true },
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
            modifier = Modifier
              .defaultMinSize(minWidth = 32.dp, minHeight = 30.dp)
              .height(30.dp)
              .semantics { contentDescription = "Score project actions" }
              .pointerHoverIcon(PointerIcon.Hand),
          ) {
            Text("⋮", style = MaterialTheme.typography.labelMedium)
          }
          DropdownMenu(
            expanded = scoreMenuExpanded,
            onDismissRequest = { scoreMenuExpanded = false },
          ) {
            if (!showInlineHistory) {
              DropdownMenuItem(
                text = { Text("Undo", style = MaterialTheme.typography.bodyLarge) },
                enabled = editorState.canUndo,
                onClick = {
                  scoreMenuExpanded = false
                  editorState.undo()
                },
              )
              DropdownMenuItem(
                text = { Text("Redo", style = MaterialTheme.typography.bodyLarge) },
                enabled = editorState.canRedo,
                onClick = {
                  scoreMenuExpanded = false
                  editorState.redo()
                },
              )
              HorizontalDivider()
            }
            if (FrogPondFeatureFlags.enableAiAssistant && !showInlineFeatureButtons) {
              DropdownMenuItem(
                text = { Text("AI compose", style = MaterialTheme.typography.bodyLarge) },
                enabled = isOnline && geminiConfigured,
                onClick = {
                  scoreMenuExpanded = false
                  onOpenAiAssistant()
                },
              )
            }
            if (FrogPondFeatureFlags.enableCloudSync && !showInlineFeatureButtons) {
              DropdownMenuItem(
                text = { Text("Commit to GitHub", style = MaterialTheme.typography.bodyLarge) },
                enabled = isOnline,
                onClick = {
                  scoreMenuExpanded = false
                  onCommitToGitHub()
                },
              )
            }
            DropdownMenuItem(
              text = { Text("Share LilyPond source", style = MaterialTheme.typography.bodyLarge) },
              onClick = {
                scoreMenuExpanded = false
                onRequestShareSource(activeFile)
              },
            )
            DropdownMenuItem(
              text = { Text("Rename score…", style = MaterialTheme.typography.bodyLarge) },
              onClick = {
                scoreMenuExpanded = false
                onRequestRenameScore()
              },
            )
            DropdownMenuItem(
              text = { Text("Duplicate score", style = MaterialTheme.typography.bodyLarge) },
              onClick = {
                scoreMenuExpanded = false
                onRequestDuplicateScore()
              },
            )
            DropdownMenuItem(
              text = {
                Text(
                  text = "Delete score…",
                  style = MaterialTheme.typography.bodyLarge,
                  color = MaterialTheme.colorScheme.error,
                )
              },
              onClick = {
                scoreMenuExpanded = false
                onRequestDeleteScore()
              },
            )
          }
        }
      }
    }

    // Row 2: Slim single-line file tab strip + compact physical-keyboard symbol bar toggle.
    if (!isCompactTyping || allFiles.size > 1) {
      Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        modifier = Modifier.fillMaxWidth(),
      ) {
        Row(
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(6.dp),
          modifier = Modifier
            .weight(1f)
            .horizontalScroll(fileTabScrollState),
        ) {
          allFiles.forEach { fileName ->
            val isActive = fileName == activeFile
            val isPartFile = fileName != score.mainFileName
            Box {
              AssistChip(
                onClick = {
                  if (isActive && isPartFile) {
                    partMenuForPath = fileName
                  } else {
                    selectedFileTab = fileName
                  }
                },
                label = {
                  Text(
                    text = when {
                      isActive && isPartFile -> "● $fileName ▾"
                      isActive -> "● $fileName"
                      else -> fileName
                    },
                    fontFamily = FontFamily.Monospace,
                    style = MaterialTheme.typography.labelMedium,
                  )
                },
                modifier = Modifier
                  .height(30.dp)
                  .pointerHoverIcon(PointerIcon.Hand),
              )
              if (isPartFile) {
                DropdownMenu(
                  expanded = partMenuForPath == fileName,
                  onDismissRequest = { partMenuForPath = null },
                ) {
                  DropdownMenuItem(
                    text = { Text("Rename part…", style = MaterialTheme.typography.bodyLarge) },
                    onClick = {
                      partMenuForPath = null
                      partToRename = fileName
                    },
                  )
                  DropdownMenuItem(
                    text = {
                      Text(
                        text = "Delete part…",
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.error,
                      )
                    },
                    onClick = {
                      partMenuForPath = null
                      partToDelete = fileName
                    },
                  )
                }
              }
            }
          }

          AssistChip(
            onClick = { showAddPartDialog = true },
            label = { Text("+ Add part", style = MaterialTheme.typography.labelMedium) },
            modifier = Modifier
              .height(30.dp)
              .pointerHoverIcon(PointerIcon.Hand),
          )
        }

        if (hasPhysicalKeyboard) {
          TooltipBox(
            positionProvider = TooltipDefaults.rememberTooltipPositionProvider(
              positioning = TooltipAnchorPosition.Below,
            ),
            tooltip = {
              PlainTooltip {
                Text(
                  if (forceShowTouchToolbar) "Hide touch quick-symbol bar" else "Show touch quick-symbol bar",
                )
              }
            },
            state = rememberTooltipState(),
          ) {
            AssistChip(
              onClick = { forceShowTouchToolbar = !forceShowTouchToolbar },
              label = {
                Text(
                  text = if (forceShowTouchToolbar) "Hide ⌨" else "⌨ {}",
                  style = MaterialTheme.typography.labelSmall,
                )
              },
              modifier = Modifier
                .height(30.dp)
                .semantics { contentDescription = "Toggle quick-symbol bar" }
                .pointerHoverIcon(PointerIcon.Hand),
            )
          }
        }
      }
    }

    // Compiler / syntax diagnostics: tap one to jump to its file, line and column.
    if (score.diagnostics.isNotEmpty()) {
      Card(
        colors = CardDefaults.cardColors(
          containerColor = MaterialTheme.colorScheme.errorContainer,
        ),
        modifier = Modifier.fillMaxWidth(),
      ) {
        Column(
          modifier = Modifier
            .heightIn(max = if (isCompactTyping) 72.dp else 120.dp)
            .verticalScroll(rememberScrollState())
            .padding(if (isCompactTyping) 6.dp else 10.dp),
        ) {
          score.diagnostics.take(MAX_DIAGNOSTICS_SHOWN).forEach { diag ->
            Text(
              text = "${diag.fileName}:${diag.line}:${diag.column}: ${if (diag.isError) "error" else "warning"}: ${diag.message}",
              fontFamily = FontFamily.Monospace,
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.onErrorContainer,
              modifier = Modifier
                .fillMaxWidth()
                .pointerHoverIcon(PointerIcon.Hand)
                .clickable { onJumpToLocation(diag.fileName, diag.line, diag.column) },
            )
          }
          val hidden = score.diagnostics.size - MAX_DIAGNOSTICS_SHOWN
          if (hidden > 0) {
            Text(
              text = "… and $hidden more",
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.onErrorContainer,
            )
          }
        }
      }
    }

    key(score.id, activeFile, score.externalRevision) {
      LilyPondCodeEditor(
        state = editorState,
        fileName = activeFile,
        diagnostics = score.diagnostics,
        jumpRequest = editorJump,
        onTextChange = { text -> onSourceChange(activeFile, text) },
        onCursorChange = onCursorChange,
        onJumpConsumed = onJumpConsumed,
        autoIndentEnabled = autoIndentEnabled,
        autoClosePairsEnabled = autoClosePairsEnabled,
        modifier = Modifier
          .weight(1f)
          .fillMaxWidth(),
      )
    }

    // Slim IDE-style bottom status footer (reclaims top space and avoids truncation)
    Row(
      modifier = Modifier
        .fillMaxWidth()
        .padding(top = 2.dp),
      horizontalArrangement = Arrangement.spacedBy(8.dp),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Text(
        text = buildString {
          append("Ln $cursorLine, Col $cursorColumn")
          if (statusBanner.isNotBlank()) append(" • $statusBanner")
        },
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.weight(1f),
      )
      SaveStatusLabel(saveStatus)
    }

    // Quick-Symbol Toolbar: slim keyboard accessory strip docked flush above the soft keyboard
    // (hidden automatically when a physical keyboard is attached).
    if (!hasPhysicalKeyboard || forceShowTouchToolbar) {
      Surface(
        tonalElevation = 3.dp,
        shape = RoundedCornerShape(8.dp),
        modifier = Modifier.fillMaxWidth(),
      ) {
        Row(
          modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(symbolToolbarScrollState)
            .padding(horizontal = 6.dp, vertical = 4.dp),
          horizontalArrangement = Arrangement.spacedBy(5.dp),
          verticalAlignment = Alignment.CenterVertically,
        ) {
          LILYPOND_QUICK_SYMBOLS.forEach { symbol ->
            Surface(
              onClick = { editorState.insert(symbol) },
              shape = RoundedCornerShape(6.dp),
              color = MaterialTheme.colorScheme.surface,
              border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
              modifier = Modifier
                .defaultMinSize(minWidth = 34.dp, minHeight = 32.dp)
                .height(32.dp)
                .pointerHoverIcon(PointerIcon.Hand),
            ) {
              Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier.padding(horizontal = 10.dp),
              ) {
                Text(
                  text = symbol.label,
                  style = MaterialTheme.typography.labelLarge,
                  fontFamily = FontFamily.Monospace,
                  fontWeight = FontWeight.Bold,
                )
              }
            }
          }
        }
      }
    }
  }
}

@Composable
private fun SaveStatusLabel(status: SaveStatus) {
  val (text, color) = when (status) {
    SaveStatus.Idle -> return
    SaveStatus.Unsaved -> "Saving…" to MaterialTheme.colorScheme.onSurfaceVariant
    is SaveStatus.Saved -> {
      val time = remember(status.atEpochMs) {
        DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(status.atEpochMs))
      }
      "Saved $time" to MaterialTheme.colorScheme.primary
    }
    is SaveStatus.Failed -> "Save failed: ${status.message}" to MaterialTheme.colorScheme.error
  }
  Text(
    text = text,
    style = MaterialTheme.typography.labelSmall,
    color = color,
    maxLines = 1,
    overflow = TextOverflow.Ellipsis,
  )
}
