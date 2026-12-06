package com.frogpond.editor.ui.main

/**
 * Pure-Kotlin split-pane ratio math enforcing safe minimum pane widths (`260 dp`) and `[25%, 75%]`
 * bounds for the resizable Workspace divider.
 */
object WorkspaceSplitMath {
  const val MIN_RATIO = 0.25f
  const val MAX_RATIO = 0.75f
  const val DEFAULT_RATIO = 0.50f
  const val MIN_PANE_WIDTH_DP = 260f
  const val DIVIDER_WIDTH_DP = 20f

  fun clampSplitRatio(
    desiredRatio: Float,
    totalWidthDp: Float,
    dividerWidthDp: Float = DIVIDER_WIDTH_DP,
  ): Float {
    if (!desiredRatio.isFinite()) return DEFAULT_RATIO
    val usable = (totalWidthDp - dividerWidthDp).coerceAtLeast(1f)
    if (usable <= MIN_PANE_WIDTH_DP * 2f) {
      return DEFAULT_RATIO
    }
    val minAllowed = maxOf(MIN_RATIO, MIN_PANE_WIDTH_DP / usable)
    val maxAllowed = minOf(MAX_RATIO, 1f - MIN_PANE_WIDTH_DP / usable)
    return if (minAllowed >= maxAllowed) {
      DEFAULT_RATIO
    } else {
      desiredRatio.coerceIn(minAllowed, maxAllowed)
    }
  }

  fun applyDragDelta(
    currentRatio: Float,
    dragDeltaPx: Float,
    totalWidthPx: Float,
    totalWidthDp: Float,
    dividerWidthDp: Float = DIVIDER_WIDTH_DP,
  ): Float {
    val usablePx = totalWidthPx * ((totalWidthDp - dividerWidthDp).coerceAtLeast(1f) / totalWidthDp.coerceAtLeast(1f))
    if (!usablePx.isFinite() || usablePx <= 1f) {
      return clampSplitRatio(currentRatio, totalWidthDp, dividerWidthDp)
    }
    val nextRatio = currentRatio + (dragDeltaPx / usablePx)
    return clampSplitRatio(nextRatio, totalWidthDp, dividerWidthDp)
  }
}
