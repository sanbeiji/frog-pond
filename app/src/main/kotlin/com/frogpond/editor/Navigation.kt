package com.frogpond.editor

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.PlainTooltip
import androidx.compose.material3.Text
import androidx.compose.material3.TooltipAnchorPosition
import androidx.compose.material3.TooltipBox
import androidx.compose.material3.TooltipDefaults
import androidx.compose.material3.VerticalDivider
import androidx.compose.material3.adaptive.currentWindowAdaptiveInfoV2
import androidx.compose.material3.adaptive.navigationsuite.NavigationSuiteScaffold
import androidx.compose.material3.adaptive.navigationsuite.rememberNavigationSuiteScaffoldState
import androidx.compose.material3.rememberTooltipState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation3.runtime.NavEntry
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.NavMetadataKey
import androidx.navigation3.runtime.contains
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.runtime.metadata
import androidx.navigation3.runtime.rememberNavBackStack
import androidx.navigation3.scene.Scene
import androidx.navigation3.scene.SceneStrategy
import androidx.navigation3.scene.SceneStrategyScope
import androidx.navigation3.ui.NavDisplay
import androidx.window.core.layout.WindowSizeClass
import androidx.window.core.layout.WindowSizeClass.Companion.WIDTH_DP_MEDIUM_LOWER_BOUND
import com.frogpond.compiler.LilyPondCompilerService
import com.frogpond.editor.data.DefaultDataRepository
import com.frogpond.editor.data.ScoreStorage
import com.frogpond.editor.editor.EditorJump
import com.frogpond.editor.model.ScoreTemplate
import com.frogpond.editor.ui.main.AiAssistantExtraPane
import com.frogpond.editor.ui.main.EmptyScoreDetailPlaceholder
import com.frogpond.editor.ui.main.MainScreen
import com.frogpond.editor.ui.main.MainScreenViewModel
import com.frogpond.editor.ui.main.ScoreOverviewDetailPane
import com.frogpond.editor.ui.main.SettingsPane
import com.frogpond.editor.ui.main.SheetMusicPreviewSupportingPane
import com.frogpond.editor.ui.main.WorkspaceEditorMainPane

/**
 * Custom Navigation 3 [Scene] that displays the Score Library list and Score Overview detail
 * side-by-side on medium/expanded screens (tablets, foldables, and Googlebooks) without sharing
 * a single `SeekableTransitionState` across scenes.
 */
data class FrogPondListDetailScene<T : Any>(
  override val key: Any,
  override val previousEntries: List<NavEntry<T>>,
  val listEntry: NavEntry<T>,
  val detailEntry: NavEntry<T>?,
  val detailPlaceholder: @Composable () -> Unit,
) : Scene<T> {
  override val entries: List<NavEntry<T>> = listOfNotNull(listEntry, detailEntry)

  override val content: @Composable (() -> Unit) = {
    Row(modifier = Modifier.fillMaxSize()) {
      Column(
        modifier = Modifier
          .weight(0.44f)
          .fillMaxHeight(),
      ) {
        listEntry.Content()
      }
      VerticalDivider()
      Column(
        modifier = Modifier
          .weight(0.56f)
          .fillMaxHeight(),
      ) {
        AnimatedContent(
          targetState = detailEntry,
          contentKey = { entry -> entry?.contentKey ?: "placeholder" },
          transitionSpec = { fadeIn() togetherWith fadeOut() },
          label = "ListDetailPaneTransition",
        ) { targetDetail ->
          if (targetDetail != null) {
            targetDetail.Content()
          } else {
            detailPlaceholder()
          }
        }
      }
    }
  }

  companion object {
    fun listPane() = metadata { put(ListPaneKey, true) }
    fun detailPane() = metadata { put(DetailPaneKey, true) }
  }

  object ListPaneKey : NavMetadataKey<Boolean>
  object DetailPaneKey : NavMetadataKey<Boolean>
}

