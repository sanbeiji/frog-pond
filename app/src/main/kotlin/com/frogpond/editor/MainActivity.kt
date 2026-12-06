package com.frogpond.editor

import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.frogpond.editor.data.SharedPreferencesKeyValueStore
import com.frogpond.editor.data.ThemeMode
import com.frogpond.editor.data.UserPreferencesRepository
import com.frogpond.editor.ui.theme.FrogPondTheme

class MainActivity : ComponentActivity() {
  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)

    enableEdgeToEdge()
    setContent {
      val userPreferences = remember {
        (applicationContext as? FrogPondApplication)?.userPreferences
          ?: UserPreferencesRepository(SharedPreferencesKeyValueStore(applicationContext))
      }
      val prefs by userPreferences.state.collectAsStateWithLifecycle()
      val systemDark = isSystemInDarkTheme()
      val effectiveDarkTheme = when (prefs.themeMode) {
        ThemeMode.System -> systemDark
        ThemeMode.Light -> false
        ThemeMode.Dark -> true
      }

      DisposableEffect(effectiveDarkTheme) {
        enableEdgeToEdge(
          statusBarStyle = if (effectiveDarkTheme) {
            SystemBarStyle.dark(Color.TRANSPARENT)
          } else {
            SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
          },
          navigationBarStyle = if (effectiveDarkTheme) {
            SystemBarStyle.dark(Color.TRANSPARENT)
          } else {
            SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
          },
        )
        onDispose {}
      }

      FrogPondTheme(darkTheme = effectiveDarkTheme) {
        Surface(
          modifier = Modifier.fillMaxSize(),
          color = MaterialTheme.colorScheme.background,
        ) {
          MainNavigation(
            userPreferences = userPreferences,
            isDarkTheme = effectiveDarkTheme,
          )
        }
      }
    }
  }
}
