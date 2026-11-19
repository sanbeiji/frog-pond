package com.frogpond.editor.storage

import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.os.CancellationSignal
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract.Document
import android.provider.DocumentsContract.Root
import android.provider.DocumentsContract
import android.provider.DocumentsProvider
import com.frogpond.editor.FrogPondApplication
import com.frogpond.editor.R
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException

/**
 * Pure helper for mapping between [FrogPondDocumentsProvider] document IDs and files strictly
 * confined inside `filesDir/FrogPondScores/`.
 */
object FrogPondDocumentPaths {
  const val SCORES_DIR_NAME = "FrogPondScores"
  const val ROOT_ID = "frogpond_scores"
  const val ROOT_DOCUMENT_ID = "root"
  private const val DOC_PREFIX = "doc:"

  /** Converts a file inside [rootDir] into its stable SAF document ID. */
  fun documentIdFor(rootDir: File, file: File): String {
    val canonicalRoot = rootDir.canonicalFile
    val canonicalFile = file.canonicalFile
    if (canonicalFile == canonicalRoot) return ROOT_DOCUMENT_ID
    val rootPrefix = canonicalRoot.path + File.separator
    require(canonicalFile.path.startsWith(rootPrefix)) {
      "File escapes FrogPondScores root: ${file.path}"
    }
    val relative = canonicalFile.relativeTo(canonicalRoot).invariantSeparatorsPath
    return "$DOC_PREFIX$relative"
  }

  /**
   * Resolves [documentId] to a [File] strictly inside [rootDir], throwing [FileNotFoundException]
   * on invalid IDs or path traversal attempts.
   */
  @Throws(FileNotFoundException::class)
  fun fileForDocumentId(rootDir: File, documentId: String): File {
    val canonicalRoot = rootDir.canonicalFile
    if (documentId == ROOT_DOCUMENT_ID) return canonicalRoot
    if (!documentId.startsWith(DOC_PREFIX)) {
      throw FileNotFoundException("Unknown document ID: $documentId")
    }
    val relative = documentId.removePrefix(DOC_PREFIX)
    if (relative.isEmpty() || relative.contains('\u0000')) {
      throw FileNotFoundException("Invalid document ID: $documentId")
    }
    val candidate = File(canonicalRoot, relative).canonicalFile
    val rootPrefix = canonicalRoot.path + File.separator
    if (!candidate.path.startsWith(rootPrefix)) {
      throw FileNotFoundException("Document ID escapes FrogPondScores root: $documentId")
    }
    return candidate
  }

  /** Returns `true` for internal marker / atomic-staging files hidden from the Files app. */
  fun isHiddenInternalFile(file: File): Boolean {
    val name = file.name
    return name.startsWith(".") || name.endsWith(".tmp")
  }

  /** Validates a single path segment for create/rename operations. */
  fun isSafeDisplayName(name: String): Boolean =
    name.isNotBlank() &&
      name != "." &&
      name != ".." &&
      !name.contains('/') &&
      !name.contains('\\') &&
      !name.contains('\u0000')

  /** Disambiguates colliding names inside [parentDir] (e.g. `etude.ly` -> `etude (2).ly`). */
  fun uniqueChildFile(parentDir: File, displayName: String, isDirectory: Boolean): File {
    var candidate = File(parentDir, displayName)
    if (!candidate.exists()) return candidate

    val dotIdx = if (isDirectory) -1 else displayName.lastIndexOf('.')
    val stem = if (dotIdx > 0) displayName.substring(0, dotIdx) else displayName
    val ext = if (dotIdx > 0) displayName.substring(dotIdx) else ""
    var counter = 2
    while (candidate.exists()) {
      candidate = File(parentDir, "$stem ($counter)$ext")
      counter++
    }
    return candidate
  }

