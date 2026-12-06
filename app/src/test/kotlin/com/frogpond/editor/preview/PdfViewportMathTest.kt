package com.frogpond.editor.preview

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PdfViewportMathTest {

  private val letterPage = PdfPageDimension(pageIndex = 0, widthPt = 612, heightPt = 792)
  private val twoPages = listOf(
    PdfPageDimension(pageIndex = 0, widthPt = 612, heightPt = 792),
    PdfPageDimension(pageIndex = 1, widthPt = 612, heightPt = 792),
  )

  @Test
  fun computeFitPageZoom_scalesPortraitPageToFitInsideViewport() {
    // Viewport is wider than tall (800 x 600); at zoom 1.0 page height would be 800 * 792/612 = 1035 px.
    val fitZoom = PdfViewportMath.computeFitPageZoom(
      page = letterPage,
      viewportWidthPx = 800f,
      viewportHeightPx = 600f,
      verticalPaddingPx = 4f,
    )
    val expected = (592f / (800f / letterPage.aspectRatio)).coerceIn(PdfViewportMath.MIN_ZOOM, 1.0f)
    assertEquals(expected, fitZoom, 0.001f)
    assertTrue(fitZoom in PdfViewportMath.MIN_ZOOM..1.0f)
  }

  @Test
  fun pageLeftPx_centersWhenZoomedOutAndAllowsPanningToEdgesWhenZoomedIn() {
    // At 75% zoom on a 1000 px viewport, page is 750 px wide -> centered at +125 px.
    assertEquals(125f, PdfViewportMath.pageLeftPx(750f, 1000f, scrollX = 0f), 0.01f)

    // At 200% zoom on a 1000 px viewport, page is 2000 px wide -> scrollX in [0..1000].
    val (clampedMinX, _) = PdfViewportMath.clampScroll(-50f, 0f, 2000f, 2600f, 1000f, 800f)
    val (clampedMaxX, _) = PdfViewportMath.clampScroll(1500f, 0f, 2000f, 2600f, 1000f, 800f)
    assertEquals(0f, clampedMinX, 0.01f)
    assertEquals(1000f, clampedMaxX, 0.01f)
    // Left edge (scrollX=0) -> left=0; right edge (scrollX=1000) -> left=-1000 (right edge flush at 1000).
    assertEquals(0f, PdfViewportMath.pageLeftPx(2000f, 1000f, scrollX = clampedMinX), 0.01f)
    assertEquals(-1000f, PdfViewportMath.pageLeftPx(2000f, 1000f, scrollX = clampedMaxX), 0.01f)
  }

  @Test
  fun zoomAroundFocalPoint_keepsFocalNoteheadStationary() {
    val viewportW = 1000f
    val viewportH = 800f
    val gap = 10f
    val pad = 4f
    val focalX = 250f
    val focalY = 300f

    // Start at 100%, scrolled slightly down
    val oldScrollX = 0f
    val oldScrollY = 120f
    val oldLayout = PdfViewportMath.computePageLayout(twoPages, viewportW, 1.0f, gap, pad)
    val oldPage = oldLayout.pages[0]
    val normXBefore = (focalX - PdfViewportMath.pageLeftPx(oldPage.widthPx, viewportW, oldScrollX)) / oldPage.widthPx
    val normYBefore = (oldScrollY + focalY - oldPage.topPx) / oldPage.heightPx

    val (newScrollX, newScrollY) = PdfViewportMath.zoomAroundFocalPoint(
      oldZoom = 1.0f,
      newZoom = 2.0f,
      focalX = focalX,
      focalY = focalY,
      scrollX = oldScrollX,
      scrollY = oldScrollY,
      pages = twoPages,
      referenceWidthPx = viewportW,
      viewportWidthPx = viewportW,
      viewportHeightPx = viewportH,
      pageGapPx = gap,
      verticalPaddingPx = pad,
    )

    val newLayout = PdfViewportMath.computePageLayout(twoPages, viewportW, 2.0f, gap, pad)
    val newPage = newLayout.pages[0]
    val normXAfter = (focalX - PdfViewportMath.pageLeftPx(newPage.widthPx, viewportW, newScrollX)) / newPage.widthPx
    val normYAfter = (newScrollY + focalY - newPage.topPx) / newPage.heightPx

    assertEquals(normXBefore, normXAfter, 0.002f)
    assertEquals(normYBefore, normYAfter, 0.002f)
    // Zooming on left quarter (focalX=250) leaves scrollX = 250 so left edge is reachable by panning left.
    assertTrue("Expected non-zero horizontal scroll when zooming off-center", newScrollX > 0f)
  }

  @Test
  fun currentVisiblePageOneBased_tracksPageTransitionsAcrossScroll() {
    val layout = PdfViewportMath.computePageLayout(twoPages, referenceWidthPx = 800f, zoom = 1.0f, pageGapPx = 10f, verticalPaddingPx = 4f)
    assertEquals(1, PdfViewportMath.currentVisiblePageOneBased(layout, scrollY = 0f, viewportHeightPx = 600f))
    val page2Top = layout.pages[1].topPx
    assertEquals(2, PdfViewportMath.currentVisiblePageOneBased(layout, scrollY = page2Top, viewportHeightPx = 600f))
  }

  @Test
  fun computePageLayout_preservesAspectRatioAndDecouplesFromViewportWidth() {
    val layout = PdfViewportMath.computePageLayout(
      pages = listOf(letterPage),
      referenceWidthPx = 1000f,
      zoom = 2.07f,
      pageGapPx = 10f,
      verticalPaddingPx = 4f,
    )
    val page = layout.pages.single()
    assertEquals(2070f, page.widthPx, 0.1f)
    assertEquals(2070f / letterPage.aspectRatio, page.heightPx, 0.1f)
    assertEquals(letterPage.aspectRatio, page.widthPx / page.heightPx, 0.0001f)
  }

  @Test
  fun adjustScrollForViewportResize_keepsDocumentCenterAnchored() {
    // 2000 x 2600 document; old viewport 1000 x 800 scrolled to (500, 400) -> center is (1000, 800).
    // Resize viewport narrower to 600 x 800 -> new scrollX should be 1000 - 300 = 700, scrollY = 400.
    val (nextX, nextY) = PdfViewportMath.adjustScrollForViewportResize(
      oldViewportWidthPx = 1000f,
      oldViewportHeightPx = 800f,
      newViewportWidthPx = 600f,
      newViewportHeightPx = 800f,
      scrollX = 500f,
      scrollY = 400f,
      contentWidthPx = 2000f,
      contentHeightPx = 2600f,
    )
    assertEquals(700f, nextX, 0.1f)
    assertEquals(400f, nextY, 0.1f)

    // Resize wider to 1400 x 800 -> center stays (1000, 800) -> new scrollX = 1000 - 700 = 300.
    val (widerX, widerY) = PdfViewportMath.adjustScrollForViewportResize(
      oldViewportWidthPx = 600f,
      oldViewportHeightPx = 800f,
      newViewportWidthPx = 1400f,
      newViewportHeightPx = 800f,
      scrollX = nextX,
      scrollY = nextY,
      contentWidthPx = 2000f,
      contentHeightPx = 2600f,
    )
    assertEquals(300f, widerX, 0.1f)
    assertEquals(400f, widerY, 0.1f)
  }
}
