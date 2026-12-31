package app.whispr.ui

import android.text.format.DateUtils
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.whispr.Graph
import app.whispr.R
import app.whispr.data.HistoryEntry
import app.whispr.data.Settings
import app.whispr.data.Totals
import app.whispr.overlay.Blob
import app.whispr.overlay.BlobMood
import app.whispr.packs.Catalog
import app.whispr.packs.PackState
import app.whispr.packs.Translations
import kotlinx.coroutines.launch

@Composable
fun Home(graph: Graph, settings: Settings, onLanguages: () -> Unit, onHistory: () -> Unit, onTranslation: () -> Unit) = Page {
    val allowed = rememberAllowed()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val states by graph.packs.states.collectAsStateWithLifecycle()
    val hasPack = settings.languages.mapNotNull(Catalog::language).any { states[it.pack.id] is PackState.Ready }
    val since = remember { System.currentTimeMillis() - 7 * DateUtils.DAY_IN_MILLIS }
    val totals by remember { graph.database.history().totals(since) }.collectAsStateWithLifecycle(Totals(0, 0, 0))
    val recent by remember { graph.database.history().search("") }.collectAsStateWithLifecycle(emptyList())
    var text by rememberSaveable { mutableStateOf("") }

    Title(stringResource(R.string.app_name))
    when {
        !hasPack -> Status(stringResource(R.string.missing_pack), stringResource(R.string.trouble_no_pack), stringResource(R.string.fix), onLanguages)
        !allowed.microphone -> Status(stringResource(R.string.missing_mic), stringResource(R.string.mic_text), stringResource(R.string.fix), allowed.askMicrophone)
        !allowed.accessibility -> Status(stringResource(R.string.missing_access), stringResource(R.string.access_steps), stringResource(R.string.fix), context::openAccessibilitySettings)
        !settings.bubbleOn -> Status(stringResource(R.string.paused), stringResource(R.string.paused_text), stringResource(R.string.turn_on)) { scope.launch { graph.settings.update { it.copy(bubbleOn = true) } } }
        else -> Status(stringResource(R.string.ready), stringResource(R.string.ready_text), null) {}
    }
    OutlinedTextField(text, { text = it }, Modifier.fillMaxWidth().padding(top = 16.dp), label = { Text(stringResource(R.string.practice)) }, minLines = 2, maxLines = 6, shape = MaterialTheme.shapes.large)

    Group(Modifier.padding(top = 16.dp)) {
        val missing = Translations.needed(settings.languages, settings.translateTo).any { !graph.packs.isReady(it) }
        LinkRow(stringResource(R.string.translate_row), if (missing) stringResource(R.string.translate_missing) else translationSummary(settings), onTranslation)
    }

    if (totals.dictations > 0) {
        Section(stringResource(R.string.this_week))
        Group {
            Row(Modifier.fillMaxWidth().padding(18.dp), Arrangement.SpaceBetween) {
                Figure("%,d".format(totals.words), stringResource(R.string.words_label))
                Figure("%,d".format(if (totals.audioMs > 0) totals.words * 60_000L / totals.audioMs else 0), stringResource(R.string.pace_label))
                Figure("%,d".format(totals.dictations), stringResource(R.string.dictations_label))
            }
        }
    }
    Section(stringResource(R.string.recent))
    if (recent.isEmpty()) Hint(stringResource(if (settings.keepHistory) R.string.recent_empty else R.string.history_off), Modifier.padding(start = 4.dp))
    else Group { recent.take(3).forEachIndexed { i, e -> if (i > 0) Line(); Entry(e, onHistory) } }
}

@Composable
private fun Status(title: String, text: String, button: String?, onClick: () -> Unit) =
    Surface(Modifier.fillMaxWidth().padding(top = 8.dp), MaterialTheme.shapes.large, if (button == null) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainer) {
        Row(Modifier.padding(18.dp), Arrangement.spacedBy(14.dp), Alignment.CenterVertically) {
            if (button == null) Blob(BlobMood.BREATHE, { 0f }, Ink.drop, Ink.dropDeep, Modifier.size(40.dp), fill = { 0.78f })
            else Icon(painterResource(R.drawable.ic_alert), null, Modifier.size(28.dp), MaterialTheme.colorScheme.error)
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleMedium)
                Text(text, style = MaterialTheme.typography.bodyMedium)
            }
            if (button != null) Button(onClick) { Text(button) }
        }
    }

@Composable
private fun Figure(n: String, label: String) = Column {
    Text(n, style = MaterialTheme.typography.headlineMedium)
    Text(label, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
}

@Composable
fun Entry(e: HistoryEntry, onClick: () -> Unit) = Surface(onClick, Modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.surfaceContainer) {
    Column(Modifier.padding(horizontal = 18.dp, vertical = 12.dp)) {
        Text(e.text, style = MaterialTheme.typography.bodyLarge, maxLines = 3, overflow = TextOverflow.Ellipsis)
        Text(whenAndWhat(e), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
fun whenAndWhat(e: HistoryEntry): String = DateUtils.getRelativeTimeSpanString(e.at, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS).toString() + " \u2013 " + (Catalog.language(e.language)?.name ?: e.language)
