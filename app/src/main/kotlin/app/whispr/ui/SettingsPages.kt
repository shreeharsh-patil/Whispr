package app.whispr.ui

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.whispr.BuildConfig
import app.whispr.Graph
import app.whispr.R
import app.whispr.access.FieldPolicy
import app.whispr.data.BubbleSize
import app.whispr.data.BubbleWhen
import app.whispr.data.Settings
import app.whispr.data.TalkMode
import app.whispr.data.ThemeChoice
import app.whispr.refine.Profile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

const val TRANSLATE = "translate"
const val APPS = "apps"
const val PRIVACY = "privacy"

@Composable
fun SettingsPage(graph: Graph, s: Settings, onOpen: (String) -> Unit) = Page {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    fun set(change: (Settings) -> Settings) { scope.launch { graph.settings.update(change) } }

    Title(stringResource(R.string.settings))

    Group(Modifier.padding(top = 12.dp)) { LinkRow(stringResource(R.string.translate_row), translationSummary(s)) { onOpen(TRANSLATE) } }

    Section(stringResource(R.string.set_bubble))
    Group {
        SwitchRow(stringResource(R.string.set_bubble_on), s.bubbleOn) { v -> set { it.copy(bubbleOn = v) } }
        Line()
        Choices(stringResource(R.string.set_when), listOf(BubbleWhen.KEYBOARD to stringResource(R.string.when_keyboard), BubbleWhen.TEXT_FIELD to stringResource(R.string.when_field), BubbleWhen.ALWAYS to stringResource(R.string.when_always)), s.bubbleWhen) { v -> set { it.copy(bubbleWhen = v) } }
        Line()
        Choices(stringResource(R.string.set_talk), listOf(TalkMode.TAP to stringResource(R.string.talk_tap), TalkMode.HOLD to stringResource(R.string.talk_hold)), s.talkMode) { v -> set { it.copy(talkMode = v) } }
        Line()
        Choices(stringResource(R.string.set_size), listOf(BubbleSize.SMALL to stringResource(R.string.size_small), BubbleSize.MEDIUM to stringResource(R.string.size_medium), BubbleSize.LARGE to stringResource(R.string.size_large)), s.bubbleSize) { v -> set { it.copy(bubbleSize = v) } }
        Line()
        Choices(stringResource(R.string.set_side), listOf(false to stringResource(R.string.side_left), true to stringResource(R.string.side_right)), s.bubbleRight) { v -> set { it.copy(bubbleRight = v) } }
        Line()
        Choices(stringResource(R.string.set_motion), listOf(0f to stringResource(R.string.motion_off), 0.5f to stringResource(R.string.motion_calm), 1f to stringResource(R.string.motion_full)), s.motion) { v -> set { it.copy(motion = v) } }
        Line()
        SwitchRow(stringResource(R.string.set_preview), s.livePreview) { v -> set { it.copy(livePreview = v) } }
        Line()
        SwitchRow(stringResource(R.string.set_haptics), s.haptics) { v -> set { it.copy(haptics = v) } }
        Line()
        SwitchRow(stringResource(R.string.set_music), s.pauseMusic) { v -> set { it.copy(pauseMusic = v) } }
    }
    Hint(stringResource(R.string.set_drag_hint), Modifier.padding(start = 4.dp, top = 8.dp))

    Section(stringResource(R.string.set_profile))
    Group {
        val profiles = listOf(
            Triple(Profile.GENERAL, R.string.profile_general, R.string.profile_general_text),
            Triple(Profile.MESSAGING, R.string.profile_messaging, R.string.profile_messaging_text),
            Triple(Profile.EMAIL, R.string.profile_email, R.string.profile_email_text),
            Triple(Profile.NOTES, R.string.profile_notes, R.string.profile_notes_text),
            Triple(Profile.PROFESSIONAL, R.string.profile_professional, R.string.profile_professional_text),
        )
        profiles.forEachIndexed { i, (p, name, text) ->
            if (i > 0) Line()
            RadioRow(stringResource(name), stringResource(text), s.profile == p) { set { it.copy(profile = p) } }
        }
    }

    Section(stringResource(R.string.set_text))
    Group {
        SwitchRow(stringResource(R.string.set_punctuation), s.punctuation, stringResource(R.string.set_punctuation_text)) { v -> set { it.copy(punctuation = v) } }
        Line()
        SwitchRow(stringResource(R.string.set_fillers), s.removeFillers) { v -> set { it.copy(removeFillers = v) } }
        Line()
        SwitchRow(stringResource(R.string.set_corrections), s.fixCorrections, stringResource(R.string.set_corrections_text)) { v -> set { it.copy(fixCorrections = v) } }
        Line()
        SwitchRow(stringResource(R.string.set_commands), s.spokenCommands, stringResource(R.string.set_commands_text)) { v -> set { it.copy(spokenCommands = v) } }
    }

    Section(stringResource(R.string.set_privacy))
    Group {
        SwitchRow(stringResource(R.string.set_keep), s.keepHistory) { v -> set { it.copy(keepHistory = v) } }
        if (s.keepHistory) {
            Line()
            Choices(stringResource(R.string.set_days), listOf(7 to stringResource(R.string.days_7), 30 to stringResource(R.string.days_30), 90 to stringResource(R.string.days_90), 0 to stringResource(R.string.days_never)), s.historyDays) { v -> set { it.copy(historyDays = v) } }
        }
        Line()
        LinkRow(stringResource(R.string.set_hidden), stringResource(R.string.set_hidden_text)) { onOpen(APPS) }
        Line()
        LinkRow(stringResource(R.string.privacy_what)) { onOpen(PRIVACY) }
    }

    Section(stringResource(R.string.set_app))
    Group {
        Choices(stringResource(R.string.set_theme), listOf(ThemeChoice.SYSTEM to stringResource(R.string.theme_system), ThemeChoice.LIGHT to stringResource(R.string.theme_light), ThemeChoice.DARK to stringResource(R.string.theme_dark)), s.theme) { v -> set { it.copy(theme = v) } }
        Line()
        SwitchRow(stringResource(R.string.set_ready), s.stayReady, stringResource(R.string.set_ready_text)) { v -> set { it.copy(stayReady = v) } }
        Line()
        LinkRow(stringResource(R.string.set_battery), stringResource(R.string.set_battery_text), context::openAppInfo)
        Line()
        val last by graph.controller.last.collectAsStateWithLifecycle()
        val r = last
        RowText(
            stringResource(R.string.set_speed),
            if (r == null || r.audioMs == 0) stringResource(R.string.speed_none)
            else stringResource(R.string.speed_text, r.audioMs / 1000f, r.busyMs / 1000f, r.audioMs / maxOf(1f, r.busyMs.toFloat()), r.finishMs, r.loadMs),
            Modifier.padding(horizontal = 18.dp),
        )
    }
    Hint(stringResource(R.string.set_version, BuildConfig.VERSION_NAME), Modifier.padding(start = 4.dp, top = 12.dp))
}

