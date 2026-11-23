package com.frogpond.editor.data

import com.frogpond.compiler.LilyPondCompileResult
import com.frogpond.compiler.LilyPondCompilerService
import com.frogpond.compiler.NativeNoteAnnotation
import com.frogpond.editor.editor.LilyPondSyntaxValidator
import com.frogpond.editor.model.CompilerDiagnostic
import com.frogpond.editor.model.ScoreNoteBox
import com.frogpond.editor.model.ScoreProject
import com.frogpond.editor.model.ScoreTemplate
import java.io.IOException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * Source of truth for the score library.
 *
 * Keystroke-path methods ([updateScoreFile]) are cheap and synchronous; anything heavier
 * ([analyzeScore], [persistScore], [compileScore], [renameScore], [deleteScore], [reloadFromStorage])
 * is meant to be debounced/dispatched off the main thread by the caller.
 */
interface DataRepository {
  val scores: StateFlow<List<ScoreProject>>

  val scoresRootPath: String?

  /** True when this launch seeded fresh starter data or has no persistent storage yet. */
  val isFirstRunSession: Boolean
    get() = false

  fun createScoreFromTemplate(
    template: ScoreTemplate,
    customTitle: String? = null,
    customComposer: String? = null,
  ): ScoreProject

  /**
   * Atomically renames a score's title, composer, folder (`FrogPondScores/<slug>/`), main `.ly`
   * filename, compiled `.pdf`/`.midi` paths, and `project.json` while keeping [ScoreProject.id]
   * stable. Rejects empty titles and colliding slugs. Blocking IO; call off the main thread.
   */
  fun renameScore(
    scoreId: String,
    newTitle: String,
    newComposer: String? = null,
  ): Result<ScoreProject>

  /** Duplicates an existing score (including all `parts/<name>.ly` files) into a new unique project folder. */
  fun duplicateScore(
    scoreId: String,
    customTitle: String? = null,
  ): Result<ScoreProject>

  /** Permanently deletes a score from memory and disk. Blocking IO; call off the main thread. */
  fun deleteScore(scoreId: String): Result<Unit>

  /**
   * Adds a new `parts/<slug>.ly` file to [scoreId], optionally inserting `\include "parts/<slug>.ly"`
   * into the main `.ly` file. Returns the updated score and normalized relative part path.
   */
  fun addPartFile(
    scoreId: String,
    partNameInput: String,
    insertIncludeInMain: Boolean = true,
  ): Result<Pair<ScoreProject, String>>

  /**
   * Renames `parts/<old>.ly` to `parts/<new>.ly` and rewrites `\include` references in the main
   * score and sibling part files.
   */
  fun renamePartFile(
    scoreId: String,
    oldPartPath: String,
    newPartNameInput: String,
  ): Result<Pair<ScoreProject, String>>

  /**
   * Deletes [partPath] from [scoreId] and optionally removes its `\include` line from the main file.
   */
  fun deletePartFile(
    scoreId: String,
    partPath: String,
    removeIncludeFromMain: Boolean = true,
  ): Result<ScoreProject>

  /** Reloads scores from local storage (e.g. after edits in the Android Files app). Blocking IO. */
  fun reloadFromStorage(skipScoreIds: Set<String> = emptySet())

  /** Applies user typing to [fileName] (the main file or a file under `parts/`). Does not touch disk. */
  fun updateScoreFile(scoreId: String, fileName: String, newText: String)

  /** Replaces a file programmatically (e.g. AI diff accepted); open editors reload via `externalRevision`. */
  fun replaceScoreFile(scoreId: String, fileName: String, newText: String)

  /** Recomputes syntax diagnostics (and fallback note boxes) from the current text. CPU-bound. */
  fun analyzeScore(scoreId: String)

  /** Writes the score to local storage. Blocking IO; call off the main thread. */
  @Throws(IOException::class)
  fun persistScore(scoreId: String)

  suspend fun compileScore(scoreId: String, enablePointAndClick: Boolean = true): ScoreProject?

  /**
   * Compiles a clean publication export (`-dno-point-and-click`, zero `textedit://` URIs) in an
   * isolated `exports/<slug>/` staging directory without overwriting the open preview PDF.
   */
  suspend fun exportCleanScore(scoreId: String): LilyPondCompileResult?

  fun commitScoreToGitHub(scoreId: String): ScoreProject?
}

