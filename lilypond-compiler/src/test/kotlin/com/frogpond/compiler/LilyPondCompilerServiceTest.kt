package com.frogpond.compiler

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.util.zip.DeflaterOutputStream
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class LilyPondCompilerServiceTest {

  companion object {
    private fun locateTestBinary(): File {
      val osName = System.getProperty("os.name")?.lowercase().orEmpty()
      val arch = System.getProperty("os.arch")?.lowercase().orEmpty()
      val isArm64 = arch.contains("aarch64") || arch.contains("arm64")

      val relativePath = if (osName.contains("linux")) {
        val linuxDir = if (isArm64) "linux-arm64" else "linux-x86_64"
        "src/test/fixtures/standin/$linuxDir/lilypond-standin"
      } else {
        "src/test/fixtures/standin/lilypond-host-standin.py"
      }

      val candidates = listOf(
        File(relativePath),
        File("lilypond-compiler/$relativePath"),
      )
      return candidates.first { it.exists() }.canonicalFile.apply { setExecutable(true) }
    }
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

      val pdfBytes = result.pdfFile!!.readBytes()
      val pdfText = String(pdfBytes, Charsets.ISO_8859_1)
      assertTrue(pdfText.startsWith("%PDF-1."))
      val texteditUris = LilyPondCompilerService.extractTexteditUrisFromPdf(pdfBytes)
      assertTrue(
        "PDF should embed textedit:// link annotations",
        texteditUris.any { it.startsWith("textedit://nocturne-test.ly:") },
      )

      val midiBytes = result.midiFile!!.readBytes()
      assertEquals('M'.code.toByte(), midiBytes[0])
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
      val texteditUris = LilyPondCompilerService.extractTexteditUrisFromPdf(result.pdfFile!!.readBytes())
      assertTrue(
        "Exported PDF with -dno-point-and-click must not contain textedit:// URIs, got $texteditUris",
        texteditUris.isEmpty(),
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

  @Test
  fun extractTarStream_restoresMtimesSoGoBytecodeStaysNewerThanScmSource() {
    val tempDest = Files.createTempDirectory("frogpond-tar-mtime-test").toFile()
    try {
      val scmMtimeSec = 1_767_225_600L
      val goMtimeSec = 1_767_225_660L
      val tarBytes = ByteArrayOutputStream().apply {
        write(buildTarEntry("share/lilypond/2.24.4/scm/lily.scm", "(define x 1)\n".toByteArray(), scmMtimeSec))
        write(buildTarEntry("lib/lilypond/2.24.4/ccache/lily/lily.go", "ELFGO".toByteArray(), goMtimeSec))
        write(ByteArray(1024)) // Two 512-byte EOF zero blocks
      }.toByteArray()

      LilyPondCompilerService.extractTarStream(ByteArrayInputStream(tarBytes), tempDest)

      val scmFile = File(tempDest, "share/lilypond/2.24.4/scm/lily.scm")
      val goFile = File(tempDest, "lib/lilypond/2.24.4/ccache/lily/lily.go")
      assertTrue(scmFile.isFile)
      assertTrue(goFile.isFile)
      assertEquals(scmMtimeSec * 1000L, scmFile.lastModified())
      assertEquals(goMtimeSec * 1000L, goFile.lastModified())
      assertTrue("Precompiled .go must remain newer than .scm", goFile.lastModified() > scmFile.lastModified())
    } finally {
      tempDest.deleteRecursively()
    }
  }

  @Test
  fun extractTarStream_rejectsPathTraversalOutsideDestination() {
    val tempDest = Files.createTempDirectory("frogpond-tar-sec-test").toFile()
    try {
      val evilTar = ByteArrayOutputStream().apply {
        write(buildTarEntry("../../escaped.txt", "boom".toByteArray(), 1_700_000_000L))
        write(ByteArray(1024))
      }.toByteArray()

      assertThrows(SecurityException::class.java) {
        LilyPondCompilerService.extractTarStream(ByteArrayInputStream(evilTar), tempDest)
      }
    } finally {
      tempDest.deleteRecursively()
    }
  }

  @Test
  fun extractTexteditUrisFromPdf_inflatesCairoFlateDecodeObjStmStreams() {
    val objStmPayload =
      "<< /Type /Annot /Subtype /Link /Rect [ 100 700 112 712 ] /A << /S /URI /URI (textedit://solo.ly:14:8:9) >> >>"
        .toByteArray(Charsets.ISO_8859_1)
    val compressed = ByteArrayOutputStream().also { baos ->
      DeflaterOutputStream(baos).use { it.write(objStmPayload) }
    }.toByteArray()

    val fakePdf = ByteArrayOutputStream().apply {
      write("%PDF-1.7\n10 0 obj\n<< /Type /ObjStm /Filter /FlateDecode >>\nstream\n".toByteArray(Charsets.ISO_8859_1))
      write(compressed)
      write("\nendstream\nendobj\n%%EOF\n".toByteArray(Charsets.ISO_8859_1))
    }.toByteArray()

    val uris = LilyPondCompilerService.extractTexteditUrisFromPdf(fakePdf)
    assertEquals(listOf("textedit://solo.ly:14:8:9"), uris)
  }

  private fun buildTarEntry(name: String, content: ByteArray, mtimeSec: Long): ByteArray {
    val out = ByteArrayOutputStream()
    val header = ByteArray(512)
    val nameBytes = name.toByteArray(Charsets.UTF_8)
    System.arraycopy(nameBytes, 0, header, 0, nameBytes.size)
    writeOctal(header, 100, 8, 420L) // 0644
    writeOctal(header, 124, 12, content.size.toLong())
    writeOctal(header, 136, 12, mtimeSec)
    header[156] = '0'.code.toByte()
    out.write(header)
    out.write(content)
    val padding = (512 - (content.size % 512)) % 512
    if (padding > 0) out.write(ByteArray(padding))
    return out.toByteArray()
  }

  private fun writeOctal(header: ByteArray, offset: Int, width: Int, value: Long) {
    val oct = value.toString(8).padStart(width - 1, '0')
    val bytes = oct.toByteArray(Charsets.US_ASCII)
    System.arraycopy(bytes, 0, header, offset, bytes.size)
    header[offset + width - 1] = 0
  }
}