  fun mimeTypeFor(file: File): String {
    if (file.isDirectory) return Document.MIME_TYPE_DIR
    return when (file.extension.lowercase()) {
      "ly", "ily", "txt", "md" -> "text/plain"
      "pdf" -> "application/pdf"
      "midi", "mid" -> "audio/midi"
      "json" -> "application/json"
      else -> "application/octet-stream"
    }
  }
}

/**
 * Exposes FrogPond's local `filesDir/FrogPondScores/` directory directly inside the Android and
 * Googlebook system **Files** app while keeping fast native POSIX paths for `liblilypond.so`.
 */
class FrogPondDocumentsProvider : DocumentsProvider() {
  private val mainHandler by lazy { Handler(Looper.getMainLooper()) }

  private fun scoresRootDir(): File {
    val ctx = checkNotNull(context) { "DocumentsProvider context is unavailable" }
    return File(ctx.filesDir, FrogPondDocumentPaths.SCORES_DIR_NAME).apply { mkdirs() }
  }

  override fun onCreate(): Boolean {
    context?.let {
      File(it.filesDir, FrogPondDocumentPaths.SCORES_DIR_NAME).mkdirs()
    }
    return true
  }

  override fun queryRoots(projection: Array<out String>?): Cursor {
    val rootDir = scoresRootDir()
    val cols = projection ?: DEFAULT_ROOT_PROJECTION
    val result = MatrixCursor(cols)
    result.newRow().apply {
      add(Root.COLUMN_ROOT_ID, FrogPondDocumentPaths.ROOT_ID)
      add(Root.COLUMN_DOCUMENT_ID, FrogPondDocumentPaths.ROOT_DOCUMENT_ID)
      add(Root.COLUMN_TITLE, context?.getString(R.string.app_name) ?: "FrogPond")
      add(Root.COLUMN_SUMMARY, FrogPondDocumentPaths.SCORES_DIR_NAME)
      add(Root.COLUMN_ICON, R.mipmap.ic_launcher)
      add(Root.COLUMN_FLAGS, Root.FLAG_SUPPORTS_CREATE or Root.FLAG_LOCAL_ONLY or Root.FLAG_SUPPORTS_IS_CHILD)
      add(Root.COLUMN_MIME_TYPES, "*/*")
      add(Root.COLUMN_AVAILABLE_BYTES, rootDir.usableSpace)
    }
    return result
  }

  @Throws(FileNotFoundException::class)
  override fun queryDocument(documentId: String, projection: Array<out String>?): Cursor {
    val rootDir = scoresRootDir()
    val file = FrogPondDocumentPaths.fileForDocumentId(rootDir, documentId)
    if (!file.exists()) {
      throw FileNotFoundException("Document does not exist: $documentId")
    }
    val result = MatrixCursor(projection ?: DEFAULT_DOCUMENT_PROJECTION)
    includeFile(result, rootDir, file)
    return result
  }

  @Throws(FileNotFoundException::class)
  override fun queryChildDocuments(
    parentDocumentId: String,
    projection: Array<out String>?,
    sortOrder: String?,
  ): Cursor {
    val rootDir = scoresRootDir()
    val parent = FrogPondDocumentPaths.fileForDocumentId(rootDir, parentDocumentId)
    if (!parent.isDirectory) {
      throw FileNotFoundException("Parent is not a directory: $parentDocumentId")
    }

    val result = MatrixCursor(projection ?: DEFAULT_DOCUMENT_PROJECTION)
    val children = parent.listFiles()
      ?.filterNot { FrogPondDocumentPaths.isHiddenInternalFile(it) }
      ?.sortedWith(compareBy<File> { !it.isDirectory }.thenBy { it.name.lowercase() })
      .orEmpty()
    children.forEach { child -> includeFile(result, rootDir, child) }

    context?.let { ctx ->
      val notifyUri = DocumentsContract.buildChildDocumentsUri(authority(ctx), parentDocumentId)
      result.setNotificationUri(ctx.contentResolver, notifyUri)
    }
    return result
  }

