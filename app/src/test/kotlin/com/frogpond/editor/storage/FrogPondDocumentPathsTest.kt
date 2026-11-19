package com.frogpond.editor.storage

import java.io.File
import java.io.FileNotFoundException
import java.nio.file.Files
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class FrogPondDocumentPathsTest {
  private lateinit var rootDir: File

  @Before
  fun setUp() {
    rootDir = Files.createTempDirectory("frogpond-docs-test").toFile()
  }

  @After
  fun tearDown() {
    rootDir.deleteRecursively()
  }

  @Test
  fun documentIdRoundTrip_mapsRootFoldersAndNestedPartFiles() {
    val partFile = File(rootDir, "choral-prelude/parts/soprano.ly").apply {
      parentFile!!.mkdirs()
      writeText("{ c'4 }")
    }

    assertEquals(FrogPondDocumentPaths.ROOT_DOCUMENT_ID, FrogPondDocumentPaths.documentIdFor(rootDir, rootDir))
    assertEquals(rootDir.canonicalFile, FrogPondDocumentPaths.fileForDocumentId(rootDir, FrogPondDocumentPaths.ROOT_DOCUMENT_ID))

    val docId = FrogPondDocumentPaths.documentIdFor(rootDir, partFile)
    assertEquals("doc:choral-prelude/parts/soprano.ly", docId)
    assertEquals(partFile.canonicalFile, FrogPondDocumentPaths.fileForDocumentId(rootDir, docId))
  }

  @Test
  fun fileForDocumentId_rejectsTraversalAndMalformedIds() {
    assertThrows(FileNotFoundException::class.java) {
      FrogPondDocumentPaths.fileForDocumentId(rootDir, "doc:../outside.ly")
    }
    assertThrows(FileNotFoundException::class.java) {
      FrogPondDocumentPaths.fileForDocumentId(rootDir, "doc:score/../../etc/passwd")
    }
    assertThrows(FileNotFoundException::class.java) {
      FrogPondDocumentPaths.fileForDocumentId(rootDir, "unknown-id")
    }
    assertThrows(FileNotFoundException::class.java) {
      FrogPondDocumentPaths.fileForDocumentId(rootDir, "doc:")
    }
  }

  @Test
  fun hiddenFileAndDisplayNameValidation_filtersInternalFilesAndUnsafeNames() {
    assertTrue(FrogPondDocumentPaths.isHiddenInternalFile(File(rootDir, ".seeded")))
    assertTrue(FrogPondDocumentPaths.isHiddenInternalFile(File(rootDir, "score.ly.tmp")))
    assertFalse(FrogPondDocumentPaths.isHiddenInternalFile(File(rootDir, "score.ly")))

    assertTrue(FrogPondDocumentPaths.isSafeDisplayName("nocturne.ly"))
    assertFalse(FrogPondDocumentPaths.isSafeDisplayName("../evil.ly"))
    assertFalse(FrogPondDocumentPaths.isSafeDisplayName("sub/file.ly"))
    assertFalse(FrogPondDocumentPaths.isSafeDisplayName("  "))
  }

  @Test
  fun uniqueChildFile_disambiguatesCollidingFilesAndFolders() {
    File(rootDir, "etude.ly").writeText("1")
    val second = FrogPondDocumentPaths.uniqueChildFile(rootDir, "etude.ly", isDirectory = false)
    assertEquals("etude (2).ly", second.name)

    File(rootDir, "my-score").mkdirs()
    val secondDir = FrogPondDocumentPaths.uniqueChildFile(rootDir, "my-score", isDirectory = true)
    assertEquals("my-score (2)", secondDir.name)
  }

  @Test
  fun mimeTypeFor_mapsLilyPondPdfMidiAndJson() {
    val dir = File(rootDir, "suite").apply { mkdirs() }
    assertEquals("vnd.android.document/directory", FrogPondDocumentPaths.mimeTypeFor(dir))
    assertEquals("text/plain", FrogPondDocumentPaths.mimeTypeFor(File(dir, "suite.ly")))
    assertEquals("application/pdf", FrogPondDocumentPaths.mimeTypeFor(File(dir, "suite.pdf")))
    assertEquals("audio/midi", FrogPondDocumentPaths.mimeTypeFor(File(dir, "suite.midi")))
    assertEquals("application/json", FrogPondDocumentPaths.mimeTypeFor(File(dir, "project.json")))
  }
}
