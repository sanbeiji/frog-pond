package com.frogpond.compiler

import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.util.zip.DeflaterOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PdfPointAndClickParserTest {

  @Test
  fun parse_extractsMultiPageCairoObjStmAnnotationsAndResolvesRelativePathsAndOneBasedColumns() {
    val scoreDir = Files.createTempDirectory("frogpond-pnc-parser-test").toFile()
    try {
      File(scoreDir, "solo.ly").writeText(
        """
        \version "2.24.0"
        melody = \relative c'' {
          g4\mf b d | g2 fis8[ e] |
        }
        """.trimIndent(),
      )
      val partsDir = File(scoreDir, "parts").apply { mkdirs() }
      File(partsDir, "My Violin.ly").writeText(
        """
        violinPart = \relative c'' {
          a4 b c d | e2. r4 |
        }
        """.trimIndent(),
      )

      val canonicalScorePath = scoreDir.canonicalPath.replace('\\', '/')
      val mainEncoded = "$canonicalScorePath/solo.ly"
      val partEncoded = "$canonicalScorePath/parts/My%20Violin.ly"
      val systemInitEncoded = "/opt/lilypond/share/lilypond/2.24.4/ly/init.ly"

      // Objects packed inside a Cairo-style PDF 1.7 /Type /ObjStm stream:
      //  1: /Pages with 2 pages (2 0 R, 3 0 R)
      //  2: Page 0 (596 x 842), annots [ 4 0 R 5 0 R ] (fis8 on line 3 charIndex=17 -> col=18, plus a system init link to ignore)
      //  3: Page 1 (596 x 842), annots 6 0 R -> [ 7 0 R ] (e2. in parts/My Violin.ly line 2 charIndex=13 -> col=14)
      //  8: /Catalog
      val objMap = linkedMapOf(
        1 to "<< /Type /Pages /Kids [ 2 0 R 3 0 R ] /Count 2 /MediaBox [ 0 0 596 842 ] >>",
        2 to "<< /Type /Page % 1\n /Parent 1 0 R /Annots [ 4 0 R 5 0 R ] >>",
        3 to "<< /Type /Page % 2\n /Parent 1 0 R /Annots 6 0 R >>",
        4 to """
          << /Type /Annot /Subtype /Link
             /QuadPoints [ 173.32 769.80 180.17 769.80 180.17 764.40 173.32 764.40 ]
             /Rect [ 173 764 181 770 ]
             /A << /Type /Action /S /URI /URI (textedit://$mainEncoded:3:17:17) >> >>
        """.trimIndent(),
        5 to """
          << /Type /Annot /Subtype /Link
             /Rect [ 10 10 20 20 ]
             /A << /Type /Action /S /URI /URI (textedit://$systemInitEncoded:12:0:0) >> >>
        """.trimIndent(),
        6 to "[ 7 0 R ]",
        7 to """
          << /Type /Annot /Subtype /Link
             /Rect [ 298 421 310 431 ]
             /A << /Type /Action /S /URI /URI (textedit://$partEncoded:2:13:13) >> >>
        """.trimIndent(),
        8 to "<< /Type /Catalog /Pages 1 0 R >>",
      )

      val pdfBytes = buildFakeObjStmPdf(objStmObjectId = 20, entries = objMap)
      val parsed = PdfPointAndClickParser.parse(pdfBytes, scoreDir)

      assertEquals("System init.ly link outside scoreDir must be filtered out", 2, parsed.size)

      val first = parsed[0]
      assertEquals("solo.ly", first.fileName)
      assertEquals(0, first.pageIndex)
      assertEquals(3, first.line)
      assertEquals(18, first.column) // 0-based charIndex 17 -> 1-based column 18 ('f' of fis8)
      assertEquals("fis8", first.pitchLabel)
      assertEquals(2, first.measureNumber)
      assertEquals(173.32f / 596f, first.normX, 0.002f)
      assertEquals((842f - 769.80f) / 842f, first.normY, 0.002f)

      val second = parsed[1]
      assertEquals("parts/My Violin.ly", second.fileName)
      assertEquals(1, second.pageIndex)
      assertEquals(2, second.line)
      assertEquals(14, second.column) // 0-based charIndex 13 -> 1-based column 14 ('e' of e2.)
      assertEquals("e2.", second.pitchLabel)
      assertEquals(2, second.measureNumber)
      assertTrue(second.normX in 0.49f..0.51f)
      assertTrue(second.normY in 0.48f..0.50f)
    } finally {
      scoreDir.deleteRecursively()
    }
  }

  private fun buildFakeObjStmPdf(objStmObjectId: Int, entries: Map<Int, String>): ByteArray {
    val bodyBuilder = StringBuilder()
    val indexPairs = ArrayList<String>()
    for ((id, dict) in entries) {
      val offset = bodyBuilder.length
      indexPairs += "$id $offset"
      bodyBuilder.append(dict).append('\n')
    }
    val indexHeader = indexPairs.joinToString(" ") + "\n"
    val firstOffset = indexHeader.toByteArray(Charsets.ISO_8859_1).size
    val fullStreamText = indexHeader + bodyBuilder.toString()
    val compressed = ByteArrayOutputStream().also { baos ->
      DeflaterOutputStream(baos).use { it.write(fullStreamText.toByteArray(Charsets.ISO_8859_1)) }
    }.toByteArray()

    return ByteArrayOutputStream().apply {
      write(
        "%PDF-1.7\n$objStmObjectId 0 obj\n<< /Type /ObjStm /N ${entries.size} /First $firstOffset /Filter /FlateDecode >>\nstream\n"
          .toByteArray(Charsets.ISO_8859_1),
      )
      write(compressed)
      write("\nendstream\nendobj\n%%EOF\n".toByteArray(Charsets.ISO_8859_1))
    }.toByteArray()
  }
}
