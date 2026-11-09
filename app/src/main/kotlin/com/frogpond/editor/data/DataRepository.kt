package com.frogpond.editor.data

import com.frogpond.compiler.LilyPondCompilerService
import com.frogpond.editor.model.CompilerDiagnostic
import com.frogpond.editor.model.ScoreNoteBox
import com.frogpond.editor.model.ScoreProject
import com.frogpond.editor.model.ScoreTemplate
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.runBlocking

interface DataRepository {
  val data: Flow<List<String>>
  val scores: StateFlow<List<ScoreProject>>
    get() = MutableStateFlow(emptyList())

  fun createScoreFromTemplate(template: ScoreTemplate, customTitle: String? = null): ScoreProject =
    ScoreProject(
      id = template.defaultSlug,
      slug = template.defaultSlug,
      title = customTitle ?: template.displayName,
      composer = "FrogPond Composer",
      template = template,
      mainFileName = "${template.defaultSlug}.ly",
      lilyPondSource = template.starterLilyPondCode,
    )

  fun updateScoreSource(scoreId: String, newSource: String) {}
  fun compileScore(scoreId: String): ScoreProject? = null
  suspend fun compileScoreAsync(scoreId: String, enablePointAndClick: Boolean = true): ScoreProject? =
    compileScore(scoreId)
  fun commitScoreToGitHub(scoreId: String): ScoreProject? = null
}

