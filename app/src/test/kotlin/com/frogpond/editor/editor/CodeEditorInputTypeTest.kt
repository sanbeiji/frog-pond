package com.frogpond.editor.editor

import android.text.InputType
import android.view.inputmethod.EditorInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class CodeEditorInputTypeTest {

  @Test
  fun applyRawCodeEditorInputType_stripsSuggestionsAndSetsRawCodeFlags() {
    val noisyInputType =
      InputType.TYPE_CLASS_TEXT or
        InputType.TYPE_TEXT_FLAG_AUTO_CORRECT or
        InputType.TYPE_TEXT_FLAG_AUTO_COMPLETE or
        InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS or
        InputType.TYPE_TEXT_FLAG_CAP_WORDS or
        InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or
        InputType.TYPE_TEXT_VARIATION_EMAIL_SUBJECT

    val result = applyRawCodeEditorInputType(noisyInputType)

    assertEquals(
      InputType.TYPE_CLASS_TEXT,
      result and InputType.TYPE_MASK_CLASS,
    )
    assertEquals(
      InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD,
      result and InputType.TYPE_MASK_VARIATION,
    )
    assertNotEquals(0, result and InputType.TYPE_TEXT_FLAG_MULTI_LINE)
    assertNotEquals(0, result and InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS)
    assertEquals(0, result and InputType.TYPE_TEXT_FLAG_AUTO_CORRECT)
    assertEquals(0, result and InputType.TYPE_TEXT_FLAG_AUTO_COMPLETE)
    assertEquals(0, result and InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS)
    assertEquals(0, result and InputType.TYPE_TEXT_FLAG_CAP_WORDS)
    assertEquals(0, result and InputType.TYPE_TEXT_FLAG_CAP_SENTENCES)
  }

  @Test
  fun applyRawCodeEditorInputType_setsExpectedBitsFromZero() {
    val result = applyRawCodeEditorInputType(0)

    assertEquals(
      InputType.TYPE_CLASS_TEXT or
        InputType.TYPE_TEXT_FLAG_MULTI_LINE or
        InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS or
        InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD,
      result,
    )
  }

  @Test
  fun applyRawCodeEditorImeOptions_preservesActionAndAddsNoPersonalizedLearning() {
    val initial = EditorInfo.IME_ACTION_DONE or EditorInfo.IME_FLAG_NO_EXTRACT_UI
    val result = applyRawCodeEditorImeOptions(initial)

    assertEquals(
      EditorInfo.IME_ACTION_DONE,
      result and EditorInfo.IME_MASK_ACTION,
    )
    assertNotEquals(0, result and EditorInfo.IME_FLAG_NO_EXTRACT_UI)
    assertNotEquals(0, result and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING)
  }
}
