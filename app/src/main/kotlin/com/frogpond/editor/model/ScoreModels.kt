package com.frogpond.editor.model

import kotlinx.serialization.Serializable

@Serializable
enum class ScoreTemplate(
  val id: String,
  val displayName: String,
  val instrumentationSummary: String,
  val defaultSlug: String,
  val starterLilyPondCode: String,
) {
  Blank(
    id = "blank",
    displayName = "Blank Score",
    instrumentationSummary = "Minimal LilyPond 2.24+ skeleton",
    defaultSlug = "untitled-score",
    starterLilyPondCode = """
      \version "2.24.0"

      \header {
        title = "Untitled Score"
        composer = "FrogPond Composer"
      }

      \score {
        \relative c' {
          \clef treble
          \key c \major
          \time 4/4
          c4 d e f | g2 g | a4 a a a | g1 \bar "|."
        }
        \layout { }
        \midi { }
      }
    """.trimIndent(),
  ),
  SoloInstrument(
    id = "solo-instrument",
    displayName = "Solo Instrument",
    instrumentationSummary = "Single melody staff with dynamics & tempo",
    defaultSlug = "solo-etude",
    starterLilyPondCode = """
      \version "2.24.0"

      \header {
        title = "Solo Etude in G Major"
        instrument = "Violin / Flute"
        composer = "FrogPond Composer"
      }

      melody = \relative c'' {
        \clef treble
        \key g \major
        \time 3/4
        \tempo "Allegretto" 4 = 112
        g4\mf b d | g2 fis8[ e] | d4 b g | a2 d,4 |
        g4 b d | e2 g4 | fis8[ e] d4 fis | g2. \bar "|."
      }

      \score {
        \new Staff \with { instrumentName = "Solo" } { \melody }
        \layout { }
        \midi { }
      }
    """.trimIndent(),
  ),
  SoloPlusPiano(
    id = "solo-plus-piano",
    displayName = "Solo Instrument + Piano",
    instrumentationSummary = "Solo staff accompanied by Piano Grand Staff",
    defaultSlug = "romanza-solo-piano",
    starterLilyPondCode = """
      \version "2.24.0"

      \header {
        title = "Romanza for Solo & Piano"
        composer = "FrogPond Composer"
      }

      soloPart = \relative c'' {
        \clef treble
        \key d \minor
        \time 4/4
        \tempo "Andante espressivo" 4 = 76
        a2\mp f4 d | bes'2 a4 g | f4 e8 f g4 cis, | d1 \bar "|."
      }

      pianoUpper = \relative c' {
        \clef treble
        \key d \minor
        \time 4/4
        <d f a>2 <d f a> | <d g bes>2 <cis e a> | <d f a>2 <bes e g> | <a d f>1 \bar "|."
      }

      pianoLower = \relative c {
        \clef bass
        \key d \minor
        \time 4/4
        d2 c | bes2 a | d2 g,4 a | d,1 \bar "|."
      }

      \score {
        <<
          \new Staff \with { instrumentName = "Solo" } \soloPart
          \new PianoStaff \with { instrumentName = "Piano" } <<
            \new Staff = "upper" \pianoUpper
            \new Staff = "lower" \pianoLower
          >>
        >>
        \layout { }
        \midi { }
      }
    """.trimIndent(),
  ),
  PianoGrandStaff(
    id = "piano-grand-staff",
    displayName = "Piano Grand Staff",
    instrumentationSummary = "Treble & bass PianoStaff with pedaling",
    defaultSlug = "nocturne-sketch",
    starterLilyPondCode = """
      \version "2.24.0"

      \header {
        title = "Nocturne Sketch"
        composer = "FrogPond Composer"
      }

      upper = \relative c'' {
        \clef treble
        \key ees \major
        \time 6/8
        \tempo "Lento" 4. = 52
        bes4.\p( g'4 f8 | ees4 c8 bes4 aes8 | g4. f4 ees8 | f2.) \bar "|."
      }

      lower = \relative c {
        \clef bass
        \key ees \major
        \time 6/8
        ees,8 bes' g' ees, bes' g' | aes, ees' c' aes, ees' c' |
        ees,8 bes' g' g, bes' ees | bes, f' d' bes, f' d' \bar "|."
      }

      \score {
        \new PianoStaff \with { instrumentName = "Piano" } <<
          \new Staff = "upper" \upper
          \new Staff = "lower" \lower
        >>
        \layout { }
        \midi { }
      }
    """.trimIndent(),
  ),
  SatbChoir(
    id = "satb-choir",
    displayName = "SATB Choir",
    instrumentationSummary = "Soprano, Alto, Tenor, Bass ChoirStaff",
    defaultSlug = "choral-prelude",
    starterLilyPondCode = """
      \version "2.24.0"

      \header {
        title = "Choral Counterpoint Exercise"
        composer = "FrogPond Composer"
      }

      soprano = \relative c'' {
        \key c \major \time 4/4
        c2 d | e2 c | f2 e | d1 | c1 \bar "|."
      }
      alto = \relative c' {
        \key c \major \time 4/4
        e2 g | g2 e | a2 g | g2( f) | e1 \bar "|."
      }
      tenor = \relative c' {
        \clef "treble_8" \key c \major \time 4/4
        g2 b | c2 g | c2 c | b1 | g1 \bar "|."
      }
      bass = \relative c {
        \clef bass \key c \major \time 4/4
        c2 g' | c,2 e | f2 c | g'1 | c,1 \bar "|."
      }

      \score {
        \new ChoirStaff <<
          \new Staff \with { instrumentName = "Soprano" } \soprano
          \new Staff \with { instrumentName = "Alto" } \alto
          \new Staff \with { instrumentName = "Tenor" } \tenor
          \new Staff \with { instrumentName = "Bass" } \bass
        >>
        \layout { }
        \midi { }
      }
    """.trimIndent(),
  ),
  StringQuintet(
    id = "string-quintet",
    displayName = "String Quartet / Quintet",
    instrumentationSummary = "2 Violins, Viola, Cello & Double Bass",
    defaultSlug = "string-quintet-op1",
    starterLilyPondCode = """
      \version "2.24.0"

      \header {
        title = "String Quintet in C Major"
        composer = "FrogPond Composer"
      }

      violinOne = \relative c'' {
        \clef treble \key c \major \time 4/4
        e4 g c b | a2 g | f4 d g f | e1 \bar "|."
      }
      violinTwo = \relative c'' {
        \clef treble \key c \major \time 4/4
        c4 e g g | f2 e | d4 b d d | c1 \bar "|."
      }
      viola = \relative c' {
        \clef alto \key c \major \time 4/4
        g4 c e d | c2 c | a4 f b g | g1 \bar "|."
      }
      cello = \relative c {
        \clef bass \key c \major \time 4/4
        c2 e | f2 c | d2 g, | c1 \bar "|."
      }
      contrabass = \relative c {
        \clef "bass_8" \key c \major \time 4/4
        c2 e | f2 c | d2 g, | c1 \bar "|."
      }

      \score {
        \new StaffGroup <<
          \new Staff \with { instrumentName = "Violin I" } \violinOne
          \new Staff \with { instrumentName = "Violin II" } \violinTwo
          \new Staff \with { instrumentName = "Viola" } \viola
          \new Staff \with { instrumentName = "Cello" } \cello
          \new Staff \with { instrumentName = "Double Bass" } \contrabass
        >>
        \layout { }
        \midi { }
      }
    """.trimIndent(),
  ),
}