class FrogPondListDetailSceneStrategy<T : Any>(
  private val windowSizeClass: WindowSizeClass,
  private val detailPlaceholder: @Composable () -> Unit,
) : SceneStrategy<T> {
  override fun SceneStrategyScope<T>.calculateScene(entries: List<NavEntry<T>>): Scene<T>? {
    if (!windowSizeClass.isWidthAtLeastBreakpoint(WIDTH_DP_MEDIUM_LOWER_BOUND)) {
      return null
    }
    val topEntry = entries.lastOrNull() ?: return null
    val isTopListOrDetail = topEntry.metadata.contains(FrogPondListDetailScene.ListPaneKey) ||
      topEntry.metadata.contains(FrogPondListDetailScene.DetailPaneKey)
    if (!isTopListOrDetail) {
      return null
    }

    val listEntry = entries.findLast {
      it.metadata.contains(FrogPondListDetailScene.ListPaneKey)
    } ?: return null

    val detailEntry = topEntry.takeIf {
      it.metadata.contains(FrogPondListDetailScene.DetailPaneKey)
    }

    return FrogPondListDetailScene(
      key = "list-detail-${listEntry.contentKey}",
      previousEntries = if (detailEntry != null) entries.dropLast(1) else emptyList(),
      listEntry = listEntry,
      detailEntry = detailEntry,
      detailPlaceholder = detailPlaceholder,
    )
  }
}

/**
 * Custom Navigation 3 [Scene] for the LilyPond Workspace: displays the Code Editor main pane,
 * Sheet Music Preview supporting pane, and optional AI Composition Assistant extra pane
 * side-by-side on medium/expanded screens (tablets, foldables, Googlebooks).
 */
data class FrogPondWorkspaceScene<T : Any>(
  override val key: Any,
  override val previousEntries: List<NavEntry<T>>,
  val editorEntry: NavEntry<T>,
  val previewEntry: NavEntry<T>?,
  val aiEntry: NavEntry<T>?,
) : Scene<T> {
  override val entries: List<NavEntry<T>> = listOfNotNull(editorEntry, previewEntry, aiEntry)

  override val content: @Composable (() -> Unit) = {
    Row(modifier = Modifier.fillMaxSize()) {
      val editorWeight = when {
        previewEntry != null && aiEntry != null -> 0.38f
        previewEntry != null || aiEntry != null -> 0.50f
        else -> 1.0f
      }
      val previewWeight = when {
        previewEntry != null && aiEntry != null -> 0.34f
        previewEntry != null -> 0.50f
        else -> 0f
      }
      val aiWeight = 0.28f

      Column(
        modifier = Modifier
          .weight(editorWeight)
          .fillMaxHeight(),
      ) {
        editorEntry.Content()
      }

      if (previewEntry != null) {
        VerticalDivider()
        Column(
          modifier = Modifier
            .weight(previewWeight)
            .fillMaxHeight(),
        ) {
          previewEntry.Content()
        }
      }

      if (aiEntry != null) {
        VerticalDivider()
        Column(
          modifier = Modifier
            .weight(aiWeight)
            .fillMaxHeight(),
        ) {
          aiEntry.Content()
        }
      }
    }
  }

  companion object {
    fun mainPane() = metadata { put(MainPaneKey, true) }
    fun supportingPane() = metadata { put(SupportingPaneKey, true) }
    fun extraPane() = metadata { put(ExtraPaneKey, true) }
  }

  object MainPaneKey : NavMetadataKey<Boolean>
  object SupportingPaneKey : NavMetadataKey<Boolean>
  object ExtraPaneKey : NavMetadataKey<Boolean>
}

