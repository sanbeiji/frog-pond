package com.frogpond.compiler

import java.io.ByteArrayOutputStream
import java.io.File

/**
 * Parses `textedit://file:line:char:col` `/Link` annotations and page-normalized `[0..1]` bounding
 * rectangles directly from PDF 1.4–1.7 files emitted by GNU LilyPond (`-dbackend=cairo`).
 *
 * Works across all Android 11+ (`minSdk = 30`) devices without requiring API 35's
 * `PdfRenderer.Page.getLinkContents()`, and handles Cairo 1.18's `FlateDecode`-compressed
 * `/Type /ObjStm` object streams as well as multi-page `/Pages` trees.
 */
object PdfPointAndClickParser {

  private val TOP_OBJ_REGEX = Regex("""(\d+)\s+\d+\s+obj\b""")
  private val END_OBJ_BYTES = "endobj".toByteArray(Charsets.ISO_8859_1)
  private val STREAM_BYTES = "stream".toByteArray(Charsets.ISO_8859_1)
  private val END_STREAM_BYTES = "endstream".toByteArray(Charsets.ISO_8859_1)

  private val TYPE_OBJSTM_REGEX = Regex("""/Type\s*/ObjStm\b""")
  private val TYPE_CATALOG_REGEX = Regex("""/Type\s*/Catalog\b""")
  private val TYPE_PAGES_REGEX = Regex("""/Type\s*/Pages\b""")
  private val TYPE_PAGE_REGEX = Regex("""/Type\s*/Page\b""")
  private val SUBTYPE_LINK_REGEX = Regex("""/Subtype\s*/Link\b""")

  private val OBJSTM_N_REGEX = Regex("""/N\s+(\d+)""")
  private val OBJSTM_FIRST_REGEX = Regex("""/First\s+(\d+)""")
  private val PAGES_REF_REGEX = Regex("""/Pages\s+(\d+)\s+\d+\s+R""")
  private val KIDS_ARRAY_REGEX = Regex("""/Kids\s*\[([^\]]*)]""")
  private val MEDIA_BOX_REGEX = Regex("""/MediaBox\s*\[\s*([^\]]+)]""")
  private val ANNOTS_INLINE_REGEX = Regex("""/Annots\s*\[([^\]]*)]""")
  private val ANNOTS_REF_REGEX = Regex("""/Annots\s+(\d+)\s+\d+\s+R""")
  private val OBJ_REF_REGEX = Regex("""(\d+)\s+\d+\s+R""")
  private val QUAD_POINTS_REGEX = Regex("""/QuadPoints\s*\[\s*([^\]]+)]""")
  private val RECT_REGEX = Regex("""/Rect\s*\[\s*([^\]]+)]""")
  private val URI_STRING_REGEX = Regex("""/URI\s*\(((?:\\.|[^\\)])*)\)""")
  private val NUMBER_TOKEN_REGEX = Regex("""[-+]?(?:\d+\.?\d*|\.\d+)""")
  private val INT_TOKEN_REGEX = Regex("""\d+""")
  private val TEXTEDIT_PARSE_REGEX = Regex("""^textedit://(.+):(\d+):(\d+):(\d+)$""")
  private val TOKEN_AT_COL_REGEX = Regex("""^(?:\\[A-Za-z]+|<[^>]+>|[a-g](?:is|es)*[',!?]*\d*\.?)""")

  private data class PageDict(
    val dictText: String,
    val mediaBox: DoubleArray,
  )

  private class SourceFileCache(private val scoreDir: File) {
    private val linesByFile = HashMap<String, List<String>>()

    fun describeLocation(relPath: String, line: Int, column: Int): Pair<String, Int> {
      val lines = linesByFile.getOrPut(relPath) {
        val f = File(scoreDir, relPath)
        if (f.isFile) runCatching { f.readLines() }.getOrDefault(emptyList()) else emptyList()
      }
      if (lines.isEmpty() || line !in 1..lines.size) {
        return "$relPath:$line" to 1
      }
      var measure = 1
      for (idx in 0 until line) {
        val raw = lines[idx].substringBefore('%')
        val slice = if (idx == line - 1) {
          raw.substring(0, (column - 1).coerceIn(0, raw.length))
        } else {
          raw
        }
        if (!slice.trimStart().startsWith("\\")) {
          measure += slice.count { it == '|' }
        }
      }
      val targetLine = lines[line - 1]
      val startIdx = (column - 1).coerceIn(0, targetLine.length)
      val tail = targetLine.substring(startIdx)
      val token = TOKEN_AT_COL_REGEX.find(tail)?.value
        ?: tail.takeWhile { !it.isWhitespace() && it != '}' && it != ']' && it != ')' }.take(16)
      val label = token.ifBlank { "$relPath:$line" }
      return label to measure
    }
  }

