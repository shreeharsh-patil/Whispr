package app.whispr

import android.app.Application
import android.content.Context
import android.os.Build
import app.whispr.data.WhisprDatabase
import app.whispr.data.DictionaryWord
import app.whispr.data.SettingsStore
import app.whispr.dictation.DictationController
import app.whispr.packs.PackStore
import app.whispr.refine.Refiner
import app.whispr.speech.SpeechEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import java.io.File

/** The parts of the app that live as long as its process. */
class Graph(context: Context) {
    private val background = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val scope = MainScope()
    val settings = SettingsStore(context, background)
    val database = WhisprDatabase.open(context)
    val words: StateFlow<List<DictionaryWord>> = database.words().all().stateIn(background, SharingStarted.Eagerly, emptyList())
    val packs = PackStore(File(context.filesDir, "packs"), background)
    val engine = SpeechEngine(context)
    /** Set-up has reached the page where the bubble can be tried. */
    val trying = MutableStateFlow(false)
    val controller = DictationController(context, scope, settings, packs, words, database.history(), engine, Refiner())
}

class WhisprApp : Application() {
    /** Built on first use: the speech engine's process has an Application too and needs none of it. */
    val graph: Graph by lazy { Graph(this) }

    override fun onCreate() {
        super.onCreate()
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P || !getProcessName().endsWith(":engine")) graph
    }
}

val Context.graph: Graph get() = (applicationContext as WhisprApp).graph