private data class InstalledApp(val id: String, val name: String)

private fun installed(context: Context): List<InstalledApp> {
    val pm = context.packageManager
    return pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
        .map { InstalledApp(it.activityInfo.packageName, it.loadLabel(pm).toString()) }
        .distinctBy { it.id }.filter { it.id != context.packageName }.sortedBy { it.name.lowercase() }
}

@Composable
fun HiddenApps(graph: Graph, s: Settings, onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val apps by produceState(emptyList<InstalledApp>()) { value = withContext(Dispatchers.IO) { installed(context) } }
    Row(Modifier.fillMaxSize(), Arrangement.Center) {
        LazyColumn(Modifier.widthIn(max = 640.dp).fillMaxSize().padding(horizontal = 20.dp)) {
            item { Title(stringResource(R.string.set_hidden), onBack = onBack) }
            items(apps, { it.id }) { a ->
                val always = FieldPolicy.isFinancial(a.id)
                SwitchRow(a.name, always || a.id in s.hiddenApps, if (always) stringResource(R.string.always_hidden) else null, enabled = !always) { on ->
                    scope.launch { graph.settings.update { it.copy(hiddenApps = if (on) it.hiddenApps + a.id else it.hiddenApps - a.id) } }
                }
            }
        }
    }
}

@Composable
fun Privacy(onBack: () -> Unit) = Page {
    Title(stringResource(R.string.privacy_what), onBack = onBack)
    Text(stringResource(R.string.privacy_text), Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodyLarge)
}
