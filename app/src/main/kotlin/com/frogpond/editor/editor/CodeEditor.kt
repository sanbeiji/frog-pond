package com.frogpond.editor.editor

import android.text.InputType
import android.view.inputmethod.EditorInfo
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.OutputTransformation
import androidx.compose.foundation.text.input.TextFieldBuffer
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.InterceptPlatformTextInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.PlatformTextInputInterceptor
import androidx.compose.ui.platform.PlatformTextInputMethodRequest
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import com.frogpond.editor.model.CompilerDiagnostic
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first

private val EDITOR_VERTICAL_PADDING = 8.dp

/** Request to place the editor caret at a 1-based [line]/[column], optionally in a specific file. */
data class EditorJump(
  val fileName: String?,
  val line: Int,
  val column: Int,
  val nonce: Int,
)

/** One touch shortcut in the Quick-Symbol bar. */
@Immutable
data class QuickSymbol(
  val label: String,
  val insertion: String = label,
  /** Caret position inside [insertion] after inserting. */
  val cursorOffset: Int = insertion.length,
  /** When set and text is selected, the selection is wrapped as `prefix + selection + suffix`. */
  val wrapPrefix: String? = null,
  val wrapSuffix: String? = null,
  /** Insert a separating space first if the caret directly follows a non-space character. */
  val spaceBefore: Boolean = false,
)

val LILYPOND_QUICK_SYMBOLS = listOf(
  QuickSymbol("\\"),
  QuickSymbol("{", insertion = "{  }", cursorOffset = 2, wrapPrefix = "{ ", wrapSuffix = " }"),
  QuickSymbol("}"),
  QuickSymbol("<", insertion = "<>", cursorOffset = 1, wrapPrefix = "<", wrapSuffix = ">"),
  QuickSymbol(">"),
  QuickSymbol("<<", insertion = "<<\n  \n>>", cursorOffset = 5),
  QuickSymbol("'"),
  QuickSymbol(","),
  QuickSymbol("|"),
  QuickSymbol("~"),
  QuickSymbol("["),
  QuickSymbol("]"),
  QuickSymbol("\\relative", insertion = "\\relative c' {\n  \n}", cursorOffset = 17, spaceBefore = true),
  QuickSymbol("\\score", insertion = "\\score {\n  \n}", cursorOffset = 11, spaceBefore = true),
  QuickSymbol("4"),
  QuickSymbol("8"),
  QuickSymbol("16"),
)

/**
 * Editor text + selection. It lives outside the repository so fast typing is never overwritten by
 * asynchronous repository updates; the repository only hears about edits via [LilyPondCodeEditor]'s
 * `onTextChange`.
 */
@OptIn(ExperimentalFoundationApi::class)
@Stable
class CodeEditorState(initialText: String) {
  val textFieldState = TextFieldState(initialText, TextRange.Zero)

  val text: String get() = textFieldState.text.toString()
  val selection: TextRange get() = textFieldState.selection

  val canUndo: Boolean get() = textFieldState.undoState.canUndo
  val canRedo: Boolean get() = textFieldState.undoState.canRedo

  fun undo() {
    if (textFieldState.undoState.canUndo) {
      textFieldState.undoState.undo()
    }
  }

  fun redo() {
    if (textFieldState.undoState.canRedo) {
      textFieldState.undoState.redo()
    }
  }

  /** Selects `[start, end)`; with one argument it just places the caret. */
  fun select(start: Int, end: Int = start) {
    textFieldState.edit { selection = TextRange(start, end) }
  }

  fun insert(symbol: QuickSymbol) {
    textFieldState.edit {
      val start = selection.min
      val end = selection.max
      val selected = asCharSequence().subSequence(start, end).toString()

      val inserted: String
      val caret: Int
      if (selected.isNotEmpty() && symbol.wrapPrefix != null && symbol.wrapSuffix != null) {
        inserted = symbol.wrapPrefix + selected + symbol.wrapSuffix
        caret = inserted.length
      } else {
        val needsSpace = symbol.spaceBefore && start > 0 && !asCharSequence()[start - 1].isWhitespace()
        val prefix = if (needsSpace) " " else ""
        inserted = prefix + symbol.insertion
        caret = prefix.length + symbol.cursorOffset
      }
      replace(start, end, inserted)
      selection = TextRange(start + caret)
    }
  }

