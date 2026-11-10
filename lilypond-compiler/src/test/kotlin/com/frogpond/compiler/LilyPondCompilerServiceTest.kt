package com.frogpond.compiler

import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LilyPondCompilerServiceTest {

  private fun locateTestBinary(): File {
    val arch = System.getProperty("os.arch")?.lowercase().orEmpty()
    val abiDir = if (arch.contains("aarch64") || arch.contains("arm64")) "arm64-v8a" else "x86_64"
    val candidates = listOf(
      File("src/main/jniLibs/$abiDir/liblilypond.so"),
      File("lilypond-compiler/src/main/jniLibs/$abiDir/liblilypond.so"),
    )
    return candidates.first { it.exists() }.apply { setExecutable(true) }
  }

  @Test
  fun compileScore_generatesValidPdfAndMidiWithPointAndClickUnderThreeSeconds() = runTest {
    val tempRoot = Files.createTempDirectory("frogpond-compiler-test").toFile()
    try {
      val service = LilyPondCompilerService(
        overrideNativeBinary = locateTestBinary(),
        overrideRootDir = tempRoot,
      )
      val source = """
        \version "2.24.0"
        \header {
          title = "Nocturne for Violin & Piano"
          composer = "FrogPond Test"
        }
        soloPart = \relative c'' {
          \clef "treble"
          \time 4/4
          a4 b c d | e2 d4 c | b1 |
        }
        pianoUpper = \relative c' {
          \clef "treble"
          \time 4/4
          c4 d e f | g2 f4 e | d1 |
        }
      """.trimIndent()

      val result = service.compileScore(
        scoreSlug = "nocturne-test",
        mainFileName = "nocturne-test.ly",
        lilyPondSource = source,
        enablePointAndClick = true,
      )

      assertTrue("Expected native compilation to succeed: ${result.rawStderr}", result.success)
      assertTrue("Compile duration (${result.durationMs} ms) must be < 3000 ms", result.durationMs < 3000L)
      assertNotNull(result.pdfFile)
      assertNotNull(result.midiFile)

      val pdfText = result.pdfFile!!.readText(Charsets.ISO_8859_1)
      assertTrue(pdfText.startsWith("%PDF-1.4"))
      assertTrue("PDF should embed textedit:// link annotations", pdfText.contains("textedit://nocturne-test.ly:"))

      val midiBytes = result.midiFile!!.readBytes()
      assertEquals('M'.code.toByte(), midiBytes[0])
      assertEquals('T'.code.toByte(), midiBytes[1])
      assertEquals('h'.code.toByte(), midiBytes[2])
      assertEquals('d'.code.toByte(), midiBytes[3])

      assertTrue("Point-and-Click note boxes should be extracted", result.pointAndClickNotes.isNotEmpty())
    } finally {
      tempRoot.deleteRecursively()
    }
  }

  @Test
  fun compileScore_withNoPointAndClick_stripsTexteditLinksForExportHygiene() = runTest {
    val tempRoot = Files.createTempDirectory("frogpond-export-test").toFile()
    try {
      val service = LilyPondCompilerService(
        overrideNativeBinary = locateTestBinary(),
        overrideRootDir = tempRoot,
      )
      val source = """
        \version "2.24.0"
        \new Staff \relative c' { c4 d e f | g1 }
      """.trimIndent()

      val result = service.compileScore(
        scoreSlug = "clean-export",
        mainFileName = "clean-export.ly",
        lilyPondSource = source,
        enablePointAndClick = false,
      )

      assertTrue(result.success)
      val pdfText = result.pdfFile!!.readText(Charsets.ISO_8859_1)
      assertFalse(
        "Exported PDF with -dno-point-and-click must not contain textedit:// URIs",
        pdfText.contains("textedit://"),
      )
      assertTrue(result.pointAndClickNotes.isEmpty())
    } finally {
      tempRoot.deleteRecursively()
    }
  }

  @Test
  fun compileScore_withHugeStderrOutput_doesNotDeadlockOnPipeBuffer() = runTest {
    val tempRoot = Files.createTempDirectory("frogpond-bigstderr-test").toFile()
    try {
      val service = LilyPondCompilerService(
        overrideNativeBinary = locateTestBinary(),
        overrideRootDir = tempRoot,
      )
      // Each unmatched '}' makes the compiler print one ~70-byte diagnostic line; 5,000 of them is
      // ~350 KB, well past the ~64 KB OS pipe buffer that used to stall the child process.
      val noisySource = buildString {
        appendLine("\\version \"2.24.0\"")
        repeat(5_000) { appendLine("}") }
      }

      val result = service.compileScore(
        scoreSlug = "noisy-score",
        mainFileName = "noisy-score.ly",
        lilyPondSource = noisySource,
        timeoutSeconds = 10,
      )

      assertFalse("Large stderr must not trigger the runaway timeout", result.timedOut)
      assertFalse(result.success)
      assertTrue("Expected > 64 KB of stderr, got ${result.rawStderr.length}", result.rawStderr.length > 65_536)
      assertTrue(result.diagnostics.size >= 5_000)
      assertFalse(
        "Temporary compile log must be cleaned up",
        File(tempRoot, "FrogPondScores/noisy-score/noisy-score.compile.log").exists(),
      )
    } finally {
      tempRoot.deleteRecursively()
    }
  }

  @Test
  fun compileScore_withUnclosedBrace_returnsStructuredStderrDiagnostics() = runTest {
    val tempRoot = Files.createTempDirectory("frogpond-error-test").toFile()
    try {
      val service = LilyPondCompilerService(
        overrideNativeBinary = locateTestBinary(),
        overrideRootDir = tempRoot,
      )
      val brokenSource = """
        \version "2.24.0"
        \new Staff {
          c'4 d' e' f'
      """.trimIndent()

      val result = service.compileScore(
        scoreSlug = "broken-score",
        mainFileName = "broken-score.ly",
        lilyPondSource = brokenSource,
      )

      assertFalse(result.success)
      assertTrue(result.diagnostics.any { it.isError && it.line == 2 })
    } finally {
      tempRoot.deleteRecursively()
    }
  }
}
