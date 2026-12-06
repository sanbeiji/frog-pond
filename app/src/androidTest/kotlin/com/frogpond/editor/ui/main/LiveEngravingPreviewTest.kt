package com.frogpond.editor.ui.main

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.test.platform.app.InstrumentationRegistry
import com.frogpond.compiler.LilyPondCompilerService
import com.frogpond.compiler.PdfPointAndClickParser
import com.frogpond.editor.MainActivity
import com.frogpond.editor.model.ScoreTemplate
import java.io.File
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/**
 * End-to-end instrumented test verifying that creating a Solo Instrument score (`fis8[ e]`) in
 * [MainActivity] and opening the Workspace compiles the score via real GNU LilyPond 2.24.4
 * (`-dbackend=cairo`), renders the zoomable sheet music PDF, and jumps the editor caret to the
 * exact line and column when tapping a real engraved notehead.
 */
class LiveEngravingPreviewTest {

  @get:Rule val composeTestRule = createAndroidComposeRule<MainActivity>()

  @Test
  fun selectingSoloInstrumentTemplate_compilesRendersZoomsAndJumpsCaretOnNoteheadTap() {
    // Expand starter templates if collapsed (when saved projects already exist on disk).
    if (
      composeTestRule
        .onAllNodesWithText(ScoreTemplate.SoloInstrument.instrumentationSummary)
        .fetchSemanticsNodes()
        .isEmpty()
    ) {
      composeTestRule.onNodeWithText("Starter templates").performClick()
    }
    // Match the starter template card uniquely via its instrumentation subtitle so repeated runs
    // with existing saved "Solo instrument" projects in FrogPondScores remain 100% idempotent.
    composeTestRule.onNodeWithText(ScoreTemplate.SoloInstrument.instrumentationSummary).performClick()
    // MVP Create score dialog lets the user confirm title/composer with live FrogPondScores/<slug> preview.
    composeTestRule.onNodeWithText("Create score").assertIsDisplayed().performClick()
    composeTestRule.onNodeWithText("Edit & preview score").performClick()

    // MVP UI hides Post-MVP AI & GitHub controls while exposing local Undo/Redo & + Add part controls.
    assertTrue(
      "Expected AI compose button hidden in MVP",
      composeTestRule.onAllNodesWithText("✨ AI compose").fetchSemanticsNodes().isEmpty(),
    )
    assertTrue(
      "Expected GitHub Commit button hidden in MVP",
      composeTestRule.onAllNodesWithText("Commit to GitHub").fetchSemanticsNodes().isEmpty(),
    )
    composeTestRule.onNodeWithContentDescription("Undo edit").assertIsDisplayed()
    composeTestRule.onNodeWithContentDescription("Redo edit").assertIsDisplayed()
    composeTestRule.onNodeWithText("+ Add part").assertIsDisplayed()

    // On compact screens, explicitly open the preview pane if it isn't already side-by-side.
    val expectedDesc = "Engraved sheet music PDF for ${ScoreTemplate.SoloInstrument.displayName}"
    if (
      composeTestRule.onAllNodesWithText("Sheet music", substring = true).fetchSemanticsNodes().isEmpty() &&
      composeTestRule.onAllNodesWithContentDescription("Compile and preview sheet music").fetchSemanticsNodes().isNotEmpty()
    ) {
      composeTestRule.onNodeWithContentDescription("Compile and preview sheet music").performClick()
    }

    composeTestRule.waitUntil(timeoutMillis = 25_000L) {
      composeTestRule
        .onAllNodesWithContentDescription(expectedDesc)
        .fetchSemanticsNodes()
        .isNotEmpty()
    }

    val pdfImageNode = composeTestRule.onNodeWithContentDescription(expectedDesc)
    pdfImageNode.assertIsDisplayed()

    val filesDir = InstrumentationRegistry.getInstrumentation().targetContext.filesDir
    val scoresRoot = File(filesDir, "FrogPondScores")
    val soloPdf = scoresRoot
      .walkTopDown()
      .filter { it.isFile && it.name.startsWith("solo-instrument") && it.name.endsWith(".pdf") }
      .maxByOrNull { it.lastModified() }

    assertNotNull("Expected compiled solo-instrument*.pdf under $scoresRoot", soloPdf)
    val pdfBytes = soloPdf!!.readBytes()
    assertTrue(
      "Expected real GNU LilyPond Emmentaler font embedded in ${soloPdf.name}",
      String(pdfBytes, Charsets.ISO_8859_1).contains("Emmentaler"),
    )

    val parsedNotes = PdfPointAndClickParser.parse(pdfBytes, soloPdf.parentFile!!)
    val fis8Note = parsedNotes.firstOrNull { it.pitchLabel == "fis8" && it.pageIndex == 0 }
    assertNotNull("Expected parsed fis8 Point-and-Click annotation in ${soloPdf.name}", fis8Note)

    // Tap the exact center of the real engraved `fis8` notehead using the unclipped page layout size!
    val fullPageSize = pdfImageNode.fetchSemanticsNode().size
    val centerNormX = fis8Note!!.normX + fis8Note.normW * 0.5f
    val centerNormY = fis8Note.normY + fis8Note.normH * 0.5f
    pdfImageNode.performTouchInput {
      click(Offset(x = fullPageSize.width * centerNormX, y = fullPageSize.height * centerNormY))
    }

    composeTestRule.waitUntil(timeoutMillis = 5_000L) {
      composeTestRule
        .onAllNodesWithText("Ln ${fis8Note.line}, Col ${fis8Note.column}", substring = true)
        .fetchSemanticsNodes()
        .isNotEmpty()
    }
    composeTestRule
      .onNodeWithText("Ln ${fis8Note.line}, Col ${fis8Note.column}", substring = true)
      .assertIsDisplayed()

    // Verify zoom controls (100% -> 125% -> 100%)
    if (composeTestRule.onAllNodesWithContentDescription("Zoom in PDF").fetchSemanticsNodes().isNotEmpty()) {
      composeTestRule.onNodeWithContentDescription("Zoom in PDF").performClick()
      composeTestRule.onNodeWithText("125%").assertIsDisplayed()
      composeTestRule.onNodeWithContentDescription("Reset PDF zoom").performClick()
      composeTestRule.onNodeWithText("100%").assertIsDisplayed()
    }

    assertTrue(
      "Expected Point-and-Click textedit:// URIs in ${soloPdf.name}",
      LilyPondCompilerService.extractTexteditUrisFromPdf(pdfBytes).isNotEmpty(),
    )
  }
}