  fun parse(pdfBytes: ByteArray, scoreDir: File): List<NativeNoteAnnotation> {
    if (pdfBytes.isEmpty()) return emptyList()
    val objects = collectPdfObjects(pdfBytes)
    if (objects.isEmpty()) return emptyList()

    val pages = resolveOrderedPages(objects)
    if (pages.isEmpty()) return emptyList()

    val canonicalScoreDir = runCatching { scoreDir.canonicalFile }.getOrElse { scoreDir.absoluteFile }
    val rawAbsScoreDir = scoreDir.absoluteFile
    val sourceCache = SourceFileCache(scoreDir)
    val annotations = ArrayList<NativeNoteAnnotation>()

    pages.forEachIndexed { pageIndex, page ->
      val llx = page.mediaBox[0]
      val lly = page.mediaBox[1]
      val urx = page.mediaBox[2]
      val ury = page.mediaBox[3]
      val pageW = (urx - llx).takeIf { it > 1.0 } ?: 595.0
      val pageH = (ury - lly).takeIf { it > 1.0 } ?: 842.0

      val annotIds = resolveAnnotObjectIds(page.dictText, objects)
      for (annotId in annotIds) {
        val annotDict = objects[annotId] ?: continue
        if (!SUBTYPE_LINK_REGEX.containsMatchIn(annotDict)) continue

        val rawUri = URI_STRING_REGEX.find(annotDict)?.groupValues?.get(1)?.let(::unescapePdfString)
          ?: continue
        val uriMatch = TEXTEDIT_PARSE_REGEX.matchEntire(rawUri.trim()) ?: continue

        val decodedPath = percentDecodeUtf8(uriMatch.groupValues[1])
        val relFileName = resolveRelativeScorePath(decodedPath, canonicalScoreDir, rawAbsScoreDir)
          ?: continue

        val line = (uriMatch.groupValues[2].toIntOrNull() ?: 1).coerceAtLeast(1)
        val charIndexZeroBased = (uriMatch.groupValues[3].toIntOrNull() ?: 0).coerceAtLeast(0)
        // GNU LilyPond's `Input::get_counts` emits 1-based `line` and 0-based `chr` in `textedit://`.
        val column = charIndexZeroBased + 1

        val bounds = parseAnnotationBounds(annotDict) ?: continue
        val minX = bounds[0]
        val minY = bounds[1]
        val maxX = bounds[2]
        val maxY = bounds[3]

        val normX = ((minX - llx) / pageW).toFloat().coerceIn(0f, 1f)
        val normY = ((ury - maxY) / pageH).toFloat().coerceIn(0f, 1f)
        val normW = ((maxX - minX) / pageW).toFloat().coerceIn(0.004f, 1f)
        val normH = ((maxY - minY) / pageH).toFloat().coerceIn(0.004f, 1f)

        val (pitchLabel, measureNumber) = sourceCache.describeLocation(relFileName, line, column)
        annotations += NativeNoteAnnotation(
          fileName = relFileName,
          line = line,
          column = column,
          pitchLabel = pitchLabel,
          measureNumber = measureNumber,
          normX = normX,
          normY = normY,
          normW = normW,
          normH = normH,
          pageIndex = pageIndex,
        )
      }
    }

    return annotations
  }

  internal fun collectPdfObjects(pdfBytes: ByteArray): Map<Int, String> {
    val objects = LinkedHashMap<Int, String>()
    val rawLatin1 = String(pdfBytes, Charsets.ISO_8859_1)

    for (match in TOP_OBJ_REGEX.findAll(rawLatin1)) {
      val objId = match.groupValues[1].toIntOrNull() ?: continue
      val bodyStart = match.range.last + 1
      val endObjIdx = LilyPondCompilerService.indexOfBytes(pdfBytes, END_OBJ_BYTES, bodyStart)
      if (endObjIdx <= bodyStart) continue

      val streamIdx = LilyPondCompilerService.indexOfBytes(pdfBytes, STREAM_BYTES, bodyStart)
      if (streamIdx in bodyStart until endObjIdx) {
        val headerText = rawLatin1.substring(bodyStart, streamIdx).trim()
        objects[objId] = headerText

        if (TYPE_OBJSTM_REGEX.containsMatchIn(headerText)) {
          val n = OBJSTM_N_REGEX.find(headerText)?.groupValues?.get(1)?.toIntOrNull() ?: 0
          val first = OBJSTM_FIRST_REGEX.find(headerText)?.groupValues?.get(1)?.toIntOrNull() ?: 0
          var dataStart = streamIdx + STREAM_BYTES.size
          if (dataStart < endObjIdx && pdfBytes[dataStart] == '\r'.code.toByte()) dataStart++
          if (dataStart < endObjIdx && pdfBytes[dataStart] == '\n'.code.toByte()) {
            dataStart++
            val endStreamIdx = LilyPondCompilerService.indexOfBytes(pdfBytes, END_STREAM_BYTES, dataStart)
            if (endStreamIdx in (dataStart + 1)..endObjIdx && n > 0 && first > 0) {
              var dataEnd = endStreamIdx
              if (dataEnd > dataStart && pdfBytes[dataEnd - 1] == '\n'.code.toByte()) dataEnd--
              if (dataEnd > dataStart && pdfBytes[dataEnd - 1] == '\r'.code.toByte()) dataEnd--
              val inflated = LilyPondCompilerService.inflatePdfStreamOrNull(
                pdfBytes,
                dataStart,
                dataEnd - dataStart,
              )
              if (inflated != null && first <= inflated.size) {
                unpackObjStm(inflated, n, first, objects)
              }
            }
          }
        }
      } else {
        objects[objId] = rawLatin1.substring(bodyStart, endObjIdx).trim()
      }
    }

    return objects
  }