  override fun isChildDocument(parentDocumentId: String, documentId: String): Boolean {
    val rootDir = scoresRootDir()
    val parent = runCatching { FrogPondDocumentPaths.fileForDocumentId(rootDir, parentDocumentId) }.getOrNull()
      ?: return false
    val child = runCatching { FrogPondDocumentPaths.fileForDocumentId(rootDir, documentId) }.getOrNull()
      ?: return false
    val parentPath = parent.canonicalPath
    val childPath = child.canonicalPath
    return childPath == parentPath || childPath.startsWith(parentPath + File.separator)
  }

  @Throws(FileNotFoundException::class)
  override fun openDocument(
    documentId: String,
    mode: String,
    signal: CancellationSignal?,
  ): ParcelFileDescriptor {
    val rootDir = scoresRootDir()
    val file = FrogPondDocumentPaths.fileForDocumentId(rootDir, documentId)
    if (!file.isFile) {
      throw FileNotFoundException("Not a readable file: $documentId")
    }
    val accessMode = ParcelFileDescriptor.parseMode(mode)
    val isWrite = mode.contains('w', ignoreCase = true)
    return if (isWrite) {
      try {
        ParcelFileDescriptor.open(file, accessMode, mainHandler) {
          notifyParentChanged(rootDir, file.parentFile)
          triggerAppReload()
        }
      } catch (e: IOException) {
        throw FileNotFoundException("Unable to open $documentId for write: ${e.message}")
      }
    } else {
      ParcelFileDescriptor.open(file, accessMode)
    }
  }

  @Throws(FileNotFoundException::class)
  override fun createDocument(
    parentDocumentId: String,
    mimeType: String,
    displayName: String,
  ): String {
    if (!FrogPondDocumentPaths.isSafeDisplayName(displayName)) {
      throw FileNotFoundException("Invalid display name: $displayName")
    }
    val rootDir = scoresRootDir()
    val parent = FrogPondDocumentPaths.fileForDocumentId(rootDir, parentDocumentId)
    if (!parent.isDirectory) {
      throw FileNotFoundException("Parent is not a directory: $parentDocumentId")
    }
    val isDir = mimeType == Document.MIME_TYPE_DIR
    val target = FrogPondDocumentPaths.uniqueChildFile(parent, displayName.trim(), isDir)
    val created = try {
      if (isDir) target.mkdir() else target.createNewFile()
    } catch (e: IOException) {
      throw FileNotFoundException("Failed to create $displayName: ${e.message}")
    }
    if (!created) {
      throw FileNotFoundException("Could not create document: $displayName")
    }
    notifyParentChanged(rootDir, parent)
    triggerAppReload()
    return FrogPondDocumentPaths.documentIdFor(rootDir, target)
  }

  @Throws(FileNotFoundException::class)
  override fun renameDocument(documentId: String, displayName: String): String {
    if (documentId == FrogPondDocumentPaths.ROOT_DOCUMENT_ID) {
      throw FileNotFoundException("Cannot rename the FrogPondScores root")
    }
    if (!FrogPondDocumentPaths.isSafeDisplayName(displayName)) {
      throw FileNotFoundException("Invalid target name: $displayName")
    }
    val rootDir = scoresRootDir()
    val src = FrogPondDocumentPaths.fileForDocumentId(rootDir, documentId)
    val parent = src.parentFile ?: throw FileNotFoundException("Missing parent directory")
    if (!src.exists()) {
      throw FileNotFoundException("Document does not exist: $documentId")
    }
    val dst = File(parent, displayName.trim())
    if (dst.exists() && dst.canonicalFile != src.canonicalFile) {
      throw FileNotFoundException("Target already exists: ${dst.name}")
    }
    if (!src.renameTo(dst)) {
      throw FileNotFoundException("Failed to rename ${src.name} to ${dst.name}")
    }
    notifyParentChanged(rootDir, parent)
    triggerAppReload()
    return FrogPondDocumentPaths.documentIdFor(rootDir, dst)
  }

