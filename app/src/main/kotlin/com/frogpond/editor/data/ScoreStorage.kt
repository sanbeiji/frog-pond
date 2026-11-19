package com.frogpond.editor.data

import com.frogpond.compiler.LilyPondCompilerService
import com.frogpond.compiler.PdfPointAndClickParser
import com.frogpond.editor.model.ScoreProject
import com.frogpond.editor.model.ScoreTemplate
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** Small JSON sidecar (`project.json`) next to the plain `.ly` files; the source itself stays in `.ly`. */
@Serializable
internal data class ScoreMetadata(
  val id: String,
  val title: String,
  val composer: String,
  val templateId: String,
  val mainFileName: String,
  val lastCompiledEpochMs: Long = 0L,
  val lastCompileDurationMs: Long = 0L,
  val isSyncedToGitHub: Boolean = false,
  val lastGitHubCommitSha: String? = null,
)

/**
 * Local-first project storage rooted at `filesDir/FrogPondScores/`:
 *
 * ```
 * <slug>/<slug>.ly        main score (single-file scores are just this)
 * <slug>/parts/<name>.ly  optional parts pulled in with \include
 * <slug>/project.json     metadata
 * <slug>/<slug>.pdf|.midi compiler outputs
 * ```
 *
 * All writes go through a temp file + atomic rename so a crash mid-save never leaves a truncated score.
 */
