package com.frogpond.editor.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

private class InMemoryKeyValueStore : KeyValueStore {
  private val strings = mutableMapOf<String, String>()
  private val booleans = mutableMapOf<String, Boolean>()
  private val floats = mutableMapOf<String, Float>()

  override fun getString(key: String, defaultValue: String?): String? = strings[key] ?: defaultValue
  override fun putString(key: String, value: String) { strings[key] = value }
  override fun getBoolean(key: String, defaultValue: Boolean): Boolean = booleans[key] ?: defaultValue
  override fun putBoolean(key: String, value: Boolean) { booleans[key] = value }
  override fun getFloat(key: String, defaultValue: Float): Float = floats[key] ?: defaultValue
  override fun putFloat(key: String, value: Float) { floats[key] = value }
}

class UserPreferencesTest {

  @Test
  fun defaultsMatchGuardrails() {
    val repo = UserPreferencesRepository(InMemoryKeyValueStore())
    val state = repo.state.value
    assertEquals(ThemeMode.System, state.themeMode)
    assertFalse(state.invertSheetMusicInDarkMode)
    assertTrue(state.autoIndentEnabled)
    assertTrue(state.autoClosePairsEnabled)
    assertEquals(0.50f, state.workspaceSplitRatio, 0.001f)
    assertTrue(state.isNavVisible)
  }

  @Test
  fun preferencesPersistAcrossRepositoryRecreationsAndClampSplitRatio() {
    val store = InMemoryKeyValueStore()
    val repo1 = UserPreferencesRepository(store)
    repo1.setThemeMode(ThemeMode.Dark)
    repo1.setInvertSheetMusicInDarkMode(true)
    repo1.setAutoIndentEnabled(false)
    repo1.setAutoClosePairsEnabled(false)
    repo1.setWorkspaceSplitRatio(0.95f) // should clamp to 0.75f
    repo1.setNavVisible(false)

    val repo2 = UserPreferencesRepository(store)
    val reloaded = repo2.state.value
    assertEquals(ThemeMode.Dark, reloaded.themeMode)
    assertTrue(reloaded.invertSheetMusicInDarkMode)
    assertFalse(reloaded.autoIndentEnabled)
    assertFalse(reloaded.autoClosePairsEnabled)
    assertEquals(0.75f, reloaded.workspaceSplitRatio, 0.001f)
    assertFalse(reloaded.isNavVisible)
  }
}
