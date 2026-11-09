package com.frogpond.editor.ui.main

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.frogpond.editor.data.DataRepository
import com.frogpond.editor.data.DefaultDataRepository
import com.frogpond.editor.model.ScoreProject
import com.frogpond.editor.model.ScoreTemplate
import com.frogpond.editor.ui.main.MainScreenUiState.Success
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class MainScreenViewModel(
  private val dataRepository: DataRepository = DefaultDataRepository(),
) : ViewModel() {
  val uiState: StateFlow<MainScreenUiState> =
    dataRepository.data
      .map<List<String>, MainScreenUiState>(::Success)
      .catch { emit(MainScreenUiState.Error(it)) }
      .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), MainScreenUiState.Loading)

  val scores: StateFlow<List<ScoreProject>> = dataRepository.scores

  fun createFromTemplate(template: ScoreTemplate, customTitle: String? = null): ScoreProject =
    dataRepository.createScoreFromTemplate(template, customTitle)

  fun updateSource(scoreId: String, newSource: String) {
    dataRepository.updateScoreSource(scoreId, newSource)
  }

  fun compileScore(scoreId: String): ScoreProject? =
    dataRepository.compileScore(scoreId)

  fun compileScoreInBackground(
    scoreId: String,
    enablePointAndClick: Boolean = true,
    onCompleted: ((ScoreProject?) -> Unit)? = null,
  ) {
    viewModelScope.launch {
      val result = dataRepository.compileScoreAsync(scoreId, enablePointAndClick)
      onCompleted?.invoke(result)
    }
  }

  fun commitToGitHub(scoreId: String): ScoreProject? =
    dataRepository.commitScoreToGitHub(scoreId)
}

sealed interface MainScreenUiState {
  object Loading : MainScreenUiState

  data class Error(val throwable: Throwable) : MainScreenUiState

  data class Success(val data: List<String>) : MainScreenUiState
}
