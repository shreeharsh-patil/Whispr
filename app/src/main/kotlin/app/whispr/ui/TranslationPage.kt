package app.whispr.ui

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.whispr.Graph
import app.whispr.R
import app.whispr.data.Settings
import app.whispr.packs.Direction
import app.whispr.packs.PackState
import app.whispr.packs.Translations
import kotlinx.coroutines.launch

/** The two files of a direction seen as one download. */
fun Map<String, PackState>.of(d: Direction): PackState {
    val both = listOf(d.model, d.vocabulary).map { it to (this[it.id] ?: PackState.Absent) }
    both.firstNotNullOfOrNull { it.second as? PackState.Failed }?.let { return it }
    val done = both.sumOf { (p, s) -> when (s) { is PackState.Ready, PackState.Checking -> p.bytes; is PackState.Downloading -> s.done; else -> 0 } }
    return when {
        both.all { it.second is PackState.Ready } -> PackState.Ready(d.bytes)
        both.any { it.second is PackState.Downloading } -> PackState.Downloading(done, d.bytes)
        both.any { it.second == PackState.Checking } -> PackState.Checking
        else -> PackState.Absent
    }
}

@Composable
fun translationSummary(s: Settings): String =
    Translations.target(s.translateTo)?.let { stringResource(R.string.translate_to, it.name) } ?: stringResource(R.string.translate_off)

@Composable
fun TranslationPage(graph: Graph, s: Settings, onBack: () -> Unit) = Page {
    val scope = rememberCoroutineScope()
    val states by graph.packs.states.collectAsStateWithLifecycle()
    fun choose(code: String) {
        scope.launch { graph.settings.update { it.copy(translateTo = code) } }
        Translations.needed(s.languages, code).forEach(graph.packs::fetch)
    }

    Title(stringResource(R.string.translate), onBack = onBack)
    Hint(stringResource(R.string.translate_text), Modifier.padding(bottom = 16.dp))

    val needed = Translations.needed(s.languages, s.translateTo)
    val spare = Translations.directions.filter { it !in needed && states.of(it) != PackState.Absent }
    if (s.translateTo.isNotEmpty() && needed.isEmpty()) {
        Hint(stringResource(R.string.translate_add_source, Translations.name(s.translateTo)), Modifier.padding(bottom = 16.dp))
    }
    if (needed.isNotEmpty()) {
        Section(stringResource(R.string.translate_files))
        Group { needed.forEachIndexed { i, d -> if (i > 0) Line(); DirectionRow(graph, d, states.of(d), false) } }
        if (needed.any { states.of(it) == PackState.Absent }) {
            Button({ needed.forEach(graph.packs::fetch) }, Modifier.padding(top = 12.dp)) { Text(stringResource(R.string.download)) }
        }
    }

    Section(stringResource(R.string.translate_row))
    Group {
        RadioRow(stringResource(R.string.translate_off), stringResource(R.string.translate_none), s.translateTo.isEmpty()) { choose("") }
        for (t in Translations.targets) {
            Line()
            RadioRow(if (t.name == t.nativeName) t.name else "${t.name} \u2013 ${t.nativeName}", null, s.translateTo == t.code) { choose(t.code) }
        }
    }

    if (spare.isNotEmpty()) {
        Section(stringResource(R.string.translate_other))
        Group { spare.forEachIndexed { i, d -> if (i > 0) Line(); DirectionRow(graph, d, states.of(d), true) } }
    }
}

@Composable
private fun DirectionRow(graph: Graph, d: Direction, state: PackState, spare: Boolean) {
    Row(Modifier.fillMaxWidth().padding(start = 18.dp, end = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        val size = stringResource(R.string.size_mb, (d.bytes / 1_000_000).toInt())
        RowText(stringResource(R.string.direction, Translations.name(d.from), Translations.name(d.to)), packText(state).ifEmpty { size }, Modifier.weight(1f))
        when (state) {
            is PackState.Failed -> TextButton({ graph.packs.fetch(d) }) { Text(stringResource(R.string.retry)) }
            is PackState.Downloading -> TextButton({ graph.packs.stop(d.model); graph.packs.stop(d.vocabulary) }) { Text(stringResource(R.string.cancel)) }
            else -> {}
        }
        if (spare && state is PackState.Ready) IconAction(R.drawable.ic_delete, stringResource(R.string.delete)) {
            graph.engine.release()
            graph.packs.delete(d.model)
            graph.packs.delete(d.vocabulary)
        }
    }
    if (state is PackState.Downloading) LinearProgressIndicator({ state.done.toFloat() / state.total }, Modifier.fillMaxWidth().padding(horizontal = 18.dp).padding(bottom = 8.dp))
}