  @Throws(FileNotFoundException::class)
  override fun deleteDocument(documentId: String) {
    if (documentId == FrogPondDocumentPaths.ROOT_DOCUMENT_ID) {
      throw FileNotFoundException("Cannot delete the FrogPondScores root")
    }
    val rootDir = scoresRootDir()
    val target = FrogPondDocumentPaths.fileForDocumentId(rootDir, documentId)
    if (!target.exists()) {
      throw FileNotFoundException("Document does not exist: $documentId")
    }
    val parent = target.parentFile
    val deleted = if (target.isDirectory) target.deleteRecursively() else target.delete()
    if (!deleted) {
      throw FileNotFoundException("Failed to delete ${target.name}")
    }
    notifyParentChanged(rootDir, parent)
    triggerAppReload()
  }

  private fun includeFile(cursor: MatrixCursor, rootDir: File, file: File) {
    val docId = FrogPondDocumentPaths.documentIdFor(rootDir, file)
    val isRoot = docId == FrogPondDocumentPaths.ROOT_DOCUMENT_ID
    var flags = 0
    if (file.isDirectory) {
      flags = flags or Document.FLAG_DIR_SUPPORTS_CREATE
    } else if (file.canWrite()) {
      flags = flags or Document.FLAG_SUPPORTS_WRITE
    }
    if (!isRoot && file.canWrite()) {
      flags = flags or Document.FLAG_SUPPORTS_DELETE or Document.FLAG_SUPPORTS_RENAME
    }

    cursor.newRow().apply {
      add(Document.COLUMN_DOCUMENT_ID, docId)
      add(
        Document.COLUMN_DISPLAY_NAME,
        if (isRoot) FrogPondDocumentPaths.SCORES_DIR_NAME else file.name,
      )
      add(Document.COLUMN_SIZE, if (file.isDirectory) 0L else file.length())
      add(Document.COLUMN_MIME_TYPE, FrogPondDocumentPaths.mimeTypeFor(file))
      add(Document.COLUMN_LAST_MODIFIED, file.lastModified())
      add(Document.COLUMN_FLAGS, flags)
    }
  }

  private fun notifyParentChanged(rootDir: File, parentDir: File?) {
    val ctx = context ?: return
    val parent = parentDir ?: rootDir
    val parentId = runCatching { FrogPondDocumentPaths.documentIdFor(rootDir, parent) }
      .getOrDefault(FrogPondDocumentPaths.ROOT_DOCUMENT_ID)
    val uri = DocumentsContract.buildChildDocumentsUri(authority(ctx), parentId)
    ctx.contentResolver.notifyChange(uri, null)
  }

  private fun triggerAppReload() {
    (context?.applicationContext as? FrogPondApplication)?.onExternalDocumentsChanged()
  }

  companion object {
    fun authority(context: Context): String = "${context.packageName}.documents"

    private val DEFAULT_ROOT_PROJECTION = arrayOf(
      Root.COLUMN_ROOT_ID,
      Root.COLUMN_MIME_TYPES,
      Root.COLUMN_FLAGS,
      Root.COLUMN_ICON,
      Root.COLUMN_TITLE,
      Root.COLUMN_SUMMARY,
      Root.COLUMN_DOCUMENT_ID,
      Root.COLUMN_AVAILABLE_BYTES,
    )

    private val DEFAULT_DOCUMENT_PROJECTION = arrayOf(
      Document.COLUMN_DOCUMENT_ID,
      Document.COLUMN_MIME_TYPE,
      Document.COLUMN_DISPLAY_NAME,
      Document.COLUMN_LAST_MODIFIED,
      Document.COLUMN_FLAGS,
      Document.COLUMN_SIZE,
    )
  }
}
