package com.frogpond.compiler

import android.content.Context
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPInputStream
import java.util.zip.Inflater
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
  val pageIndex: Int = 0,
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
 * Manages unpacking the offline GNU LilyPond 2.24.4 + Guile 3.0.11 runtime (`lilypond-runtime.tar.gz`)
 * and executing `liblilypond.so` (`-dbackend=cairo`) in an isolated child process per compile
 * so 100% of native C++/Scheme/BDW-GC heap memory is reclaimed by the OS kernel immediately upon exit.
 */
class LilyPondCompilerService(
  private val context: Context? = null,
  private val overrideNativeBinary: File? = null,
  private val overrideRootDir: File? = null,
) {
  companion object {
    const val LILYPOND_VERSION = "2.24.4"
    const val GUILE_EFFECTIVE_VERSION = "3.0"
    private const val RUNTIME_VERSION = "2.24.4-gnu-cairo-v1"
    // Named .tgz rather than .tar.gz because Android's aapt2 automatically gunzips & strips any .gz asset!
    private const val RUNTIME_ASSET_NAME = "lilypond-runtime.tgz"
    const val COMPILE_TIMEOUT_SECONDS = 15L

    private val runtimeLock = Any()

    private val DIAGNOSTIC_REGEX = Regex(
      """^([^:\r\n]+):(\d+):(\d+):\s*(fatal error|programming error|error|warning):\s*(.+)$""",
    )
    private val TEXTEDIT_URI_REGEX = Regex("""textedit://[^\s)>\\]+""")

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
            isError = severity != "warning",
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

    /**
     * Extracts all `textedit://file:line:char:col` Point-and-Click URIs embedded in [pdfBytes],
     * searching both uncompressed PDF object bytes and `FlateDecode`-compressed PDF 1.7 `/ObjStm`
     * streams (emitted by Cairo 1.18+).
     */
    fun extractTexteditUrisFromPdf(pdfBytes: ByteArray): List<String> {
      val found = LinkedHashSet<String>()
      val rawLatin1 = String(pdfBytes, Charsets.ISO_8859_1)
      TEXTEDIT_URI_REGEX.findAll(rawLatin1).forEach { found += it.value }

      val streamMarker = "stream".toByteArray(Charsets.ISO_8859_1)
      val endStreamMarker = "endstream".toByteArray(Charsets.ISO_8859_1)
      var searchFrom = 0
      while (searchFrom < pdfBytes.size) {
        val streamIdx = indexOfBytes(pdfBytes, streamMarker, searchFrom)
        if (streamIdx < 0) break
        var dataStart = streamIdx + streamMarker.size
        if (dataStart < pdfBytes.size && pdfBytes[dataStart] == '\r'.code.toByte()) dataStart++
        if (dataStart < pdfBytes.size && pdfBytes[dataStart] == '\n'.code.toByte()) {
          dataStart++
          val endIdx = indexOfBytes(pdfBytes, endStreamMarker, dataStart)
          if (endIdx > dataStart) {
            var dataEnd = endIdx
            if (dataEnd > dataStart && pdfBytes[dataEnd - 1] == '\n'.code.toByte()) dataEnd--
            if (dataEnd > dataStart && pdfBytes[dataEnd - 1] == '\r'.code.toByte()) dataEnd--
            inflatePdfStreamOrNull(pdfBytes, dataStart, dataEnd - dataStart)?.let { inflated ->
              val text = String(inflated, Charsets.ISO_8859_1)
              TEXTEDIT_URI_REGEX.findAll(text).forEach { found += it.value }
            }
            searchFrom = endIdx + endStreamMarker.size
            continue
          }
        }
        searchFrom = streamIdx + streamMarker.size
      }
      return found.toList()
    }

    internal fun indexOfBytes(haystack: ByteArray, needle: ByteArray, startIndex: Int): Int {
      if (needle.isEmpty() || haystack.size - startIndex < needle.size) return -1
      val first = needle[0]
      val limit = haystack.size - needle.size
      var i = startIndex.coerceAtLeast(0)
      while (i <= limit) {
        if (haystack[i] == first) {
          var j = 1
          while (j < needle.size && haystack[i + j] == needle[j]) j++
          if (j == needle.size) return i
        }
        i++
      }
      return -1
    }

    internal fun inflatePdfStreamOrNull(data: ByteArray, offset: Int, length: Int): ByteArray? {
      if (length <= 0) return null
      return tryInflate(data, offset, length, nowrap = false)
        ?: tryInflate(data, offset, length, nowrap = true)
    }

    private fun tryInflate(data: ByteArray, offset: Int, length: Int, nowrap: Boolean): ByteArray? {
      val inflater = Inflater(nowrap)
      return try {
        inflater.setInput(data, offset, length)
        val out = ByteArrayOutputStream(minOf(length * 4, 262_144))
        val buf = ByteArray(8192)
        var total = 0
        while (!inflater.finished() && total < 8 * 1024 * 1024) {
          val n = inflater.inflate(buf)
          if (n <= 0) {
            if (inflater.needsInput() || inflater.needsDictionary()) break
          } else {
            out.write(buf, 0, n)
            total += n
          }
        }
        if (total > 0) out.toByteArray() else null
      } catch (_: Exception) {
        null
      } finally {
        inflater.end()
      }
    }

    internal fun extractTarStream(tarIn: InputStream, destDir: File) {
      val canonicalDest = destDir.canonicalFile
      val canonicalDestPrefix = canonicalDest.path + File.separator
      val header = ByteArray(512)
      val dirMtimes = ArrayList<Pair<File, Long>>()
      var pendingLongName: String? = null

      while (true) {
        val bytesRead = readFullyOrEof(tarIn, header, 512)
        if (bytesRead < 512) return
        if (header.all { it == 0.toByte() }) break

        val rawName = parseTarString(header, 0, 100)
        val prefix = parseTarString(header, 345, 155)
        val combinedName = pendingLongName ?: if (prefix.isNotEmpty()) "$prefix/$rawName" else rawName
        pendingLongName = null

        val size = parseTarOctal(header, 124, 12)
        val mtimeSec = parseTarOctal(header, 136, 12)
        val typeFlag = header[156].toInt().toChar()

        when (typeFlag) {
          'L' -> {
            // GNU tar long-filename record: payload contains UTF-8 path for the next header
            val nameBytes = ByteArray(size.toInt())
            readFullyOrEof(tarIn, nameBytes, nameBytes.size)
            skipTarPadding(tarIn, size)
            pendingLongName = String(nameBytes, Charsets.UTF_8).trimEnd('\u0000', '\n', '\r')
          }
          'x', 'g' -> {
            // POSIX PAX extended header: skip payload + padding
            skipExactBytes(tarIn, size)
            skipTarPadding(tarIn, size)
          }
          '5' -> {
            if (combinedName.isNotEmpty()) {
              val outDir = resolveSafeTarTarget(canonicalDest, canonicalDestPrefix, combinedName)
              outDir.mkdirs()
              if (mtimeSec > 0L) dirMtimes += outDir to (mtimeSec * 1000L)
            }
            skipExactBytes(tarIn, size)
            skipTarPadding(tarIn, size)
          }
          '0', '\u0000' -> {
            if (combinedName.endsWith("/")) {
              val outDir = resolveSafeTarTarget(canonicalDest, canonicalDestPrefix, combinedName)
              outDir.mkdirs()
              if (mtimeSec > 0L) dirMtimes += outDir to (mtimeSec * 1000L)
              skipExactBytes(tarIn, size)
              skipTarPadding(tarIn, size)
            } else if (combinedName.isNotEmpty()) {
              val outFile = resolveSafeTarTarget(canonicalDest, canonicalDestPrefix, combinedName)
              outFile.parentFile?.mkdirs()
              FileOutputStream(outFile).use { fos ->
                var remaining = size
                val buf = ByteArray(16_384)
                while (remaining > 0L) {
                  val toRead = minOf(remaining, buf.size.toLong()).toInt()
                  val n = tarIn.read(buf, 0, toRead)
                  if (n <= 0) break
                  fos.write(buf, 0, n)
                  remaining -= n
                }
              }
              if (mtimeSec > 0L) {
                outFile.setLastModified(mtimeSec * 1000L)
              }
              skipTarPadding(tarIn, size)
            } else {
              skipExactBytes(tarIn, size)
              skipTarPadding(tarIn, size)
            }
          }
          else -> {
            skipExactBytes(tarIn, size)
            skipTarPadding(tarIn, size)
          }
        }
      }

      // Restore directory mtimes last (in reverse depth order) after all child files are written.
      for (i in dirMtimes.indices.reversed()) {
        val (dir, mtimeMs) = dirMtimes[i]
        dir.setLastModified(mtimeMs)
      }
    }

    private fun resolveSafeTarTarget(
      canonicalDest: File,
      canonicalDestPrefix: String,
      entryName: String,
    ): File {
      val candidate = File(canonicalDest, entryName).canonicalFile
      if (candidate != canonicalDest && !candidate.path.startsWith(canonicalDestPrefix)) {
        throw SecurityException("Tar entry outside target directory: $entryName")
      }
      return candidate
    }

    private fun parseTarString(header: ByteArray, offset: Int, length: Int): String {
      var end = offset
      val max = offset + length
      while (end < max && header[end] != 0.toByte()) end++
      return String(header, offset, end - offset, Charsets.UTF_8).trim()
    }

    private fun parseTarOctal(header: ByteArray, offset: Int, length: Int): Long {
      val s = parseTarString(header, offset, length).trim('\u0000', ' ')
      return s.toLongOrNull(8) ?: 0L
    }

    private fun readFullyOrEof(input: InputStream, buffer: ByteArray, length: Int): Int {
      var total = 0
      while (total < length) {
        val r = input.read(buffer, total, length - total)
        if (r < 0) return total
        total += r
      }
      return total
    }

    private fun skipTarPadding(tarIn: InputStream, size: Long) {
      val padding = (512L - (size % 512L)) % 512L
      if (padding > 0L) skipExactBytes(tarIn, padding)
    }

    private fun skipExactBytes(input: InputStream, count: Long) {
      var remaining = count
      while (remaining > 0L) {
        val skipped = input.skip(remaining)
        if (skipped <= 0L) {
          if (input.read() < 0) break
          remaining--
        } else {
          remaining -= skipped
        }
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

  fun ensureRuntimeExtracted(): File = synchronized(runtimeLock) {
    val runtimeDir = File(resolveRootFilesDir(), "lilypond-runtime")
    val stampFile = File(runtimeDir, ".runtime-version")
    val ctx = context
    val expectedGnuMarker = File(runtimeDir, "lib/lilypond/$LILYPOND_VERSION/ccache/lily/lily.go")
    if (
      stampFile.isFile &&
      stampFile.readText().trim() == RUNTIME_VERSION &&
      (ctx == null || expectedGnuMarker.isFile)
    ) {
      return runtimeDir
    }

    if (runtimeDir.exists()) {
      runtimeDir.deleteRecursively()
    }
    runtimeDir.mkdirs()

    if (ctx != null) {
      ctx.assets.open(RUNTIME_ASSET_NAME).use { assetStream ->
        GZIPInputStream(BufferedInputStream(assetStream, 65_536)).use { gzipIn ->
          extractTarStream(gzipIn, runtimeDir)
        }
      }
    } else {
      // Minimal fallback layout for host JVM unit tests without an Android AssetManager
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
  ): LilyPondCompileResult = compileInDirectory(
    workingDir = getScoreDirectory(scoreSlug),
    outputSlug = scoreSlug,
    mainFileName = mainFileName,
    lilyPondSource = lilyPondSource,
    partFiles = partFiles,
    enablePointAndClick = enablePointAndClick,
    timeoutSeconds = timeoutSeconds,
  )

  /**
   * Compiles a clean publication PDF (`-dno-point-and-click`, zero `textedit://` URIs) and MIDI file
   * inside an isolated `exports/<scoreSlug>/` staging folder so the open editor's interactive
   * Point-and-Click PDF in `FrogPondScores/<scoreSlug>/` is never overwritten.
   */
  suspend fun compileCleanExport(
    scoreSlug: String,
    mainFileName: String,
    lilyPondSource: String,
    partFiles: Map<String, String> = emptyMap(),
    timeoutSeconds: Long = COMPILE_TIMEOUT_SECONDS,
  ): LilyPondCompileResult {
    val exportDir = File(File(resolveRootFilesDir(), "exports"), scoreSlug).apply {
      if (exists()) deleteRecursively()
      mkdirs()
    }
    return compileInDirectory(
      workingDir = exportDir,
      outputSlug = scoreSlug,
      mainFileName = mainFileName,
      lilyPondSource = lilyPondSource,
      partFiles = partFiles,
      enablePointAndClick = false,
      timeoutSeconds = timeoutSeconds,
    )
  }

  private suspend fun compileInDirectory(
    workingDir: File,
    outputSlug: String,
    mainFileName: String,
    lilyPondSource: String,
    partFiles: Map<String, String>,
    enablePointAndClick: Boolean,
    timeoutSeconds: Long,
  ): LilyPondCompileResult = withContext(Dispatchers.IO) {
    val startNs = System.nanoTime()
    val runtimeDir = ensureRuntimeExtracted()
    val scoreDir = workingDir.apply { mkdirs() }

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

    val notesTsvFile = File(scoreDir, "$outputSlug.notes.tsv")
    notesTsvFile.delete()

    val pointAndClickFlag = if (enablePointAndClick) "-dpoint-and-click" else "-dno-point-and-click"
    val command = listOf(
      binaryFile.absolutePath,
      "-dbackend=cairo",
      pointAndClickFlag,
      "-o",
      outputSlug,
      mainFileName,
    )

    // Redirect merged stdout/stderr to a log file instead of a pipe: OS pipe buffers are ~64 KB, so a
    // verbose compiler would otherwise block on write() while we sit in waitFor() until the timeout.
    val logFile = File(scoreDir, "$outputSlug.compile.log")
    logFile.delete()
    val pb = ProcessBuilder(command)
      .directory(scoreDir)
      .redirectErrorStream(true)
      .redirectOutput(ProcessBuilder.Redirect.to(logFile))

    val rootFilesDir = resolveRootFilesDir()
    val homeDir = File(rootFilesDir, "lilypond-home").apply { mkdirs() }
    val cacheDir = File(rootFilesDir, "lilypond-cache").apply { mkdirs() }

    val env = pb.environment()
    env["HOME"] = homeDir.absolutePath
    env["XDG_CACHE_HOME"] = cacheDir.absolutePath
    env["TMPDIR"] = cacheDir.absolutePath
    env["LANG"] = "C.UTF-8"
    env["LC_ALL"] = "C.UTF-8"

    val lilyShareDir = File(runtimeDir, "share/lilypond/$LILYPOND_VERSION")
    if (lilyShareDir.isDirectory) {
      val lilyLibDir = File(runtimeDir, "lib/lilypond/$LILYPOND_VERSION")
      val lilyCcacheDir = File(lilyLibDir, "ccache")
      val guileShareDir = File(runtimeDir, "share/guile/$GUILE_EFFECTIVE_VERSION")
      val guileCcacheDir = File(runtimeDir, "lib/guile/$GUILE_EFFECTIVE_VERSION/ccache")
      env["LILYPOND_DATADIR"] = lilyShareDir.absolutePath
      env["LILYPOND_LIBDIR"] = lilyLibDir.absolutePath
      env["GUILE_LOAD_PATH"] = guileShareDir.absolutePath
      env["GUILE_LOAD_COMPILED_PATH"] =
        "${lilyCcacheDir.absolutePath}${File.pathSeparator}${guileCcacheDir.absolutePath}"
      env["GUILE_AUTO_COMPILE"] = "0"
      env["FONTCONFIG_FILE"] = File(runtimeDir, "etc/fonts/fonts.conf").absolutePath
      env["FONTCONFIG_PATH"] = File(runtimeDir, "etc/fonts").absolutePath
    } else {
      // Host JVM unit-test fallback layout
      env["LILYPOND_DATADIR"] = runtimeDir.absolutePath
      env["GUILE_LOAD_PATH"] = File(runtimeDir, "scm").absolutePath
      env["FONTCONFIG_FILE"] = File(runtimeDir, "fonts/fonts.conf").absolutePath
    }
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
    val pdfFile = if (exitCode == 0) {
      File(scoreDir, "$outputSlug.pdf").takeIf { it.isFile && it.length() > 0L }
    } else {
      null
    }
    val midiFile = if (exitCode == 0) {
      File(scoreDir, "$outputSlug.midi").takeIf { it.isFile && it.length() > 0L }
    } else {
      null
    }
    val pointAndClickNotes = when {
      exitCode != 0 || !enablePointAndClick || pdfFile == null -> emptyList()
      notesTsvFile.isFile -> parsePointAndClickNotes(notesTsvFile)
      else -> PdfPointAndClickParser.parse(pdfFile.readBytes(), scoreDir)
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
}