  /** Moves the caret to a 1-based line/column (clamped to the text) and returns the new offset. */
  fun moveCursorTo(line: Int, column: Int): Int {
    val content = textFieldState.text
    val starts = LilyPondSyntaxValidator.lineStartOffsets(content)
    val lineIndex = (line - 1).coerceIn(0, starts.lastIndex)
    val lineStart = starts[lineIndex]
    val lineEnd = if (lineIndex + 1 < starts.size) starts[lineIndex + 1] - 1 else content.length
    val offset = (lineStart + (column - 1)).coerceIn(lineStart, lineEnd.coerceAtLeast(lineStart))
    select(offset)
    return offset
  }

  /** 1-based (line, column) of the caret. */
  fun cursorPosition(): Pair<Int, Int> {
    val content = textFieldState.text
    val offset = textFieldState.selection.start.coerceIn(0, content.length)
    val starts = LilyPondSyntaxValidator.lineStartOffsets(content)
    val lineIndex = LilyPondSyntaxValidator.lineIndexOf(starts, offset)
    return (lineIndex + 1) to (offset - starts[lineIndex] + 1)
  }
}

@Immutable
data class SyntaxPalette(
  val command: Color,
  val comment: Color,
  val string: Color,
  val scheme: Color,
  val pitch: Color,
  val octave: Color,
  val duration: Color,
  val punctuation: Color,
  val errorBackground: Color,
  val warningBackground: Color,
  val gutter: Color,
  val gutterError: Color,
  val gutterWarning: Color,
)

@Composable
fun rememberSyntaxPalette(): SyntaxPalette {
  val colorScheme = MaterialTheme.colorScheme
  val isDark = colorScheme.background.luminance() < 0.5f
  return remember(isDark, colorScheme.error, colorScheme.outline) {
    if (isDark) {
      SyntaxPalette(
        command = Color(0xFF82B1FF),
        comment = Color(0xFF9E9E9E),
        string = Color(0xFFF48FB1),
        scheme = Color(0xFFCE93D8),
        pitch = Color(0xFF81C784),
        octave = Color(0xFF4DD0E1),
        duration = Color(0xFFFFB74D),
        punctuation = Color(0xFFB0BEC5),
        errorBackground = colorScheme.error.copy(alpha = 0.30f),
        warningBackground = Color(0xFFFFB74D).copy(alpha = 0.25f),
        gutter = colorScheme.outline,
        gutterError = colorScheme.error,
        gutterWarning = Color(0xFFFFB74D),
      )
    } else {
      SyntaxPalette(
        command = Color(0xFF1565C0),
        comment = Color(0xFF757575),
        string = Color(0xFFAD1457),
        scheme = Color(0xFF6A1B9A),
        pitch = Color(0xFF2E7D32),
        octave = Color(0xFF00838F),
        duration = Color(0xFFEF6C00),
        punctuation = Color(0xFF455A64),
        errorBackground = colorScheme.error.copy(alpha = 0.18f),
        warningBackground = Color(0xFFEF6C00).copy(alpha = 0.16f),
        gutter = colorScheme.outline,
        gutterError = colorScheme.error,
        gutterWarning = Color(0xFFEF6C00),
      )
    }
  }
}

/** Colors LilyPond tokens and marks diagnostic lines. Display-only: it never changes the text. */
private class LilyPondOutputTransformation(
  private val palette: SyntaxPalette,
  private val diagnostics: List<CompilerDiagnostic>,
) : OutputTransformation {
  override fun TextFieldBuffer.transformOutput() {
    val source = asCharSequence().toString()
    LilyPondTokenizer.tokenize(source).forEach { token ->
      val style = when (token.type) {
        LilyPondTokenType.Command -> SpanStyle(color = palette.command)
        LilyPondTokenType.Comment -> SpanStyle(color = palette.comment, fontStyle = FontStyle.Italic)
        LilyPondTokenType.String -> SpanStyle(color = palette.string)
        LilyPondTokenType.Scheme -> SpanStyle(color = palette.scheme)
        LilyPondTokenType.Pitch -> SpanStyle(color = palette.pitch)
        LilyPondTokenType.Octave -> SpanStyle(color = palette.octave)
        LilyPondTokenType.Duration -> SpanStyle(color = palette.duration)
        LilyPondTokenType.Punctuation -> SpanStyle(color = palette.punctuation)
      }
      addStyle(style, token.start, token.endExclusive)
    }
    diagnosticRanges(source, diagnostics).forEach { range ->
      addStyle(
        SpanStyle(
          background = if (range.isError) palette.errorBackground else palette.warningBackground,
          textDecoration = TextDecoration.Underline,
        ),
        range.start,
        range.endExclusive,
      )
    }
  }
}

internal data class DiagnosticRange(val start: Int, val endExclusive: Int, val isError: Boolean)

