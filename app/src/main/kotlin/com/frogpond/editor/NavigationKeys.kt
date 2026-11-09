package com.frogpond.editor

import androidx.navigation3.runtime.NavKey
import kotlinx.serialization.Serializable

/**
 * Top-level and multi-pane scene navigation keys for Jetpack Navigation 3.
 */
@Serializable
data object Main : NavKey

@Serializable
data class ScoreDetailKey(val scoreId: String) : NavKey

@Serializable
data class WorkspaceEditorKey(val scoreId: String) : NavKey

@Serializable
data class WorkspacePreviewKey(val scoreId: String) : NavKey

@Serializable
data class WorkspaceAiAssistantKey(val scoreId: String) : NavKey

@Serializable
data object SettingsDestinationKey : NavKey
