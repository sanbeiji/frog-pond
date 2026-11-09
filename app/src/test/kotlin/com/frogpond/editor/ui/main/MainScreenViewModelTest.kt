package com.frogpond.editor.ui.main

import com.frogpond.compiler.LilyPondCompilerService
import com.frogpond.editor.data.DataRepository
import com.frogpond.editor.data.DefaultDataRepository
import com.frogpond.editor.model.ScoreTemplate
import java.io.File
import java.nio.file.Files
import junit.framework.TestCase.assertEquals
import junit.framework.TestCase.assertFalse
import junit.framework.TestCase.assertNotNull
import junit.framework.TestCase.assertTrue
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.runTest
import org.junit.Test

class MainScreenViewModelTest {
  @Test
  fun uiState_initiallyLoading() = runTest {
    val viewModel = MainScreenViewModel(FakeMyModelRepository())
    assertEquals(viewModel.uiState.first(), MainScreenUiState.Loading)
  }

  @Test
  fun uiState_onItemSaved_isDisplayed() = runTest {
    val viewModel = MainScreenViewModel(FakeMyModelRepository())
    assertEquals(viewModel.uiState.first(), MainScreenUiState.Loading)
  }

  @Test
  fun starterTemplates_allSixTemplatesCompileWithZeroSyntaxErrors() {
    val repository = DefaultDataRepository()
    assertEquals(6, ScoreTemplate.entries.size)

    ScoreTemplate.entries.forEach { template ->
      val created = repository.createScoreFromTemplate(template)
      assertTrue(created.lilyPondSource.contains("\\version \"2.24.0\""))
      assertTrue(
        "Template ${template.displayName} should have zero syntax errors",
        created.diagnostics.isEmpty(),
      )
      assertFalse(
        "Template ${template.displayName} should extract Point-and-Click note boxes",
        created.interactiveNotes.isEmpty(),
      )
    }
  }

  @Test
  fun syntaxValidator_detectsUnmatchedBraces() {
    val diagnostics = DefaultDataRepository.validateLilyPondSyntax(
      fileName = "test.ly",
      source = "\\version \"2.24.0\"\n\\score { { c4 d e f }",
    )
    assertEquals(1, diagnostics.size)
    assertTrue(diagnostics.first().isError)
  }

  @Test
  fun nativeCairoCompiler_compilesAllSixStarterTemplatesUnderThreeSeconds() = runTest {
    val arch = System.getProperty("os.arch")?.lowercase().orEmpty()
    val abiDir = if (arch.contains("aarch64") || arch.contains("arm64")) "arm64-v8a" else "x86_64"
    val binary = listOf(
      File("../lilypond-compiler/src/main/jniLibs/$abiDir/liblilypond.so"),
      File("lilypond-compiler/src/main/jniLibs/$abiDir/liblilypond.so"),
    ).first { it.exists() }.apply { setExecutable(true) }

    val tempDir = Files.createTempDirectory("frogpond-templates-bench").toFile()
    try {
      val compilerService = LilyPondCompilerService(
        overrideNativeBinary = binary,
        overrideRootDir = tempDir,
      )
      val repository = DefaultDataRepository(compilerService = compilerService)

      ScoreTemplate.entries.forEach { template ->
        val created = repository.createScoreFromTemplate(template)
        val compiled = repository.compileScoreAsync(created.id, enablePointAndClick = true)
        assertNotNull(compiled)
        assertTrue(
          "Template ${template.displayName} had errors: ${compiled!!.diagnostics}",
          compiled.diagnostics.none { it.isError },
        )
        assertTrue(
          "Template ${template.displayName} compile took ${compiled.lastCompileDurationMs}ms (>= 3000ms)",
          compiled.lastCompileDurationMs < 3000L,
        )
        assertNotNull("Expected PDF output for ${template.displayName}", compiled.compiledPdfPath)
        assertNotNull("Expected MIDI output for ${template.displayName}", compiled.compiledMidiPath)
        assertTrue(File(compiled.compiledPdfPath!!).length() > 100L)
        assertTrue(File(compiled.compiledMidiPath!!).length() > 20L)
      }
    } finally {
      tempDir.deleteRecursively()
    }
  }
}

private class FakeMyModelRepository : DataRepository {
  override val data: Flow<List<String>> = flow { emit(listOf("Sample")) }
}
