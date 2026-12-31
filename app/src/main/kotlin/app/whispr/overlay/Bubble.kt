package app.whispr.overlay

import android.accessibilityservice.AccessibilityService
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.PixelFormat
import android.graphics.Point
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.provider.Settings.Global
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.view.WindowInsets
import android.view.WindowManager
import android.view.WindowManager.LayoutParams
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.ComposeView
import androidx.core.animation.doOnEnd
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import app.whispr.Graph
import app.whispr.MainActivity
import app.whispr.data.Settings
import app.whispr.data.TalkMode
import app.whispr.dictation.Delivery
import app.whispr.dictation.DictationState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** What [BubbleContent] draws besides the dictation itself. Changes rarely; the animation has its own state. */
class BubbleLook {
    /** The card is wanted (it may still be opening or closing). */
    var open by mutableStateOf(false)
    var right by mutableStateOf(true)
    /** Middle of the closed bubble inside the window, from the top. */
    var anchor by mutableFloatStateOf(0f)
    /** Letting go now would cancel. */
    var away by mutableStateOf(false)
    var holding by mutableStateOf(false)
    var dragging by mutableStateOf(false)
}

/**
 * The floating window. It is as small as what it shows and never takes the input focus, so the keyboard stays.
 * An accessibility overlay needs no "display over other apps" permission.
 */
