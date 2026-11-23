package com.frogpond.editor.ui.main

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.frogpond.editor.data.DefaultDataRepository
import com.frogpond.editor.data.ScoreProjectUtils
import com.frogpond.editor.model.ScoreProject
import com.frogpond.editor.model.ScoreTemplate

@Composable
fun CreateScoreDialog(
  template: ScoreTemplate,
  existingSlugs: Set<String>,
  onDismiss: () -> Unit,
  onCreate: (title: String, composer: String) -> Unit,
) {
  var titleInput by rememberSaveable(template.id) { mutableStateOf(template.displayName) }
  var composerInput by rememberSaveable(template.id) { mutableStateOf(DefaultDataRepository.DEFAULT_COMPOSER) }

  val trimmedTitle = titleInput.trim()
  val baseSlug = ScoreProjectUtils.sanitizeSlug(trimmedTitle, fallback = template.defaultSlug)
  val resolvedSlug = remember(baseSlug, existingSlugs) {
    ScoreProjectUtils.uniqueSlug(baseSlug, existingSlugs)
  }
  val wasDisambiguated = resolvedSlug != baseSlug && trimmedTitle.isNotEmpty()

  AlertDialog(
    onDismissRequest = onDismiss,
    title = {
      Text(
        text = "New score — ${template.displayName}",
        style = MaterialTheme.typography.headlineSmall,
      )
    },
    text = {
      Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        OutlinedTextField(
          value = titleInput,
          onValueChange = { titleInput = it },
          label = { Text("Score title", style = MaterialTheme.typography.bodyMedium) },
          singleLine = true,
          isError = trimmedTitle.isEmpty(),
          supportingText = if (trimmedTitle.isEmpty()) {
            { Text("Enter a title for your score", style = MaterialTheme.typography.bodySmall) }
          } else null,
          modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
          value = composerInput,
          onValueChange = { composerInput = it },
          label = { Text("Composer (optional)", style = MaterialTheme.typography.bodyMedium) },
          singleLine = true,
          modifier = Modifier.fillMaxWidth(),
        )
        PathPreviewBadge(
          label = "Local folder & main file",
          path = "FrogPondScores/$resolvedSlug/$resolvedSlug.ly",
          helperNote = if (wasDisambiguated) {
            "Folder '$baseSlug' already exists — using '$resolvedSlug'"
          } else {
            "Updates \\header { title & composer } automatically"
          },
        )
      }
    },
    confirmButton = {
      Button(
        onClick = { onCreate(trimmedTitle, composerInput.trim()) },
        enabled = trimmedTitle.isNotEmpty(),
      ) {
        Text("Create score", style = MaterialTheme.typography.labelLarge)
      }
    },
    dismissButton = {
      TextButton(onClick = onDismiss) {
        Text("Cancel", style = MaterialTheme.typography.labelLarge)
      }
    },
  )
}

@Composable
fun RenameScoreDialog(
  score: ScoreProject,
  otherScoreSlugs: Set<String>,
  onDismiss: () -> Unit,
  onRename: (newTitle: String, newComposer: String) -> Unit,
) {
  var titleInput by rememberSaveable(score.id) { mutableStateOf(score.title) }
  var composerInput by rememberSaveable(score.id) { mutableStateOf(score.composer) }

  val trimmedTitle = titleInput.trim()
  val targetSlug = ScoreProjectUtils.sanitizeSlug(trimmedTitle, fallback = "")
  val validationError = when {
    trimmedTitle.isEmpty() -> "Score title cannot be empty"
    targetSlug.isEmpty() -> "Title must contain at least one letter or number"
    targetSlug in otherScoreSlugs -> "Another score already uses folder '$targetSlug'"
    else -> null
  }

  AlertDialog(
    onDismissRequest = onDismiss,
    title = {
      Text(
        text = "Rename score",
        style = MaterialTheme.typography.headlineSmall,
      )
    },
    text = {
      Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        OutlinedTextField(
          value = titleInput,
          onValueChange = { titleInput = it },
          label = { Text("Score title", style = MaterialTheme.typography.bodyMedium) },
          singleLine = true,
          isError = validationError != null,
          supportingText = validationError?.let { err ->
            { Text(err, style = MaterialTheme.typography.bodySmall) }
          },
          modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
          value = composerInput,
          onValueChange = { composerInput = it },
          label = { Text("Composer", style = MaterialTheme.typography.bodyMedium) },
          singleLine = true,
          modifier = Modifier.fillMaxWidth(),
        )
        if (targetSlug.isNotEmpty()) {
          PathPreviewBadge(
            label = "Renamed folder & main file",
            path = "FrogPondScores/$targetSlug/$targetSlug.ly",
            helperNote = "Renames folder, .ly, .pdf, .midi, and project.json together",
          )
        }
      }
    },
    confirmButton = {
      Button(
        onClick = { onRename(trimmedTitle, composerInput.trim()) },
        enabled = validationError == null,
      ) {
        Text("Rename", style = MaterialTheme.typography.labelLarge)
      }
    },
    dismissButton = {
      TextButton(onClick = onDismiss) {
        Text("Cancel", style = MaterialTheme.typography.labelLarge)
      }
    },
  )
}