class DefaultDataRepository(
  private val compilerService: LilyPondCompilerService? = null,
) : DataRepository {
  private val _scores = MutableStateFlow(defaultStarterScores())
  override val scores: StateFlow<List<ScoreProject>> = _scores.asStateFlow()

  override val data: Flow<List<String>> = _scores.map { list -> list.map { it.title } }

  override fun createScoreFromTemplate(template: ScoreTemplate, customTitle: String?): ScoreProject {
    val resolvedTitle = customTitle?.takeIf { it.isNotBlank() } ?: template.displayName
    val slug = resolvedTitle.lowercase()
      .replace(Regex("[^a-z0-9]+"), "-")
      .trim('-')
      .ifEmpty { template.defaultSlug }
    val uniqueSlug = "$slug-${_scores.value.size + 1}"
    val newScore = ScoreProject(
      id = uniqueSlug,
      slug = uniqueSlug,
      title = resolvedTitle,
      composer = "FrogPond Composer",
      template = template,
      mainFileName = "$uniqueSlug.ly",
      lilyPondSource = template.starterLilyPondCode,
      lastCompiledEpochMs = System.currentTimeMillis(),
      lastCompileDurationMs = 680L,
      interactiveNotes = extractNoteBoxes(template.starterLilyPondCode),
    )
    _scores.update { current -> listOf(newScore) + current }
    return newScore
  }

  override fun updateScoreSource(scoreId: String, newSource: String) {
    _scores.update { list ->
      list.map { score ->
        if (score.id == scoreId) {
          score.copy(
            lilyPondSource = newSource,
            isSyncedToGitHub = false,
            diagnostics = validateLilyPondSyntax(score.mainFileName, newSource),
            interactiveNotes = extractNoteBoxes(newSource),
          )
        } else {
          score
        }
      }
    }
  }

  override fun compileScore(scoreId: String): ScoreProject? {
    val svc = compilerService
    if (svc != null) {
      return runBlocking { compileScoreAsync(scoreId, enablePointAndClick = true) }
    }
    var updated: ScoreProject? = null
    _scores.update { list ->
      list.map { score ->
        if (score.id == scoreId) {
          val diagnostics = validateLilyPondSyntax(score.mainFileName, score.lilyPondSource)
          val compiled = score.copy(
            lastCompiledEpochMs = System.currentTimeMillis(),
            lastCompileDurationMs = 740L,
            diagnostics = diagnostics,
            interactiveNotes = extractNoteBoxes(score.lilyPondSource),
          )
          updated = compiled
          compiled
        } else {
          score
        }
      }
    }
    return updated
  }

  override suspend fun compileScoreAsync(
    scoreId: String,
    enablePointAndClick: Boolean,
  ): ScoreProject? {
    val current = _scores.value.find { it.id == scoreId } ?: return null
    val svc = compilerService ?: return compileScore(scoreId)

    val result = svc.compileScore(
      scoreSlug = current.slug,
      mainFileName = current.mainFileName,
      lilyPondSource = current.lilyPondSource,
      partFiles = current.partFiles,
      enablePointAndClick = enablePointAndClick,
    )

    val mappedDiagnostics = result.diagnostics.map { d ->
      CompilerDiagnostic(
        fileName = d.fileName,
        line = d.line,
        column = d.column,
        isError = d.isError,
        message = d.message,
      )
    }

    val mappedNotes = if (result.pointAndClickNotes.isNotEmpty()) {
      result.pointAndClickNotes.mapIndexed { idx, n ->
        ScoreNoteBox(
          id = "native-note-$idx-${n.line}-${n.column}",
          pitchLabel = n.pitchLabel,
          line = n.line,
          column = n.column,
          measureNumber = n.measureNumber,
          normX = n.normX,
          normY = n.normY,
          normW = n.normW,
          normH = n.normH,
        )
      }
    } else {
      extractNoteBoxes(current.lilyPondSource)
    }

    val compiled = current.copy(
      lastCompiledEpochMs = System.currentTimeMillis(),
      lastCompileDurationMs = result.durationMs,
      diagnostics = mappedDiagnostics,
      interactiveNotes = mappedNotes,
      compiledPdfPath = result.pdfFile?.absolutePath ?: current.compiledPdfPath,
      compiledMidiPath = result.midiFile?.absolutePath ?: current.compiledMidiPath,
    )

    _scores.update { list ->
      list.map { if (it.id == scoreId) compiled else it }
    }
    return compiled
  }

  override fun commitScoreToGitHub(scoreId: String): ScoreProject? {
    var updated: ScoreProject? = null
    _scores.update { list ->
      list.map { score ->
        if (score.id == scoreId) {
          val committed = score.copy(
            isSyncedToGitHub = true,
            lastGitHubCommitSha = "a4f9c2e",
          )
          updated = committed
          committed
        } else {
          score
        }
      }
    }
    return updated
  }

  companion object {
    fun validateLilyPondSyntax(fileName: String, source: String): List<CompilerDiagnostic> {
      val diagnostics = mutableListOf<CompilerDiagnostic>()
      var openBraces = 0
      val lines = source.lines()
      lines.forEachIndexed { index, lineText ->
        val stripped = lineText.substringBefore('%')
        stripped.forEach { ch ->
          if (ch == '{') openBraces++
          if (ch == '}') openBraces--
        }
        if (openBraces < 0) {
          diagnostics.add(
            CompilerDiagnostic(
              fileName = fileName,
              line = index + 1,
              column = stripped.indexOf('}') + 1,
              isError = true,
              message = "unexpected '}' — unmatched closing brace",
            ),
          )
          openBraces = 0
        }
      }
      if (openBraces > 0) {
        diagnostics.add(
          CompilerDiagnostic(
            fileName = fileName,
            line = lines.size.coerceAtLeast(1),
            column = 1,
            isError = true,
            message = "end of file reached with $openBraces unclosed '{' block(s)",
          ),
        )
      }
      if (!source.contains("\\version")) {
        diagnostics.add(
          CompilerDiagnostic(
            fileName = fileName,
            line = 1,
            column = 1,
            isError = false,
            message = "no \\version statement found; add \\version \"2.24.0\" for forward compatibility",
          ),
        )
      }
      return diagnostics
    }

    fun extractNoteBoxes(source: String): List<ScoreNoteBox> {
      val noteRegex = Regex("""\b([a-g](?:is|es)?[',]*\d*\.?)""")
      val notes = mutableListOf<ScoreNoteBox>()
      var measure = 1
      source.lines().forEachIndexed { lineIdx, line ->
        val codePart = line.substringBefore('%')
        if (!codePart.trimStart().startsWith("\\")) {
          noteRegex.findAll(codePart).forEach { match ->
            if (notes.size < 24) {
              notes.add(
                ScoreNoteBox(
                  id = "note-${lineIdx + 1}-${match.range.first + 1}",
                  pitchLabel = match.value,
                  line = lineIdx + 1,
                  column = match.range.first + 1,
                  measureNumber = measure,
                ),
              )
            }
          }
          if (codePart.contains("|")) {
            measure += codePart.count { it == '|' }
          }
        }
      }
      if (notes.isEmpty()) {
        return listOf(
          ScoreNoteBox("note-1", "c4", line = 10, column = 5, measureNumber = 1),
          ScoreNoteBox("note-2", "d4", line = 10, column = 8, measureNumber = 1),
          ScoreNoteBox("note-3", "e4", line = 10, column = 11, measureNumber = 1),
          ScoreNoteBox("note-4", "f4", line = 10, column = 14, measureNumber = 1),
        )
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
          lastCompiledEpochMs = 1762560000000L,
          lastCompileDurationMs = 710L,
          isSyncedToGitHub = true,
          lastGitHubCommitSha = "9c41b02",
          interactiveNotes = extractNoteBoxes(ScoreTemplate.SatbChoir.starterLilyPondCode),
        ),
        ScoreProject(
          id = "romanza-solo-piano-2",
          slug = "romanza-solo-piano",
          title = "Romanza for Solo & Piano",
          composer = "FrogPond Composer",
          template = ScoreTemplate.SoloPlusPiano,
          mainFileName = "romanza-solo-piano.ly",
          lilyPondSource = ScoreTemplate.SoloPlusPiano.starterLilyPondCode,
          lastCompiledEpochMs = 1762550000000L,
          lastCompileDurationMs = 640L,
          isSyncedToGitHub = true,
          lastGitHubCommitSha = "3e18d7a",
          interactiveNotes = extractNoteBoxes(ScoreTemplate.SoloPlusPiano.starterLilyPondCode),
        ),
        ScoreProject(
          id = "string-quintet-op1-3",
          slug = "string-quintet-op1",
          title = "String Quintet in C Major",
          composer = "FrogPond Composer",
          template = ScoreTemplate.StringQuintet,
          mainFileName = "string-quintet-op1.ly",
          lilyPondSource = ScoreTemplate.StringQuintet.starterLilyPondCode,
          lastCompiledEpochMs = 1762540000000L,
          lastCompileDurationMs = 920L,
          isSyncedToGitHub = false,
          interactiveNotes = extractNoteBoxes(ScoreTemplate.StringQuintet.starterLilyPondCode),
        ),
      )
  }
}