class Bubble(
    private val service: AccessibilityService,
    private val graph: Graph,
    private val scope: CoroutineScope,
    private val onStart: () -> Unit,
    private val onDismiss: () -> Unit,
) {
    private val wm = service.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val density get() = service.resources.displayMetrics.density
    private val look = BubbleLook()
    private var root: Root? = null
    private var keyboard: Int? = null
    private var wide = false // the window has the card's size
    private var glide: ValueAnimator? = null
    private val follow: Job
    private val settings: Settings get() = graph.settings.now

    init {
        follow = scope.launch {
            var before: DictationState = DictationState.Idle
            graph.controller.state.collect { s ->
                val open = s.isCard()
                if (open && !look.open) widen()
                look.open = open
                feel(before, s)
                before = s
            }
        }
        scope.launch { graph.settings.loaded.collect { if (root != null && !gesture.active) layout() } }
    }

    private val gesture = Gesture(ViewConfiguration.get(service).scaledTouchSlop.toFloat(), 120 * density)

    /** Shows or hides the bubble, above a keyboard whose top edge is at [keyboard]. */
    fun place(show: Boolean, keyboard: Int?) {
        this.keyboard = keyboard
        if (show && root == null) add()
        if (!show && root != null) remove()
        if (show && !gesture.active) layout()
    }

    fun screenChanged() { if (root != null) layout() }

    fun close() {
        follow.cancel()
        remove()
    }

    // ---- window

    private fun placement(): Placement {
        val margin = (8 * density).toInt()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val m = wm.maximumWindowMetrics
            val i = m.windowInsets.getInsetsIgnoringVisibility(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
            return Placement(m.bounds.width(), i.top, m.bounds.height() - i.bottom, margin)
        }
        val p = Point()
        @Suppress("DEPRECATION") wm.defaultDisplay.getRealSize(p)
        return Placement(p.x, (28 * density).toInt(), p.y - (48 * density).toInt(), margin)
    }

    private fun px(dp: Int) = (dp * density).toInt()
    private fun bubbleBox(p: Placement) = p.bubble(px(settings.bubbleSize.dp + 2 * BubbleMetrics.PAD), settings.bubbleRight, settings.bubbleY, keyboard)

    private fun layout() {
        val r = root ?: return
        if (glide?.isRunning == true) return
        val p = placement()
        val b = bubbleBox(p)
        val box = if (wide) p.card(px(BubbleMetrics.CARD_WIDTH), px(BubbleMetrics.cardHeight(settings.livePreview, service.resources.configuration.fontScale)), b, settings.bubbleRight, keyboard) else b
        look.right = settings.bubbleRight
        look.anchor = (b.y + b.h / 2 - box.y).toFloat()
        move(r, box)
    }

    private fun move(r: Root, box: Box) {
        val lp = r.layoutParams as LayoutParams
        if (lp.x == box.x && lp.y == box.y && lp.width == box.w && lp.height == box.h) return
        lp.x = box.x
        lp.y = box.y
        lp.width = box.w
        lp.height = box.h
        wm.updateViewLayout(r, lp)
    }

    private fun widen() {
        wide = true
        layout()
    }

    /** The closing animation is over. */
    private fun closed() {
        if (look.open || !wide) return
        wide = false
        layout()
    }

    @SuppressLint("RtlHardcoded") // the window is placed in screen pixels, which do not turn around
    private fun add() {
        val r = Root(service)
        val lp = LayoutParams(1, 1, LayoutParams.TYPE_ACCESSIBILITY_OVERLAY, LayoutParams.FLAG_NOT_FOCUSABLE or LayoutParams.FLAG_NOT_TOUCH_MODAL or
            LayoutParams.FLAG_LAYOUT_IN_SCREEN or LayoutParams.FLAG_LAYOUT_NO_LIMITS or LayoutParams.FLAG_HARDWARE_ACCELERATED, PixelFormat.TRANSLUCENT)
        lp.gravity = Gravity.TOP or Gravity.LEFT
        lp.title = "Whispr bubble"
        lp.windowAnimations = 0
        // the system would let the window slide to its new place while its content is there already: the drop would jump
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) lp.setCanPlayMoveAnimation(false)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) lp.fitInsetsTypes = 0
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) lp.layoutInDisplayCutoutMode = LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        wide = look.open
        r.layoutParams = lp
        try {
            wm.addView(r, lp)
        } catch (_: WindowManager.BadTokenException) {
            return // the service is being switched off
        }
        root = r
        layout()
        r.owner.start()
    }

    private fun remove() {
        val r = root ?: return
        root = null
        glide?.cancel()
        rest?.cancel()
        r.owner.stop()
        wm.removeViewImmediate(r)
    }

    // ---- touch

    private var rest: Job? = null
    private var grab = Box(0, 0, 0, 0)

    /** Returns false if the touch belongs to the card's own buttons. */
    private fun touch(r: Root, e: MotionEvent): Boolean {
        if (e.actionMasked != MotionEvent.ACTION_DOWN && !gesture.active) return false
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (look.open || wide) return false
                gesture.down(e.rawX, e.rawY) // first, or the end of the glide would put the bubble elsewhere
                glide?.cancel()
                val lp = r.layoutParams as LayoutParams
                grab = Box(lp.x, lp.y, lp.width, lp.height)
                graph.controller.getReady()
                val hold = settings.talkMode == TalkMode.HOLD
                rest = scope.launch {
                    delay(if (hold) 180L else ViewConfiguration.getLongPressTimeout().toLong())
                    act(r, gesture.rested(hold, SystemClock.uptimeMillis()))
                }
            }
            MotionEvent.ACTION_MOVE -> act(r, gesture.move(e.rawX, e.rawY))
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                rest?.cancel()
                act(r, gesture.up(SystemClock.uptimeMillis(), e.actionMasked == MotionEvent.ACTION_CANCEL))
            }
        }
        return true
    }

    private fun act(r: Root, a: Gesture.Act) {
        when (a) {
            Gesture.Act.NONE -> {}
            Gesture.Act.TAP -> tap()
            Gesture.Act.LONG_PRESS -> {
                buzz(HapticFeedbackConstants.LONG_PRESS)
                onDismiss()
            }
            Gesture.Act.DRAG -> {
                look.dragging = true
                val p = placement()
                move(r, grab.copy(x = grab.x + gesture.dx.toInt(), y = p.bubble(grab.h, true, p.share(grab.y + grab.h / 2 + gesture.dy), keyboard).y))
            }
            Gesture.Act.DROP -> drop(r)
            Gesture.Act.TALK -> {
                look.holding = true
                look.away = false
                onStart()
            }
            Gesture.Act.TALK_AWAY -> {
                look.away = true
                buzz(HapticFeedbackConstants.CLOCK_TICK)
            }
            Gesture.Act.TALK_ON -> look.away = false
            Gesture.Act.TALK_END, Gesture.Act.TALK_CANCEL -> {
                look.holding = false
                look.away = false
                if (a == Gesture.Act.TALK_END) graph.controller.stop() else graph.controller.cancel()
            }
        }
    }

    private fun tap() {
        // holding is how one talks in that mode, but a tap must do something too, not least for screen readers
        onStart()
    }

    private fun drop(r: Root) {
        look.dragging = false
        val lp = r.layoutParams as LayoutParams
        val p = placement()
        val right = lp.x + lp.width / 2 > p.bubble(lp.width, true, 0f, null).x / 2 + lp.width / 2
        val share = p.share(lp.y + lp.height / 2f)
        look.right = right
        val from = lp.x
        val to = if (right) p.bubble(lp.width, true, 0f, null).x else 0
        glide = ValueAnimator.ofInt(from, to).apply {
            duration = 220
            interpolator = DecelerateInterpolator()
            addUpdateListener { if (root === r) move(r, Box(it.animatedValue as Int, lp.y, lp.width, lp.height)) }
            doOnEnd {
                glide = null
                // the keyboard may have come or gone meanwhile; if the new place is not saved yet, saving it does this
                if (root === r && !gesture.active && settings.bubbleRight == right && settings.bubbleY == share) layout()
            }
            start()
        }
        scope.launch { graph.settings.update { it.copy(bubbleRight = right, bubbleY = share) } }
    }

    // ---- touch feedback

    private fun feel(before: DictationState, now: DictationState) {
        if (now::class == before::class) return
        when (now) {
            is DictationState.Listening -> buzz(HapticFeedbackConstants.VIRTUAL_KEY)
            is DictationState.Processing -> buzz(HapticFeedbackConstants.CLOCK_TICK)
            is DictationState.Success -> buzz(if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) HapticFeedbackConstants.CONFIRM else HapticFeedbackConstants.KEYBOARD_TAP)
            is DictationState.Failure -> buzz(if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) HapticFeedbackConstants.REJECT else HapticFeedbackConstants.LONG_PRESS)
            DictationState.Idle -> {}
        }
    }

    private fun buzz(kind: Int) { if (settings.haptics) root?.performHapticFeedback(kind) }

    /** Android's "remove animations" beats the app's own setting. */
    private fun motion() = if (Global.getFloat(service.contentResolver, Global.ANIMATOR_DURATION_SCALE, 1f) == 0f) 0f else settings.motion

    @SuppressLint("ViewConstructor")
    private inner class Root(context: Context) : FrameLayout(context) {
        val owner = Owner()

        init {
            setViewTreeLifecycleOwner(owner)
            setViewTreeSavedStateRegistryOwner(owner)
            addView(ComposeView(context).apply {
                setContent {
                    BubbleContent(
                        look, graph, motion = motion(),
                        onTap = ::tap, onCancel = graph.controller::cancel, onDone = graph.controller::stop, onClosed = ::closed,
                        onOpenApp = {
                            graph.controller.cancel()
                            service.startActivity(Intent(service, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                        },
                    )
                }
            })
        }

        override fun dispatchTouchEvent(e: MotionEvent): Boolean = touch(this, e) || super.dispatchTouchEvent(e)
    }

    /** Compose needs a lifecycle, which a window without an activity does not have. */
    private class Owner : LifecycleOwner, SavedStateRegistryOwner {
        private val registry = LifecycleRegistry(this)
        private val saved = SavedStateRegistryController.create(this).apply { performRestore(Bundle()) }
        override val lifecycle: Lifecycle get() = registry
        override val savedStateRegistry: SavedStateRegistry get() = saved.savedStateRegistry
        init { registry.currentState = Lifecycle.State.CREATED }
        fun start() { registry.currentState = Lifecycle.State.RESUMED }
        fun stop() { registry.currentState = Lifecycle.State.DESTROYED }
    }
}

/** Whether the state needs the card: everything but rest and the short tick after a success. */
internal fun DictationState.isCard() = when (this) {
    DictationState.Idle -> false
    is DictationState.Success -> how != Delivery.INSERTED
    else -> true
}
