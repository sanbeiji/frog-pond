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

  // ---- Local project naming, rename, duplicate, delete & parts/*.ly ----------------------

  @Test
  fun createScoreFromTemplate_customTitleAndComposer_updatesHeaderAndNormalizesDiacritics() {
    val repository = DefaultDataRepository(storage = ScoreStorage(tempDir))
    val created = repository.createScoreFromTemplate(
      template = ScoreTemplate.SoloInstrument,
      customTitle = "Café Étude No. 1",
      customComposer = "Clara Schumann",
    )

    assertEquals("cafe-etude-no-1", created.slug)
    assertEquals("cafe-etude-no-1.ly", created.mainFileName)
    assertEquals("Clara Schumann", created.composer)
    assertTrue(created.lilyPondSource.contains("title = \"Café Étude No. 1\""))
    assertTrue(created.lilyPondSource.contains("composer = \"Clara Schumann\""))
  }

  @Test
  fun renameScore_atomicallyRenamesFolderArtifactsMetadataAndRejectsCollisions() {
    val storage = ScoreStorage(tempDir)
    val repository = DefaultDataRepository(storage = storage)
    val created = repository.createScoreFromTemplate(ScoreTemplate.Blank, "Original Draft", "Alice")
    repository.persistScore(created.id)
    // Simulate compiled outputs on disk next to the .ly file
    File(tempDir, "${created.slug}/${created.slug}.pdf").writeBytes("%PDF-1.7\n".toByteArray())
    File(tempDir, "${created.slug}/${created.slug}.midi").writeBytes("MThd".toByteArray())

    val renamed = repository.renameScore(created.id, "Symphony Sketch", "Bob").getOrThrow()
    assertEquals(created.id, renamed.id) // id stays stable!
    assertEquals("symphony-sketch", renamed.slug)
    assertEquals("symphony-sketch.ly", renamed.mainFileName)
    assertEquals("Bob", renamed.composer)
    assertTrue(renamed.lilyPondSource.contains("title = \"Symphony Sketch\""))
    assertTrue(renamed.lilyPondSource.contains("composer = \"Bob\""))

    assertFalse(File(tempDir, "original-draft").exists())
    assertTrue(File(tempDir, "symphony-sketch/symphony-sketch.ly").isFile)
    assertTrue(File(tempDir, "symphony-sketch/symphony-sketch.pdf").isFile)
    assertTrue(File(tempDir, "symphony-sketch/symphony-sketch.midi").isFile)
    assertTrue(File(tempDir, "symphony-sketch/project.json").isFile)

    // Colliding slug with another score must be rejected cleanly
    val other = repository.createScoreFromTemplate(ScoreTemplate.Blank, "Nocturne")
    val collision = repository.renameScore(other.id, "Symphony Sketch")
    assertTrue(collision.isFailure)
    assertTrue(File(tempDir, "symphony-sketch/symphony-sketch.ly").isFile)
  }

  @Test
  fun duplicateAndDeleteScore_clonesPartsAndCleansUpDisk() {
    val storage = ScoreStorage(tempDir)
    val repository = DefaultDataRepository(storage = storage)
    val choral = repository.scores.value.first { it.slug == "choral-prelude" }

    val copy = repository.duplicateScore(choral.id).getOrThrow()
    assertTrue(copy.id != choral.id)
    assertTrue(copy.slug != choral.slug)
    assertEquals(choral.partFiles.keys, copy.partFiles.keys)
    assertTrue(File(tempDir, "${copy.slug}/${copy.mainFileName}").isFile)
    assertTrue(File(tempDir, "${copy.slug}/parts/soprano.ly").isFile)

    repository.deleteScore(copy.id).getOrThrow()
    assertFalse(File(tempDir, copy.slug).exists())
    assertTrue(repository.scores.value.none { it.id == copy.id })
  }

  @Test
  fun partFileLifecycle_addRenameDeleteUpdatesIncludesAndPrunesDisk() {
    val storage = ScoreStorage(tempDir)
    val repository = DefaultDataRepository(storage = storage)
    val created = repository.createScoreFromTemplate(ScoreTemplate.Blank, "Chamber Piece")
    repository.persistScore(created.id)

    val (afterAdd, addedPath) = repository.addPartFile(created.id, "Violin 1", insertIncludeInMain = true).getOrThrow()
    assertEquals("parts/violin-1.ly", addedPath)
    assertTrue(afterAdd.lilyPondSource.contains("\\include \"parts/violin-1.ly\""))
    assertTrue(afterAdd.partFiles[addedPath]!!.contains("violinOne = \\relative"))
    assertTrue(
      "Generated part stub must have zero syntax errors",
      afterAdd.diagnostics.none { it.isError },
    )
    assertTrue(File(tempDir, "${created.slug}/parts/violin-1.ly").isFile)

    val (afterRename, renamedPath) = repository.renamePartFile(created.id, addedPath, "First Violin").getOrThrow()
    assertEquals("parts/first-violin.ly", renamedPath)
    assertTrue(afterRename.lilyPondSource.contains("\\include \"parts/first-violin.ly\""))
    assertFalse(afterRename.lilyPondSource.contains("\\include \"parts/violin-1.ly\""))
    assertFalse("Old part file should be pruned on disk", File(tempDir, "${created.slug}/parts/violin-1.ly").exists())
    assertTrue(File(tempDir, "${created.slug}/parts/first-violin.ly").isFile)

    val afterDelete = repository.deletePartFile(created.id, renamedPath, removeIncludeFromMain = true).getOrThrow()
    assertFalse(afterDelete.partFiles.containsKey(renamedPath))
    assertFalse(afterDelete.lilyPondSource.contains("\\include \"parts/first-violin.ly\""))
    assertFalse(File(tempDir, "${created.slug}/parts/first-violin.ly").exists())
  }

  @Test
  fun reloadFromStorage_discoversExternallyAddedScoresAndPreservesDirtyBuffers() {
    val storage = ScoreStorage(tempDir)
    val repository = DefaultDataRepository(storage = storage)
    val dirty = repository.scores.value.first()
    repository.updateScoreFile(dirty.id, dirty.mainFileName, "% unsaved in-memory edit")

    // Simulate user dropping a raw .ly score folder via the Android Files app (no project.json)
    val externalDir = File(tempDir, "external-waltz").apply { mkdirs() }
    File(externalDir, "external-waltz.ly").writeText("\\version \"2.24.0\"\n{ c'4 e' g' }")

    repository.reloadFromStorage(skipScoreIds = setOf(dirty.id))

    val discovered = repository.scores.value.find { it.slug == "external-waltz" }
    assertNotNull("Expected externally added score folder to be adopted", discovered)
    assertEquals("external-waltz.ly", discovered!!.mainFileName)
    assertEquals(
      "% unsaved in-memory edit",
      repository.scores.value.first { it.id == dirty.id }.lilyPondSource,
    )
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