@Composable
fun DeleteScoreDialog(
  score: ScoreProject,
  onDismiss: () -> Unit,
  onConfirmDelete: () -> Unit,
) {
  AlertDialog(
    onDismissRequest = onDismiss,
    title = {
      Text(
        text = "Delete score?",
        style = MaterialTheme.typography.headlineSmall,
      )
    },
    text = {
      Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
          text = "Permanently delete \"${score.title}\" and all files inside its local folder?",
          style = MaterialTheme.typography.bodyMedium,
        )
        PathPreviewBadge(
          label = "Folder to delete",
          path = "FrogPondScores/${score.slug}/",
          helperNote = "This cannot be undone.",
        )
      }
    },
    confirmButton = {
      Button(
        onClick = onConfirmDelete,
        colors = ButtonDefaults.buttonColors(
          containerColor = MaterialTheme.colorScheme.error,
          contentColor = MaterialTheme.colorScheme.onError,
        ),
      ) {
        Text("Delete", style = MaterialTheme.typography.labelLarge)
      }
    },
    dismissButton = {
      TextButton(onClick = onDismiss) {
        Text("Cancel", style = MaterialTheme.typography.labelLarge)
      }
    },
  )
}

@Composable
fun AddPartDialog(
  mainFileName: String,
  existingPartPaths: Set<String>,
  onDismiss: () -> Unit,
  onAddPart: (partNameInput: String, insertInclude: Boolean) -> Unit,
) {
  var partInput by rememberSaveable { mutableStateOf("") }
  var insertInclude by rememberSaveable { mutableStateOf(true) }

  val sanitizedPath = ScoreProjectUtils.sanitizePartPath(partInput)
  val validationError = when {
    partInput.isBlank() -> null
    sanitizedPath == null -> "Use letters or numbers for the part name"
    sanitizedPath in existingPartPaths -> "Part '$sanitizedPath' already exists"
    else -> null
  }
  val canConfirm = sanitizedPath != null && validationError == null

  AlertDialog(
    onDismissRequest = onDismiss,
    title = {
      Text(
        text = "Add part file",
        style = MaterialTheme.typography.headlineSmall,
      )
    },
    text = {
      Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        OutlinedTextField(
          value = partInput,
          onValueChange = { partInput = it },
          label = { Text("Part name (e.g. cello, violin-1)", style = MaterialTheme.typography.bodyMedium) },
          singleLine = true,
          isError = validationError != null,
          supportingText = validationError?.let { err ->
            { Text(err, style = MaterialTheme.typography.bodySmall) }
          },
          modifier = Modifier.fillMaxWidth(),
        )
        if (sanitizedPath != null) {
          val variableName = ScoreProjectUtils.lilyPondVariableName(sanitizedPath)
          PathPreviewBadge(
            label = "Part file & LilyPond variable",
            path = sanitizedPath,
            helperNote = "Creates \\$variableName starter stub",
          )
        }
        Row(
          modifier = Modifier
            .fillMaxWidth()
            .clickable { insertInclude = !insertInclude },
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
          Checkbox(
            checked = insertInclude,
            onCheckedChange = { insertInclude = it },
          )
          Text(
            text = "Insert \\include in $mainFileName",
            style = MaterialTheme.typography.bodySmall,
          )
        }
      }
    },
    confirmButton = {
      Button(
        onClick = { onAddPart(partInput, insertInclude) },
        enabled = canConfirm,
      ) {
        Text("Add part", style = MaterialTheme.typography.labelLarge)
      }
    },
    dismissButton = {
      TextButton(onClick = onDismiss) {
        Text("Cancel", style = MaterialTheme.typography.labelLarge)
      }
    },
  )
}