/** Maps diagnostics to the rest of their line (from the reported column); one range per line, errors win. */
internal fun diagnosticRanges(text: String, diagnostics: List<CompilerDiagnostic>): List<DiagnosticRange> {
  if (diagnostics.isEmpty()) return emptyList()
  val starts = LilyPondSyntaxValidator.lineStartOffsets(text)
  val perLine = LinkedHashMap<Int, CompilerDiagnostic>()
  diagnostics.forEach { diagnostic ->
    val existing = perLine[diagnostic.line]
    if (existing == null || (diagnostic.isError && !existing.isError)) perLine[diagnostic.line] = diagnostic
  }
  return perLine.values.take(200).mapNotNull { diagnostic ->
    val lineIndex = diagnostic.line - 1
    if (lineIndex !in starts.indices) return@mapNotNull null
    val lineStart = starts[lineIndex]
    val lineEnd = if (lineIndex + 1 < starts.size) starts[lineIndex + 1] - 1 else text.length
    if (lineEnd <= lineStart) return@mapNotNull null
    var start = lineStart + (diagnostic.column - 1).coerceAtLeast(0)
    if (start >= lineEnd) start = lineStart
    DiagnosticRange(start, lineEnd, diagnostic.isError)
  }
}

/**
 * Syntax-highlighted LilyPond editor with a line-number gutter, diagnostic underlines and
 * "jump to line:column" support (used by Point-and-Click and the error list).
 */
@Composable
fun LilyPondCodeEditor(
  state: CodeEditorState,
  fileName: String,
  diagnostics: List<CompilerDiagnostic>,
  jumpRequest: EditorJump?,
  onTextChange: (String) -> Unit,
  onCursorChange: (line: Int, column: Int) -> Unit,
  onJumpConsumed: (nonce: Int) -> Unit,
  autoIndentEnabled: Boolean = true,
  autoClosePairsEnabled: Boolean = true,
  modifier: Modifier = Modifier,
) {
  val palette = rememberSyntaxPalette()
  val fileDiagnostics = remember(diagnostics, fileName) { diagnostics.filter { it.fileName == fileName } }
  val transformation = remember(palette, fileDiagnostics) { LilyPondOutputTransformation(palette, fileDiagnostics) }
  val inputTransformation = remember(autoIndentEnabled, autoClosePairsEnabled) {
    LilyPondInputTransformation(
      autoIndentEnabled = autoIndentEnabled,
      autoClosePairsEnabled = autoClosePairsEnabled,
    )
  }
  val diagnosticLines = remember(fileDiagnostics) {
    buildMap<Int, Boolean> {
      fileDiagnostics.forEach { put(it.line, (get(it.line) ?: false) || it.isError) }
    }
  }

  val textStyle = MaterialTheme.typography.bodyMedium.copy(
    fontFamily = FontFamily.Monospace,
    color = MaterialTheme.colorScheme.onSurface,
  )
  val gutterStyle = textStyle.copy(color = palette.gutter)
  val textMeasurer = rememberTextMeasurer()
  val density = LocalDensity.current

  var layout by remember { mutableStateOf<TextLayoutResult?>(null) }
  var viewportHeightPx by remember { mutableIntStateOf(0) }
  var pendingScrollOffset by remember { mutableStateOf<Int?>(null) }
  val scrollState = rememberScrollState()

  val text = state.text
  val lineStarts = remember(text) { LilyPondSyntaxValidator.lineStartOffsets(text) }
  val lineCount = lineStarts.size

  val glyphSize = remember(textStyle) { textMeasurer.measure("0", textStyle).size }
  val gutterDigits = lineCount.toString().length.coerceAtLeast(2)
  val gutterPaddingPx = with(density) { 8.dp.toPx() }
  val rowTopPaddingPx = with(density) { EDITOR_VERTICAL_PADDING.toPx() }
  val gutterWidthPx = glyphSize.width * gutterDigits + gutterPaddingPx * 2
  val contentHeightPx = layout?.size?.height ?: (glyphSize.height * lineCount)

  val latestOnCursorChange by rememberUpdatedState(onCursorChange)
  val latestOnTextChange by rememberUpdatedState(onTextChange)

  LaunchedEffect(state) {
    snapshotFlow { state.cursorPosition() }.collect { (line, column) -> latestOnCursorChange(line, column) }
  }
  // Reports typing and programmatic edits (Quick-Symbol taps) alike; caret-only moves are filtered out.
  LaunchedEffect(state) {
    var lastReported = state.text
    snapshotFlow { state.text }.collect { current ->
      if (current != lastReported) {
        lastReported = current
        latestOnTextChange(current)
      }
    }
  }

  LaunchedEffect(jumpRequest?.nonce) {
    val jump = jumpRequest ?: return@LaunchedEffect
    pendingScrollOffset = state.moveCursorTo(jump.line, jump.column)
    onJumpConsumed(jump.nonce)
  }
  LaunchedEffect(pendingScrollOffset) {
    val offset = pendingScrollOffset ?: return@LaunchedEffect
    val measured = snapshotFlow { layout }.filterNotNull().first()
    val safeOffset = offset.coerceIn(0, measured.layoutInput.text.length)
    val top = measured.getLineTop(measured.getLineForOffset(safeOffset))
    scrollState.animateScrollTo((top - viewportHeightPx / 3).toInt().coerceAtLeast(0))
    pendingScrollOffset = null
  }

  Box(
    modifier = modifier
      .clip(RoundedCornerShape(8.dp))
      .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(8.dp))
      .onSizeChanged { viewportHeightPx = it.height },
  ) {
    Row(
      modifier = Modifier
        .fillMaxSize()
        .verticalScroll(scrollState)
        .padding(vertical = EDITOR_VERTICAL_PADDING),
    ) {
      Canvas(
        modifier = Modifier
          .width(with(density) { gutterWidthPx.toDp() })
          .height(with(density) { maxOf(contentHeightPx, viewportHeightPx).toDp() }),
      ) {
        val measuredLayout = layout
        val visibleTop = scrollState.value - glyphSize.height * 2f
        val visibleBottom = scrollState.value + viewportHeightPx + glyphSize.height * 2f
        for (line in 0 until lineCount) {
          val offset = lineStarts[line]
          val top = if (measuredLayout != null) {
            val safe = offset.coerceIn(0, measuredLayout.layoutInput.text.length)
            measuredLayout.getLineTop(measuredLayout.getLineForOffset(safe))
          } else {
            (line * glyphSize.height).toFloat()
          }
          // Canvas content starts below the Row's top padding, which the scroll offset includes.
          if (top + rowTopPaddingPx < visibleTop || top + rowTopPaddingPx > visibleBottom) continue
          val label = (line + 1).toString()
          val color = when (diagnosticLines[line + 1]) {
            true -> palette.gutterError
            false -> palette.gutterWarning
            null -> palette.gutter
          }
          drawText(
            textMeasurer = textMeasurer,
            text = label,
            topLeft = Offset(gutterWidthPx - gutterPaddingPx - glyphSize.width * label.length, top),
            style = gutterStyle.copy(color = color),
          )
        }
      }

      RawCodeEditorInput(modifier = Modifier.weight(1f)) {
        BasicTextField(
          state = state.textFieldState,
          textStyle = textStyle,
          cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
          inputTransformation = inputTransformation,
          outputTransformation = transformation,
          onTextLayout = { getLayout -> layout = getLayout() },
          keyboardOptions = KeyboardOptions(
            capitalization = KeyboardCapitalization.None,
            autoCorrectEnabled = false,
          ),
          modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = with(density) { viewportHeightPx.toDp() })
            .padding(end = 8.dp)
            .pointerHoverIcon(PointerIcon.Text),
        )
      }
    }
  }
}

