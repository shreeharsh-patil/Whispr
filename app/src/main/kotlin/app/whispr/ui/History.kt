package app.whispr.ui

import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.whispr.Graph
import app.whispr.R
import app.whispr.access.Inserter
import app.whispr.data.HistoryEntry
import app.whispr.data.Settings
import kotlinx.coroutines.launch

@Composable
fun History(graph: Graph, settings: Settings, say: (String) -> Unit) {
    val dao = graph.database.history()
    val scope = rememberCoroutineScope()
    var query by rememberSaveable { mutableStateOf("") }
    var opened by rememberSaveable { mutableLongStateOf(-1) }
    var asking by remember { mutableStateOf(false) }
    val found by remember(query) { dao.search(query.trim()) }.collectAsStateWithLifecycle(null)
    val entries = found ?: emptyList()

    Row(Modifier.fillMaxSize(), Arrangement.Center) {
        LazyColumn(Modifier.widthIn(max = 640.dp).fillMaxSize().padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            item {
                Title(stringResource(R.string.history)) { if (entries.isNotEmpty() && query.isEmpty()) TextButton({ asking = true }) { Text(stringResource(R.string.clear_history)) } }
                OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth().padding(vertical = 8.dp), placeholder = { Text(stringResource(R.string.search)) }, singleLine = true, shape = MaterialTheme.shapes.large)
                if (!settings.keepHistory) Hint(stringResource(R.string.history_off))
                if (found?.isEmpty() == true) Hint(stringResource(if (query.isBlank()) R.string.history_empty else R.string.history_none), Modifier.padding(4.dp))
            }
            items(entries, { it.id }) { e ->
                Group(Modifier.animateItem()) {
                    if (e.id == opened) Opened(e, say) { scope.launch { dao.delete(e.id) } } else Entry(e) { opened = e.id }
                }
            }
            item { }
        }
    }
    if (asking) AlertDialog(
        onDismissRequest = { asking = false },
        title = { Text(stringResource(R.string.clear_history_ask)) },
        text = { Text(stringResource(R.string.clear_history_text)) },
        confirmButton = { TextButton({ asking = false; scope.launch { dao.clear() } }) { Text(stringResource(R.string.clear_history)) } },
        dismissButton = { TextButton({ asking = false }) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
private fun Opened(e: HistoryEntry, say: (String) -> Unit, onDelete: () -> Unit) {
    val context = LocalContext.current
    val copied = stringResource(R.string.copied)
    Column(Modifier.padding(horizontal = 18.dp, vertical = 12.dp)) {
        SelectionContainer { Text(e.text, style = MaterialTheme.typography.bodyLarge) }
        if (e.heard != e.text) {
            Text(stringResource(R.string.heard_as), Modifier.padding(top = 10.dp), MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelMedium)
            Hint(e.heard)
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(whenAndWhat(e), Modifier.weight(1f), MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
            IconAction(R.drawable.ic_copy, stringResource(R.string.copy)) { Inserter.copy(context, e.text); say(copied) }
            IconAction(R.drawable.ic_share, stringResource(R.string.share)) { context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, e.text), null)) }
            IconAction(R.drawable.ic_delete, stringResource(R.string.delete), onDelete)
        }
    }
}
