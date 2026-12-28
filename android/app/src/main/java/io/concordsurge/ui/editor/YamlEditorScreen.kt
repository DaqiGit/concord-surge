package io.concordsurge.ui.editor

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Redo
import androidx.compose.material.icons.automirrored.outlined.Undo
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.concordsurge.core.config.SafeYaml
import io.concordsurge.core.config.YamlParseException
import io.concordsurge.ui.DetailTopBar
import io.concordsurge.ui.DiscardChangesDialog
import io.concordsurge.ui.EditorSource
import io.concordsurge.ui.Formatters
import io.concordsurge.ui.NoticeCard
import io.concordsurge.ui.ThinDivider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Edits a whole profile. The draft lives in this screen alone: a keystroke changes nothing in the
 * view model, and so recomposes nothing but the text field.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun YamlEditorScreen(
    source: EditorSource,
    saving: Boolean,
    saveError: String?,
    onBack: () -> Unit,
    onClearError: () -> Unit,
    onSave: (yaml: String) -> Unit,
    onMessage: (String) -> Unit,
) {
    val draft = remember(source) { TextFieldState(source.yaml, TextRange.Zero) }
    val dirty by remember(draft) { derivedStateOf { !draft.text.contentEquals(source.yaml) } }
    var stats by remember(source) { mutableStateOf(TextStats.of(source.yaml)) }
    var syntaxError by remember(source) { mutableStateOf<String?>(null) }
    var checking by remember { mutableStateOf(false) }
    var confirmLeave by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val focus = remember { FocusRequester() }

    LaunchedEffect(draft) {
        snapshotFlow { draft.text }.collectLatest { text ->
            delay(150L)
            // Back at the saved text there is nothing left that an error could be about.
            if (text.contentEquals(source.yaml)) {
                syntaxError = null
                onClearError()
            }
            stats = withContext(Dispatchers.Default) { TextStats.of(text) }
        }
    }

    fun check(onValid: (String) -> Unit) {
        if (checking || saving) return
        val text = draft.text.toString()
        checking = true
        onClearError()
        scope.launch {
            syntaxError = withContext(Dispatchers.Default) {
                try {
                    SafeYaml.load(text)
                    null
                } catch (e: YamlParseException) {
                    e.message ?: "YAML 语法错误"
                }
            }
            checking = false
            if (syntaxError == null) onValid(text)
        }
    }

    val leave = { if (dirty) confirmLeave = true else onBack() }
    BackHandler(enabled = dirty || saving) { if (!saving) confirmLeave = true }

    Scaffold(
        topBar = {
            DetailTopBar(title = "编辑配置", subtitle = source.name, onBack = { if (!saving) leave() }) {
                TextButton(
                    onClick = { check { onMessage("YAML 语法正确") } },
                    enabled = !checking && !saving,
                ) { Text("校验") }
                Button(
                    onClick = { check(onSave) },
                    enabled = dirty && !checking && !saving,
                    modifier = Modifier.padding(end = 12.dp),
                ) { Text(if (saving) "保存中" else "保存") }
            }
        },
    ) { padding ->
        Column(modifier = Modifier.fillMaxSize().padding(padding)) {
            if (saving || checking) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            (syntaxError ?: saveError)?.let { error ->
                ErrorBanner(error) { line ->
                    draft.edit { selection = lineRange(asCharSequence(), line) }
                    focus.requestFocus()
                }
            }
            Box(modifier = Modifier.weight(1f).fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainer)) {
                BasicTextField(
                    state = draft,
                    readOnly = saving,
                    scrollState = rememberScrollState(),
                    textStyle = MaterialTheme.typography.bodySmall.copy(
                        fontFamily = FontFamily.Monospace,
                        lineHeight = 19.sp,
                        color = MaterialTheme.colorScheme.onSurface,
                    ),
                    cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                    keyboardOptions = KeyboardOptions(
                        capitalization = KeyboardCapitalization.None,
                        autoCorrectEnabled = false,
                    ),
                    modifier = Modifier
                        .fillMaxSize()
                        .focusRequester(focus)
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                )
            }
            ThinDivider()
            Surface(color = MaterialTheme.colorScheme.background) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = "${stats.lines} 行 · ${Formatters.formatBytes(stats.bytes)}" + if (dirty) " · 未保存" else "",
                        style = MaterialTheme.typography.labelMedium,
                        color = if (dirty) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f),
                    )
                    IconButton(onClick = { draft.undoState.undo() }, enabled = draft.undoState.canUndo && !saving) {
                        Icon(Icons.AutoMirrored.Outlined.Undo, contentDescription = "撤销", modifier = Modifier.size(20.dp))
                    }
                    IconButton(onClick = { draft.undoState.redo() }, enabled = draft.undoState.canRedo && !saving) {
                        Icon(Icons.AutoMirrored.Outlined.Redo, contentDescription = "重做", modifier = Modifier.size(20.dp))
                    }
                }
            }
        }
    }

    if (confirmLeave) DiscardChangesDialog(onDismiss = { confirmLeave = false }, onDiscard = onBack)
}

@Composable
private fun ErrorBanner(error: String, onJump: (line: Int) -> Unit) {
    val line = yamlErrorLine(error)
    NoticeCard(
        icon = Icons.Outlined.ErrorOutline,
        title = if (line == null) "配置没有保存" else "第 $line 行有错误，配置没有保存",
        color = MaterialTheme.colorScheme.error,
        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
        trailing = { if (line != null) TextButton(onClick = { onJump(line) }) { Text("定位") } },
    ) {
        Text(error, style = MaterialTheme.typography.bodySmall, maxLines = 5)
    }
}

private data class TextStats(val lines: Int, val bytes: Long) {
    companion object {
        fun of(text: CharSequence) =
            TextStats(lines = text.count { it == '\n' } + 1, bytes = text.toString().toByteArray().size.toLong())
    }
}

private val ERROR_LINE = Regex("第 (\\d+) 行|\\bline (\\d+)", RegexOption.IGNORE_CASE)

/** The 1-based line an error of the parser or of the core points at. */
internal fun yamlErrorLine(message: String): Int? =
    ERROR_LINE.find(message)?.let { match -> match.groupValues.drop(1).firstNotNullOfOrNull(String::toIntOrNull) }
        ?.takeIf { it > 0 }

/** The characters of the 1-based [line], without its line break; the end of the text beyond the last one. */
internal fun lineRange(text: CharSequence, line: Int): TextRange {
    var start = 0
    repeat(line - 1) {
        val next = text.indexOf('\n', start)
        if (next < 0) return TextRange(text.length)
        start = next + 1
    }
    val end = text.indexOf('\n', start).takeIf { it >= 0 } ?: text.length
    return TextRange(start, end)
}
