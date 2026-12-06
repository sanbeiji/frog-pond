package com.frogpond.editor.preview

import kotlin.math.roundToInt

enum class PdfFitMode {
  FitWidth,
  FitPage,
  Custom,
}

data class PageRectPx(
  val pageIndex: Int,
  val topPx: Float,
  val widthPx: Float,
  val heightPx: Float,
) {
  val bottomPx: Float get() = topPx + heightPx
}

data class PdfContentLayout(
  val pages: List<PageRectPx>,
  val contentWidthPx: Float,
  val contentHeightPx: Float,
)

/**
 * Pure-Kotlin 2D viewport math for zoomed, panned, and multi-page PDF sheet music rendering.
 */
object PdfViewportMath {
  const val MIN_ZOOM = 0.35f
  const val MAX_ZOOM = 3.00f
  const val ZOOM_STEP = 0.25f

  fun computePageLayout(
    pages: List<PdfPageDimension>,
    referenceWidthPx: Float,
    zoom: Float,
    pageGapPx: Float,
    verticalPaddingPx: Float,
  ): PdfContentLayout {
    if (pages.isEmpty() || referenceWidthPx <= 0f) {
      return PdfContentLayout(emptyList(), 0f, 0f)
    }
    val clampedZoom = zoom.coerceIn(MIN_ZOOM, MAX_ZOOM)
    val pageWidth = referenceWidthPx * clampedZoom
    val rects = ArrayList<PageRectPx>(pages.size)
    var y = verticalPaddingPx
    pages.forEachIndexed { idx, page ->
      val pageHeight = pageWidth / page.aspectRatio.coerceAtLeast(0.1f)
      rects += PageRectPx(
        pageIndex = page.pageIndex,
        topPx = y,
        widthPx = pageWidth,
        heightPx = pageHeight,
      )
      y += pageHeight
      if (idx < pages.lastIndex) {
        y += pageGapPx
      }
    }
    val totalHeight = (y + verticalPaddingPx).coerceAtLeast(verticalPaddingPx * 2f)
    return PdfContentLayout(
      pages = rects,
      contentWidthPx = pageWidth,
      contentHeightPx = totalHeight,
    )
  }

  fun computeFitPageZoom(
    page: PdfPageDimension,
    viewportWidthPx: Float,
    viewportHeightPx: Float,
    verticalPaddingPx: Float,
  ): Float {
    if (viewportWidthPx <= 0f || viewportHeightPx <= 0f) return 1.0f
    val availableHeight = (viewportHeightPx - verticalPaddingPx * 2f).coerceAtLeast(1f)
    val widthOnePageHeight = (viewportWidthPx / page.aspectRatio.coerceAtLeast(0.1f)).coerceAtLeast(1f)
    val fitHeightZoom = availableHeight / widthOnePageHeight
    return minOf(1.0f, fitHeightZoom).coerceIn(MIN_ZOOM, 1.0f)
  }

  fun pageLeftPx(
    pageWidthPx: Float,
    viewportWidthPx: Float,
    scrollX: Float,
  ): Float {
    return if (pageWidthPx <= viewportWidthPx) {
      (viewportWidthPx - pageWidthPx) * 0.5f
    } else {
      -scrollX
    }
  }

  fun clampScroll(
    scrollX: Float,
    scrollY: Float,
    contentWidthPx: Float,
    contentHeightPx: Float,
    viewportWidthPx: Float,
    viewportHeightPx: Float,
  ): Pair<Float, Float> {
    val maxX = (contentWidthPx - viewportWidthPx).coerceAtLeast(0f)
    val maxY = (contentHeightPx - viewportHeightPx).coerceAtLeast(0f)
    val safeX = if (scrollX.isFinite()) scrollX.coerceIn(0f, maxX) else 0f
    val safeY = if (scrollY.isFinite()) scrollY.coerceIn(0f, maxY) else 0f
    return safeX to safeY
  }

