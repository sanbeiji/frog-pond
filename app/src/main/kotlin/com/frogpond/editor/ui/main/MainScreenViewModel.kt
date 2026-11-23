package com.frogpond.editor.ui.main

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.frogpond.compiler.LilyPondCompileResult
import com.frogpond.editor.data.DataRepository
import com.frogpond.editor.data.DefaultDataRepository
import com.frogpond.editor.model.ScoreProject
import com.frogpond.editor.model.ScoreTemplate
import java.io.IOException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Where the user's latest edits are relative to local storage. */
sealed interface SaveStatus {
  /** Nothing edited yet this session. */
  data object Idle : SaveStatus

  /** Edits exist that have not been written to disk yet (auto-save pending). */
  data object Unsaved : SaveStatus

  data class Saved(val atEpochMs: Long) : SaveStatus

  data class Failed(val message: String) : SaveStatus
}

class MainScreenViewModel(
  private val dataRepository: DataRepository = DefaultDataRepository(),
  private val defaultDispatcher: CoroutineDispatcher = Dispatchers.Default,
  private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
  private val analysisDebounceMs: Long = ANALYSIS_DEBOUNCE_MS,
  private val saveDebounceMs: Long = SAVE_DEBOUNCE_MS,
  private val clock: () -> Long = System::currentTimeMillis,
) : ViewModel() {
  val scores: StateFlow<List<ScoreProject>> = dataRepository.scores

  val scoresRootPath: String?
    get() = dataRepository.scoresRootPath

  val isFirstRunSession: Boolean
    get() = dataRepository.isFirstRunSession

  private val _saveStatus = MutableStateFlow<SaveStatus>(SaveStatus.Idle)
  val saveStatus: StateFlow<SaveStatus> = _saveStatus.asStateFlow()

  // All of the below is touched only from the main thread (viewModelScope = Dispatchers.Main.immediate).
  private val analysisJobs = HashMap<String, Job>()
  private val saveJobs = HashMap<String, Job>()
  private val dirtyScoreIds = LinkedHashSet<String>()

  fun createFromTemplate(
    template: ScoreTemplate,
    customTitle: String? = null,
    customComposer: String? = null,
  ): ScoreProject {
    val created = dataRepository.createScoreFromTemplate(template, customTitle, customComposer)
    markDirtyAndSchedule(created.id, analyze = false)
    return created
  }

  /** Atomically renames a score's title, composer, folder, and main `.ly` filename. */
  fun renameScore(
    scoreId: String,
    newTitle: String,
    newComposer: String? = null,
    onResult: (Result<ScoreProject>) -> Unit = {},
  ) {
    saveJobs.remove(scoreId)?.cancel()
    dirtyScoreIds -= scoreId
    viewModelScope.launch {
      val result = withContext(ioDispatcher) {
        dataRepository.renameScore(scoreId, newTitle, newComposer)
      }
      if (result.isSuccess) {
        _saveStatus.value = if (dirtyScoreIds.isEmpty()) SaveStatus.Saved(clock()) else SaveStatus.Unsaved
      }
      onResult(result)
    }
  }

  /** Duplicates an existing score and all its `parts/<name>.ly` files into a new project folder. */
  fun duplicateScore(
    scoreId: String,
    customTitle: String? = null,
    onResult: (Result<ScoreProject>) -> Unit = {},
  ) {
    viewModelScope.launch {
      val result = withContext(ioDispatcher) {
        dataRepository.duplicateScore(scoreId, customTitle)
      }
      if (result.isSuccess) {
        _saveStatus.value = if (dirtyScoreIds.isEmpty()) SaveStatus.Saved(clock()) else SaveStatus.Unsaved
      }
      onResult(result)
    }
  }

  /** Permanently deletes a score from disk and memory, cancelling any pending debounce jobs. */
  fun deleteScore(
    scoreId: String,
    onResult: (Result<Unit>) -> Unit = {},
  ) {
    analysisJobs.remove(scoreId)?.cancel()
    saveJobs.remove(scoreId)?.cancel()
    dirtyScoreIds -= scoreId
    viewModelScope.launch {
      val result = withContext(ioDispatcher) {
        dataRepository.deleteScore(scoreId)
      }
      if (result.isSuccess && dirtyScoreIds.isEmpty()) {
        _saveStatus.value = SaveStatus.Idle
      }
      onResult(result)
    }
  }

  /** Creates a new `parts/<name>.ly` file and optionally inserts an `\include` directive. */
  fun addPartFile(
    scoreId: String,
    partNameInput: String,
    insertIncludeInMain: Boolean = true,
    onResult: (Result<Pair<ScoreProject, String>>) -> Unit = {},
  ) {
    saveJobs.remove(scoreId)?.cancel()
    dirtyScoreIds -= scoreId
    viewModelScope.launch {
      val result = withContext(ioDispatcher) {
        dataRepository.addPartFile(scoreId, partNameInput, insertIncludeInMain)
      }
      if (result.isSuccess) {
        _saveStatus.value = if (dirtyScoreIds.isEmpty()) SaveStatus.Saved(clock()) else SaveStatus.Unsaved
      }
      onResult(result)
    }
  }

  /** Renames an existing `parts/<old>.ly` file and updates `\include` directives across the score. */
  fun renamePartFile(
    scoreId: String,
    oldPartPath: String,
    newPartNameInput: String,
    onResult: (Result<Pair<ScoreProject, String>>) -> Unit = {},
  ) {
    saveJobs.remove(scoreId)?.cancel()
    dirtyScoreIds -= scoreId
    viewModelScope.launch {
      val result = withContext(ioDispatcher) {
        dataRepository.renamePartFile(scoreId, oldPartPath, newPartNameInput)
      }
      if (result.isSuccess) {
        _saveStatus.value = if (dirtyScoreIds.isEmpty()) SaveStatus.Saved(clock()) else SaveStatus.Unsaved
      }
      onResult(result)
    }
  }

  /** Deletes a `parts/<name>.ly` file and optionally removes its `\include` line from the main file. */
  fun deletePartFile(
    scoreId: String,
    partPath: String,
    removeIncludeFromMain: Boolean = true,
    onResult: (Result<ScoreProject>) -> Unit = {},
  ) {
    saveJobs.remove(scoreId)?.cancel()
    dirtyScoreIds -= scoreId
    viewModelScope.launch {
      val result = withContext(ioDispatcher) {
        dataRepository.deletePartFile(scoreId, partPath, removeIncludeFromMain)
      }
      if (result.isSuccess) {
        _saveStatus.value = if (dirtyScoreIds.isEmpty()) SaveStatus.Saved(clock()) else SaveStatus.Unsaved
      }
      onResult(result)
    }
  }

  /** Reloads scores from local storage without overwriting scores that have unsaved keystrokes. */
  fun reloadFromStorage(onCompleted: () -> Unit = {}) {
    val dirtySnapshot = dirtyScoreIds.toSet()
    viewModelScope.launch {
      withContext(ioDispatcher) {
        dataRepository.reloadFromStorage(skipScoreIds = dirtySnapshot)
      }
      onCompleted()
    }
  }

  /** User typing: cheap immediate text update, then debounced analysis and auto-save. */
  fun updateSource(scoreId: String, fileName: String, newText: String) {
    dataRepository.updateScoreFile(scoreId, fileName, newText)
    markDirtyAndSchedule(scoreId, analyze = true)
  }

  /** Programmatic replacement (e.g. accepting an AI diff); open editors reload. */
  fun replaceSource(scoreId: String, fileName: String, newText: String) {
    dataRepository.replaceScoreFile(scoreId, fileName, newText)
    markDirtyAndSchedule(scoreId, analyze = true)
  }

  fun compileScoreInBackground(
    scoreId: String,
    enablePointAndClick: Boolean = true,
    onCompleted: ((ScoreProject?) -> Unit)? = null,
  ) {
    viewModelScope.launch {
      val result = dataRepository.compileScore(scoreId, enablePointAndClick)
      onCompleted?.invoke(result)
    }
  }

  fun exportCleanScore(
    scoreId: String,
    onResult: (LilyPondCompileResult?) -> Unit,
  ) {
    viewModelScope.launch {
      val result = dataRepository.exportCleanScore(scoreId)
      onResult(result)
    }
  }

  fun commitToGitHub(scoreId: String): ScoreProject? =
    dataRepository.commitScoreToGitHub(scoreId)

  /** Writes any pending edits immediately (Ctrl+S, app paused/stopped). */
  fun flushPendingSaves() {
    saveJobs.values.forEach { it.cancel() }
    saveJobs.clear()
    val pending = dirtyScoreIds.toList()
    dirtyScoreIds.clear()
    if (pending.isEmpty()) return
    viewModelScope.launch { pending.forEach { persist(it) } }
  }

  private fun markDirtyAndSchedule(scoreId: String, analyze: Boolean) {
    dirtyScoreIds += scoreId
    _saveStatus.value = SaveStatus.Unsaved

    if (analyze) {
      analysisJobs.remove(scoreId)?.cancel()
      analysisJobs[scoreId] = viewModelScope.launch {
        delay(analysisDebounceMs)
        withContext(defaultDispatcher) { dataRepository.analyzeScore(scoreId) }
      }
    }
    saveJobs.remove(scoreId)?.cancel()
    saveJobs[scoreId] = viewModelScope.launch {
      delay(saveDebounceMs)
      dirtyScoreIds -= scoreId
      persist(scoreId)
    }
  }

  private suspend fun persist(scoreId: String) {
    _saveStatus.value = try {
      withContext(ioDispatcher) { dataRepository.persistScore(scoreId) }
      if (dirtyScoreIds.isEmpty()) SaveStatus.Saved(clock()) else SaveStatus.Unsaved
    } catch (e: IOException) {
      dirtyScoreIds += scoreId
      SaveStatus.Failed(e.message ?: "Could not write to local storage")
    } catch (e: IllegalArgumentException) {
      // Storage refused an unsafe slug / path; retrying cannot help, so don't re-queue it.
      SaveStatus.Failed(e.message ?: "Score could not be saved")
    }
  }

  companion object {
    /** Syntax checking waits for a short pause in typing. */
    const val ANALYSIS_DEBOUNCE_MS = 300L

    /** Matches the 1,000 ms local auto-save guardrail in the design plan. */
    const val SAVE_DEBOUNCE_MS = 1_000L
  }
}
