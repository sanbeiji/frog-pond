package com.frogpond.compiler

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LilyPondCompilerInstrumentedTest {

  private lateinit var service: LilyPondCompilerService

  @Before
  fun setUp() {
    val targetContext = InstrumentationRegistry.getInstrumentation().targetContext
    service = LilyPondCompilerService(context = targetContext)
  }

  @Test
  fun ensureRuntimeExtracted_unpacksGnuLilyPondAndRestoresNewerGoMtimes() {
    val runtimeDir = service.ensureRuntimeExtracted()

    val initLy = File(runtimeDir, "share/lilypond/2.24.4/ly/init.ly")
    val lilyScm = File(runtimeDir, "share/lilypond/2.24.4/scm/lily/lily.scm")
    val lilyGo = File(runtimeDir, "lib/lilypond/2.24.4/ccache/lily/lily.go")
    val bootScm = File(runtimeDir, "share/guile/3.0/ice-9/boot-9.scm")
    val bootGo = File(runtimeDir, "lib/guile/3.0/ccache/ice-9/boot-9.go")
    val fontsConf = File(runtimeDir, "etc/fonts/fonts.conf")
    val otfDir = File(runtimeDir, "share/lilypond/2.24.4/fonts/otf")

    assertTrue("Missing init.ly", initLy.isFile)
    assertTrue("Missing lily.scm", lilyScm.isFile)
    assertTrue("Missing precompiled lily.go", lilyGo.isFile)
    assertTrue("Missing boot-9.scm", bootScm.isFile)
    assertTrue("Missing precompiled boot-9.go", bootGo.isFile)
    assertTrue("Missing etc/fonts/fonts.conf", fontsConf.isFile)
    assertTrue("Missing emmentaler-20.otf", File(otfDir, "emmentaler-20.otf").isFile)
    assertTrue("Missing emmentaler-brace.otf", File(otfDir, "emmentaler-brace.otf").isFile)

    val otfCount = otfDir.listFiles { f -> f.isFile && f.name.endsWith(".otf") }?.size ?: 0
    assertEquals("Expected all 33 bundled OTF fonts (9 Emmentaler + 24 text)", 33, otfCount)

    assertTrue(
      "lily.go (${lilyGo.lastModified()}) must be newer than lily.scm (${lilyScm.lastModified()})",
      lilyGo.lastModified() > lilyScm.lastModified(),
    )
    assertTrue(
      "boot-9.go (${bootGo.lastModified()}) must be newer than boot-9.scm (${bootScm.lastModified()})",
      bootGo.lastModified() > bootScm.lastModified(),
    )
  }

  @Test
  fun compileAllSixStarterTemplates_realCairoEngravingUnderThreeSecondsEach() = runTest {
    // Warm up runtime extraction & initial FontConfig cache once before timing each starter template.
    val warmup = service.compileScore(
      scoreSlug = "warmup-blank",
      mainFileName = "warmup-blank.ly",
      lilyPondSource = STARTER_TEMPLATES.getValue("blank"),
      enablePointAndClick = true,
    )
    assertTrue("Warmup compile failed: ${warmup.rawStderr}", warmup.success)

    for ((slug, source) in STARTER_TEMPLATES) {
      val mainFile = "$slug.ly"
      val result = service.compileScore(
        scoreSlug = slug,
        mainFileName = mainFile,
        lilyPondSource = source,
        enablePointAndClick = true,
      )

      assertTrue("Template '$slug' failed: ${result.rawStderr}", result.success)
      assertEquals(0, result.exitCode)
      assertTrue(
        "Template '$slug' took ${result.durationMs} ms (must be < 3000 ms)",
        result.durationMs < 3_000L,
      )
      assertFalse(
        "Unexpected Cairo error in '$slug': ${result.rawStderr}",
        result.rawStderr.contains("Cairo surface status"),
      )
      assertFalse(
        "Unexpected stale Guile bytecode warning in '$slug': ${result.rawStderr}",
        result.rawStderr.contains("is newer"),
      )

      val pdfFile = result.pdfFile
      val midiFile = result.midiFile
      assertNotNull("Missing PDF for '$slug'", pdfFile)
      assertNotNull("Missing MIDI for '$slug'", midiFile)

      val pdfBytes = pdfFile!!.readBytes()
      val pdfLatin1 = String(pdfBytes, Charsets.ISO_8859_1)
      assertTrue(pdfLatin1.startsWith("%PDF-1."))
      assertTrue("Real GNU LilyPond PDF must embed Emmentaler music font", pdfLatin1.contains("Emmentaler"))

      val uris = LilyPondCompilerService.extractTexteditUrisFromPdf(pdfBytes)
      Log.i(
        "FrogPondBenchmark",
        "Template=$slug durationMs=${result.durationMs} pdfBytes=${pdfBytes.size} texteditLinks=${uris.size}",
      )
      assertTrue(
        "Expected Point-and-Click textedit:// URIs for '$slug', found none",
        uris.any { it.contains("$mainFile:") },
      )
      assertTrue(
        "Expected parsed NativeNoteAnnotation boxes from real Cairo PDF for '$slug'",
        result.pointAndClickNotes.isNotEmpty(),
      )
      if (slug == "solo-instrument") {
        assertTrue(
          "Expected parsed fis8 notehead annotation in solo-instrument, got ${result.pointAndClickNotes.map { it.pitchLabel }}",
          result.pointAndClickNotes.any { it.pitchLabel == "fis8" && it.fileName == "solo-instrument.ly" },
        )
      }

      // Render page 0 via Android's PdfRenderer and confirm dark engraved notation pixels exist.
      assertPdfRendersWithNotationInk(pdfFile)

      val midiBytes = midiFile!!.readBytes()
      assertTrue("MIDI file too small for '$slug': ${midiBytes.size}B", midiBytes.size > 64)
      assertEquals("MThd", String(midiBytes, 0, 4, Charsets.US_ASCII))
    }
  }

  @Test
  fun compileScore_withNoPointAndClick_stripsAllTexteditUrisInRealCairoPdf() = runTest {
    val result = service.compileScore(
      scoreSlug = "solo-export-clean",
      mainFileName = "solo-export-clean.ly",
      lilyPondSource = STARTER_TEMPLATES.getValue("solo-instrument"),
      enablePointAndClick = false,
    )

    assertTrue("Clean export failed: ${result.rawStderr}", result.success)
    val uris = LilyPondCompilerService.extractTexteditUrisFromPdf(result.pdfFile!!.readBytes())
    assertTrue("Expected zero textedit:// URIs with -dno-point-and-click, got $uris", uris.isEmpty())
  }

  @Test
  fun compileScore_withOver64KbStderr_doesNotDeadlockAndParsesDiagnostics() = runTest {
    val noisySource = """
      \version "2.24.0"
      #(do ((i 0 (+ i 1))) ((= i 1200))
         (ly:input-warning (*location*) "frogpond-pipe-stress-line-~a-padding-0123456789abcdef" i))
      \new Staff {
        c'4 d' e' f'
    """.trimIndent()

    val result = service.compileScore(
      scoreSlug = "noisy-real-lilypond",
      mainFileName = "noisy-real-lilypond.ly",
      lilyPondSource = noisySource,
      timeoutSeconds = 15,
    )

    assertFalse("Over-64KB stderr must not deadlock or time out", result.timedOut)
    assertFalse("Unclosed brace must fail compilation", result.success)
    assertTrue(
      "Expected > 64 KB stderr, got ${result.rawStderr.length} chars",
      result.rawStderr.length > 65_536,
    )
    assertTrue("Expected >= 1200 structured diagnostics", result.diagnostics.size >= 1_200)
    assertTrue("Expected at least one syntax error diagnostic", result.diagnostics.any { it.isError })
    assertFalse(
      "Temporary .compile.log file must be deleted",
      File(service.getScoreDirectory("noisy-real-lilypond"), "noisy-real-lilypond.compile.log").exists(),
    )
  }

  @Test
  fun compileScore_withMultiFilePartIncludes_embedsPartTexteditLinks() = runTest {
    val mainSource = """
      \version "2.24.0"
      \include "parts/violin.ly"
      \score {
        \new Staff \violinMelody
        \layout { }
        \midi { }
      }
    """.trimIndent()

    val partSource = """
      violinMelody = \relative c'' {
        \clef treble
        \key g \major
        \time 3/4
        g4 b d | g2 fis8[ e] | d2. \bar "|."
      }
    """.trimIndent()

    val result = service.compileScore(
      scoreSlug = "multi-file-etude",
      mainFileName = "multi-file-etude.ly",
      lilyPondSource = mainSource,
      partFiles = mapOf("parts/violin.ly" to partSource),
      enablePointAndClick = true,
    )

    assertTrue("Multi-file compile failed: ${result.rawStderr}", result.success)
    val uris = LilyPondCompilerService.extractTexteditUrisFromPdf(result.pdfFile!!.readBytes())
    assertTrue(
      "Expected Point-and-Click URIs pointing into violin.ly, got: ${uris.take(5)}",
      uris.any { it.contains("violin.ly:") },
    )
    assertTrue(
      "Expected parsed Point-and-Click annotations with relative fileName == 'parts/violin.ly'",
      result.pointAndClickNotes.any { it.fileName == "parts/violin.ly" && it.pitchLabel == "fis8" },
    )
  }

  @Test
  fun compileMultiPageScoreAndCleanExport_resolvesPerPageBoxesAndPreservesInteractivePdf() = runTest {
    val twoPageSource = """
      \version "2.24.0"
      \score {
        \new Staff \relative c'' {
          c4 d e f | g1 \pageBreak
          a4 b c d | e1 \bar "|."
        }
        \layout { }
      }
    """.trimIndent()

    val interactive = service.compileScore(
      scoreSlug = "two-page-etude",
      mainFileName = "two-page-etude.ly",
      lilyPondSource = twoPageSource,
      enablePointAndClick = true,
    )
    assertTrue("Two-page compile failed: ${interactive.rawStderr}", interactive.success)
    assertTrue("Expected page 0 annotations", interactive.pointAndClickNotes.any { it.pageIndex == 0 })
    assertTrue("Expected page 1 annotations", interactive.pointAndClickNotes.any { it.pageIndex == 1 })

    val cleanExport = service.compileCleanExport(
      scoreSlug = "two-page-etude",
      mainFileName = "two-page-etude.ly",
      lilyPondSource = twoPageSource,
    )
    assertTrue("Clean export failed: ${cleanExport.rawStderr}", cleanExport.success)
    assertTrue(
      "Clean export PDF must have zero textedit:// URIs",
      LilyPondCompilerService.extractTexteditUrisFromPdf(cleanExport.pdfFile!!.readBytes()).isEmpty(),
    )
    assertTrue(
      "Interactive workspace PDF must still retain its textedit:// URIs after clean export",
      LilyPondCompilerService.extractTexteditUrisFromPdf(interactive.pdfFile!!.readBytes()).isNotEmpty(),
    )
  }

  private fun assertPdfRendersWithNotationInk(pdfFile: File) {
    ParcelFileDescriptor.open(pdfFile, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
      PdfRenderer(pfd).use { renderer ->
        assertTrue("Expected >= 1 page in ${pdfFile.name}", renderer.pageCount >= 1)
        renderer.openPage(0).use { page ->
          val bmp = Bitmap.createBitmap(page.width, page.height, Bitmap.Config.ARGB_8888)
          bmp.eraseColor(Color.WHITE)
          page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)

          var darkPixels = 0
          val pixels = IntArray(bmp.width * bmp.height)
          bmp.getPixels(pixels, 0, bmp.width, 0, 0, bmp.width, bmp.height)
          for (px in pixels) {
            val r = Color.red(px)
            val g = Color.green(px)
            val b = Color.blue(px)
            if (r < 128 && g < 128 && b < 128) darkPixels++
          }
          bmp.recycle()
          assertTrue(
            "Rendered PDF ${pdfFile.name} appears blank (darkPixels=$darkPixels)",
            darkPixels > 200,
          )
        }
      }
    }
  }

  companion object {
    private val STARTER_TEMPLATES: Map<String, String> = linkedMapOf(
      "blank" to """
        \version "2.24.0"
        \header { title = "Untitled Score" composer = "FrogPond Composer" }
        \score {
          \relative c' { \clef treble \key c \major \time 4/4 c4 d e f | g2 g | a4 a a a | g1 \bar "|." }
          \layout { }
          \midi { }
        }
      """.trimIndent(),
      "solo-instrument" to """
        \version "2.24.0"
        \header { title = "Solo Etude in G Major" instrument = "Violin / Flute" composer = "FrogPond Composer" }
        melody = \relative c'' {
          \clef treble \key g \major \time 3/4 \tempo "Allegretto" 4 = 112
          g4\mf b d | g2 fis8[ e] | d4 b g | a2 d,4 |
          g4 b d | e2 g4 | fis8[ e] d4 fis | g2. \bar "|."
        }
        \score {
          \new Staff \with { instrumentName = "Solo" } { \melody }
          \layout { }
          \midi { }
        }
      """.trimIndent(),
      "solo-plus-piano" to """
        \version "2.24.0"
        \header { title = "Romanza for Solo & Piano" composer = "FrogPond Composer" }
        soloPart = \relative c'' {
          \clef treble \key d \minor \time 4/4 \tempo "Andante espressivo" 4 = 76
          a2\mp f4 d | bes'2 a4 g | f4 e8 f g4 cis, | d1 \bar "|."
        }
        pianoUpper = \relative c' {
          \clef treble \key d \minor \time 4/4
          <d f a>2 <d f a> | <d g bes>2 <cis e a> | <d f a>2 <bes e g> | <a d f>1 \bar "|."
        }
        pianoLower = \relative c {
          \clef bass \key d \minor \time 4/4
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
      "piano-grand-staff" to """
        \version "2.24.0"
        \header { title = "Nocturne Sketch" composer = "FrogPond Composer" }
        upper = \relative c'' {
          \clef treble \key ees \major \time 6/8 \tempo "Lento" 4. = 52
          bes4.\p( g'4 f8 | ees4 c8 bes4 aes8 | g4. f4 ees8 | f2.) \bar "|."
        }
        lower = \relative c {
          \clef bass \key ees \major \time 6/8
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
      "satb-choir" to """
        \version "2.24.0"
        \header { title = "Choral Counterpoint Exercise" composer = "FrogPond Composer" }
        soprano = \relative c'' { \key c \major \time 4/4 c2 d | e2 c | f2 e | d1 | c1 \bar "|." }
        alto = \relative c' { \key c \major \time 4/4 e2 g | g2 e | a2 g | g2( f) | e1 \bar "|." }
        tenor = \relative c' { \clef "treble_8" \key c \major \time 4/4 g2 b | c2 g | c2 c | b1 | g1 \bar "|." }
        bass = \relative c { \clef bass \key c \major \time 4/4 c2 g' | c,2 e | f2 c | g'1 | c,1 \bar "|." }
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
      "string-quintet" to """
        \version "2.24.0"
        \header { title = "String Quintet in C Major" composer = "FrogPond Composer" }
        violinOne = \relative c'' { \clef treble \key c \major \time 4/4 e4 g c b | a2 g | f4 d g f | e1 \bar "|." }
        violinTwo = \relative c'' { \clef treble \key c \major \time 4/4 c4 e g g | f2 e | d4 b d d | c1 \bar "|." }
        viola = \relative c' { \clef alto \key c \major \time 4/4 g4 c e d | c2 c | a4 f b g | g1 \bar "|." }
        cello = \relative c { \clef bass \key c \major \time 4/4 c2 e | f2 c | d2 g, | c1 \bar "|." }
        contrabass = \relative c { \clef "bass_8" \key c \major \time 4/4 c2 e | f2 c | d2 g, | c1 \bar "|." }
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
    )
  }
}
