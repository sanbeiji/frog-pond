package com.frogpond.editor.editor

import com.frogpond.editor.model.CompilerDiagnostic

enum class LilyPondTokenType {
  Command,
  Comment,
  String,
  Scheme,
  Pitch,
  Octave,
  Duration,
  Punctuation,
}

/** A styled range `[start, endExclusive)` in the source text. Tokens never overlap and are ordered. */
data class LilyPondToken(
  val start: Int,
  val endExclusive: Int,
  val type: LilyPondTokenType,
)

/**
 * Fast single-pass LilyPond lexer used for syntax highlighting and structural validation.
 *
 * It is intentionally forgiving: it never throws and an unterminated string, block comment or Scheme
 * expression simply runs to the end of the text, which matches how editors behave while you type.
 */
object LilyPondTokenizer {
  // English/Dutch note names (c, cis, ees, as, es …) plus rests (r, R) and spacer rests (s).
  private val PITCH_WORD = Regex("^(?:[a-g](?:is|es)*|es(?:es)?|as(?:es)?|[rRs])$")
  private const val PUNCTUATION = "{}<>()[]|~"

  fun tokenize(text: String): List<LilyPondToken> {
    val tokens = ArrayList<LilyPondToken>()
    val n = text.length
    var i = 0
    while (i < n) {
      val c = text[i]
      when {
        c == '%' -> {
          val end = if (i + 1 < n && text[i + 1] == '{') {
            val close = text.indexOf("%}", startIndex = i + 2)
            if (close < 0) n else close + 2
          } else {
            lineEnd(text, i)
          }
          tokens += LilyPondToken(i, end, LilyPondTokenType.Comment)
          i = end
        }
        c == '"' -> {
          val end = stringEnd(text, i)
          tokens += LilyPondToken(i, end, LilyPondTokenType.String)
          i = end
        }
        c == '#' -> {
          val end = schemeEnd(text, i)
          tokens += LilyPondToken(i, end, LilyPondTokenType.Scheme)
          i = end
        }
        c == '\\' -> {
          var end = i + 1
          if (end < n && text[end].isAsciiLetter()) {
            while (end < n && text[end].isAsciiLetter()) end++
          } else if (end < n && text[end] != '\n') {
            end++ // single-character commands such as \< \> \! \( \) \\ \~
          }
          tokens += LilyPondToken(i, end, LilyPondTokenType.Command)
          i = end
        }
        c.isAsciiLetter() -> {
          var wordEnd = i
          while (wordEnd < n && text[wordEnd].isAsciiLetter()) wordEnd++
          if (PITCH_WORD.matches(text.substring(i, wordEnd))) {
            tokens += LilyPondToken(i, wordEnd, LilyPondTokenType.Pitch)
            var p = wordEnd

            val octaveStart = p
            while (p < n && (text[p] == '\'' || text[p] == ',')) p++
            while (p < n && (text[p] == '!' || text[p] == '?')) p++ // forced/cautionary accidental marks
            if (p > octaveStart) tokens += LilyPondToken(octaveStart, p, LilyPondTokenType.Octave)

            val durationStart = p
            while (p < n && text[p].isDigit()) p++
            if (p > durationStart) {
              while (p < n && text[p] == '.') p++
              tokens += LilyPondToken(durationStart, p, LilyPondTokenType.Duration)
            }
            i = p
          } else {
            i = wordEnd
          }
        }
        PUNCTUATION.indexOf(c) >= 0 -> {
          val doubled = (c == '<' || c == '>') && i + 1 < n && text[i + 1] == c
          val end = if (doubled) i + 2 else i + 1
          tokens += LilyPondToken(i, end, LilyPondTokenType.Punctuation)
          i = end
        }
        else -> i++
      }
    }
    return tokens
  }

  private fun Char.isAsciiLetter(): Boolean = this in 'a'..'z' || this in 'A'..'Z'

  private fun lineEnd(text: String, from: Int): Int {
    val newline = text.indexOf('\n', startIndex = from)
    return if (newline < 0) text.length else newline
  }

  private fun stringEnd(text: String, start: Int): Int {
    var i = start + 1
    while (i < text.length) {
      when (text[i]) {
        '\\' -> i += 2
        '"' -> return i + 1
        else -> i++
      }
    }
    return text.length
  }

