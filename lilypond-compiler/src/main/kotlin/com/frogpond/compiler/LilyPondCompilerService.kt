package com.frogpond.compiler

import android.content.Context
import java.io.BufferedInputStream
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPInputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class NativeCompilerDiagnostic(
  val fileName: String,
  val line: Int,
  val column: Int,
  val isError: Boolean,
  val message: String,
)

data class NativeNoteAnnotation(
  val fileName: String,
  val line: Int,
  val column: Int,
  val pitchLabel: String,
  val measureNumber: Int,
  val normX: Float,
  val normY: Float,
  val normW: Float,
  val normH: Float,
)

data class LilyPondCompileResult(
  val success: Boolean,
  val exitCode: Int,
  val durationMs: Long,
  val timedOut: Boolean,
  val pdfFile: File?,
  val midiFile: File?,
  val diagnostics: List<NativeCompilerDiagnostic>,
  val pointAndClickNotes: List<NativeNoteAnnotation>,
  val rawStderr: String,
)

/**
 * Manages unpacking the offline LilyPond 2.24.4 runtime data (`lilypond-runtime.tar.gz`)
 * and executing `liblilypond.so` (`-dbackend=cairo`) in an isolated child process per compile
 * so 100% of native heap memory is reclaimed by the OS kernel immediately upon exit.
 */
