package app.bolipi.ui

import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.selection.toggleable
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.bolipi.Graph
import app.bolipi.R
import app.bolipi.data.Settings
import app.bolipi.overlay.Blob
import app.bolipi.overlay.BlobMood
import app.bolipi.packs.Catalog
import app.bolipi.packs.PackState
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.sin

private const val LAST = 4

@Composable
fun Onboarding(graph: Graph, settings: Settings) {
    var page by rememberSaveable { mutableIntStateOf(0) }
    val scope = rememberCoroutineScope()
    BackHandler(page > 0) { page-- }
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(Modifier.safeDrawingPadding().imePadding().padding(horizontal = 24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Row(Modifier.padding(top = 20.dp).fillMaxWidth(), Arrangement.spacedBy(6.dp)) {
                for (i in 0..LAST) Box(Modifier.weight(1f).height(4.dp).clip(CircleShape).background(if (i <= page) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant))
            }
            AnimatedContent(page, Modifier.weight(1f).widthIn(max = 520.dp), { (slideInHorizontally { it / 6 * (if (targetState > initialState) 1 else -1) } + fadeIn()) togetherWith fadeOut() }, label = "page") { p ->
                when (p) {
                    0 -> Hello { page = 1 }
                    1 -> Pick(graph, settings) { page = 2 }
                    2 -> Mic { page = 3 }
                    3 -> Access { page = 4 }
                    else -> TryIt { scope.launch { graph.settings.update { it.copy(onboarded = true) } } }
                }
            }
            // the bubble works from the last page on, so that it can be tried there
            LaunchedEffect(page) { if (page == LAST) graph.trying.value = true }
        }
    }
}

@Composable
private fun Page(title: String, button: String, enabled: Boolean = true, onNext: () -> Unit, content: @Composable ColumnScope.() -> Unit) = Column(Modifier.fillMaxSize()) {
    Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(top = 32.dp, bottom = 16.dp)) {
        Text(title, Modifier.semantics { heading() }, style = MaterialTheme.typography.displaySmall)
        Spacer(Modifier.height(14.dp))
        content()
    }
    Button(onNext, Modifier.fillMaxWidth().padding(vertical = 16.dp).height(56.dp), enabled) { Text(button) }
}

@Composable
private fun Hello(onNext: () -> Unit) = Page(stringResource(R.string.hello_title), stringResource(R.string.begin), onNext = onNext) {
    // decoration: a gentle movement that does not pretend to listen
    val start = rememberSaveable { System.nanoTime() }
    Blob(BlobMood.LISTEN, { val t = (System.nanoTime() - start) / 1e9f; 0.25f * abs(sin(0.8f * t)) }, Ink.drop, Ink.dropDeep, Modifier.padding(vertical = 12.dp).size(220.dp).align(Alignment.CenterHorizontally))
    Text(stringResource(R.string.hello_text), style = MaterialTheme.typography.bodyLarge)
    Spacer(Modifier.height(14.dp))
    Hint(stringResource(R.string.hello_private))
}

@Composable
private fun Pick(graph: Graph, settings: Settings, onNext: () -> Unit) {
    val states by graph.packs.states.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val wanted = settings.languages.mapNotNull(Catalog::language)
    val missing = wanted.map { it.pack }.distinct().filter { states[it.id] !is PackState.Ready }
    val busy = missing.any { states[it.id].let { s -> s is PackState.Downloading || s is PackState.Checking } }
    Page(
        stringResource(R.string.pick_title), stringResource(if (missing.isEmpty()) R.string.next else R.string.pick_download), enabled = wanted.isNotEmpty() && !busy,
        onNext = { if (missing.isEmpty()) onNext() else missing.forEach(graph.packs::fetch) },
    ) {
        Hint(stringResource(R.string.pick_text))
        Spacer(Modifier.height(16.dp))
        Group {
            Catalog.languages.forEachIndexed { i, l ->
                if (i > 0) Line()
                val on = l.code in settings.languages
                val s = states[l.pack.id]
                Row(
                    Modifier.fillMaxWidth().toggleable(on, role = Role.Checkbox) { scope.launch { graph.settings.update { it.copy(languages = toggled(it.languages, l.code) ?: it.languages) } } }.padding(horizontal = 18.dp),
                    Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
                ) {
                    Checkbox(on, null)
                    RowText(if (l.nativeName == l.name) l.name else "${l.name} \u2013 ${l.nativeName}", if (on && s != PackState.Absent) packText(s) else l.note.ifEmpty { null }, Modifier.weight(1f))
                }
            }
        }
    }
}

@Composable
private fun Mic(onNext: () -> Unit) {
    val allowed = rememberAllowed()
    Page(stringResource(R.string.mic_title), stringResource(if (allowed.microphone) R.string.next else R.string.mic_allow), onNext = { if (allowed.microphone) onNext() else allowed.askMicrophone() }) {
        Text(stringResource(R.string.mic_text), style = MaterialTheme.typography.bodyLarge)
        Spacer(Modifier.height(14.dp))
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) Hint(stringResource(R.string.mic_notice))
    }
}

@Composable
private fun Access(onNext: () -> Unit) {
    val allowed = rememberAllowed()
    val context = LocalContext.current
    Page(stringResource(R.string.access_title), stringResource(if (allowed.accessibility) R.string.next else R.string.access_open), onNext = { if (allowed.accessibility) onNext() else context.openAccessibilitySettings() }) {
        Text(stringResource(R.string.access_text), style = MaterialTheme.typography.bodyLarge)
        for (why in listOf(R.string.access_why_1, R.string.access_why_2)) Row(Modifier.padding(top = 8.dp), Arrangement.spacedBy(10.dp)) {
            Text("•", color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.bodyLarge)
            Text(stringResource(why), style = MaterialTheme.typography.bodyLarge)
        }
        Spacer(Modifier.height(14.dp))
        Hint(stringResource(R.string.access_not))
        if (!allowed.accessibility) {
            Spacer(Modifier.height(14.dp))
            Text(stringResource(R.string.access_steps), style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(20.dp))
            Hint(stringResource(R.string.access_restricted))
            TextButton(context::openAppInfo) { Text(stringResource(R.string.access_info)) }
        }
    }
}

@Composable
private fun TryIt(onNext: () -> Unit) {
    var text by rememberSaveable { mutableStateOf("") }
    Page(stringResource(R.string.try_title), stringResource(R.string.try_done), onNext = onNext) {
        Hint(stringResource(R.string.try_text))
        Spacer(Modifier.height(16.dp))
        OutlinedTextField(text, { text = it }, Modifier.fillMaxWidth(), placeholder = { Text(stringResource(R.string.try_hint)) }, minLines = 4, shape = MaterialTheme.shapes.large)
    }
}