class ScoreStorage(
  private val rootDir: File,
  private val onStorageChanged: (() -> Unit)? = null,
) {
  val scoresRootDir: File get() = rootDir

  private val json = Json {
    prettyPrint = true
    ignoreUnknownKeys = true
    encodeDefaults = true
  }

  private val seedMarker: File get() = File(rootDir, ".seeded")

  fun hasBeenSeeded(): Boolean = seedMarker.exists()

  fun markSeeded() {
    rootDir.mkdirs()
    seedMarker.writeText("1")
  }

  /**
   * Loads every valid project folder, most recently modified first.
   * Also adopts folders created externally (e.g. via the system Files app / DocumentsProvider)
   * that contain at least one `.ly` file even without a `project.json` sidecar.
   */
  fun loadAll(): List<ScoreProject> {
    val dirs = rootDir.listFiles { file ->
      file.isDirectory &&
        !file.name.startsWith(".") &&
        (File(file, METADATA_FILE).isFile || hasTopLevelLilyPondFile(file))
    } ?: return emptyList()
    return dirs
      .sortedByDescending { lastModifiedOf(it) }
      .mapNotNull { dir -> runCatching { load(dir) }.getOrNull() }
  }

  private fun hasTopLevelLilyPondFile(dir: File): Boolean =
    dir.listFiles { f -> f.isFile && f.extension == "ly" }?.isNotEmpty() == true

  private fun lastModifiedOf(dir: File): Long {
    val meta = File(dir, METADATA_FILE)
    if (meta.isFile) return meta.lastModified()
    return dir.listFiles()?.maxOfOrNull { it.lastModified() } ?: dir.lastModified()
  }

  private fun load(dir: File): ScoreProject {
    val slug = dir.name
    require(isSafeSlug(slug)) { "Unsafe score folder name: $slug" }

    val metaFile = File(dir, METADATA_FILE)
    val metadata = if (metaFile.isFile) {
      json.decodeFromString<ScoreMetadata>(metaFile.readText())
    } else {
      val preferredMain = File(dir, "$slug.ly").takeIf { it.isFile }
        ?: dir.listFiles { f -> f.isFile && f.extension == "ly" }?.sortedBy { it.name }?.firstOrNull()
        ?: throw IOException("No .ly file found in $dir")
      val humanTitle = slug.split('-').filter { it.isNotEmpty() }
        .joinToString(" ") { part -> part.replaceFirstChar { it.uppercaseChar() } }
        .ifBlank { slug }
      ScoreMetadata(
        id = slug,
        title = humanTitle,
        composer = "FrogPond Composer",
        templateId = ScoreTemplate.Blank.id,
        mainFileName = preferredMain.name,
      )
    }

    require(isSafeFileName(metadata.mainFileName)) { "Unsafe main file name: ${metadata.mainFileName}" }

    val mainFile = File(dir, metadata.mainFileName)
    val partsDir = File(dir, PARTS_DIR)
    val parts = if (partsDir.isDirectory) {
      partsDir.walkTopDown()
        .filter { it.isFile && it.extension == "ly" }
        .sortedBy { it.path }
        .associate { it.relativeTo(dir).invariantSeparatorsPath to it.readText() }
    } else {
      emptyMap()
    }

    val pdf = File(dir, "$slug.pdf").takeIf { it.isFile && it.length() > 0L }
    val midi = File(dir, "$slug.midi").takeIf { it.isFile && it.length() > 0L }
    val parsedPdfNotes = if (pdf != null) {
      runCatching { PdfPointAndClickParser.parse(pdf.readBytes(), dir) }.getOrDefault(emptyList())
    } else {
      emptyList()
    }
    val nativeNotes = parsedPdfNotes.ifEmpty {
      LilyPondCompilerService.parsePointAndClickNotes(File(dir, "$slug.notes.tsv"))
    }
    val notes = nativeNotes.mapIndexed { index, note -> note.toScoreNoteBox(index) }

    return ScoreProject(
      id = metadata.id,
      slug = slug,
      title = metadata.title,
      composer = metadata.composer,
      template = ScoreTemplate.entries.firstOrNull { it.id == metadata.templateId } ?: ScoreTemplate.Blank,
      mainFileName = metadata.mainFileName,
      lilyPondSource = if (mainFile.isFile) mainFile.readText() else "",
      partFiles = parts,
      lastCompiledEpochMs = metadata.lastCompiledEpochMs,
      lastCompileDurationMs = metadata.lastCompileDurationMs,
      isSyncedToGitHub = metadata.isSyncedToGitHub,
      lastGitHubCommitSha = metadata.lastGitHubCommitSha,
      interactiveNotes = notes,
      compiledPdfPath = pdf?.absolutePath,
      compiledMidiPath = midi?.absolutePath,
    )
  }

  /** Writes the score's `.ly` files, prunes deleted `parts/<name>.ly` files, and writes metadata. */
  @Throws(IOException::class)
  fun save(score: ScoreProject) {
    require(isSafeSlug(score.slug)) { "Unsafe score slug: ${score.slug}" }
    require(isSafeFileName(score.mainFileName)) { "Unsafe main file name: ${score.mainFileName}" }
    val dir = File(rootDir, score.slug).apply { mkdirs() }

    writeAtomically(File(dir, score.mainFileName), score.lilyPondSource)
    val expectedPartFiles = HashSet<File>()
    score.partFiles.forEach { (relativePath, text) ->
      val target = resolveInside(dir, relativePath)
      expectedPartFiles += target
      writeAtomically(target, text)
    }

    // Prune orphaned .ly files under parts/ that were renamed or removed from score.partFiles.
    val partsDir = File(dir, PARTS_DIR)
    if (partsDir.isDirectory) {
      partsDir.walkTopDown()
        .filter { it.isFile && it.extension == "ly" }
        .forEach { existing ->
          if (existing.canonicalFile !in expectedPartFiles) {
            existing.delete()
          }
        }
      if (score.partFiles.isEmpty() && partsDir.listFiles().isNullOrEmpty()) {
        partsDir.delete()
      }
    }

    val metadata = ScoreMetadata(
      id = score.id,
      title = score.title,
      composer = score.composer,
      templateId = score.template.id,
      mainFileName = score.mainFileName,
      lastCompiledEpochMs = score.lastCompiledEpochMs,
      lastCompileDurationMs = score.lastCompileDurationMs,
      isSyncedToGitHub = score.isSyncedToGitHub,
      lastGitHubCommitSha = score.lastGitHubCommitSha,
    )
    writeAtomically(File(dir, METADATA_FILE), json.encodeToString(ScoreMetadata.serializer(), metadata))
    onStorageChanged?.invoke()
  }

  /**
   * Atomically renames a score's folder (`<oldSlug>/` -> `<newSlug>/`), main `.ly` file, and
   * compiled `.pdf`/`.midi`/`.notes.tsv` outputs, then persists updated metadata.
   */
  @Throws(IOException::class)
  fun renameScore(oldSlug: String, oldMainFileName: String, updatedScore: ScoreProject) {
    require(isSafeSlug(oldSlug)) { "Unsafe source score slug: $oldSlug" }
    require(isSafeSlug(updatedScore.slug)) { "Unsafe target score slug: ${updatedScore.slug}" }
    require(isSafeFileName(oldMainFileName)) { "Unsafe source main file name: $oldMainFileName" }
    require(isSafeFileName(updatedScore.mainFileName)) { "Unsafe target main file name: ${updatedScore.mainFileName}" }

    rootDir.mkdirs()
    val oldDir = resolveInside(rootDir, oldSlug)
    val newDir = resolveInside(rootDir, updatedScore.slug)

    if (oldSlug != updatedScore.slug) {
      require(!newDir.exists()) { "A score named '${updatedScore.slug}' already exists" }
      if (oldDir.isDirectory) {
        Files.move(oldDir.toPath(), newDir.toPath())
        renameSiblingIfExists(newDir, oldMainFileName, updatedScore.mainFileName)
        renameSiblingIfExists(newDir, "$oldSlug.pdf", "${updatedScore.slug}.pdf")
        renameSiblingIfExists(newDir, "$oldSlug.midi", "${updatedScore.slug}.midi")
        renameSiblingIfExists(newDir, "$oldSlug.notes.tsv", "${updatedScore.slug}.notes.tsv")
      }
    } else if (oldMainFileName != updatedScore.mainFileName && oldDir.isDirectory) {
      renameSiblingIfExists(oldDir, oldMainFileName, updatedScore.mainFileName)
    }

    save(updatedScore)
  }

  /** Permanently deletes `FrogPondScores/<slug>/` from local storage. */
  @Throws(IOException::class)
  fun deleteScore(slug: String) {
    require(isSafeSlug(slug)) { "Unsafe score slug: $slug" }
    if (!rootDir.exists()) return
    val dir = resolveInside(rootDir, slug)
    if (dir.exists()) {
      if (!dir.deleteRecursively()) {
        throw IOException("Failed to delete score folder: ${dir.name}")
      }
      onStorageChanged?.invoke()
    }
  }

  /** Returns the expected file path for a compiled artifact inside [slug]. */
  fun artifactFile(slug: String, fileName: String): File =
    File(File(rootDir, slug), fileName)

  private fun renameSiblingIfExists(dir: File, oldName: String, newName: String) {
    if (oldName == newName) return
    val src = File(dir, oldName)
    if (!src.isFile) return
    val dst = File(dir, newName)
    Files.move(src.toPath(), dst.toPath(), StandardCopyOption.REPLACE_EXISTING)
  }

  private fun writeAtomically(target: File, text: String) {
    target.parentFile?.mkdirs()
    val temp = File(target.parentFile, target.name + ".tmp")
    temp.writeText(text)
    Files.move(
      temp.toPath(),
      target.toPath(),
      StandardCopyOption.REPLACE_EXISTING,
      StandardCopyOption.ATOMIC_MOVE,
    )
  }

  /** Resolves [relativePath] under [dir], refusing anything (e.g. `../x`) that escapes it. */
  private fun resolveInside(dir: File, relativePath: String): File {
    val resolved = File(dir, relativePath).canonicalFile
    require(resolved.path.startsWith(dir.canonicalPath + File.separator)) {
      "Path escapes parent folder: $relativePath"
    }
    return resolved
  }

  companion object {
    const val METADATA_FILE = "project.json"
    const val PARTS_DIR = "parts"

    private val SAFE_SLUG = Regex("^[a-z0-9][a-z0-9-]*$")

    fun isSafeSlug(slug: String): Boolean = SAFE_SLUG.matches(slug)

    fun isSafeFileName(name: String): Boolean =
      name.isNotEmpty() && name == File(name).name && name != "." && name != ".."
  }
}