  private fun unpackObjStm(
    inflated: ByteArray,
    count: Int,
    firstOffset: Int,
    outObjects: MutableMap<Int, String>,
  ) {
    val text = String(inflated, Charsets.ISO_8859_1)
    val indexTokens = INT_TOKEN_REGEX.findAll(text.substring(0, firstOffset)).map { it.value.toInt() }.toList()
    val pairCount = minOf(count, indexTokens.size / 2)
    for (i in 0 until pairCount) {
      val subObjId = indexTokens[2 * i]
      val relStart = indexTokens[2 * i + 1]
      val relEnd = if (i + 1 < pairCount) indexTokens[2 * (i + 1) + 1] else text.length - firstOffset
      val absStart = (firstOffset + relStart).coerceIn(firstOffset, text.length)
      val absEnd = (firstOffset + relEnd).coerceIn(absStart, text.length)
      outObjects[subObjId] = text.substring(absStart, absEnd).trim()
    }
  }

  private fun resolveOrderedPages(objects: Map<Int, String>): List<PageDict> {
    val defaultMediaBox = doubleArrayOf(0.0, 0.0, 595.0, 842.0)
    val catalogBody = objects.values.firstOrNull { TYPE_CATALOG_REGEX.containsMatchIn(it) }
    val rootPagesId = catalogBody?.let { PAGES_REF_REGEX.find(it)?.groupValues?.get(1)?.toIntOrNull() }
      ?: objects.entries.firstOrNull { TYPE_PAGES_REGEX.containsMatchIn(it.value) && !it.value.contains("/Parent") }?.key

    val ordered = ArrayList<PageDict>()
    val visited = HashSet<Int>()

    fun walk(nodeId: Int, inheritedMediaBox: DoubleArray) {
      if (!visited.add(nodeId)) return
      val dict = objects[nodeId] ?: return
      val mediaBox = parseMediaBox(dict) ?: inheritedMediaBox
      when {
        TYPE_PAGES_REGEX.containsMatchIn(dict) -> {
          val kidsArray = KIDS_ARRAY_REGEX.find(dict)?.groupValues?.get(1).orEmpty()
          OBJ_REF_REGEX.findAll(kidsArray).forEach { ref ->
            val kidId = ref.groupValues[1].toIntOrNull()
            if (kidId != null) walk(kidId, mediaBox)
          }
        }
        TYPE_PAGE_REGEX.containsMatchIn(dict) -> {
          ordered += PageDict(dict, mediaBox)
        }
      }
    }

    if (rootPagesId != null) {
      walk(rootPagesId, defaultMediaBox)
    }
    if (ordered.isEmpty()) {
      objects.entries
        .sortedBy { it.key }
        .filter { TYPE_PAGE_REGEX.containsMatchIn(it.value) }
        .forEach { (_, dict) ->
          ordered += PageDict(dict, parseMediaBox(dict) ?: defaultMediaBox)
        }
    }
    return ordered
  }

  private fun parseMediaBox(dict: String): DoubleArray? {
    val raw = MEDIA_BOX_REGEX.find(dict)?.groupValues?.get(1) ?: return null
    val nums = NUMBER_TOKEN_REGEX.findAll(raw).mapNotNull { it.value.toDoubleOrNull() }.toList()
    return if (nums.size >= 4) doubleArrayOf(nums[0], nums[1], nums[2], nums[3]) else null
  }