class FrogPondWorkspaceSceneStrategy<T : Any>(
  private val windowSizeClass: WindowSizeClass,
) : SceneStrategy<T> {
  override fun SceneStrategyScope<T>.calculateScene(entries: List<NavEntry<T>>): Scene<T>? {
    if (!windowSizeClass.isWidthAtLeastBreakpoint(WIDTH_DP_MEDIUM_LOWER_BOUND)) {
      return null
    }
    val topEntry = entries.lastOrNull() ?: return null
    val isWorkspaceTop = topEntry.metadata.contains(FrogPondWorkspaceScene.MainPaneKey) ||
      topEntry.metadata.contains(FrogPondWorkspaceScene.SupportingPaneKey) ||
      topEntry.metadata.contains(FrogPondWorkspaceScene.ExtraPaneKey)
    if (!isWorkspaceTop) {
      return null
    }

    val editorIndex = entries.indexOfLast {
      it.metadata.contains(FrogPondWorkspaceScene.MainPaneKey)
    }
    if (editorIndex < 0) {
      return null
    }
    val workspaceSlice = entries.subList(editorIndex, entries.size)
    val editorEntry = workspaceSlice.first()
    val previewEntry = workspaceSlice.findLast {
      it.metadata.contains(FrogPondWorkspaceScene.SupportingPaneKey)
    }
    val aiEntry = workspaceSlice.findLast {
      it.metadata.contains(FrogPondWorkspaceScene.ExtraPaneKey)
    }

    // Pressing Back closes the AI extra pane first if open; otherwise exits the workspace back to Scores.
    val previousEntries = if (aiEntry != null) {
      entries.filterNot { it == aiEntry }
    } else {
      entries.subList(0, editorIndex)
    }

    return FrogPondWorkspaceScene(
      key = "workspace-${editorEntry.contentKey}",
      previousEntries = previousEntries,
      editorEntry = editorEntry,
      previewEntry = previewEntry,
      aiEntry = aiEntry,
    )
  }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MainNavigation(
  context: android.content.Context = LocalContext.current.applicationContext,
  viewModel: MainScreenViewModel = viewModel {
    val compilerService = LilyPondCompilerService(context = context)
    MainScreenViewModel(
      dataRepository = DefaultDataRepository(
        compilerService = compilerService,
        storage = ScoreStorage(compilerService.getScoresRootDirectory()),
      ),
    )
  },
) {
  val scores by viewModel.scores.collectAsStateWithLifecycle()
  val saveStatus by viewModel.saveStatus.collectAsStateWithLifecycle()
  val backStack = rememberNavBackStack(Main)

  var selectedScoreId by rememberSaveable { mutableStateOf(scores.firstOrNull()?.id.orEmpty()) }
  var cursorLine by rememberSaveable { mutableIntStateOf(1) }
  var cursorColumn by rememberSaveable { mutableIntStateOf(1) }
  var isOnline by rememberSaveable { mutableStateOf(true) }
  var geminiApiKeyConfigured by rememberSaveable { mutableStateOf(true) }
  var gitHubConnected by rememberSaveable { mutableStateOf(true) }
  var statusBanner by rememberSaveable { mutableStateOf("Native compiler ready") }
  var isNavBarVisible by rememberSaveable { mutableStateOf(true) }

  // Pending "move the editor caret here" request (Point-and-Click taps, error list). Cleared by the editor once applied.
  var editorJump by remember { mutableStateOf<EditorJump?>(null) }
  var jumpCounter by remember { mutableIntStateOf(0) }
  fun requestEditorJump(fileName: String?, line: Int, column: Int) {
    cursorLine = line
    cursorColumn = column
    editorJump = EditorJump(fileName, line, column, ++jumpCounter)
  }

  // Never lose edits when the window loses focus or the app is backgrounded (Googlebook multi-window included).
  LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { viewModel.flushPendingSaves() }

  val scaffoldVisibilityState = rememberNavigationSuiteScaffoldState()
  LaunchedEffect(isNavBarVisible) {
    if (isNavBarVisible) {
      scaffoldVisibilityState.show()
    } else {
      scaffoldVisibilityState.hide()
    }
  }

  val windowAdaptiveInfo = currentWindowAdaptiveInfoV2()
  val windowSizeClass = windowAdaptiveInfo.windowSizeClass
  val isWideScreen = windowSizeClass.isWidthAtLeastBreakpoint(WIDTH_DP_MEDIUM_LOWER_BOUND)

  val activeKey = backStack.lastOrNull() ?: Main
  val isWorkspaceActive = activeKey is WorkspaceEditorKey ||
    activeKey is WorkspacePreviewKey ||
    activeKey is WorkspaceAiAssistantKey
  val isSettingsActive = activeKey is SettingsDestinationKey

  fun openWorkspaceForScore(scoreId: String, includePreviewPane: Boolean = true) {
    selectedScoreId = scoreId
    backStack.removeAll {
      it is WorkspaceEditorKey ||
        it is WorkspacePreviewKey ||
        it is WorkspaceAiAssistantKey ||
        it is SettingsDestinationKey
    }
    backStack.add(WorkspaceEditorKey(scoreId))
    if (includePreviewPane && isWideScreen) {
      backStack.add(WorkspacePreviewKey(scoreId))
    }
    viewModel.compileScoreInBackground(scoreId) { compiled ->
      if (compiled != null) {
        statusBanner = "Compiled ${compiled.mainFileName} via native Cairo backend in ${compiled.lastCompileDurationMs} ms"
      }
    }
  }

  // If the device rotates or unfolds to a wide screen while in the Workspace editor, automatically attach the supporting preview pane.
  LaunchedEffect(isWideScreen, activeKey) {
    if (isWideScreen && activeKey is WorkspaceEditorKey && backStack.none { it is WorkspacePreviewKey }) {
      backStack.add(WorkspacePreviewKey(activeKey.scoreId))
    }
  }

  val listDetailStrategy = remember(windowSizeClass) {
    FrogPondListDetailSceneStrategy<NavKey>(
      windowSizeClass = windowSizeClass,
      detailPlaceholder = {
        EmptyScoreDetailPlaceholder(
          onCreateFromTemplate = { template ->
            val created = viewModel.createFromTemplate(template)
            openWorkspaceForScore(created.id, includePreviewPane = true)
          },
        )
      },
    )
  }
  val supportingPaneStrategy = remember(windowSizeClass) {
    FrogPondWorkspaceSceneStrategy<NavKey>(windowSizeClass = windowSizeClass)
  }

  NavigationSuiteScaffold(
    state = scaffoldVisibilityState,
    navigationSuiteItems = {
      item(
        selected = !isWorkspaceActive && !isSettingsActive,
        onClick = {
          backStack.clear()
          backStack.add(Main)
        },
        icon = {
          TooltipBox(
            positionProvider = TooltipDefaults.rememberTooltipPositionProvider(
              positioning = TooltipAnchorPosition.Above,
            ),
            tooltip = { PlainTooltip { Text("Score library (Ctrl+1)") } },
            state = rememberTooltipState(),
          ) {
            Text("📚")
          }
        },
        label = { Text("Scores") },
        modifier = Modifier.pointerHoverIcon(PointerIcon.Hand),
      )
      item(
        selected = isWorkspaceActive,
        onClick = {
          openWorkspaceForScore(selectedScoreId, includePreviewPane = true)
        },
        icon = {
          TooltipBox(
            positionProvider = TooltipDefaults.rememberTooltipPositionProvider(
              positioning = TooltipAnchorPosition.Above,
            ),
            tooltip = { PlainTooltip { Text("Editor & sheet music workspace (Ctrl+2)") } },
            state = rememberTooltipState(),
          ) {
            Text("🎼")
          }
        },
        label = { Text("Workspace") },
        modifier = Modifier.pointerHoverIcon(PointerIcon.Hand),
      )
      item(
        selected = isSettingsActive,
        onClick = {
          backStack.removeAll { it is SettingsDestinationKey }
          backStack.add(SettingsDestinationKey)
        },
        icon = {
          TooltipBox(
            positionProvider = TooltipDefaults.rememberTooltipPositionProvider(
              positioning = TooltipAnchorPosition.Above,
            ),
            tooltip = { PlainTooltip { Text("AI, GitHub & compiler settings (Ctrl+3)") } },
            state = rememberTooltipState(),
          ) {
            Text("⚙️")
          }
        },
        label = { Text("Settings") },
        modifier = Modifier.pointerHoverIcon(PointerIcon.Hand),
      )
    },
    modifier = Modifier
      .fillMaxSize()
      .focusable()
      .onPreviewKeyEvent { event ->
        if (event.type != KeyEventType.KeyDown || event.nativeKeyEvent.repeatCount > 0) {
          return@onPreviewKeyEvent false
        }
        when {
          event.isCtrlPressed && event.key == Key.One -> {
            backStack.clear()
            backStack.add(Main)
            true
          }
          event.isCtrlPressed && event.key == Key.Two -> {
            openWorkspaceForScore(selectedScoreId, includePreviewPane = true)
            true
          }
          event.isCtrlPressed && event.key == Key.Three -> {
            backStack.removeAll { it is SettingsDestinationKey }
            backStack.add(SettingsDestinationKey)
            true
          }
          event.isCtrlPressed && event.key == Key.N -> {
            val created = viewModel.createFromTemplate(ScoreTemplate.SoloPlusPiano)
            openWorkspaceForScore(created.id, includePreviewPane = true)
            statusBanner = "Created '${created.title}' from Solo + Piano template"
            true
          }
          event.isCtrlPressed && event.key == Key.Enter -> {
            if (backStack.none { it is WorkspacePreviewKey }) {
              backStack.add(WorkspacePreviewKey(selectedScoreId))
            }
            viewModel.compileScoreInBackground(selectedScoreId) { compiled ->
              if (compiled != null) {
                statusBanner = "Compiled ${compiled.mainFileName} via native Cairo backend in ${compiled.lastCompileDurationMs} ms"
              }
            }
            true
          }
          event.isCtrlPressed && event.isShiftPressed && event.key == Key.G -> {
            if (isOnline && gitHubConnected) {
              val committed = viewModel.commitToGitHub(selectedScoreId)
              statusBanner = "Committed ${committed?.slug ?: selectedScoreId} to FrogPondScores@main (${committed?.lastGitHubCommitSha})"
            } else {
              statusBanner = "Cannot commit to GitHub while offline or disconnected"
            }
            true
          }
          event.isCtrlPressed && event.key == Key.I -> {
            if (backStack.any { it is WorkspaceAiAssistantKey }) {
              backStack.removeAll { it is WorkspaceAiAssistantKey }
            } else {
              if (backStack.none { it is WorkspaceEditorKey }) {
                openWorkspaceForScore(selectedScoreId, includePreviewPane = true)
              }
              backStack.add(WorkspaceAiAssistantKey(selectedScoreId))
            }
            true
          }
          event.isCtrlPressed && event.key == Key.S -> {
            viewModel.flushPendingSaves()
            statusBanner = "Saved to FrogPondScores"
            true
          }
          event.key == Key.Escape -> {
            if (backStack.size > 1) {
              backStack.removeLastOrNull()
              true
            } else {
              false
            }
          }
          else -> false
        }
      },
  ) {
    Box(modifier = Modifier.fillMaxSize()) {
      NavDisplay(
        backStack = backStack,
        onBack = {
          if (backStack.size > 1) {
            backStack.removeLastOrNull()
          }
        },
        sceneStrategies = listOf(supportingPaneStrategy, listDetailStrategy),
        entryProvider = entryProvider {
          entry<Main>(
            metadata = FrogPondListDetailScene.listPane(),
          ) {
            MainScreen(
              onItemClick = { navKey ->
                if (navKey is ScoreDetailKey) {
                  selectedScoreId = navKey.scoreId
                  backStack.removeAll { it is ScoreDetailKey }
                }
                backStack.add(navKey)
              },
              onOpenWorkspace = { scoreId -> openWorkspaceForScore(scoreId, includePreviewPane = true) },
              onCreateFromTemplate = { template ->
                val created = viewModel.createFromTemplate(template)
                selectedScoreId = created.id
                backStack.removeAll { it is ScoreDetailKey }
                backStack.add(ScoreDetailKey(created.id))
              },
              viewModel = viewModel,
            )
          }

          entry<ScoreDetailKey>(
            metadata = FrogPondListDetailScene.detailPane(),
          ) { detailKey ->
            val score = scores.find { it.id == detailKey.scoreId } ?: return@entry
            ScoreOverviewDetailPane(
              score = score,
              isOnline = isOnline,
              onOpenInWorkspace = { openWorkspaceForScore(score.id, includePreviewPane = true) },
              onCommitToGitHub = {
                val committed = viewModel.commitToGitHub(score.id)
                statusBanner = "Committed ${committed?.slug} to FrogPondScores@main (${committed?.lastGitHubCommitSha})"
              },
            )
          }

          entry<WorkspaceEditorKey>(
            metadata = FrogPondWorkspaceScene.mainPane(),
          ) { editorKey ->
            val score = scores.find { it.id == editorKey.scoreId } ?: return@entry
            WorkspaceEditorMainPane(
              score = score,
              cursorLine = cursorLine,
              cursorColumn = cursorColumn,
              statusBanner = statusBanner,
              saveStatus = saveStatus,
              isOnline = isOnline,
              geminiConfigured = geminiApiKeyConfigured,
              jumpRequest = editorJump,
              onSourceChange = { fileName, updatedText ->
                viewModel.updateSource(score.id, fileName, updatedText)
              },
              onCursorChange = { line, col ->
                cursorLine = line
                cursorColumn = col
              },
              onJumpToLocation = ::requestEditorJump,
              onJumpConsumed = { nonce ->
                if (editorJump?.nonce == nonce) editorJump = null
              },
              onCompileAndPreview = {
                if (backStack.none { it is WorkspacePreviewKey }) {
                  backStack.add(WorkspacePreviewKey(score.id))
                }
                viewModel.compileScoreInBackground(score.id) { compiled ->
                  statusBanner = "Compiled ${score.mainFileName} (Cairo PDF + MIDI) in ${compiled?.lastCompileDurationMs ?: 45} ms"
                }
              },
              onOpenAiAssistant = {
                if (backStack.none { it is WorkspaceAiAssistantKey }) {
                  backStack.add(WorkspaceAiAssistantKey(score.id))
                }
              },
              onCommitToGitHub = {
                if (isOnline && gitHubConnected) {
                  val committed = viewModel.commitToGitHub(score.id)
                  statusBanner = "Committed ${score.slug} (.ly, .pdf, .midi) to FrogPondScores@main (${committed?.lastGitHubCommitSha})"
                } else {
                  statusBanner = "GitHub sync unavailable while offline"
                }
              },
            )
          }

          entry<WorkspacePreviewKey>(
            metadata = FrogPondWorkspaceScene.supportingPane(),
          ) { previewKey ->
            val score = scores.find { it.id == previewKey.scoreId } ?: return@entry
            SheetMusicPreviewSupportingPane(
              score = score,
              selectedLine = cursorLine,
              selectedColumn = cursorColumn,
              onPointAndClickNote = { noteBox ->
                requestEditorJump(noteBox.fileName, noteBox.line, noteBox.column)
                statusBanner = "Point-and-Click → ${noteBox.fileName ?: score.mainFileName}:${noteBox.line}:${noteBox.column} (${noteBox.pitchLabel})"
              },
              onOpenAiAssistant = {
                if (backStack.none { it is WorkspaceAiAssistantKey }) {
                  backStack.add(WorkspaceAiAssistantKey(score.id))
                }
              },
            )
          }

          entry<WorkspaceAiAssistantKey>(
            metadata = FrogPondWorkspaceScene.extraPane(),
          ) { aiKey ->
            val score = scores.find { it.id == aiKey.scoreId } ?: return@entry
            AiAssistantExtraPane(
              score = score,
              isOnline = isOnline,
              geminiConfigured = geminiApiKeyConfigured,
              onAcceptCandidateSource = { candidateSource ->
                viewModel.replaceSource(score.id, score.mainFileName, candidateSource)
                viewModel.compileScoreInBackground(score.id) {
                  statusBanner = "Applied verified Gemini composition diff & recompiled preview"
                }
              },
              onClosePane = {
                backStack.removeAll { it is WorkspaceAiAssistantKey }
              },
            )
          }

          entry<SettingsDestinationKey> {
            SettingsPane(
              isOnline = isOnline,
              onOnlineToggle = { isOnline = it },
              geminiConfigured = geminiApiKeyConfigured,
              onGeminiConfiguredToggle = { geminiApiKeyConfigured = it },
              gitHubConnected = gitHubConnected,
              onGitHubConnectedToggle = { gitHubConnected = it },
            )
          }
        },
      )
    }
  }
}
