package com.frogpond.editor.data

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

enum class ThemeMode(val label: String) {
  System("System"),
  Light("Light"),
  Dark("Dark"),
}

data class UserPreferencesState(
  val themeMode: ThemeMode = ThemeMode.System,
  val invertSheetMusicInDarkMode: Boolean = false,
  val autoIndentEnabled: Boolean = true,
  val autoClosePairsEnabled: Boolean = true,
  val workspaceSplitRatio: Float = DEFAULT_SPLIT_RATIO,
  val isNavVisible: Boolean = true,
) {
  companion object {
    const val MIN_SPLIT_RATIO = 0.25f
    const val MAX_SPLIT_RATIO = 0.75f
    const val DEFAULT_SPLIT_RATIO = 0.50f
  }
}

interface KeyValueStore {
  fun getString(key: String, defaultValue: String?): String?
  fun putString(key: String, value: String)
  fun getBoolean(key: String, defaultValue: Boolean): Boolean
  fun putBoolean(key: String, value: Boolean)
  fun getFloat(key: String, defaultValue: Float): Float
  fun putFloat(key: String, value: Float)
}

class SharedPreferencesKeyValueStore(
  context: Context,
  prefsName: String = "frogpond_preferences",
) : KeyValueStore {
  private val prefs: SharedPreferences =
    context.applicationContext.getSharedPreferences(prefsName, Context.MODE_PRIVATE)

  override fun getString(key: String, defaultValue: String?): String? =
    prefs.getString(key, defaultValue)

  override fun putString(key: String, value: String) {
    prefs.edit().putString(key, value).apply()
  }

  override fun getBoolean(key: String, defaultValue: Boolean): Boolean =
    prefs.getBoolean(key, defaultValue)

  override fun putBoolean(key: String, value: Boolean) {
    prefs.edit().putBoolean(key, value).apply()
  }

  override fun getFloat(key: String, defaultValue: Float): Float =
    prefs.getFloat(key, defaultValue)

  override fun putFloat(key: String, value: Float) {
    prefs.edit().putFloat(key, value).apply()
  }
}

class UserPreferencesRepository(
  private val store: KeyValueStore,
) {
  private val _state = MutableStateFlow(loadInitialState())
  val state: StateFlow<UserPreferencesState> = _state.asStateFlow()

  private fun loadInitialState(): UserPreferencesState {
    val rawTheme = store.getString(KEY_THEME_MODE, ThemeMode.System.name)
    val themeMode = ThemeMode.entries.firstOrNull { it.name == rawTheme } ?: ThemeMode.System
    val invertSheetMusic = store.getBoolean(KEY_INVERT_SHEET_MUSIC, false)
    val autoIndent = store.getBoolean(KEY_AUTO_INDENT, true)
    val autoClose = store.getBoolean(KEY_AUTO_CLOSE_PAIRS, true)
    val rawSplit = store.getFloat(KEY_WORKSPACE_SPLIT_RATIO, UserPreferencesState.DEFAULT_SPLIT_RATIO)
    val splitRatio = clampSplitRatio(rawSplit)
    val navVisible = store.getBoolean(KEY_NAV_VISIBLE, true)
    return UserPreferencesState(
      themeMode = themeMode,
      invertSheetMusicInDarkMode = invertSheetMusic,
      autoIndentEnabled = autoIndent,
      autoClosePairsEnabled = autoClose,
      workspaceSplitRatio = splitRatio,
      isNavVisible = navVisible,
    )
  }

  fun setThemeMode(mode: ThemeMode) {
    store.putString(KEY_THEME_MODE, mode.name)
    _state.update { it.copy(themeMode = mode) }
  }

  fun setInvertSheetMusicInDarkMode(enabled: Boolean) {
    store.putBoolean(KEY_INVERT_SHEET_MUSIC, enabled)
    _state.update { it.copy(invertSheetMusicInDarkMode = enabled) }
  }

  fun setAutoIndentEnabled(enabled: Boolean) {
    store.putBoolean(KEY_AUTO_INDENT, enabled)
    _state.update { it.copy(autoIndentEnabled = enabled) }
  }

  fun setAutoClosePairsEnabled(enabled: Boolean) {
    store.putBoolean(KEY_AUTO_CLOSE_PAIRS, enabled)
    _state.update { it.copy(autoClosePairsEnabled = enabled) }
  }

  fun setWorkspaceSplitRatio(ratio: Float) {
    val clamped = clampSplitRatio(ratio)
    store.putFloat(KEY_WORKSPACE_SPLIT_RATIO, clamped)
    _state.update { it.copy(workspaceSplitRatio = clamped) }
  }

  fun setNavVisible(visible: Boolean) {
    store.putBoolean(KEY_NAV_VISIBLE, visible)
    _state.update { it.copy(isNavVisible = visible) }
  }

  private fun clampSplitRatio(raw: Float): Float {
    if (!raw.isFinite()) return UserPreferencesState.DEFAULT_SPLIT_RATIO
    return raw.coerceIn(
      UserPreferencesState.MIN_SPLIT_RATIO,
      UserPreferencesState.MAX_SPLIT_RATIO,
    )
  }

  companion object {
    private const val KEY_THEME_MODE = "theme_mode"
    private const val KEY_INVERT_SHEET_MUSIC = "invert_sheet_music_in_dark_mode"
    private const val KEY_AUTO_INDENT = "auto_indent_enabled"
    private const val KEY_AUTO_CLOSE_PAIRS = "auto_close_pairs_enabled"
    private const val KEY_WORKSPACE_SPLIT_RATIO = "workspace_split_ratio"
    private const val KEY_NAV_VISIBLE = "is_nav_visible"
  }
}
