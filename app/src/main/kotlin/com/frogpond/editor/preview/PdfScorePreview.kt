package com.frogpond.editor.preview

import android.graphics.Bitmap
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import android.util.LruCache
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.frogpond.editor.model.ScoreNoteBox
import com.frogpond.editor.model.ScoreProject
import java.io.Closeable
import java.io.File
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sqrt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Pure-Kotlin hit-testing for LilyPond `textedit://` Point-and-Click bounding boxes.
 *
 * Prefers tight musical glyphs (such as individual noteheads) over wide overlapping grobs
 * (such as slurs or hairpins) when a tap lands inside or within touch slop of multiple boxes.
 */
object PdfHitTester {
  private const val INNER_TOUCH_SLOP = 0.012f
  const val DEFAULT_MAX_TAP_DISTANCE = 0.055f

  fun findNoteAtTap(
    notes: List<ScoreNoteBox>,
    pageIndex: Int,
    normTapX: Float,
    normTapY: Float,
    maxDistance: Float = DEFAULT_MAX_TAP_DISTANCE,
  ): ScoreNoteBox? {
    if (notes.isEmpty()) return null

    var bestClose: ScoreNoteBox? = null
    var bestCloseArea = Float.POSITIVE_INFINITY
    var bestCloseCenterDist = Float.POSITIVE_INFINITY

    var bestNear: ScoreNoteBox? = null
    var bestNearRectDist = Float.POSITIVE_INFINITY
    var bestNearArea = Float.POSITIVE_INFINITY

    for (note in notes) {
      if (note.pageIndex != pageIndex || note.normW <= 0f || note.normH <= 0f) continue
      val right = note.normX + note.normW
      val bottom = note.normY + note.normH
      val dx = maxOf(0f, maxOf(note.normX - normTapX, normTapX - right))
      val dy = maxOf(0f, maxOf(note.normY - normTapY, normTapY - bottom))
      val rectDist = hypot(dx, dy)
      if (rectDist > maxDistance) continue

      val area = note.normW * note.normH
      val cx = note.normX + note.normW * 0.5f
      val cy = note.normY + note.normH * 0.5f
      val centerDist = hypot(normTapX - cx, normTapY - cy)

      if (rectDist <= INNER_TOUCH_SLOP) {
        if (area < bestCloseArea * 0.85f || (area <= bestCloseArea * 1.15f && centerDist < bestCloseCenterDist)) {
          bestClose = note
          bestCloseArea = area
          bestCloseCenterDist = centerDist
        }
      } else if (rectDist < bestNearRectDist - 1e-4f || (rectDist <= bestNearRectDist + 1e-4f && area < bestNearArea)) {
        bestNear = note
        bestNearRectDist = rectDist
        bestNearArea = area
      }
    }

    return bestClose ?: bestNear
  }

  fun matchesEditorCursor(
    note: ScoreNoteBox,
    activeFileName: String,
    mainFileName: String,
    selectedLine: Int,
    selectedColumn: Int,
  ): Boolean {
    if (note.normW <= 0f || note.line != selectedLine || note.column != selectedColumn) return false
    val noteFile = note.fileName ?: mainFileName
    return noteFile == activeFileName || File(noteFile).name == File(activeFileName).name
  }
}

data class PdfPageDimension(
  val pageIndex: Int,
  val widthPt: Int,
  val heightPt: Int,
) {
  val aspectRatio: Float
    get() = (widthPt.toFloat() / heightPt.coerceAtLeast(1).toFloat()).coerceIn(0.3f, 3.0f)
}

/**
 * Bounded LRU bitmap cache (`<= 48 MiB`) shared across PDF page renders so multi-page scores and
 * high-DPI zoom levels stay strictly inside FrogPond's `< 150 MB` idle / `< 350 MB` peak guardrail.
 */
internal object BoundedPdfBitmapCache {
  private const val MAX_CACHE_BYTES = 48 * 1024 * 1024 // 48 MiB

  private val cache = object : LruCache<String, Bitmap>(MAX_CACHE_BYTES) {
    override fun sizeOf(key: String, value: Bitmap): Int = value.allocationByteCount
  }

  fun get(key: String): Bitmap? = synchronized(cache) { cache.get(key) }

  fun put(key: String, bitmap: Bitmap) {
    synchronized(cache) { cache.put(key, bitmap) }
  }
}

