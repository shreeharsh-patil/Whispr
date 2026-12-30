package app.whispr.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.clickable
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.whispr.Graph
import app.whispr.R
import app.whispr.data.DictionaryWord
import kotlinx.coroutines.launch

@Composable
fun Dictionary(graph: Graph) = Page {
    val words by graph.words.collectAsStateWithLifecycle()
    val dao = graph.database.words()
    val scope = rememberCoroutineScope()
    var editing by remember { mutableStateOf<DictionaryWord?>(null) }
    Title(stringResource(R.string.dictionary))
    Hint(stringResource(R.string.dictionary_text))
    Button({ editing = DictionaryWord(written = "") }, Modifier.padding(vertical = 16.dp)) { Text(stringResource(R.string.add_word)) }
    if (words.isEmpty()) Hint(stringResource(R.string.dictionary_empty))
    else Group {
        words.forEachIndexed { i, w ->
            if (i > 0) Line()
            Row(Modifier.fillMaxWidth().clickable { editing = w }.padding(start = 18.dp, end = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                RowText(w.written, w.spoken.ifEmpty { null }, Modifier.weight(1f))
                IconAction(R.drawable.ic_delete, stringResource(R.string.delete)) { scope.launch { dao.delete(w.id) } }
            }
        }
    }
    editing?.let { w -> WordDialog(w, { editing = null }) { editing = null; scope.launch { dao.put(it) } } }
}

@Composable
private fun WordDialog(w: DictionaryWord, onClose: () -> Unit, onSave: (DictionaryWord) -> Unit) {
    var written by remember { mutableStateOf(w.written) }
    var spoken by remember { mutableStateOf(w.spoken) }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(stringResource(if (w.id == 0L) R.string.add_word else R.string.edit_word)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(written, { written = it.take(60) }, label = { Text(stringResource(R.string.word_written)) }, singleLine = true)
                OutlinedTextField(spoken, { spoken = it.take(60) }, label = { Text(stringResource(R.string.word_spoken)) }, supportingText = { Text(stringResource(R.string.word_spoken_help)) }, singleLine = true)
            }
        },
        confirmButton = { TextButton({ onSave(w.copy(written = written.trim(), spoken = spoken.trim())) }, enabled = written.isNotBlank()) { Text(stringResource(R.string.save)) } },
        dismissButton = { TextButton(onClose) { Text(stringResource(R.string.cancel)) } },
    )
}
