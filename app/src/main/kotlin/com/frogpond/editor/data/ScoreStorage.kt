package com.frogpond.editor.data

import com.frogpond.compiler.LilyPondCompilerService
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
class ScoreStorage(private val rootDir: File) {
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

  /** Loads every valid project folder, most recently saved first. Unreadable folders are skipped. */
  fun loadAll(): List<ScoreProject> {
    val dirs = rootDir.listFiles { file -> file.isDirectory && File(file, METADATA_FILE).isFile } ?: return emptyList()
    return dirs
      .sortedByDescending { File(it, METADATA_FILE).lastModified() }
      .mapNotNull { dir -> runCatching { load(dir) }.getOrNull() }
  }

  private fun load(dir: File): ScoreProject {
    val metadata = json.decodeFromString<ScoreMetadata>(File(dir, METADATA_FILE).readText())
    require(isSafeFileName(metadata.mainFileName)) { "Unsafe main file name: ${metadata.mainFileName}" }
    val slug = dir.name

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
    val notes = LilyPondCompilerService.parsePointAndClickNotes(File(dir, "$slug.notes.tsv"))
      .mapIndexed { index, note -> note.toScoreNoteBox(index) }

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

  /** Writes the score's `.ly` files and metadata. Throws [IOException] on failure. */
  @Throws(IOException::class)
  fun save(score: ScoreProject) {
    require(isSafeSlug(score.slug)) { "Unsafe score slug: ${score.slug}" }
    require(isSafeFileName(score.mainFileName)) { "Unsafe main file name: ${score.mainFileName}" }
    val dir = File(rootDir, score.slug).apply { mkdirs() }

    writeAtomically(File(dir, score.mainFileName), score.lilyPondSource)
    score.partFiles.forEach { (relativePath, text) ->
      writeAtomically(resolveInside(dir, relativePath), text)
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
      "Part path escapes score folder: $relativePath"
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