internal class PdfDocumentSession private constructor(
  private val cachePrefix: String,
  private val pfd: ParcelFileDescriptor,
  private val renderer: PdfRenderer,
  val pages: List<PdfPageDimension>,
) : Closeable {
  private val mutex = Mutex()
  @Volatile private var closed = false

  suspend fun renderPage(pageIndex: Int, scaleMultiplier: Int): ImageBitmap? = withContext(Dispatchers.IO) {
    if (closed || pageIndex !in pages.indices) return@withContext null
    val key = "$cachePrefix:p=$pageIndex:s=$scaleMultiplier"
    BoundedPdfBitmapCache.get(key)?.let { return@withContext it.asImageBitmap() }

    mutex.withLock {
      if (closed) return@withLock null
      BoundedPdfBitmapCache.get(key)?.let { return@withLock it.asImageBitmap() }

      renderer.openPage(pageIndex).use { page ->
        val rawW = (page.width * scaleMultiplier).coerceAtLeast(1190)
        val rawH = (page.height * scaleMultiplier).coerceAtLeast(1684)
        // Cap single-page allocation to ~8.5 MP (~34 MiB ARGB_8888) so huge paper sizes never OOM.
        val maxPixels = 8_500_000.0
        val clamp = if (rawW.toDouble() * rawH.toDouble() > maxPixels) {
          sqrt(maxPixels / (rawW.toDouble() * rawH.toDouble()))
        } else {
          1.0
        }
        val renderW = (rawW * clamp).roundToInt().coerceAtLeast(595)
        val renderH = (rawH * clamp).roundToInt().coerceAtLeast(842)

        val bmp = Bitmap.createBitmap(renderW, renderH, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(android.graphics.Color.WHITE)
        page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
        BoundedPdfBitmapCache.put(key, bmp)
        bmp.asImageBitmap()
      }
    }
  }

  override fun close() {
    closed = true
    runCatching { renderer.close() }
    runCatching { pfd.close() }
  }

  companion object {
    private const val MAX_PIXEL_SAFETY = 8_500_000.0

    suspend fun openOrNull(pdfPath: String, versionStamp: Long): PdfDocumentSession? = withContext(Dispatchers.IO) {
      val file = File(pdfPath)
      if (!file.isFile || file.length() == 0L) return@withContext null
      var pfd: ParcelFileDescriptor? = null
      var renderer: PdfRenderer? = null
      try {
        pfd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
        renderer = PdfRenderer(pfd)
        val count = renderer.pageCount
        if (count <= 0) {
          renderer.close()
          pfd.close()
          return@withContext null
        }
        val dims = (0 until count).map { idx ->
          renderer.openPage(idx).use { page ->
            PdfPageDimension(idx, page.width.coerceAtLeast(1), page.height.coerceAtLeast(1))
          }
        }
        PdfDocumentSession(
          cachePrefix = "${file.absolutePath}@${file.lastModified()}:$versionStamp",
          pfd = pfd,
          renderer = renderer,
          pages = dims,
        )
      } catch (_: Exception) {
        runCatching { renderer?.close() }
        runCatching { pfd?.close() }
        null
      }
    }
  }
}

@Composable
fun ZoomControlStrip(
  currentPageOneBased: Int,
  totalPages: Int,
  zoom: Float,
  onZoomChange: (Float) -> Unit,
  modifier: Modifier = Modifier,
) {
  Row(
    modifier = modifier,
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(4.dp),
  ) {
    if (totalPages > 0) {
      Surface(
        shape = RoundedCornerShape(6.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
      ) {
        Text(
          text = "Pg $currentPageOneBased/$totalPages",
          style = MaterialTheme.typography.labelSmall,
          fontFamily = FontFamily.Monospace,
          modifier = Modifier.padding(horizontal = 6.dp, vertical = 4.dp),
        )
      }
    }

    OutlinedButton(
      onClick = { onZoomChange((zoom - 0.25f).coerceIn(1.0f, 3.0f)) },
      enabled = zoom > 1.01f,
      contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
      modifier = Modifier
        .height(28.dp)
        .pointerHoverIcon(PointerIcon.Hand)
        .semantics { contentDescription = "Zoom out PDF" },
    ) {
      Text("−", style = MaterialTheme.typography.labelSmall)
    }

    OutlinedButton(
      onClick = { onZoomChange(1.0f) },
      contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
      modifier = Modifier
        .height(28.dp)
        .pointerHoverIcon(PointerIcon.Hand)
        .semantics { contentDescription = "Reset PDF zoom" },
    ) {
      Text(
        text = "${(zoom * 100).roundToInt()}%",
        style = MaterialTheme.typography.labelSmall,
        fontFamily = FontFamily.Monospace,
      )
    }

    OutlinedButton(
      onClick = { onZoomChange((zoom + 0.25f).coerceIn(1.0f, 3.0f)) },
      enabled = zoom < 2.99f,
      contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
      modifier = Modifier
        .height(28.dp)
        .pointerHoverIcon(PointerIcon.Hand)
        .semantics { contentDescription = "Zoom in PDF" },
    ) {
      Text("+", style = MaterialTheme.typography.labelSmall)
    }
  }
}

@Composable
fun ZoomableMultiPagePdfPreview(
  score: ScoreProject,
  activeFileName: String,
  selectedLine: Int,
  selectedColumn: Int,
  zoom: Float,
  onZoomChange: (Float) -> Unit,
  onVisiblePageChanged: (currentPageOneBased: Int, totalPages: Int) -> Unit,
  onPointAndClickNote: (ScoreNoteBox) -> Unit,
  fallbackContent: @Composable () -> Unit,
  modifier: Modifier = Modifier,
) {
  var session by remember(score.id) { mutableStateOf<PdfDocumentSession?>(null) }

  DisposableEffect(score.id) {
    onDispose {
      session?.close()
      session = null
    }
  }

  LaunchedEffect(score.compiledPdfPath, score.lastCompiledEpochMs) {
    val pdfPath = score.compiledPdfPath
    if (pdfPath == null) {
      session?.close()
      session = null
      onVisiblePageChanged(0, 0)
      return@LaunchedEffect
    }
    val opened = PdfDocumentSession.openOrNull(pdfPath, score.lastCompiledEpochMs)
    if (opened != null) {
      val previous = session
      session = opened
      previous?.close()
      onVisiblePageChanged(1, opened.pages.size)
    }
  }

  val activeSession = session
  if (activeSession == null) {
    Box(
      modifier = modifier
        .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(6.dp))
        .background(Color.White, RoundedCornerShape(6.dp)),
      contentAlignment = Alignment.TopCenter,
    ) {
      fallbackContent()
    }
    return
  }

  val listState = rememberLazyListState()
  val horizontalScrollState = rememberScrollState()
  val currentVisiblePage by remember(activeSession) {
    derivedStateOf { (listState.firstVisibleItemIndex + 1).coerceIn(1, activeSession.pages.size) }
  }
  LaunchedEffect(currentVisiblePage, activeSession.pages.size) {
    onVisiblePageChanged(currentVisiblePage, activeSession.pages.size)
  }

  var liveZoom by remember { mutableFloatStateOf(zoom) }
  liveZoom = zoom

  BoxWithConstraints(
    modifier = modifier
      .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(6.dp))
      .background(Color(0xFFF3F4F6), RoundedCornerShape(6.dp))
      // Two-finger pinch-to-zoom without intercepting single-finger taps or vertical scrolling.
      .pointerInput(Unit) {
        awaitEachGesture {
          do {
            val event = awaitPointerEvent()
            val pressed = event.changes.count { it.pressed }
            if (pressed >= 2) {
              val zoomDelta = event.calculateZoom()
              if (zoomDelta != 1f) {
                val updated = (liveZoom * zoomDelta).coerceIn(1.0f, 3.0f)
                liveZoom = updated
                onZoomChange(updated)
                event.changes.forEach { it.consume() }
              }
            }
          } while (event.changes.any { it.pressed })
        }
      },
  ) {
    val containerWidth = maxWidth
    val zoomedPageWidth = (containerWidth * zoom).coerceAtLeast(containerWidth)
    val scaleMultiplier = if (zoom > 1.55f) 3 else 2

    val listModifier = if (zoom > 1.01f) {
      Modifier
        .fillMaxSize()
        .horizontalScroll(horizontalScrollState)
    } else {
      Modifier.fillMaxSize()
    }

    LazyColumn(
      state = listState,
      modifier = listModifier,
      verticalArrangement = Arrangement.spacedBy(10.dp),
      contentPadding = PaddingValues(vertical = 4.dp),
    ) {
      items(
        count = activeSession.pages.size,
        key = { pageIdx -> "${score.lastCompiledEpochMs}-page-$pageIdx" },
      ) { pageIdx ->
        val pageDim = activeSession.pages[pageIdx]
        PdfScorePageItem(
          session = activeSession,
          pageDim = pageDim,
          scaleMultiplier = scaleMultiplier,
          pageWidth = zoomedPageWidth,
          score = score,
          activeFileName = activeFileName,
          selectedLine = selectedLine,
          selectedColumn = selectedColumn,
          onPointAndClickNote = onPointAndClickNote,
        )
      }
    }
  }
}

