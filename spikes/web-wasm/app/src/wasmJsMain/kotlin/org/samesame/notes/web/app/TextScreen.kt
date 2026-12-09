package org.samesame.notes.web.app

import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Text checks: (1) a plain field on the new TextFieldState API (built-in undo/redo, IME, selection, clipboard);
 * (2) a "rich" field that styles Markdown-ish marks live (**bold**, *italic*, # heading) without changing the text,
 * the way the note body keeps plain text + runs.
 */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun TextScreen() {
    val plain = rememberTextFieldState("Type here: English, हिन्दी, 日本語.")
    var rich by remember { mutableStateOf(TextFieldValue("# Heading\nSome **bold** and *italic* text.\n")) }
    LaunchedEffect(plain) { snapshotFlow { plain.text.toString() }.collect { publishText("plainText", it) } }
    LaunchedEffect(rich.text) { publishText("richText", rich.text) }
    Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Plain field (TextFieldState, undo with Ctrl+Z / buttons)", style = MaterialTheme.typography.titleSmall)
        BasicTextField(
            state = plain,
            textStyle = TextStyle(fontSize = 20.sp),
            modifier = Modifier.fillMaxWidth().heightIn(min = 80.dp).border(1.dp, Color.Gray).padding(8.dp).testTag("plain"),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { plain.undoState.undo() }, enabled = plain.undoState.canUndo) { Text("Undo") }
            Button(onClick = { plain.undoState.redo() }, enabled = plain.undoState.canRedo) { Text("Redo") }
        }
        Text("Rich field (styles from marks, text unchanged)", style = MaterialTheme.typography.titleSmall)
        BasicTextField(
            value = rich,
            onValueChange = { rich = it },
            textStyle = TextStyle(fontSize = 18.sp),
            visualTransformation = MarkStyling,
            modifier = Modifier.fillMaxWidth().heightIn(min = 120.dp).border(1.dp, Color.Gray).padding(8.dp).testTag("rich"),
        )
    }
}

/** Identity-offset styling: bold between ** **, italic between * *, larger bold line after "# ". */
object MarkStyling : VisualTransformation {
    private val bold = Regex("""\*\*(.+?)\*\*""")
    private val italic = Regex("""(?<!\*)\*(?!\*)(.+?)(?<!\*)\*(?!\*)""")
    override fun filter(text: AnnotatedString): TransformedText {
        val s = text.text
        val styled = buildAnnotatedString {
            append(s)
            var lineStart = 0
            for (line in s.split('\n')) {
                if (line.startsWith("# ")) addStyle(SpanStyle(fontWeight = FontWeight.Bold, fontSize = 26.sp), lineStart, lineStart + line.length)
                lineStart += line.length + 1
            }
            bold.findAll(s).forEach { addStyle(SpanStyle(fontWeight = FontWeight.Bold), it.range.first, it.range.last + 1) }
            italic.findAll(s).forEach { addStyle(SpanStyle(fontStyle = FontStyle.Italic), it.range.first, it.range.last + 1) }
        }
        return TransformedText(styled, OffsetMapping.Identity)
    }
}
