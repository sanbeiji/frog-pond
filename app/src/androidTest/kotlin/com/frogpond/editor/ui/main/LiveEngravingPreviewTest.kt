package com.frogpond.editor.ui.main

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.platform.app.InstrumentationRegistry
import com.frogpond.compiler.LilyPondCompilerService
import com.frogpond.editor.MainActivity
import com.frogpond.editor.model.ScoreTemplate
import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/**
 * End-to-end instrumented test verifying that creating a Solo Instrument score (`fis8[ e]`) in
 * [MainActivity] and opening the Workspace compiles the score via real GNU LilyPond 2.24.4
 * (`-dbackend=cairo`) and renders the engraved sheet music PDF in [SheetMusicPreviewSupportingPane].
 */
class LiveEngravingPreviewTest {

  @get:Rule val composeTestRule = createAndroidComposeRule<MainActivity>()

  @Test
  fun selectingSoloInstrumentTemplate_compilesAndDisplaysRealLilyPondPdfPreview() {
    composeTestRule.onNodeWithText(ScoreTemplate.SoloInstrument.displayName).performClick()
    composeTestRule.onNodeWithText("Edit & Preview Score").performClick()

    // On compact screens, explicitly open the preview pane if it isn't already side-by-side.
    val expectedDesc = "Engraved Sheet Music PDF for ${ScoreTemplate.SoloInstrument.displayName}"
    if (
      composeTestRule.onAllNodesWithText("Sheet Music (", substring = true).fetchSemanticsNodes().isEmpty() &&
      composeTestRule.onAllNodesWithText("▶ Preview PDF & MIDI").fetchSemanticsNodes().isNotEmpty()
    ) {
      composeTestRule.onNodeWithText("▶ Preview PDF & MIDI").performClick()
    }

    composeTestRule.waitUntil(timeoutMillis = 25_000L) {
      composeTestRule
        .onAllNodesWithContentDescription(expectedDesc)
        .fetchSemanticsNodes()
        .isNotEmpty()
    }

    composeTestRule.onNodeWithContentDescription(expectedDesc).assertIsDisplayed()

    val filesDir = InstrumentationRegistry.getInstrumentation().targetContext.filesDir
    val scoresRoot = File(filesDir, "FrogPondScores")
    val soloPdf = scoresRoot
      .walkTopDown()
      .firstOrNull { it.isFile && it.name.startsWith("solo-instrument") && it.name.endsWith(".pdf") }

    assertTrue("Expected compiled solo-instrument*.pdf under $scoresRoot", soloPdf != null && soloPdf.length() > 10_000L)
    val pdfBytes = soloPdf!!.readBytes()
    assertTrue(
      "Expected real GNU LilyPond Emmentaler font embedded in ${soloPdf.name}",
      String(pdfBytes, Charsets.ISO_8859_1).contains("Emmentaler"),
    )
    assertTrue(
      "Expected Point-and-Click textedit:// URIs in ${soloPdf.name}",
      LilyPondCompilerService.extractTexteditUrisFromPdf(pdfBytes).isNotEmpty(),
    )
  }
}
