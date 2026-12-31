package app.whispr.ui

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import app.whispr.Graph
import app.whispr.R
import app.whispr.data.Settings
import kotlinx.coroutines.launch

private enum class Tab(@param:StringRes val title: Int, @param:DrawableRes val icon: Int) {
    HOME(R.string.home, R.drawable.ic_home),
    HISTORY(R.string.history, R.drawable.ic_history),
    DICTIONARY(R.string.dictionary, R.drawable.ic_words),
    LANGUAGES(R.string.languages, R.drawable.ic_language),
    SETTINGS(R.string.settings, R.drawable.ic_settings),
}

@Composable
fun Tabs(graph: Graph, settings: Settings) {
    val nav = rememberNavController()
    val at by nav.currentBackStackEntryAsState()
    val bar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val say: (String) -> Unit = { scope.launch { bar.currentSnackbarData?.dismiss(); bar.showSnackbar(it) } }
    // always to the tab's first page: a kept one would bring back a page of the settings that was opened from Home
    fun go(t: Tab) = nav.navigate(t.name) {
        popUpTo(nav.graph.findStartDestination().id)
        launchSingleTop = true
    }
    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        snackbarHost = { SnackbarHost(bar) },
        bottomBar = {
            NavigationBar(containerColor = MaterialTheme.colorScheme.surfaceContainer) {
                for (t in Tab.entries) NavigationBarItem(
                    at?.destination?.route?.startsWith(t.name) == true, { go(t) },
                    { Icon(painterResource(t.icon), null, Modifier.size(24.dp)) },
                    label = { Text(stringResource(t.title), maxLines = 1, softWrap = false, overflow = TextOverflow.Visible, style = MaterialTheme.typography.labelSmall) },
                )
            }
        },
    ) { pad ->
        NavHost(nav, Tab.HOME.name, Modifier.padding(pad).consumeWindowInsets(pad).imePadding()) {
            composable(Tab.HOME.name) { Home(graph, settings, onLanguages = { go(Tab.LANGUAGES) }, onHistory = { go(Tab.HISTORY) }, onTranslation = { nav.navigate("${Tab.SETTINGS.name}/$TRANSLATE") }) }
            composable(Tab.HISTORY.name) { History(graph, settings, say) }
            composable(Tab.DICTIONARY.name) { Dictionary(graph) }
            composable(Tab.LANGUAGES.name) { Languages(graph, settings, say) }
            composable(Tab.SETTINGS.name) { SettingsPage(graph, settings, onOpen = { nav.navigate("${Tab.SETTINGS.name}/$it") }) }
            composable("${Tab.SETTINGS.name}/$TRANSLATE") { TranslationPage(graph, settings, nav::popBackStack) }
            composable("${Tab.SETTINGS.name}/$APPS") { HiddenApps(graph, settings, nav::popBackStack) }
            composable("${Tab.SETTINGS.name}/$PRIVACY") { Privacy(nav::popBackStack) }
        }
    }
}

/** A scrolling page, not wider than is comfortable to read. */
@Composable
fun Page(content: @Composable ColumnScope.() -> Unit) = Row(Modifier.fillMaxSize(), Arrangement.Center) {
    Column(Modifier.widthIn(max = 640.dp).fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).padding(bottom = 32.dp), horizontalAlignment = Alignment.Start, content = content)
}
