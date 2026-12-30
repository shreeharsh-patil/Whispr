package app.whispr.access

import android.accessibilityservice.AccessibilityService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Rect
import android.os.Build
import android.provider.Settings
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import app.whispr.data.BubbleWhen
import app.whispr.dictation.Delivery
import app.whispr.dictation.DictationState
import app.whispr.dictation.TextTarget
import app.whispr.graph
import app.whispr.overlay.Bubble
import app.whispr.refine.FieldKind
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Knows where the text cursor is, shows the bubble there and types the result.
 *
 * It asks about the focused field only: its kind, app, name and position. What is written in it is read at one moment,
 * when a dictation is inserted, to put the text in the right place.
 */
class DictationAccessibilityService : AccessibilityService() {
    private val scope = MainScope()
    private lateinit var bubble: Bubble
    private lateinit var inserter: Inserter
    private var look: Job? = null

    private data class Focus(val node: AccessibilityNodeInfo, val app: String, val kind: FieldKind, val private: Boolean, val name: String, val place: Rect)
    private val focus = MutableStateFlow<Focus?>(null)
    /** Top edge of the keyboard, or null while there is none. */
    private val keyboard = MutableStateFlow<Int?>(null)
    /** The field for which the user has sent the bubble away. */
    private var dismissed: String? = null

    override fun onServiceConnected() {
        super.onServiceConnected()
        running.value = true
        // Android's cache of the screen goes stale here, since this service does not ask to hear of every change
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) setCacheEnabled(false)
        inserter = Inserter(this)
        bubble = Bubble(this, graph, scope, onStart = ::startDictation, onDismiss = {
            dismissed = focus.value?.let(::id)
            refresh()
        })
        scope.launch {
            combine(graph.settings.loaded, graph.controller.state, focus, keyboard, graph.trying) { s, state, f, k, trying ->
                val busy = state != DictationState.Idle
                val on = s != null && (s.onboarded || trying) && s.bubbleOn
                val wanted = on && f != null && id(f) != dismissed && (k != null || s.bubbleWhen == BubbleWhen.TEXT_FIELD)
                val always = on && s.bubbleWhen == BubbleWhen.ALWAYS && dismissed == null
                (busy || wanted || (always && !blocked)) to k
            }.collect { (show, k) -> bubble.place(show, k) }
        }
        refresh()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent) {
        if (event.eventType == AccessibilityEvent.TYPE_VIEW_FOCUSED) touched = event.source
        refresh()
    }

    /** What last got the focus. */
    @Volatile private var touched: AccessibilityNodeInfo? = null

    /**
     * The text field with the cursor. Apps made with Compose answer [findFocus] with their whole surface until the
     * field itself has been asked about, so what the focus event pointed to counts too, if it is in the same window.
     */
    private fun focusedField(): AccessibilityNodeInfo? {
        fun AccessibilityNodeInfo.isField() = refresh() && isFocused && isEditable && isEnabled
        val found = findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: return null
        return found.takeIf { it.isField() } ?: touched?.takeIf { it.windowId == found.windowId && it.isField() }
    }

    override fun onInterrupt() = Unit

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        bubble.screenChanged()
        refresh()
    }

    override fun onUnbind(intent: Intent?): Boolean {
        shutDown()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        shutDown()
        scope.cancel()
        super.onDestroy()
    }

    private fun shutDown() {
        if (!running.value) return
        running.value = false
        graph.controller.cancel()
        bubble.close()
    }

    /** Looks once things have settled: focus, keyboard and windows change in bursts. */
    private fun refresh() {
        look?.cancel()
        look = scope.launch {
            delay(60)
            update()
            delay(350) // keyboards slide in and out
            update()
        }
    }

    /** The app in front must not see the bubble even without a text field ("always" mode). */
    private var blocked = false

    private suspend fun update() {
        val (found, top, front) = withContext(Dispatchers.Default) {
            val windows = windows
            val ime = windows.firstOrNull { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }?.let { w -> Rect().also(w::getBoundsInScreen) }
            val top = ime?.takeIf { it.height() > resources.displayMetrics.density * 80 }?.top
            val front = windows.firstOrNull { it.type == AccessibilityWindowInfo.TYPE_APPLICATION && it.isFocused }?.root?.packageName?.toString().orEmpty()
            Triple(look(), top, front)
        }
        blocked = FieldPolicy.isFinancial(front) || front in graph.settings.now.hiddenApps
        if (dismissed != null && found?.let(::id) != dismissed && (found != null || graph.settings.now.bubbleWhen != BubbleWhen.ALWAYS)) dismissed = null
        keyboard.value = top
        focus.value = found
    }

    private fun look(): Focus? {
        val node = focusedField() ?: return null
        val app = node.packageName?.toString() ?: return null
        val editor = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) inputMethod?.takeIf { it.currentInputStarted }?.currentInputEditorInfo?.takeIf { it.packageName == app } else null
        val facts = FieldFacts(
            app = app,
            inputType = editor?.inputType?.takeIf { it != 0 } ?: node.inputType,
            imeOptions = editor?.imeOptions ?: 0,
            password = node.isPassword,
            multiLine = node.isMultiLine,
            viewId = node.viewIdResourceName.orEmpty() + " " + editor?.fieldName.orEmpty(),
            hint = node.hintText?.toString().orEmpty() + " " + editor?.hintText?.toString().orEmpty(),
        )
        val kind = FieldPolicy.kind(facts, graph.settings.now.hiddenApps) ?: return null
        return Focus(node, app, kind, FieldPolicy.isPrivate(facts.imeOptions), facts.viewId, Rect().also(node::getBoundsInScreen))
    }

    private fun id(f: Focus) = "${f.app}/${f.name}/${f.place.left}"

    private fun startDictation() {
        val f = focus.value
        graph.controller.start(object : TextTarget {
            override val field = f?.kind ?: FieldKind.TEXT
            override val private = f?.private == true
            override suspend fun deliver(text: String): Delivery {
                val done = withContext(Dispatchers.Default) {
                    // the cursor may have moved on to another app or field meanwhile: its text is not ours to touch
                    val here = look()
                    here != null && f != null && here.app == f.app && (here.node == f.node || here.name == f.name) && inserter.insert(here.node, text, here.kind)
                }
                if (done) return Delivery.INSERTED
                Inserter.copy(this@DictationAccessibilityService, text)
                return Delivery.COPIED
            }
        })
    }

    companion object {
        private val running = MutableStateFlow(false)
        /** Whether Android has the service connected right now. */
        val isRunning: StateFlow<Boolean> = running

        fun isEnabled(context: Context): Boolean {
            val me = ComponentName(context, DictationAccessibilityService::class.java)
            return Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES).orEmpty()
                .split(':').any { ComponentName.unflattenFromString(it) == me }
        }
    }
}