  fun adjustScrollForViewportResize(
    oldViewportWidthPx: Float,
    oldViewportHeightPx: Float,
    newViewportWidthPx: Float,
    newViewportHeightPx: Float,
    scrollX: Float,
    scrollY: Float,
    contentWidthPx: Float,
    contentHeightPx: Float,
  ): Pair<Float, Float> {
    if (oldViewportWidthPx <= 0f || oldViewportHeightPx <= 0f) {
      return clampScroll(
        scrollX = scrollX,
        scrollY = scrollY,
        contentWidthPx = contentWidthPx,
        contentHeightPx = contentHeightPx,
        viewportWidthPx = newViewportWidthPx,
        viewportHeightPx = newViewportHeightPx,
      )
    }
    val oldCenterDocX = if (contentWidthPx <= oldViewportWidthPx) {
      contentWidthPx * 0.5f
    } else {
      scrollX + oldViewportWidthPx * 0.5f
    }
    val oldCenterDocY = if (contentHeightPx <= oldViewportHeightPx) {
      contentHeightPx * 0.5f
    } else {
      scrollY + oldViewportHeightPx * 0.5f
    }
    return clampScroll(
      scrollX = oldCenterDocX - newViewportWidthPx * 0.5f,
      scrollY = oldCenterDocY - newViewportHeightPx * 0.5f,
      contentWidthPx = contentWidthPx,
      contentHeightPx = contentHeightPx,
      viewportWidthPx = newViewportWidthPx,
      viewportHeightPx = newViewportHeightPx,
    )
  }

  fun zoomAroundFocalPoint(
    oldZoom: Float,
    newZoom: Float,
    focalX: Float,
    focalY: Float,
    scrollX: Float,
    scrollY: Float,
    pages: List<PdfPageDimension>,
    referenceWidthPx: Float,
    viewportWidthPx: Float,
    viewportHeightPx: Float,
    pageGapPx: Float,
    verticalPaddingPx: Float,
  ): Pair<Float, Float> {
    if (pages.isEmpty() || referenceWidthPx <= 0f || viewportWidthPx <= 0f || viewportHeightPx <= 0f) {
      return 0f to 0f
    }
    val oldLayout = computePageLayout(pages, referenceWidthPx, oldZoom, pageGapPx, verticalPaddingPx)
    val newLayout = computePageLayout(pages, referenceWidthPx, newZoom, pageGapPx, verticalPaddingPx)

    val oldLeft = pageLeftPx(oldLayout.contentWidthPx, viewportWidthPx, scrollX)
    val relX = (focalX - oldLeft) / oldLayout.contentWidthPx.coerceAtLeast(1f)
    val newLeft = focalX - relX * newLayout.contentWidthPx
    val rawScrollX = if (newLayout.contentWidthPx <= viewportWidthPx) 0f else -newLeft

    val oldContentY = scrollY + focalY
    val anchorPageIdx = oldLayout.pages.indexOfFirst { oldContentY <= it.bottomPx + pageGapPx * 0.5f }
      .let { if (it < 0) oldLayout.pages.lastIndex else it }
    val oldPage = oldLayout.pages[anchorPageIdx]
    val newPage = newLayout.pages[anchorPageIdx]
    val relYInPage = (oldContentY - oldPage.topPx) / oldPage.heightPx.coerceAtLeast(1f)
    val newContentY = newPage.topPx + relYInPage * newPage.heightPx
    val rawScrollY = newContentY - focalY

    return clampScroll(
      scrollX = rawScrollX,
      scrollY = rawScrollY,
      contentWidthPx = newLayout.contentWidthPx,
      contentHeightPx = newLayout.contentHeightPx,
      viewportWidthPx = viewportWidthPx,
      viewportHeightPx = viewportHeightPx,
    )
  }

  fun currentVisiblePageOneBased(
    layout: PdfContentLayout,
    scrollY: Float,
    viewportHeightPx: Float,
  ): Int {
    if (layout.pages.isEmpty()) return 0
    val viewMid = scrollY + viewportHeightPx * 0.35f
    val idx = layout.pages.indexOfFirst { it.bottomPx >= viewMid }
    val safeIdx = if (idx < 0) layout.pages.lastIndex else idx
    return (safeIdx + 1).coerceIn(1, layout.pages.size)
  }

  fun renderScaleMultiplier(zoom: Float): Int = when {
    zoom > 2.0f -> 4
    zoom > 1.35f -> 3
    else -> 2
  }

  fun formatZoomLabel(zoom: Float): String = "${(zoom * 100f).roundToInt()}%"
}
