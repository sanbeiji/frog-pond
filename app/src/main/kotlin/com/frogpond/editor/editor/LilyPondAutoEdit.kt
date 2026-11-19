package com.frogpond.editor.editor

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.TextFieldBuffer
import androidx.compose.ui.text.TextRange

/** Result of inspecting a single user edit for LilyPond smart indentation or pair closing. */
sealed interface AutoEditAction {
  data object NoOp : AutoEditAction

  data class Replace(
    val start: Int,
    val end: Int,
    val replacement: String,
    val caretOffset: Int,
  ) : AutoEditAction
}

/**
 * Pure LilyPond auto-indent and auto-closing pair engine.
 *
 * Handles:
 * - Smart indentation on `Enter` (preserving leading whitespace, adding `+2` spaces after `{` or
 *   `<<`, and expanding `{|}` / `<<|>>` into an indented 3-line block).
 * - Auto-closing `{ }`, `< >`, `<< >>`, and `" "` outside `%` comments and strings without
 *   interfering with LilyPond hairpins (`\<`) or escaped characters.
 * - Stepping over an auto-inserted closing `}`, `>`, or `"`, and deleting the matching closing
 *   delimiter when backspacing an empty pair.
 */
object LilyPondAutoEdit {
  private const val INDENT_UNIT = "  "

  fun compute(
    buffer: CharSequence,
    insertedStart: Int,
    insertedEnd: Int,
    originalText: CharSequence,
    originalStart: Int,
    originalEnd: Int,
    autoIndentEnabled: Boolean = true,
    autoClosePairsEnabled: Boolean = true,
  ): AutoEditAction {
    val insertedLen = insertedEnd - insertedStart
    val originalLen = originalEnd - originalStart

    // Case 1: Single-character insertion
    if (originalLen == 0 && insertedLen == 1 && insertedStart in 0 until buffer.length) {
      val ch = buffer[insertedStart]
      if (ch == '\n' && autoIndentEnabled) {
        return computeAutoIndent(buffer, insertedStart)
      }
      if (autoClosePairsEnabled) {
        return computeAutoClose(buffer, insertedStart, ch)
      }
    }

    // Case 2: Single-character backspace inside an empty auto-closed pair
    if (
      autoClosePairsEnabled &&
      insertedLen == 0 &&
      originalLen == 1 &&
      originalStart in 0 until originalText.length &&
      insertedStart in 0 until buffer.length
    ) {
      val deletedChar = originalText[originalStart]
      val nextChar = buffer[insertedStart]
      val isMatchingPair = (deletedChar == '{' && nextChar == '}') ||
        (deletedChar == '<' && nextChar == '>') ||
        (deletedChar == '"' && nextChar == '"')
      if (isMatchingPair) {
        return AutoEditAction.Replace(
          start = insertedStart,
          end = insertedStart + 1,
          replacement = "",
          caretOffset = insertedStart,
        )
      }
    }

    return AutoEditAction.NoOp
  }

  private fun computeAutoIndent(buffer: CharSequence, newlinePos: Int): AutoEditAction {
    val lineStart = if (newlinePos == 0) {
      0
    } else {
      buffer.lastIndexOf('\n', startIndex = newlinePos - 1) + 1
    }
    val prevLine = buffer.subSequence(lineStart, newlinePos).toString()
    val baseIndent = prevLine.takeWhile { it == ' ' || it == '\t' }
    val codeBeforeCaret = stripTrailingComment(prevLine).trimEnd()
    val afterPos = newlinePos + 1
    val nextChar = buffer.getOrNull(afterPos)

    // Pressing Enter between `{` and `}` or between `<<` and `>>` expands into a 3-line block.
    val expandsBraces = codeBeforeCaret.endsWith("{") && nextChar == '}'
    val expandsSimultaneous = codeBeforeCaret.endsWith("<<") &&
      afterPos + 1 < buffer.length &&
      buffer[afterPos] == '>' &&
      buffer[afterPos + 1] == '>'

    if (expandsBraces || expandsSimultaneous) {
      val innerIndent = baseIndent + INDENT_UNIT
      return AutoEditAction.Replace(
        start = afterPos,
        end = afterPos,
        replacement = "$innerIndent\n$baseIndent",
        caretOffset = afterPos + innerIndent.length,
      )
    }

    val opensBlock = codeBeforeCaret.endsWith("{") || codeBeforeCaret.endsWith("<<")
    val indent = if (opensBlock) baseIndent + INDENT_UNIT else baseIndent
    if (indent.isEmpty()) return AutoEditAction.NoOp

    return AutoEditAction.Replace(
      start = afterPos,
      end = afterPos,
      replacement = indent,
      caretOffset = afterPos + indent.length,
    )
  }

