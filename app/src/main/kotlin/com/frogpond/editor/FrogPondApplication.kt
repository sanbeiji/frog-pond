package com.frogpond.editor

import android.app.Application
import android.provider.DocumentsContract
import androidx.compose.ui.ComposeUiFlags
import androidx.compose.ui.ExperimentalComposeUiApi
import com.frogpond.compiler.LilyPondCompilerService
import com.frogpond.editor.data.DefaultDataRepository
import com.frogpond.editor.data.ScoreStorage
import com.frogpond.editor.data.SharedPreferencesKeyValueStore
import com.frogpond.editor.data.UserPreferencesRepository
import com.frogpond.editor.storage.FrogPondDocumentPaths
import com.frogpond.editor.storage.FrogPondDocumentsProvider
import java.util.concurrent.Executors

class FrogPondApplication : Application() {
  private val reloadExecutor = Executors.newSingleThreadExecutor()

  val userPreferences: UserPreferencesRepository by lazy {
    UserPreferencesRepository(SharedPreferencesKeyValueStore(applicationContext))
  }

  val compilerService: LilyPondCompilerService by lazy {
    LilyPondCompilerService(context = applicationContext)
  }

  val scoreStorage: ScoreStorage by lazy {
    ScoreStorage(
      rootDir = compilerService.getScoresRootDirectory(),
      onStorageChanged = ::notifyDocumentsRootChanged,
    )
  }

  val dataRepository: DefaultDataRepository by lazy {
    DefaultDataRepository(
      compilerService = compilerService,
      storage = scoreStorage,
    )
  }

  @OptIn(ExperimentalComposeUiApi::class)
  override fun onCreate() {
    ComposeUiFlags.isMediaQueryIntegrationEnabled = true
    super.onCreate()
  }

  /** Notifies the Android / Googlebook Files app when FrogPond mutates files in `FrogPondScores/`. */
  fun notifyDocumentsRootChanged() {
    runCatching {
      val authority = FrogPondDocumentsProvider.authority(applicationContext)
      val rootChildrenUri = DocumentsContract.buildChildDocumentsUri(
        authority,
        FrogPondDocumentPaths.ROOT_DOCUMENT_ID,
      )
      contentResolver.notifyChange(rootChildrenUri, null)
    }
  }

  /** Called by [FrogPondDocumentsProvider] after external Files-app edits to refresh the library. */
  fun onExternalDocumentsChanged() {
    reloadExecutor.execute {
      runCatching { dataRepository.reloadFromStorage() }
    }
  }
}
