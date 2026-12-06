package com.frogpond.editor.ui.main

import org.junit.Assert.assertEquals
import org.junit.Test

class WorkspaceSplitMathTest {

  @Test
  fun clampSplitRatio_enforcesTwentyFiveToSeventyFiveBoundsOnLargeTablet() {
    // On a 1280 dp wide tablet, 25% = 320 dp (> 260 dp min) so 25%..75% governs.
    assertEquals(0.25f, WorkspaceSplitMath.clampSplitRatio(0.05f, totalWidthDp = 1280f), 0.001f)
    assertEquals(0.75f, WorkspaceSplitMath.clampSplitRatio(0.95f, totalWidthDp = 1280f), 0.001f)
    assertEquals(0.62f, WorkspaceSplitMath.clampSplitRatio(0.62f, totalWidthDp = 1280f), 0.001f)
  }

  @Test
  fun clampSplitRatio_enforces260DpMinimumPaneWidthOnSmallerWideScreens() {
    // Total 660 dp - 20 dp divider = 640 dp usable -> minAllowed = 260 / 640 = 0.40625f
    val clampedLow = WorkspaceSplitMath.clampSplitRatio(0.25f, totalWidthDp = 660f)
    val clampedHigh = WorkspaceSplitMath.clampSplitRatio(0.75f, totalWidthDp = 660f)
    assertEquals(260f / 640f, clampedLow, 0.001f)
    assertEquals(1f - 260f / 640f, clampedHigh, 0.001f)
  }

  @Test
  fun clampSplitRatio_fallsBackToFiftyFiftyWhenTotalTooNarrowForTwo260DpPanes() {
    assertEquals(0.50f, WorkspaceSplitMath.clampSplitRatio(0.30f, totalWidthDp = 500f), 0.001f)
    assertEquals(0.50f, WorkspaceSplitMath.clampSplitRatio(Float.NaN, totalWidthDp = 1280f), 0.001f)
  }

  @Test
  fun applyDragDelta_movesRatioProportionallyAndClamps() {
    // 1220 dp total - 20 dp divider = 1200 dp usable; 260/1200 = 0.217 < 0.25 so 0.75 governs.
    val next = WorkspaceSplitMath.applyDragDelta(
      currentRatio = 0.50f,
      dragDeltaPx = 120f,
      totalWidthPx = 1220f,
      totalWidthDp = 1220f,
    )
    assertEquals(0.60f, next, 0.002f)

    val clampedMax = WorkspaceSplitMath.applyDragDelta(
      currentRatio = 0.70f,
      dragDeltaPx = 400f,
      totalWidthPx = 1220f,
      totalWidthDp = 1220f,
    )
    assertEquals(0.75f, clampedMax, 0.001f)
  }
}