@Composable
private fun PdfScorePageItem(
  session: PdfDocumentSession,
  pageDim: PdfPageDimension,
  scaleMultiplier: Int,
  pageWidth: androidx.compose.ui.unit.Dp,
  score: ScoreProject,
  activeFileName: String,
  selectedLine: Int,
  selectedColumn: Int,
  onPointAndClickNote: (ScoreNoteBox) -> Unit,
) {
  var pageBitmap by remember(session, pageDim.pageIndex, scaleMultiplier) {
    mutableStateOf<ImageBitmap?>(null)
  }

  LaunchedEffect(session, pageDim.pageIndex, scaleMultiplier) {
    val rendered = session.renderPage(pageDim.pageIndex, scaleMultiplier)
    if (rendered != null) {
      pageBitmap = rendered
    }
  }

  val primaryHighlightColor = MaterialTheme.colorScheme.primary
  val imageDescription = if (pageDim.pageIndex == 0) {
    "Engraved sheet music PDF for ${score.title}"
  } else {
    "Engraved sheet music PDF for ${score.title} (page ${pageDim.pageIndex + 1})"
  }

  Box(
    modifier = Modifier
      .width(pageWidth)
      .aspectRatio(pageDim.aspectRatio)
      .background(Color.White)
      .pointerInput(score.interactiveNotes, pageDim.pageIndex) {
        detectTapGestures { tapOffset ->
          val normTapX = (tapOffset.x / size.width.coerceAtLeast(1)).coerceIn(0f, 1f)
          val normTapY = (tapOffset.y / size.height.coerceAtLeast(1)).coerceIn(0f, 1f)
          val hit = PdfHitTester.findNoteAtTap(
            notes = score.interactiveNotes,
            pageIndex = pageDim.pageIndex,
            normTapX = normTapX,
            normTapY = normTapY,
          )
          if (hit != null) {
            onPointAndClickNote(hit)
          }
        }
      },
    contentAlignment = Alignment.Center,
  ) {
    val bmp = pageBitmap
    if (bmp != null) {
      Image(
        bitmap = bmp,
        contentDescription = imageDescription,
        contentScale = ContentScale.FillBounds,
        modifier = Modifier.fillMaxSize(),
      )
      Canvas(modifier = Modifier.fillMaxSize()) {
        score.interactiveNotes.forEach { note ->
          if (
            note.pageIndex == pageDim.pageIndex &&
            PdfHitTester.matchesEditorCursor(
              note = note,
              activeFileName = activeFileName,
              mainFileName = score.mainFileName,
              selectedLine = selectedLine,
              selectedColumn = selectedColumn,
            )
          ) {
            val left = note.normX * size.width
            val top = note.normY * size.height
            val w = (note.normW * size.width).coerceAtLeast(14f)
            val h = (note.normH * size.height).coerceAtLeast(14f)
            drawRoundRect(
              color = primaryHighlightColor.copy(alpha = 0.26f),
              topLeft = Offset(left - 4f, top - 4f),
              size = Size(w + 8f, h + 8f),
              cornerRadius = CornerRadius(4f, 4f),
            )
            drawRoundRect(
              color = primaryHighlightColor,
              topLeft = Offset(left - 4f, top - 4f),
              size = Size(w + 8f, h + 8f),
              cornerRadius = CornerRadius(4f, 4f),
              style = Stroke(width = 2.5f),
            )
          }
        }
      }
    } else {
      CircularProgressIndicator()
    }
  }
}
