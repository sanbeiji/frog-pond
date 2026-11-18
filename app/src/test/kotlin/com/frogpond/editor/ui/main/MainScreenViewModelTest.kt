package com.frogpond.editor.ui.main

import com.frogpond.compiler.LilyPondCompilerService
import com.frogpond.editor.data.DefaultDataRepository
import com.frogpond.editor.data.ScoreStorage
import com.frogpond.editor.model.ScoreProject
import com.frogpond.editor.model.ScoreTemplate
import java.io.File
import java.nio.file.Files
import junit.framework.TestCase.assertEquals
import junit.framework.TestCase.assertFalse
import junit.framework.TestCase.assertNotNull
import junit.framework.TestCase.assertNull
import junit.framework.TestCase.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class MainScreenViewModelTest {
  private val dispatcher = StandardTestDispatcher()
  private lateinit var tempDir: File

  @Before
  fun setUp() {
    Dispatchers.setMain(dispatcher)
    tempDir = Files.createTempDirectory("frogpond-vm-test").toFile()
  }

  @After
  fun tearDown() {
    Dispatchers.resetMain()
    tempDir.deleteRecursively()
  }

  private fun viewModel(repository: DefaultDataRepository) = MainScreenViewModel(
    dataRepository = repository,
    defaultDispatcher = dispatcher,
    ioDispatcher = dispatcher,
    clock = { 1_234L },
  )

  private fun storedMainFile(score: ScoreProject) =
    File(tempDir, "${score.slug}/${score.mainFileName}")

  // ---- Templates & syntax analysis -------------------------------------------------------

  @Test
  fun starterTemplates_allSixHaveNoSyntaxErrorsAndExposeNotes() {
    val repository = DefaultDataRepository()
    assertEquals(6, ScoreTemplate.entries.size)

    ScoreTemplate.entries.forEach { template ->
      val created = repository.createScoreFromTemplate(template)
      assertTrue(created.lilyPondSource.contains("\\version \"2.24.0\""))
      assertFalse(
        "Template ${template.displayName} should expose Point-and-Click note boxes",
        created.interactiveNotes.isEmpty(),
      )

      repository.analyzeScore(created.id)
      val analyzed = repository.scores.value.first { it.id == created.id }
      assertTrue(
        "Template ${template.displayName} should have zero syntax diagnostics, got ${analyzed.diagnostics}",
        analyzed.diagnostics.isEmpty(),
      )
    }
  }

  @Test
  fun createScoreFromTemplate_generatesUniqueSlugsInsteadOfOverwriting() {
    val repository = DefaultDataRepository()
    val first = repository.createScoreFromTemplate(ScoreTemplate.Blank)
    val second = repository.createScoreFromTemplate(ScoreTemplate.Blank)
    val third = repository.createScoreFromTemplate(ScoreTemplate.Blank)

    assertEquals(3, setOf(first.slug, second.slug, third.slug).size)
    assertEquals(3, setOf(first.id, second.id, third.id).size)
  }

  @Test
  fun newScores_doNotClaimToBeCompiledOrSynced() {
    val created = DefaultDataRepository().createScoreFromTemplate(ScoreTemplate.SoloInstrument)
    assertEquals(0L, created.lastCompiledEpochMs)
    assertEquals(0L, created.lastCompileDurationMs)
    assertFalse(created.isSyncedToGitHub)
    assertNull(created.lastGitHubCommitSha)
  }

  @Test
  fun analyzeScore_keepsCompiledHitBoxesButFlagsNewErrors() {
    val repository = DefaultDataRepository()
    val created = repository.createScoreFromTemplate(ScoreTemplate.Blank)
    repository.updateScoreFile(created.id, created.mainFileName, "\\version \"2.24.0\"\n{ c4 d")
    repository.analyzeScore(created.id)

    val analyzed = repository.scores.value.first { it.id == created.id }
    assertEquals(1, analyzed.diagnostics.count { it.isError })
    assertEquals(2, analyzed.diagnostics.first { it.isError }.line)
  }

  @Test
  fun updateScoreFile_editsPartFilesAndIgnoresUnknownFiles() {
    val repository = DefaultDataRepository()
    val choral = repository.scores.value.first { it.partFiles.isNotEmpty() }
    val partName = choral.partFiles.keys.first()

    repository.updateScoreFile(choral.id, partName, "% edited part")
    repository.updateScoreFile(choral.id, "parts/does-not-exist.ly", "x")

    val updated = repository.scores.value.first { it.id == choral.id }
    assertEquals("% edited part", updated.partFiles[partName])
    assertFalse(updated.partFiles.containsKey("parts/does-not-exist.ly"))
    assertEquals(choral.externalRevision, updated.externalRevision)
  }

  @Test
  fun replaceScoreFile_bumpsExternalRevisionSoEditorsReload() {
    val repository = DefaultDataRepository()
    val created = repository.createScoreFromTemplate(ScoreTemplate.Blank)
    repository.replaceScoreFile(created.id, created.mainFileName, "% from AI")

    val updated = repository.scores.value.first { it.id == created.id }
    assertEquals("% from AI", updated.lilyPondSource)
    assertEquals(created.externalRevision + 1, updated.externalRevision)
  }

  // ---- Local storage ---------------------------------------------------------------------

  @Test
  fun storage_seedsStarterScoresOnceAndSurvivesRestart() {
    val first = DefaultDataRepository(storage = ScoreStorage(tempDir))
    val seeded = first.scores.value
    assertEquals(3, seeded.size)
    assertTrue(seeded.any { it.partFiles.isNotEmpty() })

    val reloaded = DefaultDataRepository(storage = ScoreStorage(tempDir)).scores.value
    assertEquals(seeded.map { it.id }.toSet(), reloaded.map { it.id }.toSet())
    val choral = reloaded.first { it.slug == "choral-prelude" }
    assertEquals(setOf("parts/soprano.ly", "parts/bass.ly"), choral.partFiles.keys)
  }

  @Test
  fun storage_doesNotReseedAfterTheUserRemovedEverything() {
    DefaultDataRepository(storage = ScoreStorage(tempDir))
    tempDir.listFiles { f -> f.isDirectory }!!.forEach { it.deleteRecursively() }

    assertTrue(DefaultDataRepository(storage = ScoreStorage(tempDir)).scores.value.isEmpty())
  }

  @Test
  fun persistScore_writesEditsAndPartsToDiskAndReloadsThem() {
    val repository = DefaultDataRepository(storage = ScoreStorage(tempDir))
    val created = repository.createScoreFromTemplate(ScoreTemplate.Blank, "My Étude")
    repository.updateScoreFile(created.id, created.mainFileName, "\\version \"2.24.0\"\n{ c'4 }")
    repository.persistScore(created.id)

    assertEquals("\\version \"2.24.0\"\n{ c'4 }", storedMainFile(created).readText())
    val reloaded = DefaultDataRepository(storage = ScoreStorage(tempDir)).scores.value
      .first { it.id == created.id }
    assertEquals("\\version \"2.24.0\"\n{ c'4 }", reloaded.lilyPondSource)
    assertEquals(ScoreTemplate.Blank, reloaded.template)
  }

  @Test
  fun storage_refusesPartPathsThatEscapeTheScoreFolder() {
    val storage = ScoreStorage(tempDir)
    val evil = ScoreProject(
      id = "evil",
      slug = "evil",
      title = "Evil",
      composer = "x",
      template = ScoreTemplate.Blank,
      mainFileName = "evil.ly",
      lilyPondSource = "{ }",
      partFiles = mapOf("../../escaped.ly" to "boom"),
    )

    assertThrows(IllegalArgumentException::class.java) { storage.save(evil) }
    assertFalse(File(tempDir.parentFile, "escaped.ly").exists())
  }

  @Test
  fun storage_refusesUnsafeSlugsAndMainFileNames() {
    val storage = ScoreStorage(tempDir)
    val base = ScoreProject("a", "ok-slug", "A", "x", ScoreTemplate.Blank, "ok.ly", "{ }")

    assertThrows(IllegalArgumentException::class.java) { storage.save(base.copy(slug = "../up")) }
    assertThrows(IllegalArgumentException::class.java) { storage.save(base.copy(mainFileName = "../x.ly")) }
  }

  // ---- ViewModel auto-save ---------------------------------------------------------------

  @Test
  fun typing_isAutoSavedOnlyAfterTheDebounceElapses() = runTest(dispatcher) {
    val repository = DefaultDataRepository(storage = ScoreStorage(tempDir))
    val vm = viewModel(repository)
    val score = repository.scores.value.first { it.slug == "romanza-solo-piano" }

    vm.updateSource(score.id, score.mainFileName, "% edit one")
    runCurrent()
    assertEquals(SaveStatus.Unsaved, vm.saveStatus.value)

    advanceTimeBy(MainScreenViewModel.SAVE_DEBOUNCE_MS - 1)
    runCurrent()
    assertFalse("Must not hit disk before the debounce", storedMainFile(score).readText() == "% edit one")

    advanceTimeBy(2)
    runCurrent()
    assertEquals("% edit one", storedMainFile(score).readText())
    assertEquals(SaveStatus.Saved(1_234L), vm.saveStatus.value)
  }

  @Test
  fun continuousTyping_isCoalescedIntoASingleSaveAfterThePause() = runTest(dispatcher) {
    val repository = DefaultDataRepository(storage = ScoreStorage(tempDir))
    val vm = viewModel(repository)
    val score = repository.scores.value.first { it.slug == "romanza-solo-piano" }

    listOf("a", "ab", "abc").forEach { text ->
      vm.updateSource(score.id, score.mainFileName, text)
      runCurrent()
      advanceTimeBy(MainScreenViewModel.SAVE_DEBOUNCE_MS - 100) // keep typing before the debounce fires
      runCurrent()
      assertFalse(storedMainFile(score).readText() == text)
    }

    advanceTimeBy(MainScreenViewModel.SAVE_DEBOUNCE_MS)
    runCurrent()
    assertEquals("abc", storedMainFile(score).readText())
  }

  @Test
  fun flushPendingSaves_writesImmediatelyWithoutWaitingForTheDebounce() = runTest(dispatcher) {
    val repository = DefaultDataRepository(storage = ScoreStorage(tempDir))
    val vm = viewModel(repository)
    val score = repository.scores.value.first { it.slug == "romanza-solo-piano" }

    vm.updateSource(score.id, score.mainFileName, "% flushed on pause")
    vm.flushPendingSaves()
    runCurrent()

    assertEquals("% flushed on pause", storedMainFile(score).readText())
    assertEquals(SaveStatus.Saved(1_234L), vm.saveStatus.value)
  }

  @Test
  fun typing_triggersDebouncedSyntaxAnalysis() = runTest(dispatcher) {
    val repository = DefaultDataRepository()
    val vm = viewModel(repository)
    val created = vm.createFromTemplate(ScoreTemplate.Blank)

    vm.updateSource(created.id, created.mainFileName, "\\version \"2.24.0\"\n{ c4")
    runCurrent()
    assertTrue(
      "Analysis must wait for a pause in typing",
      repository.scores.value.first { it.id == created.id }.diagnostics.isEmpty(),
    )

    advanceTimeBy(MainScreenViewModel.ANALYSIS_DEBOUNCE_MS + 1)
    runCurrent()
    assertTrue(repository.scores.value.first { it.id == created.id }.diagnostics.any { it.isError })
  }

  // ---- Native compiler integration -------------------------------------------------------

  @Test
  fun nativeCairoCompiler_compilesAllSixStarterTemplatesUnderThreeSeconds() = runTest {
    val osName = System.getProperty("os.name")?.lowercase().orEmpty()
    val arch = System.getProperty("os.arch")?.lowercase().orEmpty()
    val isArm64 = arch.contains("aarch64") || arch.contains("arm64")
    val fixtureRelPath = if (osName.contains("linux")) {
      val linuxDir = if (isArm64) "linux-arm64" else "linux-x86_64"
      "lilypond-compiler/src/test/fixtures/standin/$linuxDir/lilypond-standin"
    } else {
      "lilypond-compiler/src/test/fixtures/standin/lilypond-host-standin.py"
    }
    val binary = listOf(
      File("../$fixtureRelPath"),
      File(fixtureRelPath),
    ).first { it.exists() }.canonicalFile.apply { setExecutable(true) }

    val compilerService = LilyPondCompilerService(overrideNativeBinary = binary, overrideRootDir = tempDir)
    val repository = DefaultDataRepository(compilerService = compilerService)

    ScoreTemplate.entries.forEach { template ->
      val created = repository.createScoreFromTemplate(template)
      val compiled = repository.compileScore(created.id, enablePointAndClick = true)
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
  }
}