@Serializable
data class CompilerDiagnostic(
  val fileName: String,
  val line: Int,
  val column: Int,
  val isError: Boolean,
  val message: String,
)

@Serializable
data class ScoreNoteBox(
  val id: String,
  val pitchLabel: String,
  val line: Int,
  val column: Int,
  val measureNumber: Int,
  /** Source file the note lives in; null means the score's main file. */
  val fileName: String? = null,
  val normX: Float = 0f,
  val normY: Float = 0f,
  val normW: Float = 0.04f,
  val normH: Float = 0.03f,
  val pageIndex: Int = 0,
)

@Serializable
data class ScoreProject(
  val id: String,
  val slug: String,
  val title: String,
  val composer: String,
  val template: ScoreTemplate,
  val mainFileName: String,
  val lilyPondSource: String,
  val partFiles: Map<String, String> = emptyMap(),
  val lastCompiledEpochMs: Long = 0L,
  val lastCompileDurationMs: Long = 0L,
  val isSyncedToGitHub: Boolean = false,
  val lastGitHubCommitSha: String? = null,
  val diagnostics: List<CompilerDiagnostic> = emptyList(),
  val interactiveNotes: List<ScoreNoteBox> = emptyList(),
  val compiledPdfPath: String? = null,
  val compiledMidiPath: String? = null,
  /**
   * Bumped whenever source text is replaced programmatically (e.g. accepting an AI diff) so open
   * editors know to reload; ordinary typing never changes it.
   */
  val externalRevision: Int = 0,
) {
  /** Main file followed by the files under `parts/`, in tab order. */
  val allFileNames: List<String>
    get() = listOf(mainFileName) + partFiles.keys.sorted()

  fun sourceOf(fileName: String): String? =
    if (fileName == mainFileName) lilyPondSource else partFiles[fileName]
}
