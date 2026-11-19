package com.frogpond.editor.ui.main

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlexAlignItems
import androidx.compose.foundation.layout.FlexBox
import androidx.compose.foundation.layout.FlexWrap
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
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
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.mediaQuery
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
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
  ExperimentalLayoutApi::class,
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
  modifier: Modifier = Modifier,
) {
  val hasPhysicalKeyboard = mediaQuery { keyboardKind == UiMediaScope.KeyboardKind.Physical }
  var forceShowTouchToolbar by rememberSaveable { mutableStateOf(false) }
  var selectedFileTab by rememberSaveable(score.id) { mutableStateOf(score.mainFileName) }
  val symbolToolbarScrollState = rememberScrollState()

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
  // replacement (AI accept, future GitHub pull) bumps externalRevision, so typing is never clobbered.
  val editorState = remember(score.id, activeFile, score.externalRevision) {
    CodeEditorState(score.sourceOf(activeFile).orEmpty())
  }

  Column(
    modifier = modifier
      .fillMaxSize()
      .imePadding()
      .padding(12.dp),
    verticalArrangement = Arrangement.spacedBy(8.dp),
  ) {
    FlexBox(
      config = {
        wrap(FlexWrap.Wrap)
        alignItems(FlexAlignItems.Center)
        gap(8.dp)
      },
      modifier = Modifier.fillMaxWidth(),
    ) {
      Text(
        text = "${score.title} (${score.mainFileName})",
        style = MaterialTheme.typography.titleMedium,
        fontWeight = FontWeight.Bold,
        modifier = Modifier.flex { grow(1f) },
      )

      TooltipBox(
        positionProvider = TooltipDefaults.rememberTooltipPositionProvider(
          positioning = TooltipAnchorPosition.Above,
        ),
        tooltip = { PlainTooltip { Text("Compile and preview sheet music (Ctrl+Enter)") } },
        state = rememberTooltipState(),
      ) {
        Button(
          onClick = onCompileAndPreview,
          modifier = Modifier.pointerHoverIcon(PointerIcon.Hand),
        ) {
          Text("▶ Preview PDF & MIDI")
        }
      }

      TooltipBox(
        positionProvider = TooltipDefaults.rememberTooltipPositionProvider(
          positioning = TooltipAnchorPosition.Above,
        ),
        tooltip = {
          PlainTooltip {
            Text(
              if (!isOnline) {
                "AI composition unavailable while offline"
              } else if (!geminiConfigured) {
                "Configure Gemini API key in Settings first"
              } else {
                "Open Gemini AI composition assistant (Ctrl+I)"
              },
            )
          }
        },
        state = rememberTooltipState(),
      ) {
        FilledTonalButton(
          onClick = onOpenAiAssistant,
          enabled = isOnline && geminiConfigured,
          modifier = Modifier.pointerHoverIcon(
            if (isOnline && geminiConfigured) PointerIcon.Hand else PointerIcon.Default,
          ),
        ) {
          Text(if (isOnline) "✨ AI Compose" else "✨ AI (Offline)")
        }
      }

      TooltipBox(
        positionProvider = TooltipDefaults.rememberTooltipPositionProvider(
          positioning = TooltipAnchorPosition.Above,
        ),
        tooltip = {
          PlainTooltip {
            Text(
              if (isOnline) {
                "Commit project & PDF/MIDI to GitHub FrogPondScores (Ctrl+Shift+G)"
              } else {
                "Connect to the internet to commit to GitHub"
              },
            )
          }
        },
        state = rememberTooltipState(),
      ) {
        OutlinedButton(
          onClick = onCommitToGitHub,
          enabled = isOnline,
          modifier = Modifier.pointerHoverIcon(
            if (isOnline) PointerIcon.Hand else PointerIcon.Default,
          ),
        ) {
          Text(if (score.isSyncedToGitHub) "GitHub ✓" else "Commit to GitHub")
        }
      }
    }

    // File tabs for multi-file scores (main score + parts/*.ly)
    if (allFiles.size > 1) {
      FlexBox(
        config = {
          wrap(FlexWrap.Wrap)
          gap(6.dp)
        },
        modifier = Modifier.fillMaxWidth(),
      ) {
        allFiles.forEach { fileName ->
          AssistChip(
            onClick = { selectedFileTab = fileName },
            label = {
              Text(
                text = if (fileName == activeFile) "● $fileName" else fileName,
                fontFamily = FontFamily.Monospace,
              )
            },
            modifier = Modifier.pointerHoverIcon(PointerIcon.Hand),
          )
        }
      }
    }

    // Status & cursor bar
    Row(
      modifier = Modifier.fillMaxWidth(),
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
        modifier = Modifier.weight(1f, fill = false),
      )
      SaveStatusLabel(saveStatus)
      if (hasPhysicalKeyboard) {
        AssistChip(
          onClick = { forceShowTouchToolbar = !forceShowTouchToolbar },
          label = {
            Text(
              if (forceShowTouchToolbar) "Hide Symbol Bar" else "Physical Keyboard Active (Show Symbols)",
              style = MaterialTheme.typography.labelSmall,
            )
          },
          modifier = Modifier.pointerHoverIcon(PointerIcon.Hand),
        )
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
            .heightIn(max = 120.dp)
            .verticalScroll(rememberScrollState())
            .padding(10.dp),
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
        modifier = Modifier
          .weight(1f)
          .fillMaxWidth(),
      )
    }

    // Quick-Symbol Toolbar: docked above the on-screen keyboard (imePadding) and hidden when a
    // physical keyboard is attached. Symbols insert at the caret, or wrap the current selection.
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
            .padding(horizontal = 8.dp, vertical = 2.dp),
          horizontalArrangement = Arrangement.spacedBy(6.dp),
          verticalAlignment = Alignment.CenterVertically,
        ) {
          LILYPOND_QUICK_SYMBOLS.forEach { symbol ->
            AssistChip(
              onClick = { editorState.insert(symbol) }, // the editor reports the change like any other edit
              label = {
                Text(
                  text = symbol.label,
                  fontFamily = FontFamily.Monospace,
                  fontWeight = FontWeight.Bold,
                )
              },
              modifier = Modifier.pointerHoverIcon(PointerIcon.Hand),
            )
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