class LilyPondCompilerService(
  private val context: Context? = null,
  private val overrideNativeBinary: File? = null,
  private val overrideRootDir: File? = null,
) {
  companion object {
    private const val RUNTIME_VERSION = "2.24.4-cairo-v1"
    private const val RUNTIME_ASSET_NAME = "lilypond-runtime.tar.gz"
    const val COMPILE_TIMEOUT_SECONDS = 15L

    private val DIAGNOSTIC_REGEX = Regex("""^([^:\r\n]+):(\d+):(\d+):\s*(error|warning):\s*(.+)$""")

    fun parseCompilerDiagnostics(stderrOutput: String): List<NativeCompilerDiagnostic> {
      return stderrOutput
        .lineSequence()
        .mapNotNull { rawLine ->
          val match = DIAGNOSTIC_REGEX.matchEntire(rawLine.trim()) ?: return@mapNotNull null
          val fileName = File(match.groupValues[1]).name
          val line = match.groupValues[2].toIntOrNull() ?: 1
          val column = match.groupValues[3].toIntOrNull() ?: 1
          val severity = match.groupValues[4]
          val message = match.groupValues[5].trim()
          NativeCompilerDiagnostic(
            fileName = fileName,
            line = line,
            column = column,
            isError = severity == "error",
            message = message,
          )
        }
        .toList()
    }

    fun parsePointAndClickNotes(notesTsvFile: File): List<NativeNoteAnnotation> {
      if (!notesTsvFile.isFile) return emptyList()
      return notesTsvFile
        .readLines()
        .mapNotNull { line ->
          val parts = line.split('\t')
          if (parts.size < 9) return@mapNotNull null
          NativeNoteAnnotation(
            fileName = parts[0],
            line = parts[1].toIntOrNull() ?: 1,
            column = parts[2].toIntOrNull() ?: 1,
            pitchLabel = parts[3],
            measureNumber = parts[4].toIntOrNull() ?: 1,
            normX = parts[5].toFloatOrNull() ?: 0f,
            normY = parts[6].toFloatOrNull() ?: 0f,
            normW = parts[7].toFloatOrNull() ?: 0.03f,
            normH = parts[8].toFloatOrNull() ?: 0.03f,
          )
        }
    }
  }

  private fun resolveRootFilesDir(): File {
    overrideRootDir?.let { return it }
    val ctx = requireNotNull(context) { "Context or overrideRootDir must be provided" }
    return ctx.filesDir
  }

  private fun resolveNativeBinary(): File {
    overrideNativeBinary?.let { return it }
    val ctx = requireNotNull(context) { "Context or overrideNativeBinary must be provided" }
    return File(ctx.applicationInfo.nativeLibraryDir, "liblilypond.so")
  }

  fun getScoresRootDirectory(): File {
    return File(resolveRootFilesDir(), "FrogPondScores").apply { mkdirs() }
  }

  fun getScoreDirectory(scoreSlug: String): File {
    return File(getScoresRootDirectory(), scoreSlug).apply { mkdirs() }
  }

  fun ensureRuntimeExtracted(): File {
    val runtimeDir = File(resolveRootFilesDir(), "lilypond-runtime")
    val stampFile = File(runtimeDir, ".runtime-version")
    if (stampFile.isFile && stampFile.readText().trim() == RUNTIME_VERSION) {
      return runtimeDir
    }
    runtimeDir.mkdirs()

    val ctx = context
    if (ctx != null) {
      runCatching {
        ctx.assets.open(RUNTIME_ASSET_NAME).use { assetStream ->
          GZIPInputStream(BufferedInputStream(assetStream)).use { gzipIn ->
            extractTarStream(gzipIn, runtimeDir)
          }
        }
      }
    }

    // Ensure minimal directories exist even in unit test environments without Android AssetManager
    File(runtimeDir, "scm").mkdirs()
    File(runtimeDir, "ly").mkdirs()
    File(runtimeDir, "fonts/otf").mkdirs()
    val fontsConf = File(runtimeDir, "fonts/fonts.conf")
    if (!fontsConf.exists()) {
      fontsConf.writeText(
        """
        <?xml version="1.0"?>
        <fontconfig><dir>${File(runtimeDir, "fonts/otf").absolutePath}</dir></fontconfig>
        """.trimIndent(),
      )
    }
    stampFile.writeText(RUNTIME_VERSION)
    return runtimeDir
  }

  suspend fun compileScore(
    scoreSlug: String,
    mainFileName: String,
    lilyPondSource: String,
    partFiles: Map<String, String> = emptyMap(),
    enablePointAndClick: Boolean = true,
    timeoutSeconds: Long = COMPILE_TIMEOUT_SECONDS,
  ): LilyPondCompileResult = withContext(Dispatchers.IO) {
    val startNs = System.nanoTime()
    val runtimeDir = ensureRuntimeExtracted()
    val scoreDir = getScoreDirectory(scoreSlug)

    // Write main .ly file and optional parts/*.ly files
    val mainLyFile = File(scoreDir, mainFileName)
    mainLyFile.parentFile?.mkdirs()
    mainLyFile.writeText(lilyPondSource)

    partFiles.forEach { (relPath, content) ->
      val partFile = File(scoreDir, relPath)
      partFile.parentFile?.mkdirs()
      partFile.writeText(content)
    }

    val binaryFile = resolveNativeBinary()
    if (!binaryFile.exists()) {
      val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNs)
      return@withContext LilyPondCompileResult(
        success = false,
        exitCode = -1,
        durationMs = elapsedMs,
        timedOut = false,
        pdfFile = null,
        midiFile = null,
        diagnostics = listOf(
          NativeCompilerDiagnostic(
            fileName = mainFileName,
            line = 1,
            column = 1,
            isError = true,
            message = "Native compiler binary not found at ${binaryFile.absolutePath}",
          ),
        ),
        pointAndClickNotes = emptyList(),
        rawStderr = "Native compiler binary not found at ${binaryFile.absolutePath}",
      )
    }

    val pointAndClickFlag = if (enablePointAndClick) "-dpoint-and-click" else "-dno-point-and-click"
    val command = listOf(
      binaryFile.absolutePath,
      "-dbackend=cairo",
      pointAndClickFlag,
      "-o",
      scoreSlug,
      mainFileName,
    )

    // Redirect merged stdout/stderr to a log file instead of a pipe: OS pipe buffers are ~64 KB, so a
    // verbose compiler would otherwise block on write() while we sit in waitFor() until the timeout.
    val logFile = File(scoreDir, "$scoreSlug.compile.log")
    logFile.delete()
    val pb = ProcessBuilder(command)
      .directory(scoreDir)
      .redirectErrorStream(true)
      .redirectOutput(ProcessBuilder.Redirect.to(logFile))

    val env = pb.environment()
    env["LILYPOND_DATADIR"] = runtimeDir.absolutePath
    env["GUILE_LOAD_PATH"] = File(runtimeDir, "scm").absolutePath
    env["FONTCONFIG_FILE"] = File(runtimeDir, "fonts/fonts.conf").absolutePath
    binaryFile.parentFile?.absolutePath?.let { env["LD_LIBRARY_PATH"] = it }

    val process = pb.start()
    val finished = process.waitFor(timeoutSeconds, TimeUnit.SECONDS)
    if (!finished) {
      process.destroyForcibly()
      logFile.delete()
      val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNs)
      return@withContext LilyPondCompileResult(
        success = false,
        exitCode = -2,
        durationMs = elapsedMs,
        timedOut = true,
        pdfFile = null,
        midiFile = null,
        diagnostics = listOf(
          NativeCompilerDiagnostic(
            fileName = mainFileName,
            line = 1,
            column = 1,
            isError = true,
            message = "Compilation exceeded ${timeoutSeconds}s runaway timeout guardrail and was terminated.",
          ),
        ),
        pointAndClickNotes = emptyList(),
        rawStderr = "Timeout after ${timeoutSeconds}s",
      )
    }

    val outputText = if (logFile.isFile) logFile.readText() else ""
    logFile.delete()
    val exitCode = process.exitValue()
    val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNs).coerceAtLeast(1L)

    val diagnostics = parseCompilerDiagnostics(outputText)
    val pdfFile = File(scoreDir, "$scoreSlug.pdf").takeIf { it.isFile && it.length() > 0L }
    val midiFile = File(scoreDir, "$scoreSlug.midi").takeIf { it.isFile && it.length() > 0L }
    val notesTsvFile = File(scoreDir, "$scoreSlug.notes.tsv")
    val pointAndClickNotes = if (enablePointAndClick) {
      parsePointAndClickNotes(notesTsvFile)
    } else {
      emptyList()
    }

    val isSuccess = exitCode == 0 && pdfFile != null && diagnostics.none { it.isError }
    LilyPondCompileResult(
      success = isSuccess,
      exitCode = exitCode,
      durationMs = elapsedMs,
      timedOut = false,
      pdfFile = pdfFile,
      midiFile = midiFile,
      diagnostics = diagnostics,
      pointAndClickNotes = pointAndClickNotes,
      rawStderr = outputText,
    )
  }

  private fun extractTarStream(tarIn: java.io.InputStream, destDir: File) {
    val header = ByteArray(512)
    while (true) {
      var bytesRead = 0
      while (bytesRead < 512) {
        val r = tarIn.read(header, bytesRead, 512 - bytesRead)
        if (r < 0) return
        bytesRead += r
      }
      if (header.all { it == 0.toByte() }) return

      val name = String(header, 0, 100, Charsets.UTF_8).trim('\u0000', ' ')
      if (name.isEmpty()) return

      val sizeOctal = String(header, 124, 12, Charsets.UTF_8).trim('\u0000', ' ')
      val size = sizeOctal.toLongOrNull(8) ?: 0L
      val typeFlag = header[156].toInt().toChar()

      val outFile = File(destDir, name)
      if (!outFile.canonicalPath.startsWith(destDir.canonicalPath)) {
        throw SecurityException("Tar entry outside target directory: $name")
      }

      if (typeFlag == '5' || name.endsWith("/")) {
        outFile.mkdirs()
      } else if (typeFlag == '0' || typeFlag == '\u0000') {
        outFile.parentFile?.mkdirs()
        FileOutputStream(outFile).use { fos ->
          var remaining = size
          val buf = ByteArray(4096)
          while (remaining > 0) {
            val toRead = minOf(remaining, buf.size.toLong()).toInt()
            val n = tarIn.read(buf, 0, toRead)
            if (n <= 0) break
            fos.write(buf, 0, n)
            remaining -= n
          }
        }
        val padding = ((512 - (size % 512)) % 512).toInt()
        if (padding > 0) {
          var skipRem = padding
          while (skipRem > 0) {
            val skipped = tarIn.skip(skipRem.toLong()).toInt()
            if (skipped <= 0) {
              if (tarIn.read() < 0) break
              skipRem--
            } else {
              skipRem -= skipped
            }
          }
        }
      }
    }
  }
}
