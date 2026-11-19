package com.frogpond.editor.storage

import android.content.pm.ProviderInfo
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.provider.DocumentsContract.Root
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.FileNotFoundException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Verifies [FrogPondDocumentsProvider] exposes `filesDir/FrogPondScores/` to the Android /
 * Googlebook system Files app and supports create, read, write, rename, delete, and path confinement.
 */
@RunWith(AndroidJUnit4::class)
class FrogPondDocumentsProviderTest {

  private fun attachProvider(): FrogPondDocumentsProvider {
    val context = InstrumentationRegistry.getInstrumentation().targetContext
    val info = ProviderInfo().apply {
      authority = FrogPondDocumentsProvider.authority(context)
      readPermission = android.Manifest.permission.MANAGE_DOCUMENTS
      writePermission = android.Manifest.permission.MANAGE_DOCUMENTS
      exported = true
      grantUriPermissions = true
    }
    return FrogPondDocumentsProvider().apply {
      attachInfo(context, info)
    }
  }

  @Test
  fun queryRoots_exposesFrogPondScoresRoot() {
    val provider = attachProvider()
    provider.queryRoots(null).use { cursor ->
      assertTrue("Expected at least one root", cursor.moveToFirst())
      val rootId = cursor.getString(cursor.getColumnIndexOrThrow(Root.COLUMN_ROOT_ID))
      val docId = cursor.getString(cursor.getColumnIndexOrThrow(Root.COLUMN_DOCUMENT_ID))
      val summary = cursor.getString(cursor.getColumnIndexOrThrow(Root.COLUMN_SUMMARY))
      assertEquals(FrogPondDocumentPaths.ROOT_ID, rootId)
      assertEquals(FrogPondDocumentPaths.ROOT_DOCUMENT_ID, docId)
      assertEquals("FrogPondScores", summary)
    }
  }

  @Test
  fun createWriteReadRenameDelete_roundTripsThroughDocumentsProvider() {
    val provider = attachProvider()
    val folderId = provider.createDocument(
      FrogPondDocumentPaths.ROOT_DOCUMENT_ID,
      Document.MIME_TYPE_DIR,
      "provider-test-score",
    )
    assertNotNull(folderId)

    var fileId: String? = null
    try {
      fileId = provider.createDocument(folderId, "text/plain", "etude.ly")
      val content = "\\version \"2.24.0\"\n{ c'4 d' e' f' }\n"
      provider.openDocument(fileId, "wt", null).use { pfd ->
        android.os.ParcelFileDescriptor.AutoCloseOutputStream(pfd).use { out ->
          out.write(content.toByteArray(Charsets.UTF_8))
        }
      }

      val readBack = provider.openDocument(fileId, "r", null).use { pfd ->
        android.os.ParcelFileDescriptor.AutoCloseInputStream(pfd).use { input ->
          input.readBytes().toString(Charsets.UTF_8)
        }
      }
      assertEquals(content, readBack)

      val renamedId = provider.renameDocument(fileId, "nocturne.ly")
      fileId = renamedId
      assertTrue(renamedId.endsWith("/nocturne.ly"))

      // Verify child listing reflects renamed file and excludes hidden internal files
      provider.queryChildDocuments(folderId, null, sortOrder = null).use { children ->
        val names = mutableListOf<String>()
        while (children.moveToNext()) {
          names += children.getString(children.getColumnIndexOrThrow(Document.COLUMN_DISPLAY_NAME))
        }
        assertEquals(listOf("nocturne.ly"), names)
      }

      assertTrue(provider.isChildDocument(FrogPondDocumentPaths.ROOT_DOCUMENT_ID, renamedId))
      assertThrows(FileNotFoundException::class.java) {
        provider.queryDocument("doc:../outside.txt", null)
      }
    } finally {
      runCatching { provider.deleteDocument(folderId) }
    }

    assertFalse(
      "Deleted folder should no longer appear in root children",
      provider.queryChildDocuments(FrogPondDocumentPaths.ROOT_DOCUMENT_ID, null, sortOrder = null).use { cursor ->
        var found = false
        while (cursor.moveToNext()) {
          if (cursor.getString(cursor.getColumnIndexOrThrow(Document.COLUMN_DOCUMENT_ID)) == folderId) {
            found = true
          }
        }
        found
      },
    )
  }
}