class DefaultDataRepository(
  private val compilerService: LilyPondCompilerService? = null,
  private val storage: ScoreStorage? = null,
) : DataRepository {
  private var firstRunDetected: Boolean = false
  private val _scores = MutableStateFlow(loadInitialScores())
  override val scores: StateFlow<List<ScoreProject>> = _scores.asStateFlow()

  override val scoresRootPath: String?
    get() = storage?.scoresRootDir?.absolutePath

  override val isFirstRunSession: Boolean
    get() = firstRunDetected

  override fun createScoreFromTemplate(
    template: ScoreTemplate,
    customTitle: String?,
    customComposer: String?,
  ): ScoreProject {
    val resolvedTitle = customTitle?.trim()?.takeIf { it.isNotEmpty() } ?: template.displayName
    val resolvedComposer = customComposer?.trim()?.takeIf { it.isNotEmpty() } ?: DEFAULT_COMPOSER
    val baseSlug = ScoreProjectUtils.sanitizeSlug(resolvedTitle, fallback = template.defaultSlug)

    var created: ScoreProject? = null
    _scores.update { current ->
      val taken = current.mapTo(HashSet()) { it.slug }
      val slug = ScoreProjectUtils.uniqueSlug(baseSlug, taken)
      val sourceWithHeader = if (customTitle != null || customComposer != null) {
        ScoreProjectUtils.applyHeaderMetadata(
          source = template.starterLilyPondCode,
          title = resolvedTitle,
          composer = resolvedComposer,
        )
      } else {
        template.starterLilyPondCode
      }
      val newScore = ScoreProject(
        id = uniqueId(slug, current.mapTo(HashSet()) { it.id }),
        slug = slug,
        title = resolvedTitle,
        composer = resolvedComposer,
        template = template,
        mainFileName = "$slug.ly",
        lilyPondSource = sourceWithHeader,
        interactiveNotes = extractNoteBoxes(sourceWithHeader),
      )
      created = newScore
      listOf(newScore) + current
    }
    return checkNotNull(created)
  }

  override fun renameScore(
    scoreId: String,
    newTitle: String,
    newComposer: String?,
  ): Result<ScoreProject> {
    val trimmedTitle = newTitle.trim()
    if (trimmedTitle.isEmpty()) {
      return Result.failure(IllegalArgumentException("Score title cannot be empty"))
    }
    val currentList = _scores.value
    val existing = currentList.find { it.id == scoreId }
      ?: return Result.failure(IllegalArgumentException("Score not found"))

    val resolvedComposer = newComposer?.trim()?.takeIf { it.isNotEmpty() } ?: existing.composer
    val targetSlug = ScoreProjectUtils.sanitizeSlug(trimmedTitle, fallback = "")
    if (targetSlug.isEmpty() || !ScoreStorage.isSafeSlug(targetSlug)) {
      return Result.failure(IllegalArgumentException("Title must contain letters or numbers"))
    }
    if (currentList.any { it.id != scoreId && it.slug == targetSlug }) {
      return Result.failure(IllegalArgumentException("A score with folder '$targetSlug' already exists"))
    }

    val newMainFileName = "$targetSlug.ly"
    val updatedMainSource = ScoreProjectUtils.applyHeaderMetadata(
      source = existing.lilyPondSource,
      title = trimmedTitle,
      composer = resolvedComposer,
    )
    val updatedParts = existing.partFiles.mapValues { (_, partText) ->
      ScoreProjectUtils.rewriteIncludeDirective(partText, existing.mainFileName, newMainFileName)
    }
    val sourceChanged = updatedMainSource != existing.lilyPondSource || updatedParts != existing.partFiles

    val expectedPdf = storage?.artifactFile(targetSlug, "$targetSlug.pdf")
    val expectedMidi = storage?.artifactFile(targetSlug, "$targetSlug.midi")
    val updatedPdfPath = when {
      existing.compiledPdfPath == null -> null
      expectedPdf != null -> expectedPdf.absolutePath
      else -> existing.compiledPdfPath
    }
    val updatedMidiPath = when {
      existing.compiledMidiPath == null -> null
      expectedMidi != null -> expectedMidi.absolutePath
      else -> existing.compiledMidiPath
    }

    val updated = existing.copy(
      slug = targetSlug,
      title = trimmedTitle,
      composer = resolvedComposer,
      mainFileName = newMainFileName,
      lilyPondSource = updatedMainSource,
      partFiles = updatedParts,
      compiledPdfPath = updatedPdfPath,
      compiledMidiPath = updatedMidiPath,
      isSyncedToGitHub = false,
      externalRevision = if (sourceChanged || existing.mainFileName != newMainFileName) {
        existing.externalRevision + 1
      } else {
        existing.externalRevision
      },
    ).let(::withAnalysis)

    return runCatching {
      storage?.renameScore(existing.slug, existing.mainFileName, updated)
      _scores.update { list ->
        list.map { if (it.id == scoreId) updated else it }
      }
      updated
    }
  }

  override fun duplicateScore(
    scoreId: String,
    customTitle: String?,
  ): Result<ScoreProject> {
    val currentList = _scores.value
    val sourceScore = currentList.find { it.id == scoreId }
      ?: return Result.failure(IllegalArgumentException("Score not found"))

    val copyTitle = customTitle?.trim()?.takeIf { it.isNotEmpty() } ?: "${sourceScore.title} (Copy)"
    val baseSlug = ScoreProjectUtils.sanitizeSlug(copyTitle, fallback = "${sourceScore.slug}-copy")
    val takenSlugs = currentList.mapTo(HashSet()) { it.slug }
    val takenIds = currentList.mapTo(HashSet()) { it.id }
    val slug = ScoreProjectUtils.uniqueSlug(baseSlug, takenSlugs)
    val id = uniqueId(slug, takenIds)
    val newMainFileName = "$slug.ly"
    val copiedMainSource = ScoreProjectUtils.applyHeaderMetadata(
      source = sourceScore.lilyPondSource,
      title = copyTitle,
      composer = sourceScore.composer,
    )
    val copiedParts = sourceScore.partFiles.mapValues { (_, partText) ->
      ScoreProjectUtils.rewriteIncludeDirective(partText, sourceScore.mainFileName, newMainFileName)
    }

    val duplicated = ScoreProject(
      id = id,
      slug = slug,
      title = copyTitle,
      composer = sourceScore.composer,
      template = sourceScore.template,
      mainFileName = newMainFileName,
      lilyPondSource = copiedMainSource,
      partFiles = copiedParts,
      interactiveNotes = extractNoteBoxes(copiedMainSource),
    ).let(::withAnalysis)

    return runCatching {
      storage?.save(duplicated)
      _scores.update { current -> listOf(duplicated) + current }
      duplicated
    }
  }

  override fun deleteScore(scoreId: String): Result<Unit> {
    val target = _scores.value.find { it.id == scoreId }
      ?: return Result.failure(IllegalArgumentException("Score not found"))
    return runCatching {
      storage?.deleteScore(target.slug)
      _scores.update { list -> list.filterNot { it.id == scoreId } }
    }
  }

  override fun addPartFile(
    scoreId: String,
    partNameInput: String,
    insertIncludeInMain: Boolean,
  ): Result<Pair<ScoreProject, String>> {
    val partPath = ScoreProjectUtils.sanitizePartPath(partNameInput)
      ?: return Result.failure(IllegalArgumentException("Enter a valid part name using letters or numbers"))

    val existing = _scores.value.find { it.id == scoreId }
      ?: return Result.failure(IllegalArgumentException("Score not found"))

    if (partPath in existing.partFiles) {
      return Result.failure(IllegalArgumentException("Part '$partPath' already exists"))
    }

    val newMainSource = if (insertIncludeInMain) {
      ScoreProjectUtils.insertIncludeDirective(existing.lilyPondSource, partPath)
    } else {
      existing.lilyPondSource
    }
    val mainChanged = newMainSource != existing.lilyPondSource
    val updated = existing.copy(
      lilyPondSource = newMainSource,
      partFiles = existing.partFiles + (partPath to ScoreProjectUtils.defaultPartStub(partPath)),
      isSyncedToGitHub = false,
      externalRevision = if (mainChanged) existing.externalRevision + 1 else existing.externalRevision,
    ).let(::withAnalysis)

    return runCatching {
      storage?.save(updated)
      _scores.update { list -> list.map { if (it.id == scoreId) updated else it } }
      updated to partPath
    }
  }

  override fun renamePartFile(
    scoreId: String,
    oldPartPath: String,
    newPartNameInput: String,
  ): Result<Pair<ScoreProject, String>> {
    val newPartPath = ScoreProjectUtils.sanitizePartPath(newPartNameInput)
      ?: return Result.failure(IllegalArgumentException("Enter a valid part name using letters or numbers"))

    val existing = _scores.value.find { it.id == scoreId }
      ?: return Result.failure(IllegalArgumentException("Score not found"))

    val oldText = existing.partFiles[oldPartPath]
      ?: return Result.failure(IllegalArgumentException("Part '$oldPartPath' not found"))

    if (newPartPath == oldPartPath) {
      return Result.success(existing to oldPartPath)
    }
    if (newPartPath in existing.partFiles) {
      return Result.failure(IllegalArgumentException("Part '$newPartPath' already exists"))
    }

    val updatedMain = ScoreProjectUtils.rewriteIncludeDirective(existing.lilyPondSource, oldPartPath, newPartPath)
    val updatedParts = LinkedHashMap<String, String>()
    existing.partFiles.forEach { (path, content) ->
      val rewritten = ScoreProjectUtils.rewriteIncludeDirective(content, oldPartPath, newPartPath)
      if (path == oldPartPath) {
        updatedParts[newPartPath] = rewritten
      } else {
        updatedParts[path] = rewritten
      }
    }

    val updated = existing.copy(
      lilyPondSource = updatedMain,
      partFiles = updatedParts,
      isSyncedToGitHub = false,
      externalRevision = existing.externalRevision + 1,
    ).let(::withAnalysis)

    return runCatching {
      storage?.save(updated)
      _scores.update { list -> list.map { if (it.id == scoreId) updated else it } }
      updated to newPartPath
    }
  }

  override fun deletePartFile(
    scoreId: String,
    partPath: String,
    removeIncludeFromMain: Boolean,
  ): Result<ScoreProject> {
    val existing = _scores.value.find { it.id == scoreId }
      ?: return Result.failure(IllegalArgumentException("Score not found"))

    if (partPath !in existing.partFiles) {
      return Result.failure(IllegalArgumentException("Part '$partPath' not found"))
    }

    val updatedMain = if (removeIncludeFromMain) {
      ScoreProjectUtils.removeIncludeDirective(existing.lilyPondSource, partPath)
    } else {
      existing.lilyPondSource
    }
    val updated = existing.copy(
      lilyPondSource = updatedMain,
      partFiles = existing.partFiles - partPath,
      isSyncedToGitHub = false,
      externalRevision = existing.externalRevision + 1,
    ).let(::withAnalysis)

    return runCatching {
      storage?.save(updated)
      _scores.update { list -> list.map { if (it.id == scoreId) updated else it } }
      updated
    }
  }

  override fun reloadFromStorage(skipScoreIds: Set<String>) {
    val store = storage ?: return
    val fromDisk = runCatching { store.loadAll() }.getOrNull() ?: return
    _scores.update { current ->
      val currentById = current.associateBy { it.id }
      val merged = fromDisk.map { diskScore ->
        val existing = currentById[diskScore.id]
        when {
          existing != null && diskScore.id in skipScoreIds -> existing
          existing != null -> {
            val contentChanged = existing.lilyPondSource != diskScore.lilyPondSource ||
              existing.partFiles != diskScore.partFiles ||
              existing.mainFileName != diskScore.mainFileName
            withAnalysis(
              diskScore.copy(
                externalRevision = if (contentChanged) existing.externalRevision + 1 else existing.externalRevision,
              ),
            )
          }
          else -> withAnalysis(diskScore)
        }
      }
      // Preserve any dirty in-memory scores not yet flushed to disk.
      val mergedIds = merged.mapTo(HashSet()) { it.id }
      val unsavedInMemory = current.filter { it.id in skipScoreIds && it.id !in mergedIds }
      unsavedInMemory + merged
    }
  }

  override fun updateScoreFile(scoreId: String, fileName: String, newText: String) {
    updateFile(scoreId, fileName, newText, external = false)
  }

  override fun replaceScoreFile(scoreId: String, fileName: String, newText: String) {
    updateFile(scoreId, fileName, newText, external = true)
  }

  private fun updateFile(scoreId: String, fileName: String, newText: String, external: Boolean) {
    _scores.update { list ->
      list.map { score ->
        if (score.id != scoreId) return@map score
        val edited = when {
          fileName == score.mainFileName -> score.copy(lilyPondSource = newText)
          fileName in score.partFiles -> score.copy(partFiles = score.partFiles + (fileName to newText))
          else -> return@map score
        }
        edited.copy(
          isSyncedToGitHub = false,
          externalRevision = if (external) score.externalRevision + 1 else score.externalRevision,
        )
      }
    }
  }

  override fun analyzeScore(scoreId: String) {
    val snapshot = _scores.value.find { it.id == scoreId } ?: return
    val diagnostics = diagnosticsFor(snapshot)
    // Keep the compiled preview's hit-test boxes (positions come from the PDF); only fall back to
    // text-derived chips when nothing has been compiled yet.
    val fallbackNotes = if (snapshot.compiledPdfPath == null) extractNoteBoxes(snapshot.lilyPondSource) else null

    _scores.update { list ->
      list.map { score ->
        // Skip if the text changed while we were analysing; a newer analysis is already scheduled.
        if (score.id == scoreId && score.lilyPondSource == snapshot.lilyPondSource && score.partFiles == snapshot.partFiles) {
          score.copy(diagnostics = diagnostics, interactiveNotes = fallbackNotes ?: score.interactiveNotes)
        } else {
          score
        }
      }
    }
  }

  override fun persistScore(scoreId: String) {
    val snapshot = _scores.value.find { it.id == scoreId } ?: return
    storage?.save(snapshot)
  }

  override suspend fun compileScore(scoreId: String, enablePointAndClick: Boolean): ScoreProject? {
    val service = compilerService ?: return null
    val snapshot = _scores.value.find { it.id == scoreId } ?: return null

    val result = service.compileScore(
      scoreSlug = snapshot.slug,
      mainFileName = snapshot.mainFileName,
      lilyPondSource = snapshot.lilyPondSource,
      partFiles = snapshot.partFiles,
      enablePointAndClick = enablePointAndClick,
    )

    val diagnostics = result.diagnostics.map {
      CompilerDiagnostic(it.fileName, it.line, it.column, it.isError, it.message)
    }
    val notes = if (result.pointAndClickNotes.isNotEmpty()) {
      result.pointAndClickNotes.mapIndexed { index, note -> note.toScoreNoteBox(index) }
    } else {
      snapshot.interactiveNotes
    }

    // Merge only compile-derived fields into the *latest* score so text typed during the compile survives.
    var updated: ScoreProject? = null
    _scores.update { list ->
      list.map { score ->
        if (score.id != scoreId) return@map score
        score.copy(
          lastCompiledEpochMs = System.currentTimeMillis(),
          lastCompileDurationMs = result.durationMs,
          diagnostics = diagnostics,
          interactiveNotes = notes,
          compiledPdfPath = result.pdfFile?.absolutePath ?: score.compiledPdfPath,
          compiledMidiPath = result.midiFile?.absolutePath ?: score.compiledMidiPath,
        ).also { updated = it }
      }
    }
    runCatching { storage?.save(checkNotNull(updated)) }
    return updated
  }

  override suspend fun exportCleanScore(scoreId: String): LilyPondCompileResult? {
    val service = compilerService ?: return null
    val snapshot = _scores.value.find { it.id == scoreId } ?: return null
    return service.compileCleanExport(
      scoreSlug = snapshot.slug,
      mainFileName = snapshot.mainFileName,
      lilyPondSource = snapshot.lilyPondSource,
      partFiles = snapshot.partFiles,
    )
  }

  override fun commitScoreToGitHub(scoreId: String): ScoreProject? {
    // Post-MVP Phase 4 replaces this placeholder with the redesigned cloud sync architecture.
    var updated: ScoreProject? = null
    _scores.update { list ->
      list.map { score ->
        if (score.id == scoreId) {
          score.copy(isSyncedToGitHub = true, lastGitHubCommitSha = "a4f9c2e").also { updated = it }
        } else {
          score
        }
      }
    }
    return updated
  }

  private fun uniqueId(baseId: String, takenIds: Set<String>): String =
    ScoreProjectUtils.uniqueSlug(baseId, takenIds)

  private fun loadInitialScores(): List<ScoreProject> {
    val store = storage ?: run {
      firstRunDetected = true
      return defaultStarterScores().map(::withAnalysis)
    }
    val loaded = runCatching {
      var projects = store.loadAll()
      if (projects.isEmpty() && !store.hasBeenSeeded()) {
        firstRunDetected = true
        defaultStarterScores().forEach(store::save)
        store.markSeeded()
        projects = store.loadAll()
      }
      projects
    }.getOrElse { defaultStarterScores() }
    return loaded.map(::withAnalysis)
  }

  private fun withAnalysis(score: ScoreProject): ScoreProject = score.copy(
    diagnostics = diagnosticsFor(score),
    interactiveNotes = score.interactiveNotes.ifEmpty { extractNoteBoxes(score.lilyPondSource) },
  )

  companion object {
    const val DEFAULT_COMPOSER = "FrogPond Composer"
    private const val MAX_FALLBACK_NOTES = 24
    private val NOTE_REGEX = Regex("""\b([a-g](?:is|es)?[',]*\d*\.?)""")

    /** Syntax diagnostics for the main file (with `\version` check) and every part file. */
    fun diagnosticsFor(score: ScoreProject): List<CompilerDiagnostic> =
      validateLilyPondSyntax(score.mainFileName, score.lilyPondSource) +
        score.partFiles.flatMap { (name, text) -> validateLilyPondSyntax(name, text, requireVersion = false) }

    fun validateLilyPondSyntax(
      fileName: String,
      source: String,
      requireVersion: Boolean = true,
    ): List<CompilerDiagnostic> = LilyPondSyntaxValidator.validate(fileName, source, requireVersion)

    fun extractNoteBoxes(source: String): List<ScoreNoteBox> {
      val notes = mutableListOf<ScoreNoteBox>()
      var measure = 1
      source.lines().forEachIndexed { lineIdx, line ->
        val codePart = line.substringBefore('%')
        if (!codePart.trimStart().startsWith("\\")) {
          NOTE_REGEX.findAll(codePart).forEach { match ->
            if (notes.size < MAX_FALLBACK_NOTES) {
              notes += ScoreNoteBox(
                id = "note-${lineIdx + 1}-${match.range.first + 1}",
                pitchLabel = match.value,
                line = lineIdx + 1,
                column = match.range.first + 1,
                measureNumber = measure,
              )
            }
          }
          measure += codePart.count { it == '|' }
        }
      }
      return notes
    }

    private fun defaultStarterScores(): List<ScoreProject> =
      listOf(
        ScoreProject(
          id = "choral-prelude-1",
          slug = "choral-prelude",
          title = "Choral Counterpoint Exercise",
          composer = "J.S. Bach / FrogPond",
          template = ScoreTemplate.SatbChoir,
          mainFileName = "choral-prelude.ly",
          lilyPondSource = ScoreTemplate.SatbChoir.starterLilyPondCode,
          partFiles = mapOf(
            "parts/soprano.ly" to "% Soprano voice extract\n\\relative c'' { c2 d | e2 c }",
            "parts/bass.ly" to "% Ground bass extract\n\\relative c { c2 g' | c,2 e }",
          ),
        ),
        ScoreProject(
          id = "romanza-solo-piano-2",
          slug = "romanza-solo-piano",
          title = "Romanza for Solo & Piano",
          composer = DEFAULT_COMPOSER,
          template = ScoreTemplate.SoloPlusPiano,
          mainFileName = "romanza-solo-piano.ly",
          lilyPondSource = ScoreTemplate.SoloPlusPiano.starterLilyPondCode,
        ),
        ScoreProject(
          id = "string-quintet-op1-3",
          slug = "string-quintet-op1",
          title = "String Quintet in C Major",
          composer = DEFAULT_COMPOSER,
          template = ScoreTemplate.StringQuintet,
          mainFileName = "string-quintet-op1.ly",
          lilyPondSource = ScoreTemplate.StringQuintet.starterLilyPondCode,
        ),
      )
  }
}

internal fun NativeNoteAnnotation.toScoreNoteBox(index: Int): ScoreNoteBox = ScoreNoteBox(
  id = "native-note-$index-$pageIndex-$line-$column",
  pitchLabel = pitchLabel,
  line = line,
  column = column,
  measureNumber = measureNumber,
  fileName = fileName,
  normX = normX,
  normY = normY,
  normW = normW,
  normH = normH,
  pageIndex = pageIndex,
)