  private fun resolveAnnotObjectIds(pageDict: String, objects: Map<Int, String>): List<Int> {
    val inline = ANNOTS_INLINE_REGEX.find(pageDict)?.groupValues?.get(1)
    if (inline != null) {
      return OBJ_REF_REGEX.findAll(inline).mapNotNull { it.groupValues[1].toIntOrNull() }.toList()
    }
    val refId = ANNOTS_REF_REGEX.find(pageDict)?.groupValues?.get(1)?.toIntOrNull() ?: return emptyList()
    val refBody = objects[refId] ?: return emptyList()
    return OBJ_REF_REGEX.findAll(refBody).mapNotNull { it.groupValues[1].toIntOrNull() }.toList()
  }

  private fun parseAnnotationBounds(annotDict: String): DoubleArray? {
    val quadRaw = QUAD_POINTS_REGEX.find(annotDict)?.groupValues?.get(1)
    if (quadRaw != null) {
      val pts = NUMBER_TOKEN_REGEX.findAll(quadRaw).mapNotNull { it.value.toDoubleOrNull() }.toList()
      if (pts.size >= 8) {
        var minX = Double.POSITIVE_INFINITY
        var minY = Double.POSITIVE_INFINITY
        var maxX = Double.NEGATIVE_INFINITY
        var maxY = Double.NEGATIVE_INFINITY
        var i = 0
        while (i + 1 < pts.size) {
          val x = pts[i]
          val y = pts[i + 1]
          if (x < minX) minX = x
          if (x > maxX) maxX = x
          if (y < minY) minY = y
          if (y > maxY) maxY = y
          i += 2
        }
        if (minX.isFinite() && minY.isFinite()) {
          return doubleArrayOf(minX, minY, maxX, maxY)
        }
      }
    }

    val rectRaw = RECT_REGEX.find(annotDict)?.groupValues?.get(1) ?: return null
    val r = NUMBER_TOKEN_REGEX.findAll(rectRaw).mapNotNull { it.value.toDoubleOrNull() }.toList()
    if (r.size < 4) return null
    return doubleArrayOf(minOf(r[0], r[2]), minOf(r[1], r[3]), maxOf(r[0], r[2]), maxOf(r[1], r[3]))
  }

  private fun resolveRelativeScorePath(
    decodedPath: String,
    canonicalScoreDir: File,
    rawAbsScoreDir: File,
  ): String? {
    if (decodedPath.isBlank()) return null
    val normalizedSlashes = decodedPath.replace('\\', '/')
    val fileObj = File(normalizedSlashes)
    if (!fileObj.isAbsolute) {
      val trimmed = normalizedSlashes.trimStart('.', '/').trim()
      return trimmed.takeIf { it.isNotEmpty() && !it.startsWith("..") }
    }

    val canonicalTarget = runCatching { fileObj.canonicalFile }.getOrNull()
    val canonicalPrefix = canonicalScoreDir.path + File.separator
    if (canonicalTarget != null && canonicalTarget.path.startsWith(canonicalPrefix)) {
      return canonicalTarget.path.removePrefix(canonicalPrefix).replace(File.separatorChar, '/')
    }

    val rawPrefix = rawAbsScoreDir.path + File.separator
    val absTarget = fileObj.absoluteFile
    if (absTarget.path.startsWith(rawPrefix)) {
      return absTarget.path.removePrefix(rawPrefix).replace(File.separatorChar, '/')
    }

    // Links pointing outside the score folder (e.g. LilyPond's own share/lilypond/2.24.4/ly/*.ly) are ignored.
    return null
  }

  private fun unescapePdfString(s: String): String {
    if ('\\' !in s) return s
    val sb = StringBuilder(s.length)
    var i = 0
    while (i < s.length) {
      val c = s[i]
      if (c == '\\' && i + 1 < s.length) {
        when (val next = s[i + 1]) {
          'n' -> sb.append('\n')
          'r' -> sb.append('\r')
          't' -> sb.append('\t')
          '(', ')', '\\' -> sb.append(next)
          else -> sb.append(next)
        }
        i += 2
      } else {
        sb.append(c)
        i++
      }
    }
    return sb.toString()
  }

  internal fun percentDecodeUtf8(encoded: String): String {
    if ('%' !in encoded) return encoded
    val out = ByteArrayOutputStream(encoded.length)
    var i = 0
    while (i < encoded.length) {
      val c = encoded[i]
      if (c == '%' && i + 2 < encoded.length) {
        val hex = encoded.substring(i + 1, i + 3)
        val byteVal = hex.toIntOrNull(16)
        if (byteVal != null) {
          out.write(byteVal)
          i += 3
          continue
        }
      }
      val utf8 = c.toString().toByteArray(Charsets.UTF_8)
      out.write(utf8)
      i++
    }
    return String(out.toByteArray(), Charsets.UTF_8)
  }
}
