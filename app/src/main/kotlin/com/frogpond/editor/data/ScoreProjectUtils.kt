package com.frogpond.editor.data

import java.text.Normalizer

/**
 * Pure utilities for score slug sanitization, LilyPond `\header` metadata updates, and multi-file
 * `parts/<name>.ly` `\include` management.
 */
object ScoreProjectUtils {
  private val COMBINING_MARKS = Regex("\\p{InCombiningDiacriticalMarks}+")
  private val SLUG_SANITIZE_REGEX = Regex("[^a-z0-9]+")
  private val HEADER_BLOCK_REGEX = Regex("""\\header\s*\{([^}]*)\}""", setOf(RegexOption.DOT_MATCHES_ALL))
  private val TITLE_ASSIGN_REGEX = Regex("""(\btitle\s*=\s*")((?:\\.|[^"\\])*)(")""")
  private val COMPOSER_ASSIGN_REGEX = Regex("""(\bcomposer\s*=\s*")((?:\\.|[^"\\])*)(")""")
  private val VERSION_LINE_REGEX = Regex("""^\s*\\version\s+"[^"]+".*$""")
  private val INCLUDE_LINE_REGEX = Regex("""^\s*\\include\s+"[^"]+".*$""")

  /** Converts a human-readable score title into a safe lowercase hyphenated slug. */
  fun sanitizeSlug(input: String, fallback: String = "untitled-score"): String {
    val normalized = Normalizer.normalize(input.trim(), Normalizer.Form.NFD)
      .replace(COMBINING_MARKS, "")
      .lowercase()
    return normalized
      .replace(SLUG_SANITIZE_REGEX, "-")
      .trim('-')
      .ifEmpty { fallback }
  }

  /** Returns the first slug derived from [baseSlug] that is not in [takenSlugs]. */
  fun uniqueSlug(baseSlug: String, takenSlugs: Set<String>): String {
    var candidate = baseSlug
    var suffix = 2
    while (candidate in takenSlugs) {
      candidate = "$baseSlug-${suffix++}"
    }
    return candidate
  }

  /**
   * Normalizes user input (e.g. `"Violin 1"`, `"cello.ly"`, `"parts/flute"`) into a safe relative
   * part path `"parts/<slug>.ly"`, or `null` if no valid slug characters remain.
   */
  fun sanitizePartPath(input: String): String? {
    val stripped = input
      .trim()
      .removePrefix("parts/")
      .removePrefix("parts\\")
      .removeSuffix(".ly")
      .trim()
    if (stripped.isEmpty()) return null
    val slug = sanitizeSlug(stripped, fallback = "")
    if (slug.isEmpty()) return null
    return "${ScoreStorage.PARTS_DIR}/$slug.ly"
  }

  /**
   * Builds a valid LilyPond identifier (ASCII letters only) from a part path such as
   * `"parts/violin-one.ly"` -> `"violinOne"` or `"parts/horn-2.ly"` -> `"hornTwo"`.
   */
  fun lilyPondVariableName(partPath: String): String {
    val base = partPath.substringAfterLast('/').removeSuffix(".ly")
    val expanded = base.replace(Regex("[0-9]")) { match ->
      when (match.value) {
        "0" -> "Zero"
        "1" -> "One"
        "2" -> "Two"
        "3" -> "Three"
        "4" -> "Four"
        "5" -> "Five"
        "6" -> "Six"
        "7" -> "Seven"
        "8" -> "Eight"
        "9" -> "Nine"
        else -> ""
      }
    }
    val tokens = expanded.split(Regex("[^A-Za-z]+")).filter { it.isNotEmpty() }
    if (tokens.isEmpty()) return "partMusic"
    return buildString {
      tokens.forEachIndexed { idx, token ->
        val lower = token.lowercase()
        if (idx == 0) {
          append(lower)
        } else {
          append(lower.replaceFirstChar { it.uppercaseChar() })
        }
      }
    }
  }

  /** Creates a syntactically valid LilyPond 2.24+ starter stub for a newly added part file. */
  fun defaultPartStub(partPath: String): String {
    val varName = lilyPondVariableName(partPath)
    return buildString {
      appendLine("% Part: $partPath")
      appendLine("% Reference \\$varName inside your \\score block after \\include \"$partPath\"")
      appendLine("$varName = \\relative c' {")
      appendLine("  \\clef treble")
      appendLine("  \\key c \\major")
      appendLine("  \\time 4/4")
      appendLine("  c4 d e f | g1 \\bar \"|.\"")
      append("}")
    }
  }

  /** Escapes characters inside a LilyPond double-quoted string literal. */
  fun escapeLilyPondString(value: String): String =
    value.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", " ").replace("\r", "")

  /**
   * Updates `title = "..."` and/or `composer = "..."` inside an existing `\header { ... }` block
   * while preserving line count and surrounding formatting.
   */
  fun applyHeaderMetadata(source: String, title: String?, composer: String?): String {
    if (title == null && composer == null) return source
    val match = HEADER_BLOCK_REGEX.find(source) ?: return source
    var body = match.groupValues[1]
    if (title != null) {
      val escapedTitle = Regex.escapeReplacement(escapeLilyPondString(title))
      body = if (TITLE_ASSIGN_REGEX.containsMatchIn(body)) {
        TITLE_ASSIGN_REGEX.replaceFirst(body, "$1$escapedTitle$3")
      } else {
        "\n  title = \"${escapeLilyPondString(title)}\"$body"
      }
    }
    if (composer != null) {
      val escapedComposer = Regex.escapeReplacement(escapeLilyPondString(composer))
      body = if (COMPOSER_ASSIGN_REGEX.containsMatchIn(body)) {
        COMPOSER_ASSIGN_REGEX.replaceFirst(body, "$1$escapedComposer$3")
      } else {
        "${body.trimEnd()}\n  composer = \"${escapeLilyPondString(composer)}\"\n"
      }
    }
    val updatedHeader = "\\header {$body}"
    return source.replaceRange(match.range, updatedHeader)
  }

  /** Inserts `\include "<partPath>"` right after existing `\include` lines or `\version`. */
  fun insertIncludeDirective(mainSource: String, partPath: String): String {
    val directive = "\\include \"$partPath\""
    if (mainSource.contains(directive)) return mainSource

    val lines = mainSource.lines().toMutableList()
    val lastIncludeIndex = lines.indexOfLast { INCLUDE_LINE_REGEX.matches(it) }
    val versionIndex = lines.indexOfFirst { VERSION_LINE_REGEX.matches(it) }

    when {
      lastIncludeIndex >= 0 -> lines.add(lastIncludeIndex + 1, directive)
      versionIndex >= 0 -> {
        lines.add(versionIndex + 1, directive)
      }
      else -> lines.add(0, directive)
    }
    return lines.joinToString("\n")
  }

  /** Rewrites `\include "<oldPath>"` to `\include "<newPath>"` in [source]. */
  fun rewriteIncludeDirective(source: String, oldPath: String, newPath: String): String {
    if (oldPath == newPath) return source
    val regex = Regex("""(\\include\s+")${Regex.escape(oldPath)}(")""")
    return regex.replace(source, "$1${Regex.escapeReplacement(newPath)}$2")
  }

  /** Removes lines matching `\include "<partPath>"` from [source]. */
  fun removeIncludeDirective(source: String, partPath: String): String {
    val lineRegex = Regex("""^\s*\\include\s+"${Regex.escape(partPath)}"\s*$""")
    val lines = source.lines()
    val filtered = lines.filterNot { lineRegex.matches(it) }
    return if (filtered.size == lines.size) source else filtered.joinToString("\n")
  }
}