@Composable
fun RenamePartDialog(
  currentPartPath: String,
  otherPartPaths: Set<String>,
  onDismiss: () -> Unit,
  onRenamePart: (newPartNameInput: String) -> Unit,
) {
  val initialStem = currentPartPath.substringAfterLast('/').removeSuffix(".ly")
  var partInput by rememberSaveable(currentPartPath) { mutableStateOf(initialStem) }

  val sanitizedPath = ScoreProjectUtils.sanitizePartPath(partInput)
  val validationError = when {
    partInput.isBlank() -> "Part name cannot be empty"
    sanitizedPath == null -> "Use letters or numbers for the part name"
    sanitizedPath in otherPartPaths -> "Part '$sanitizedPath' already exists"
    else -> null
  }
  val canConfirm = sanitizedPath != null && validationError == null

  AlertDialog(
    onDismissRequest = onDismiss,
    title = {
      Text(
        text = "Rename part",
        style = MaterialTheme.typography.headlineSmall,
      )
    },
    text = {
      Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        OutlinedTextField(
          value = partInput,
          onValueChange = { partInput = it },
          label = { Text("New part name", style = MaterialTheme.typography.bodyMedium) },
          singleLine = true,
          isError = validationError != null,
          supportingText = validationError?.let { err ->
            { Text(err, style = MaterialTheme.typography.bodySmall) }
          },
          modifier = Modifier.fillMaxWidth(),
        )
        if (sanitizedPath != null) {
          PathPreviewBadge(
            label = "Renamed part path",
            path = sanitizedPath,
            helperNote = "Automatically updates \\include \"$currentPartPath\" references",
          )
        }
      }
    },
    confirmButton = {
      Button(
        onClick = { onRenamePart(partInput) },
        enabled = canConfirm,
      ) {
        Text("Rename part", style = MaterialTheme.typography.labelLarge)
      }
    },
    dismissButton = {
      TextButton(onClick = onDismiss) {
        Text("Cancel", style = MaterialTheme.typography.labelLarge)
      }
    },
  )
}

@Composable
fun DeletePartDialog(
  partPath: String,
  mainFileName: String,
  onDismiss: () -> Unit,
  onConfirmDelete: (removeInclude: Boolean) -> Unit,
) {
  var removeInclude by rememberSaveable(partPath) { mutableStateOf(true) }

  AlertDialog(
    onDismissRequest = onDismiss,
    title = {
      Text(
        text = "Delete part?",
        style = MaterialTheme.typography.headlineSmall,
      )
    },
    text = {
      Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(
          text = "Remove $partPath from this score?",
          style = MaterialTheme.typography.bodyMedium,
        )
        Row(
          modifier = Modifier
            .fillMaxWidth()
            .clickable { removeInclude = !removeInclude },
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
          Checkbox(
            checked = removeInclude,
            onCheckedChange = { removeInclude = it },
          )
          Text(
            text = "Also remove \\include \"$partPath\" from $mainFileName",
            style = MaterialTheme.typography.bodySmall,
          )
        }
      }
    },
    confirmButton = {
      Button(
        onClick = { onConfirmDelete(removeInclude) },
        colors = ButtonDefaults.buttonColors(
          containerColor = MaterialTheme.colorScheme.error,
          contentColor = MaterialTheme.colorScheme.onError,
        ),
      ) {
        Text("Delete part", style = MaterialTheme.typography.labelLarge)
      }
    },
    dismissButton = {
      TextButton(onClick = onDismiss) {
        Text("Cancel", style = MaterialTheme.typography.labelLarge)
      }
    },
  )
}

@Composable
private fun PathPreviewBadge(
  label: String,
  path: String,
  helperNote: String? = null,
) {
  Surface(
    shape = RoundedCornerShape(8.dp),
    color = MaterialTheme.colorScheme.surfaceVariant,
    modifier = Modifier.fillMaxWidth(),
  ) {
    Column(
      modifier = Modifier.padding(10.dp),
      verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
      Text(
        text = label,
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
      )
      Text(
        text = path,
        style = MaterialTheme.typography.labelLarge,
        fontFamily = FontFamily.Monospace,
      )
      if (!helperNote.isNullOrBlank()) {
        Text(
          text = helperNote,
          style = MaterialTheme.typography.labelSmall,
          color = MaterialTheme.colorScheme.primary,
        )
      }
    }
  }
}