  private fun computeAutoClose(buffer: CharSequence, pos: Int, ch: Char): AutoEditAction {
    val lineStart = if (pos == 0) 0 else buffer.lastIndexOf('\n', startIndex = pos - 1) + 1
    val ctx = scanLinePrefix(buffer, lineStart, pos)
    if (ctx.inComment) return AutoEditAction.NoOp

    val afterPos = pos + 1
    val nextChar = buffer.getOrNull(afterPos)

    if (ch == '"') {
      if (ctx.precededByBackslash) return AutoEditAction.NoOp
      if (ctx.inString && nextChar == '"') {
        // Step over already-present closing quote.
        return AutoEditAction.Replace(
          start = pos,
          end = pos + 1,
          replacement = "",
          caretOffset = pos + 1,
        )
      }
      if (!ctx.inString && (nextChar == null || nextChar.isWhitespace() || nextChar in "})>],")) {
        return AutoEditAction.Replace(
          start = afterPos,
          end = afterPos,
          replacement = "\"",
          caretOffset = afterPos,
        )
      }
      return AutoEditAction.NoOp
    }

    if (ctx.inString || ctx.precededByBackslash) return AutoEditAction.NoOp

    return when (ch) {
      '{' -> AutoEditAction.Replace(
        start = afterPos,
        end = afterPos,
        replacement = "}",
        caretOffset = afterPos,
      )

      '<' -> {
        // Both `<` -> `<|>` and typing a second `<` inside `<|>` -> `<<|>>` insert one `>`.
        AutoEditAction.Replace(
          start = afterPos,
          end = afterPos,
          replacement = ">",
          caretOffset = afterPos,
        )
      }

      '}', '>' -> {
        if (nextChar == ch) {
          AutoEditAction.Replace(
            start = pos,
            end = pos + 1,
            replacement = "",
            caretOffset = pos + 1,
          )
        } else {
          AutoEditAction.NoOp
        }
      }

      else -> AutoEditAction.NoOp
    }
  }

  private data class LinePrefixContext(
    val inComment: Boolean,
    val inString: Boolean,
    val precededByBackslash: Boolean,
  )

  private fun scanLinePrefix(buffer: CharSequence, lineStart: Int, endExclusive: Int): LinePrefixContext {
    var inString = false
    var inComment = false
    var i = lineStart
    while (i < endExclusive) {
      val c = buffer[i]
      if (inString) {
        if (c == '\\' && i + 1 < endExclusive) {
          i += 2
          continue
        }
        if (c == '"') inString = false
      } else {
        if (c == '%') {
          inComment = true
          break
        }
        if (c == '"') inString = true
      }
      i++
    }

    var backslashes = 0
    var k = endExclusive - 1
    while (k >= lineStart && buffer[k] == '\\') {
      backslashes++
      k--
    }
    return LinePrefixContext(
      inComment = inComment,
      inString = inString,
      precededByBackslash = backslashes % 2 == 1,
    )
  }

  private fun stripTrailingComment(line: String): String {
    var inString = false
    var i = 0
    while (i < line.length) {
      val c = line[i]
      if (inString) {
        if (c == '\\' && i + 1 < line.length) {
          i += 2
          continue
        }
        if (c == '"') inString = false
      } else {
        if (c == '%') return line.substring(0, i)
        if (c == '"') inString = true
      }
      i++
    }
    return line
  }
}

@OptIn(ExperimentalFoundationApi::class)
class LilyPondInputTransformation(
  private val autoIndentEnabled: Boolean,
  private val autoClosePairsEnabled: Boolean,
) : InputTransformation {
  override fun TextFieldBuffer.transformInput() {
    if (!autoIndentEnabled && !autoClosePairsEnabled) return
    if (changes.changeCount != 1) return

    val insertedRange = changes.getRange(0)
    val originalRange = changes.getOriginalRange(0)
    val action = LilyPondAutoEdit.compute(
      buffer = asCharSequence(),
      insertedStart = insertedRange.start,
      insertedEnd = insertedRange.end,
      originalText = originalText,
      originalStart = originalRange.start,
      originalEnd = originalRange.end,
      autoIndentEnabled = autoIndentEnabled,
      autoClosePairsEnabled = autoClosePairsEnabled,
    )

    if (action is AutoEditAction.Replace) {
      replace(action.start, action.end, action.replacement)
      selection = TextRange(action.caretOffset.coerceIn(0, length))
    }
  }
}
