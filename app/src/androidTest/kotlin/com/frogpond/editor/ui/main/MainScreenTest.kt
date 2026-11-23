package com.frogpond.editor.ui.main

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.frogpond.editor.data.DefaultDataRepository
import com.frogpond.editor.model.ScoreTemplate
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test

/** UI tests for the Score Library ([ScoreLibraryListPane]). */
class MainScreenTest {

  @get:Rule val composeTestRule = createAndroidComposeRule<ComponentActivity>()

  private val scores = DefaultDataRepository().scores.value
  private val createdTemplates = mutableListOf<ScoreTemplate>()
  private val openedScoreIds = mutableListOf<String>()

  @Before
  fun setup() {
    composeTestRule.setContent {
      ScoreLibraryListPane(
        scores = scores,
        onSelectScoreDetail = {},
        onOpenWorkspace = { openedScoreIds += it },
        onCreateFromTemplate = { createdTemplates += it },
      )
    }
  }

  @Test
  fun libraryShowsEveryScoreTitle() {
    scores.forEach { composeTestRule.onNodeWithText(it.title).assertExists() }
  }

  @Test
  fun tappingAStarterTemplateRequestsANewScoreFromIt() {
    composeTestRule.onNodeWithText(ScoreTemplate.SoloPlusPiano.displayName).performClick()
    assertEquals(listOf(ScoreTemplate.SoloPlusPiano), createdTemplates)
  }

  @Test
  fun starterTemplatesCanBeHiddenAndShown() {
    composeTestRule.onNodeWithText(ScoreTemplate.Blank.displayName).assertExists()
    composeTestRule.onNodeWithText("Starter templates").performClick()
    composeTestRule.onNodeWithText(ScoreTemplate.Blank.displayName).assertDoesNotExist()
    composeTestRule.onNodeWithText("Starter templates").performClick()
    composeTestRule.onNodeWithText(ScoreTemplate.Blank.displayName).assertExists()
  }

  @Test
  fun localProjectsCanBeHiddenAndShown() {
    val firstScoreTitle = scores.first().title
    composeTestRule.onNodeWithText(firstScoreTitle).assertExists()
    composeTestRule.onNodeWithText("Local projects").performClick()
    composeTestRule.onNodeWithText(firstScoreTitle).assertDoesNotExist()
    composeTestRule.onNodeWithText("Local projects").performClick()
    composeTestRule.onNodeWithText(firstScoreTitle).assertExists()
  }
}