/**
 * Overrides the platform [EditorInfo] requested by Compose [BasicTextField] so soft keyboards
 * (such as Gboard) treat LilyPond source as literal ASCII tokens rather than natural language.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun RawCodeEditorInput(
  modifier: Modifier = Modifier,
  content: @Composable () -> Unit,
) {
  val interceptor = remember {
    PlatformTextInputInterceptor { request, nextHandler ->
      nextHandler.startInputMethod(
        PlatformTextInputMethodRequest { outAttributes ->
          request.createInputConnection(outAttributes).also {
            outAttributes.inputType = applyRawCodeEditorInputType(outAttributes.inputType)
            outAttributes.imeOptions = applyRawCodeEditorImeOptions(outAttributes.imeOptions)
          }
        },
      )
    }
  }
  Box(modifier = modifier) {
    InterceptPlatformTextInput(interceptor = interceptor, content = content)
  }
}

internal fun applyRawCodeEditorInputType(inputType: Int): Int {
  val strippedFlags =
    InputType.TYPE_TEXT_FLAG_AUTO_CORRECT or
      InputType.TYPE_TEXT_FLAG_AUTO_COMPLETE or
      InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS or
      InputType.TYPE_TEXT_FLAG_CAP_WORDS or
      InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or
      InputType.TYPE_MASK_VARIATION
  val preservedFlags = inputType and strippedFlags.inv()
  return preservedFlags or
    InputType.TYPE_CLASS_TEXT or
    InputType.TYPE_TEXT_FLAG_MULTI_LINE or
    InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS or
    InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
}

internal fun applyRawCodeEditorImeOptions(imeOptions: Int): Int =
  imeOptions or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
