package app.bolipi.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Switch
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.bolipi.Graph
import app.bolipi.R
import app.bolipi.data.Settings
import app.bolipi.packs.Catalog
import app.bolipi.packs.Language
import app.bolipi.packs.Pack
import app.bolipi.packs.PackProblem
import app.bolipi.packs.PackState
import app.bolipi.packs.Translations
import kotlinx.coroutines.launch

const val MOST_LANGUAGES = 3

/** The list with [code] switched on or off, or null if it is full. Of two spellings of a language only one stays; the last one cannot go. */
fun toggled(now: List<String>, code: String): List<String>? {
    if (code in now) return (now - code).ifEmpty { now }
    val twin = now.indexOfFirst { Catalog.sameSpeech(it, code) }
    if (twin >= 0) return now.toMutableList().also { it[twin] = code }
    return if (now.size >= MOST_LANGUAGES) null else now + code
}

@Composable
fun packText(s: PackState?): String = when (s) {
    is PackState.Downloading -> stringResource(R.string.downloading, (s.done * 100 / s.total).toInt())
    PackState.Checking -> stringResource(R.string.checking)
    is PackState.Ready -> stringResource(R.string.installed)
    is PackState.Failed -> stringResource(problemText(s.why))
    else -> ""
}

private fun problemText(p: PackProblem) = when (p) {
    PackProblem.OFFLINE -> R.string.problem_offline
    PackProblem.SERVER -> R.string.problem_server
    PackProblem.DAMAGED -> R.string.problem_damaged
    PackProblem.NO_SPACE -> R.string.problem_space
    PackProblem.NOT_A_PACK -> R.string.problem_not_pack
}

@Composable
fun Languages(graph: Graph, settings: Settings, say: (String) -> Unit) = Page {
    val states by graph.packs.states.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val notPack = stringResource(R.string.problem_not_pack)
    val full = stringResource(R.string.too_many)
    var doomed by remember { mutableStateOf<Pack?>(null) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) graph.packs.import({ context.contentResolver.openInputStream(uri) ?: throw java.io.IOException() }) { pack ->
            if (pack == null) scope.launch { say(notPack) }
        }
    }

    Title(stringResource(R.string.languages))
    Hint(stringResource(R.string.languages_text), Modifier.padding(bottom = 16.dp))
    val (on, off) = Catalog.languages.partition { it.code in settings.languages }
    val shown = on.sortedBy { settings.languages.indexOf(it.code) } + off
    Group {
        shown.forEachIndexed { i, l ->
            if (i > 0) Line()
            LanguageRow(l, states[l.pack.id], l.code in settings.languages, settings.languages.firstOrNull() == l.code && settings.languages.size > 1,
                onToggle = {
                    val next = toggled(settings.languages, l.code)
                    if (next == null) say(full) else {
                        scope.launch { graph.settings.update { it.copy(languages = next) } }
                        if (l.code in next) {
                            graph.packs.fetch(l.pack)
                            Translations.needed(next, settings.translateTo).forEach(graph.packs::fetch)
                        }
                    }
                },
                onFetch = { graph.packs.fetch(l.pack) },
                onStop = { graph.packs.stop(l.pack) },
                onFirst = if (l.code in settings.languages.drop(1)) ({ scope.launch { graph.settings.update { it.copy(languages = listOf(l.code) + (it.languages - l.code)) } } }) else null,
            )
        }
    }

    val here = Catalog.packs.filter { states[it.id] is PackState.Ready }
    if (here.isNotEmpty()) {
        Section(stringResource(R.string.downloaded_packs))
        Group {
            here.forEachIndexed { i, p ->
                if (i > 0) Line()
                Row(Modifier.fillMaxWidth().padding(start = 18.dp, end = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    RowText(names(p), stringResource(R.string.size_mb, mb((states[p.id] as PackState.Ready).bytes)), Modifier.weight(1f))
                    IconAction(R.drawable.ic_delete, stringResource(R.string.delete)) { doomed = p }
                }
            }
        }
        Hint(stringResource(R.string.packs_total, mb(here.sumOf { (states[it.id] as PackState.Ready).bytes })), Modifier.padding(start = 4.dp, top = 8.dp))
    }
    Group(Modifier.padding(top = 24.dp)) { LinkRow(stringResource(R.string.import_pack), stringResource(R.string.import_pack_text)) { picker.launch(arrayOf("application/gzip", "application/x-gzip", "application/octet-stream")) } }

    doomed?.let { p ->
        AlertDialog(
            onDismissRequest = { doomed = null },
            title = { Text(stringResource(R.string.delete_pack)) },
            text = { Text(stringResource(R.string.delete_pack_text, names(p))) },
            confirmButton = { TextButton({ graph.engine.release(); graph.packs.delete(p); doomed = null }) { Text(stringResource(R.string.delete)) } },
            dismissButton = { TextButton({ doomed = null }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}

private fun mb(bytes: Long) = (bytes / 1_000_000).toInt()
private fun names(p: Pack) = Catalog.languages.filter { it.pack == p && '-' !in it.code }.joinToString { it.name }

@Composable
private fun LanguageRow(l: Language, s: PackState?, on: Boolean, usual: Boolean, onToggle: () -> Unit, onFetch: () -> Unit, onStop: () -> Unit, onFirst: (() -> Unit)?) {
    Row(Modifier.fillMaxWidth().toggleable(on, role = Role.Switch) { onToggle() }.padding(horizontal = 18.dp).heightIn(min = 60.dp), Arrangement.spacedBy(16.dp), Alignment.CenterVertically) {
        val state = when {
            on && s !is PackState.Ready -> packText(s)
            usual -> stringResource(R.string.usual)
            l.note.isNotEmpty() -> l.note
            s is PackState.Ready -> stringResource(R.string.installed)
            else -> stringResource(R.string.size_mb, mb(l.pack.bytes))
        }
        RowText(if (l.nativeName == l.name) l.name else "${l.name} \u2013 ${l.nativeName}", state.ifEmpty { null }, Modifier.weight(1f))
        Switch(on, null)
    }
    if (!on) return
    if (s is PackState.Downloading) LinearProgressIndicator({ s.done.toFloat() / s.total }, Modifier.fillMaxWidth().padding(horizontal = 18.dp))
    Row(Modifier.padding(horizontal = 8.dp)) {
        when (s) {
            PackState.Absent -> TextButton(onFetch) { Text(stringResource(R.string.download)) }
            is PackState.Failed -> TextButton(onFetch) { Text(stringResource(R.string.retry)) }
            is PackState.Downloading -> TextButton(onStop) { Text(stringResource(R.string.cancel)) }
            else -> {}
        }
        if (onFirst != null) TextButton(onFirst) { Text(stringResource(R.string.make_usual)) }
    }
}
