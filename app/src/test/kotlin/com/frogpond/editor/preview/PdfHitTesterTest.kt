package com.frogpond.editor.preview

import com.frogpond.editor.model.ScoreNoteBox
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PdfHitTesterTest {

  @Test
  fun findNoteAtTap_prefersTightNoteheadOverOverlappingWideSlur() {
    val overarchingSlur = ScoreNoteBox(
      id = "slur-1",
      pitchLabel = "(",
      line = 12,
      column = 6,
      measureNumber = 1,
      fileName = "nocturne.ly",
      normX = 0.18f,
      normY = 0.08f,
      normW = 0.42f,
      normH = 0.04f,
      pageIndex = 0,
    )
    val noteheadUnderSlur = ScoreNoteBox(
      id = "note-fis8",
      pitchLabel = "fis8",
      line = 12,
      column = 18,
      measureNumber = 2,
      fileName = "nocturne.ly",
      normX = 0.29f,
      normY = 0.09f,
      normW = 0.011f,
      normH = 0.007f,
      pageIndex = 0,
    )
    val notes = listOf(overarchingSlur, noteheadUnderSlur)

    // Tap directly on the notehead (which is also inside the overarching slur's bounding box)
    val hitNote = PdfHitTester.findNoteAtTap(notes, pageIndex = 0, normTapX = 0.295f, normTapY = 0.093f)
    assertEquals("note-fis8", hitNote?.id)

    // Tap along the slur arc far from the notehead
    val hitSlur = PdfHitTester.findNoteAtTap(notes, pageIndex = 0, normTapX = 0.52f, normTapY = 0.085f)
    assertEquals("slur-1", hitSlur?.id)
  }

  @Test
  fun findNoteAtTap_isolatesPagesAndRejectsDistantMarginTaps() {
    val page0Note = ScoreNoteBox(
      id = "p0",
      pitchLabel = "c4",
      line = 5,
      column = 3,
      measureNumber = 1,
      normX = 0.20f,
      normY = 0.10f,
      normW = 0.012f,
      normH = 0.008f,
      pageIndex = 0,
    )
    val page1Note = ScoreNoteBox(
      id = "p1",
      pitchLabel = "g4",
      line = 25,
      column = 3,
      measureNumber = 9,
      normX = 0.20f,
      normY = 0.10f,
      normW = 0.012f,
      normH = 0.008f,
      pageIndex = 1,
    )
    val notes = listOf(page0Note, page1Note)

    assertEquals("p0", PdfHitTester.findNoteAtTap(notes, pageIndex = 0, normTapX = 0.205f, normTapY = 0.104f)?.id)
    assertEquals("p1", PdfHitTester.findNoteAtTap(notes, pageIndex = 1, normTapX = 0.205f, normTapY = 0.104f)?.id)
    assertNull(
      "Tapping blank bottom margin must not jump cursor",
      PdfHitTester.findNoteAtTap(notes, pageIndex = 0, normTapX = 0.50f, normTapY = 0.85f),
    )
  }

  @Test
  fun findNoteAtTap_resolvesWellUnder50MsLatencyBudget() {
    val densePageNotes = (0 until 250).map { idx ->
      ScoreNoteBox(
        id = "n-$idx",
        pitchLabel = "d8",
        line = 10 + idx / 16,
        column = 3 + (idx % 16) * 4,
        measureNumber = 1 + idx / 8,
        normX = 0.10f + (idx % 25) * 0.03f,
        normY = 0.08f + (idx / 25) * 0.08f,
        normW = 0.011f,
        normH = 0.007f,
        pageIndex = 0,
      )
    }

    val startNs = System.nanoTime()
    var lastHit: ScoreNoteBox? = null
    repeat(100) {
      lastHit = PdfHitTester.findNoteAtTap(densePageNotes, pageIndex = 0, normTapX = 0.405f, normTapY = 0.323f)
    }
    val avgMs = (System.nanoTime() - startNs) / 1_000_000.0 / 100.0
    assertTrue("Expected a hit on the dense page", lastHit != null)
    assertTrue("Single hit-test took $avgMs ms (budget < 50 ms)", avgMs < 50.0)
  }
}
