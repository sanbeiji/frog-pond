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
 * ([analyzeScore], [persistScore], [compileScore]) is meant to be debounced/dispatched by the caller.
 */
interface DataRepository {
  val scores: StateFlow<List<ScoreProject>>

  fun createScoreFromTemplate(template: ScoreTemplate, customTitle: String? = null): ScoreProject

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
  private val _scores = MutableStateFlow(loadInitialScores())
  override val scores: StateFlow<List<ScoreProject>> = _scores.asStateFlow()

  override fun createScoreFromTemplate(template: ScoreTemplate, customTitle: String?): ScoreProject {
    val resolvedTitle = customTitle?.takeIf { it.isNotBlank() } ?: template.displayName
    val baseSlug = resolvedTitle.lowercase()
      .replace(SLUG_SANITIZE_REGEX, "-")
      .trim('-')
      .ifEmpty { template.defaultSlug }

    var created: ScoreProject? = null
    _scores.update { current ->
      val taken = current.mapTo(HashSet()) { it.slug }
      var slug = baseSlug
      var suffix = 2
      while (slug in taken) slug = "$baseSlug-${suffix++}"
      val newScore = ScoreProject(
        id = slug,
        slug = slug,
        title = resolvedTitle,
        composer = DEFAULT_COMPOSER,
        template = template,
        mainFileName = "$slug.ly",
        lilyPondSource = template.starterLilyPondCode,
        interactiveNotes = extractNoteBoxes(template.starterLilyPondCode),
      )
      created = newScore
      listOf(newScore) + current
    }
    return checkNotNull(created)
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
    // Phase 6 replaces this placeholder with real GitHub OAuth + Git Trees commits.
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

  private fun loadInitialScores(): List<ScoreProject> {
    val store = storage ?: return defaultStarterScores().map(::withAnalysis)
    val loaded = runCatching {
      var projects = store.loadAll()
      if (projects.isEmpty() && !store.hasBeenSeeded()) {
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
    private const val DEFAULT_COMPOSER = "FrogPond Composer"
    private const val MAX_FALLBACK_NOTES = 24
    private val SLUG_SANITIZE_REGEX = Regex("[^a-z0-9]+")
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
