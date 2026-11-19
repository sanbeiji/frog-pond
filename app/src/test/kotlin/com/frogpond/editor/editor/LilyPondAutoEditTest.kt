package com.frogpond.editor.editor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LilyPondAutoEditTest {

  private fun simulateInsert(
    before: String,
    caret: Int,
    char: Char,
    autoIndent: Boolean = true,
    autoClose: Boolean = true,
  ): Pair<String, Int> {
    val buf = StringBuilder(before).insert(caret, char)
    val action = LilyPondAutoEdit.compute(
      buffer = buf,
      insertedStart = caret,
      insertedEnd = caret + 1,
      originalText = before,
      originalStart = caret,
      originalEnd = caret,
      autoIndentEnabled = autoIndent,
      autoClosePairsEnabled = autoClose,
    )
    return when (action) {
      AutoEditAction.NoOp -> buf.toString() to (caret + 1)
      is AutoEditAction.Replace -> {
        buf.replace(action.start, action.end, action.replacement)
        buf.toString() to action.caretOffset
      }
    }
  }

  private fun simulateBackspace(
    before: String,
    caret: Int,
    autoClose: Boolean = true,
  ): Pair<String, Int> {
    val deletePos = caret - 1
    val buf = StringBuilder(before).deleteCharAt(deletePos)
    val action = LilyPondAutoEdit.compute(
      buffer = buf,
      insertedStart = deletePos,
      insertedEnd = deletePos,
      originalText = before,
      originalStart = deletePos,
      originalEnd = caret,
      autoIndentEnabled = true,
      autoClosePairsEnabled = autoClose,
    )
    return when (action) {
      AutoEditAction.NoOp -> buf.toString() to deletePos
      is AutoEditAction.Replace -> {
        buf.replace(action.start, action.end, action.replacement)
        buf.toString() to action.caretOffset
      }
    }
  }

  @Test
  fun enter_preservesCurrentLineIndentation() {
    val (text, caret) = simulateInsert("  c4 d e f", 10, '\n')
    assertEquals("  c4 d e f\n  ", text)
    assertEquals(13, caret)
  }

  @Test
  fun enter_afterOpenBraceOrSimultaneous_addsIndentLevel() {
    val (braceText, braceCaret) = simulateInsert("  \\relative c' {", 16, '\n')
    assertEquals("  \\relative c' {\n    ", braceText)
    assertEquals(21, braceCaret)

    val (simText, simCaret) = simulateInsert("  << % voices", 13, '\n')
    assertEquals("  << % voices\n    ", simText)
    assertEquals(18, simCaret)
  }

  @Test
  fun enter_betweenBracePairOrSimultaneousPair_expandsThreeLineBlock() {
    val (braceText, braceCaret) = simulateInsert("  \\score {}", 10, '\n')
    assertEquals("  \\score {\n    \n  }", braceText)
    assertEquals(15, braceCaret)

    val (simText, simCaret) = simulateInsert("  <<>>", 4, '\n')
    assertEquals("  <<\n    \n  >>", simText)
    assertEquals(9, simCaret)
  }

  @Test
  fun autoClose_insertsMatchingBracesChordsSimultaneousAndQuotes() {
    val (braceText, braceCaret) = simulateInsert("\\score ", 7, '{')
    assertEquals("\\score {}", braceText)
    assertEquals(8, braceCaret)

    val (chordText, chordCaret) = simulateInsert("  ", 2, '<')
    assertEquals("  <>", chordText)
    assertEquals(3, chordCaret)

    // Typing a second `<` inside `<|>` cleanly upgrades to `<<|>>`
    val (simText, simCaret) = simulateInsert(chordText, chordCaret, '<')
    assertEquals("  <<>>", simText)
    assertEquals(4, simCaret)

    val (quoteText, quoteCaret) = simulateInsert("title = ", 8, '"')
    assertEquals("title = \"\"", quoteText)
    assertEquals(9, quoteCaret)
  }

  @Test
  fun autoClose_doesNotTriggerOnCrescendoHairpinOrInsideCommentsOrStrings() {
    val (hairpinText, hairpinCaret) = simulateInsert("c4\\", 3, '<')
    assertEquals("c4\\<", hairpinText)
    assertEquals(4, hairpinCaret)

    val (commentText, _) = simulateInsert("% comment ", 10, '{')
    assertEquals("% comment {", commentText)

    val (stringText, _) = simulateInsert("title = \"hello ", 15, '{')
    assertEquals("title = \"hello {", stringText)
  }

  @Test
  fun typingClosingDelimiter_stepsOverExistingAutoClosedChar() {
    val (braceText, braceCaret) = simulateInsert("{c4}", 3, '}')
    assertEquals("{c4}", braceText)
    assertEquals(4, braceCaret)

    val (chordText, chordCaret) = simulateInsert("<c e g>", 6, '>')
    assertEquals("<c e g>", chordText)
    assertEquals(7, chordCaret)

    val (quoteText, quoteCaret) = simulateInsert("title = \"Etude\"", 14, '"')
    assertEquals("title = \"Etude\"", quoteText)
    assertEquals(15, quoteCaret)
  }

  @Test
  fun backspacingEmptyPair_deletesMatchingCloser() {
    val (braceText, braceCaret) = simulateBackspace("{}", 1)
    assertEquals("", braceText)
    assertEquals(0, braceCaret)

    val (chordText, chordCaret) = simulateBackspace("<>", 1)
    assertEquals("", chordText)
    assertEquals(0, chordCaret)

    val (quoteText, quoteCaret) = simulateBackspace("\"\"", 1)
    assertEquals("", quoteText)
    assertEquals(0, quoteCaret)
  }

  @Test
  fun disablingPreferences_turnsOffAutoIndentAndAutoClose() {
    val (indentOff, _) = simulateInsert("  \\score {", 10, '\n', autoIndent = false, autoClose = true)
    assertEquals("  \\score {\n", indentOff)

    val (closeOff, _) = simulateInsert("\\score ", 7, '{', autoIndent = true, autoClose = false)
    assertEquals("\\score {", closeOff)
    assertTrue(closeOff.endsWith("{"))
  }
}
