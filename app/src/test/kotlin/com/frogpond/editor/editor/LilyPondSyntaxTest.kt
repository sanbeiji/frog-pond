package com.frogpond.editor.editor

import androidx.compose.ui.text.TextRange
import com.frogpond.editor.model.CompilerDiagnostic
import com.frogpond.editor.model.ScoreTemplate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LilyPondSyntaxTest {
  private fun tokens(text: String) = LilyPondTokenizer.tokenize(text)

  /** `type:substring` for every token, which keeps assertions readable. */
  private fun describe(text: String) =
    tokens(text).map { "${it.type}:${text.substring(it.start, it.endExclusive)}" }

  // ---- Tokenizer -------------------------------------------------------------------------

  @Test
  fun note_isSplitIntoPitchOctaveAndDuration() {
    assertEquals(
      listOf("Pitch:c", "Octave:'", "Duration:4"),
      describe("c'4"),
    )
  }

  @Test
  fun accidentalsOctavesAndDottedDurations() {
    assertEquals(
      listOf("Pitch:cis", "Octave:''", "Duration:8."),
      describe("cis''8."),
    )
    assertEquals(listOf("Pitch:ees", "Octave:,", "Duration:16"), describe("ees,16"))
    assertEquals(listOf("Pitch:bes", "Octave:'!", "Duration:2"), describe("bes'!2"))
  }

  @Test
  fun dutchShortFormsAndRestsAreNotes() {
    assertEquals(listOf("Pitch:as", "Duration:4"), describe("as4"))
    assertEquals(listOf("Pitch:es", "Duration:4"), describe("es4"))
    assertEquals(listOf("Pitch:r", "Duration:4"), describe("r4"))
    assertEquals(listOf("Pitch:R", "Duration:1"), describe("R1"))
    assertEquals(listOf("Pitch:s", "Duration:2"), describe("s2"))
  }

  @Test
  fun identifiersAndKeywordsContainingNoteLettersAreNotHighlightedAsPitches() {
    val text = "soloPart = \\relative c'' { }"
    val pitchTexts = tokens(text)
      .filter { it.type == LilyPondTokenType.Pitch }
      .map { text.substring(it.start, it.endExclusive) }
    assertEquals(listOf("c"), pitchTexts) // only the \relative reference pitch

    assertTrue(describe("violinOne treble bass alto").none { it.startsWith("Pitch") })
  }

  @Test
  fun commandsIncludingSingleCharacterOnesAreRecognised() {
    assertEquals(
      listOf("Command:\\clef", "Command:\\key", "Pitch:g", "Command:\\major"),
      describe("\\clef bass \\key g \\major"),
    )
    assertEquals(listOf("Pitch:c", "Duration:4", "Command:\\<", "Pitch:d", "Duration:4", "Command:\\!"), describe("c4\\< d4\\!"))
  }

  @Test
  fun commentsStringsAndSchemeSwallowTheirContents() {
    assertEquals(listOf("Comment:% c d e"), describe("% c d e"))
    assertEquals(listOf("Comment:%{ c d %}"), describe("%{ c d %}"))
    assertEquals(
      listOf("Pitch:c", "Duration:4", "Comment:% trailing note c4"),
      describe("c4% trailing note c4"),
    )
    assertEquals(
      listOf("Command:\\header", "Punctuation:{", "String:\"Solo c4 { }\"", "Punctuation:}"),
      describe("\\header {\"Solo c4 { }\"}"),
    )
    assertEquals(listOf("Scheme:#(set-global-staff-size 20)"), describe("#(set-global-staff-size 20)"))
    assertEquals(
      listOf("Scheme:#(display \")\" (list 1 2))"),
      describe("#(display \")\" (list 1 2))"),
    )
    assertEquals(listOf("Scheme:#'(1 . 2)"), describe("#'(1 . 2)"))
  }

  @Test
  fun unterminatedConstructsRunToTheEndWithoutThrowing() {
    assertEquals(listOf("String:\"abc c4"), describe("\"abc c4"))
    assertEquals(listOf("Comment:%{ never closed c4"), describe("%{ never closed c4"))
    assertEquals(listOf("Scheme:#(unclosed (list"), describe("#(unclosed (list"))
  }

  @Test
  fun tokensAreOrderedAndNeverOverlap() {
    val text = ScoreTemplate.SatbChoir.starterLilyPondCode
    var previousEnd = 0
    tokens(text).forEach {
      assertTrue("Token $it overlaps previous end $previousEnd", it.start >= previousEnd)
      assertTrue(it.endExclusive > it.start)
      previousEnd = it.endExclusive
    }
    assertTrue(previousEnd <= text.length)
  }

  @Test
  fun doubledAngleBracketsAreOnePunctuationToken() {
    assertEquals(listOf("Punctuation:<<", "Punctuation:>>"), describe("<< >>"))
    assertEquals(listOf("Punctuation:<", "Pitch:c", "Pitch:e", "Punctuation:>"), describe("<c e>"))
  }

  // ---- Validator -------------------------------------------------------------------------

  private fun validate(source: String, requireVersion: Boolean = false) =
    LilyPondSyntaxValidator.validate("score.ly", source, requireVersion)

  @Test
  fun balancedSourceHasNoDiagnostics() {
    assertTrue(validate("\\version \"2.24.0\"\n\\score { << { c4 } { d4 } >> }", requireVersion = true).isEmpty())
  }

  @Test
  fun unclosedBrace_isReportedAtTheBraceNotEndOfFile() {
    val diagnostics = validate("\\version \"2.24.0\"\n\\score {\n  { c4 d e f }\n")
    assertEquals(1, diagnostics.size)
    assertTrue(diagnostics.single().isError)
    assertEquals(2, diagnostics.single().line)
    assertEquals(8, diagnostics.single().column)
  }

  @Test
  fun unmatchedClosingBrace_isReportedWithItsPosition() {
    val diagnostics = validate("{ c4 }\n  }")
    assertEquals(1, diagnostics.size)
    assertEquals(2, diagnostics.single().line)
    assertEquals(3, diagnostics.single().column)
  }

  @Test
  fun bracesInsideStringsCommentsAndSchemeAreIgnored() {
    assertTrue(validate("title = \"{ not code\"").isEmpty())
    assertTrue(validate("% { still a comment").isEmpty())
    assertTrue(validate("%{ { %}\n{ c4 }").isEmpty())
    assertTrue(validate("#(define x '(a b))\n{ c4 }").isEmpty())
  }

  @Test
  fun unbalancedSimultaneousBlocksAreReported() {
    assertEquals(1, validate("<< { c4 }").size)
    assertEquals(1, validate("{ c4 } >>").size)
  }

  @Test
  fun missingVersion_isOnlyAWarningAndOnlyWhenRequired() {
    val required = validate("{ c4 }", requireVersion = true)
    assertEquals(1, required.size)
    assertFalse(required.single().isError)
    assertTrue(validate("{ c4 }", requireVersion = false).isEmpty())
  }

  @Test
  fun hugeBrokenFilesStillProduceABoundedNumberOfDiagnostics() {
    val diagnostics = validate("}\n".repeat(10_000))
    assertTrue(diagnostics.size <= 100)
  }

  // ---- Diagnostic ranges -----------------------------------------------------------------

  @Test
  fun diagnosticRanges_coverTheRestOfTheLineAndPreferErrors() {
    val text = "abc\ndefgh\n\nxyz"
    val ranges = diagnosticRanges(
      text,
      listOf(
        CompilerDiagnostic("f.ly", 2, 3, isError = false, message = "warn"),
        CompilerDiagnostic("f.ly", 2, 4, isError = true, message = "err"),
        CompilerDiagnostic("f.ly", 3, 1, isError = true, message = "on an empty line"),
        CompilerDiagnostic("f.ly", 99, 1, isError = true, message = "beyond the file"),
      ),
    )
    assertEquals(listOf(DiagnosticRange(7, 9, true)), ranges) // "gh" on line 2; empty/missing lines skipped
  }

  @Test
  fun diagnosticRanges_columnPastTheEndFallsBackToTheWholeLine() {
    val ranges = diagnosticRanges("abc\ndefgh", listOf(CompilerDiagnostic("f.ly", 1, 50, true, "x")))
    assertEquals(listOf(DiagnosticRange(0, 3, true)), ranges)
  }

  // ---- Editor state ----------------------------------------------------------------------

  @Test
  fun symbolInsertion_happensAtTheCaretNotTheEndOfTheText() {
    val state = CodeEditorState("c4 d4 e4")
    state.select(3)
    state.insert(QuickSymbol("|"))

    assertEquals("c4 |d4 e4", state.text)
    assertEquals(4, state.selection.start)
  }

  @Test
  fun pairSymbols_putTheCaretBetweenTheBrackets() {
    val state = CodeEditorState("")
    state.insert(LILYPOND_QUICK_SYMBOLS.first { it.label == "{" })
    assertEquals("{  }", state.text)
    assertEquals(2, state.selection.start)

    val chord = CodeEditorState("")
    chord.insert(LILYPOND_QUICK_SYMBOLS.first { it.label == "<" })
    assertEquals("<>", chord.text)
    assertEquals(1, chord.selection.start)
  }

  @Test
  fun pairSymbols_wrapTheSelection() {
    val state = CodeEditorState("c4 d4 e4")
    state.select(3, 5)
    state.insert(LILYPOND_QUICK_SYMBOLS.first { it.label == "{" })
    assertEquals("c4 { d4 } e4", state.text)

    val chord = CodeEditorState("c e g")
    chord.select(0, 5)
    chord.insert(LILYPOND_QUICK_SYMBOLS.first { it.label == "<" })
    assertEquals("<c e g>", chord.text)
  }

  @Test
  fun blockCommands_getASeparatingSpaceOnlyWhenNeeded() {
    val relative = LILYPOND_QUICK_SYMBOLS.first { it.label == "\\relative" }

    val afterText = CodeEditorState("x")
    afterText.select(1)
    afterText.insert(relative)
    assertTrue(afterText.text.startsWith("x \\relative c' {"))

    val atStart = CodeEditorState("")
    atStart.insert(relative)
    assertTrue(atStart.text.startsWith("\\relative c' {"))
    // Caret lands on the blank, indented line inside the block.
    assertEquals("\\relative c' {\n  ", atStart.text.substring(0, atStart.selection.start))

    val score = CodeEditorState("")
    score.insert(LILYPOND_QUICK_SYMBOLS.first { it.label == "\\score" })
    assertEquals("\\score {\n  ", score.text.substring(0, score.selection.start))

    val simultaneous = CodeEditorState("")
    simultaneous.insert(LILYPOND_QUICK_SYMBOLS.first { it.label == "<<" })
    assertEquals("<<\n  ", simultaneous.text.substring(0, simultaneous.selection.start))
  }

  @Test
  fun moveCursorTo_usesOneBasedLinesAndColumnsAndClamps() {
    val state = CodeEditorState("abc\ndefgh\nxy")
    assertEquals(6, state.moveCursorTo(line = 2, column = 3))
    assertEquals(6, state.selection.start)

    assertEquals(9, state.moveCursorTo(line = 2, column = 999)) // clamped to end of line 2
    assertEquals(12, state.moveCursorTo(line = 99, column = 99)) // clamped to end of text
    assertEquals(0, state.moveCursorTo(line = 0, column = 0))
  }

  @Test
  fun cursorPosition_reportsOneBasedLineAndColumn() {
    val state = CodeEditorState("abc\ndefgh\nxy")
    state.select(6)
    assertEquals(2 to 3, state.cursorPosition())
    state.select(0)
    assertEquals(1 to 1, state.cursorPosition())
  }

  @Test
  fun newEditor_startsWithTheCaretAtTheTopOfTheFile() {
    assertEquals(1 to 1, CodeEditorState("\\version \"2.24.0\"\n{ c4 }").cursorPosition())
  }
}
