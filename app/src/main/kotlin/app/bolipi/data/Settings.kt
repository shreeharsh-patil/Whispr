package app.bolipi.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import app.bolipi.refine.Profile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

enum class ThemeChoice { SYSTEM, LIGHT, DARK }
enum class TalkMode { TAP, HOLD }
enum class BubbleSize(val dp: Int) { SMALL(44), MEDIUM(52), LARGE(62) }
enum class BubbleWhen { KEYBOARD, TEXT_FIELD, ALWAYS }

data class Settings(
    val onboarded: Boolean = false,
    val theme: ThemeChoice = ThemeChoice.SYSTEM,
    /** Codes to listen for; the first is the usual one. */
    val languages: List<String> = listOf("en"),
    val bubbleOn: Boolean = true,
    val bubbleWhen: BubbleWhen = BubbleWhen.KEYBOARD,
    val bubbleSize: BubbleSize = BubbleSize.MEDIUM,
    val bubbleRight: Boolean = true,
    /** Height of the bubble's middle as a share of the screen. */
    val bubbleY: Float = 0.42f,
    val motion: Float = 1f,
    val haptics: Boolean = true,
    val talkMode: TalkMode = TalkMode.TAP,
    val livePreview: Boolean = true,
    val profile: Profile = Profile.GENERAL,
    val punctuation: Boolean = true,
    val removeFillers: Boolean = true,
    val fixCorrections: Boolean = true,
    val spokenCommands: Boolean = true,
    val keepHistory: Boolean = true,
    /** 0: for ever. */
    val historyDays: Int = 30,
    /** Language to translate dictations into; empty: none. */
    val translateTo: String = "",
    val hiddenApps: Set<String> = emptySet(),
    val pauseMusic: Boolean = true,
    /** Keeps the model in memory between dictations. */
    val stayReady: Boolean = false,
)

private val Context.store: DataStore<Preferences> by preferencesDataStore("settings", ReplaceFileCorruptionHandler { emptyPreferences() })

class SettingsStore(context: Context, scope: CoroutineScope) {
    private val store = context.applicationContext.store

    /** Null until read from disk. */
    val loaded: StateFlow<Settings?> = store.data.map(::read).stateIn(scope, SharingStarted.Eagerly, null)
    val now: Settings get() = loaded.value ?: Settings()

    suspend fun update(change: (Settings) -> Settings) {
        store.edit { p -> write(p, change(read(p))) }
    }

    private object Key {
        val onboarded = booleanPreferencesKey("onboarded")
        val theme = stringPreferencesKey("theme")
        val languages = stringPreferencesKey("languages")
        val bubbleOn = booleanPreferencesKey("bubble_on")
        val bubbleWhen = stringPreferencesKey("bubble_when")
        val bubbleSize = stringPreferencesKey("bubble_size")
        val bubbleRight = booleanPreferencesKey("bubble_right")
        val bubbleY = floatPreferencesKey("bubble_y")
        val motion = floatPreferencesKey("motion")
        val haptics = booleanPreferencesKey("haptics")
        val talkMode = stringPreferencesKey("talk_mode")
        val livePreview = booleanPreferencesKey("live_preview")
        val profile = stringPreferencesKey("profile")
        val punctuation = booleanPreferencesKey("punctuation")
        val removeFillers = booleanPreferencesKey("remove_fillers")
        val fixCorrections = booleanPreferencesKey("fix_corrections")
        val spokenCommands = booleanPreferencesKey("spoken_commands")
        val keepHistory = booleanPreferencesKey("keep_history")
        val historyDays = intPreferencesKey("history_days")
        val translateTo = stringPreferencesKey("translate_to")
        val hiddenApps = stringSetPreferencesKey("hidden_apps")
        val pauseMusic = booleanPreferencesKey("pause_music")
        val stayReady = booleanPreferencesKey("stay_ready")
    }

    private inline fun <reified T : Enum<T>> named(name: String?, or: T): T = enumValues<T>().firstOrNull { it.name == name } ?: or

    private fun read(p: Preferences): Settings {
        val d = Settings()
        return Settings(
            onboarded = p[Key.onboarded] ?: d.onboarded,
            theme = named(p[Key.theme], d.theme),
            languages = p[Key.languages]?.split(',')?.filter { it.isNotEmpty() }?.ifEmpty { null } ?: d.languages,
            bubbleOn = p[Key.bubbleOn] ?: d.bubbleOn,
            bubbleWhen = named(p[Key.bubbleWhen], d.bubbleWhen),
            bubbleSize = named(p[Key.bubbleSize], d.bubbleSize),
            bubbleRight = p[Key.bubbleRight] ?: d.bubbleRight,
            bubbleY = (p[Key.bubbleY] ?: d.bubbleY).coerceIn(0f, 1f),
            motion = (p[Key.motion] ?: d.motion).coerceIn(0f, 1.5f),
            haptics = p[Key.haptics] ?: d.haptics,
            talkMode = named(p[Key.talkMode], d.talkMode),
            livePreview = p[Key.livePreview] ?: d.livePreview,
            profile = named(p[Key.profile], d.profile),
            punctuation = p[Key.punctuation] ?: d.punctuation,
            removeFillers = p[Key.removeFillers] ?: d.removeFillers,
            fixCorrections = p[Key.fixCorrections] ?: d.fixCorrections,
            spokenCommands = p[Key.spokenCommands] ?: d.spokenCommands,
            keepHistory = p[Key.keepHistory] ?: d.keepHistory,
            historyDays = p[Key.historyDays] ?: d.historyDays,
            translateTo = p[Key.translateTo] ?: d.translateTo,
            hiddenApps = p[Key.hiddenApps] ?: d.hiddenApps,
            pauseMusic = p[Key.pauseMusic] ?: d.pauseMusic,
            stayReady = p[Key.stayReady] ?: d.stayReady,
        )
    }

    private fun write(p: MutablePreferences, s: Settings) {
        p[Key.onboarded] = s.onboarded
        p[Key.theme] = s.theme.name
        p[Key.languages] = s.languages.joinToString(",")
        p[Key.bubbleOn] = s.bubbleOn
        p[Key.bubbleWhen] = s.bubbleWhen.name
        p[Key.bubbleSize] = s.bubbleSize.name
        p[Key.bubbleRight] = s.bubbleRight
        p[Key.bubbleY] = s.bubbleY
        p[Key.motion] = s.motion
        p[Key.haptics] = s.haptics
        p[Key.talkMode] = s.talkMode.name
        p[Key.livePreview] = s.livePreview
        p[Key.profile] = s.profile.name
        p[Key.punctuation] = s.punctuation
        p[Key.removeFillers] = s.removeFillers
        p[Key.fixCorrections] = s.fixCorrections
        p[Key.spokenCommands] = s.spokenCommands
        p[Key.keepHistory] = s.keepHistory
        p[Key.historyDays] = s.historyDays
        p[Key.translateTo] = s.translateTo
        p[Key.hiddenApps] = s.hiddenApps
        p[Key.pauseMusic] = s.pauseMusic
        p[Key.stayReady] = s.stayReady
    }
}