  /** `#(...)` balanced expression, or a short `#'sym` / `#t` / `#10` / `#"str"` value. */
  private fun schemeEnd(text: String, start: Int): Int {
    val n = text.length
    var i = start + 1
    while (i < n && (text[i] == '\'' || text[i] == '`' || text[i] == ',')) i++
    if (i < n && text[i] == '(') {
      var depth = 0
      while (i < n) {
        when (text[i]) {
          '(' -> depth++
          ')' -> {
            depth--
            if (depth == 0) return i + 1
          }
          '"' -> {
            i = stringEnd(text, i)
            continue
          }
        }
        i++
      }
      return n
    }
    while (i < n && !text[i].isWhitespace() && text[i] != '{' && text[i] != '}') i++
    return i
  }
}

/** Structural validation (braces, `<< >>`, `\version`) that ignores comments, strings and Scheme. */
object LilyPondSyntaxValidator {
  private const val MAX_DIAGNOSTICS = 100

  fun validate(fileName: String, source: String, requireVersion: Boolean = true): List<CompilerDiagnostic> {
    val diagnostics = mutableListOf<CompilerDiagnostic>()
    val ignored = BooleanArray(source.length)
    LilyPondTokenizer.tokenize(source).forEach { token ->
      if (token.type == LilyPondTokenType.Comment ||
        token.type == LilyPondTokenType.String ||
        token.type == LilyPondTokenType.Scheme
      ) {
        for (k in token.start until token.endExclusive) ignored[k] = true
      }
    }

    val lineStarts = lineStartOffsets(source)
    fun position(offset: Int): Pair<Int, Int> {
      val line = lineIndexOf(lineStarts, offset)
      return (line + 1) to (offset - lineStarts[line] + 1)
    }

    val openBraces = ArrayDeque<Int>()
    val openSimultaneous = ArrayDeque<Int>()
    var i = 0
    while (i < source.length && diagnostics.size < MAX_DIAGNOSTICS) {
      if (ignored[i]) {
        i++
        continue
      }
      val c = source[i]
      val next = source.getOrNull(i + 1)
      when {
        c == '{' -> openBraces.addLast(i)
        c == '}' -> if (openBraces.isEmpty()) {
          val (line, column) = position(i)
          diagnostics += CompilerDiagnostic(fileName, line, column, true, "unexpected '}' — unmatched closing brace")
        } else {
          openBraces.removeLast()
        }
        c == '<' && next == '<' -> {
          openSimultaneous.addLast(i)
          i++
        }
        c == '>' && next == '>' && !isDirectionalCommandSuffix(source, i) -> {
          if (openSimultaneous.isEmpty()) {
            val (line, column) = position(i)
            diagnostics += CompilerDiagnostic(fileName, line, column, true, "unexpected '>>' — no matching '<<'")
          } else {
            openSimultaneous.removeLast()
          }
          i++
        }
      }
      i++
    }

    openBraces.forEach { offset ->
      val (line, column) = position(offset)
      diagnostics += CompilerDiagnostic(fileName, line, column, true, "unclosed '{' — missing matching '}'")
    }
    openSimultaneous.forEach { offset ->
      val (line, column) = position(offset)
      diagnostics += CompilerDiagnostic(fileName, line, column, true, "unclosed '<<' — missing matching '>>'")
    }

    if (requireVersion && !source.contains("\\version")) {
      diagnostics += CompilerDiagnostic(
        fileName = fileName,
        line = 1,
        column = 1,
        isError = false,
        message = "no \\version statement found; add \\version \"2.24.0\" for forward compatibility",
      )
    }
    return diagnostics
  }

  /** `\>>` is not a closing block; skip the second `>` of things like `c4\>` written without spaces. */
  private fun isDirectionalCommandSuffix(source: String, index: Int): Boolean =
    index > 0 && source[index - 1] == '\\'

  fun lineStartOffsets(text: CharSequence): IntArray {
    var count = 1
    for (ch in text) if (ch == '\n') count++
    val starts = IntArray(count)
    var line = 1
    for (index in text.indices) {
      if (text[index] == '\n') starts[line++] = index + 1
    }
    return starts
  }

  /** Zero-based line containing [offset] given sorted [lineStarts]. */
  fun lineIndexOf(lineStarts: IntArray, offset: Int): Int {
    var low = 0
    var high = lineStarts.lastIndex
    while (low < high) {
      val mid = (low + high + 1) ushr 1
      if (lineStarts[mid] <= offset) low = mid else high = mid - 1
    }
    return low
  }
}
