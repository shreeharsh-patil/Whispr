package app.whispr.overlay

import android.os.SystemClock
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.util.lerp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.whispr.Graph
import app.whispr.R
import app.whispr.data.Settings
import app.whispr.dictation.Delivery
import app.whispr.dictation.DictationState
import app.whispr.dictation.Trouble
import app.whispr.ui.Anek
import app.whispr.ui.Ink
import kotlinx.coroutines.delay

object BubbleMetrics {
    /** Room around the bubble for its outline and shadow. */
    const val PAD = 6
    const val CARD_WIDTH = 330
    private const val CONTROLS = 72
    /** Two lines of text and the room above and below them, for the font size chosen in Android. */
    fun previewHeight(fontScale: Float) = 16 + (40 * fontScale.coerceAtLeast(1f)).toInt()
    fun cardHeight(preview: Boolean, fontScale: Float) = 2 * PAD + CONTROLS + if (preview) previewHeight(fontScale) else 0
}

/** The bubble and the card it opens into, drawn as one shape that grows out of the edge of the screen. */
@Composable
fun BubbleContent(look: BubbleLook, graph: Graph, motion: Float, onTap: () -> Unit, onCancel: () -> Unit, onDone: () -> Unit, onClosed: () -> Unit, onOpenApp: () -> Unit) {
    val state by graph.controller.state.collectAsStateWithLifecycle()
    val settings = graph.settings.loaded.collectAsStateWithLifecycle().value ?: Settings()
    val morph = remember { Animatable(0f) }
    LaunchedEffect(look.open) {
        if (look.open) morph.animateTo(1f, if (motion == 0f) tween(0) else spring(0.82f, Spring.StiffnessMediumLow))
        else {
            morph.animateTo(0f, tween(if (motion == 0f) 0 else 190, easing = FastOutSlowInEasing))
            onClosed()
        }
    }
    val tone = tone(state)
    val density = LocalDensity.current
    val pad = with(density) { BubbleMetrics.PAD.dp.toPx() }
    val bubble = with(density) { settings.bubbleSize.dp.dp.toPx() }
    val name = stringResource(R.string.bubble_start)

    Box(
        Modifier.fillMaxSize().drawBehind {
            val m = morph.value
            // from the round bubble at the edge to the whole window
            val left0 = if (look.right) size.width - pad - bubble else pad
            val top0 = look.anchor - bubble / 2
            val left = lerp(left0, pad, m)
            val top = lerp(top0, pad, m)
            val w = lerp(bubble, size.width - 2 * pad, m)
            val h = lerp(bubble, size.height - 2 * pad, m)
            val r = CornerRadius(lerp(bubble / 2, 28.dp.toPx(), m.coerceIn(0f, 1f)))
            val card = (m / 0.35f).coerceIn(0f, 1f) // closed, only the drop itself is to be seen
            for (i in 1..3) { // a soft shadow without a blur, which a small window would cut off
                val g = i * 1.3f * density.density
                drawRoundRect(Color.Black.copy(alpha = 0.07f * card), Offset(left - g, top - g + density.density), Size(w + 2 * g, h + 2 * g), CornerRadius(r.x + g))
            }
            drawRoundRect(Ink.pill, Offset(left, top), Size(w, h), r, alpha = card)
            drawRoundRect(Color.White.copy(alpha = 0.10f * card), Offset(left, top), Size(w, h), r, style = Stroke(density.density))
        }.then(
            if (look.open) Modifier else Modifier.semantics { contentDescription = name; role = Role.Button; onClick { onTap(); true } }
        ),
    ) {
        // the drop itself travels from the bubble to the middle of the card's lower row
        val row = with(density) { 72.dp.toPx() }
        Box(
            Modifier.layout { drop, c ->
                val m = morph.value
                val side = lerp(bubble, row * 0.98f, m).toInt()
                val p = drop.measure(Constraints.fixed(side, side))
                val x = lerp(if (look.right) c.maxWidth - pad - bubble / 2 else pad + bubble / 2, c.maxWidth / 2f, m)
                val y = lerp(look.anchor, c.maxHeight - pad - row / 2, m)
                layout(c.maxWidth, c.maxHeight) { p.place((x - side / 2f).toInt(), (y - side / 2f).toInt()) }
            },
        ) {
            val colors = if (look.away) Ink.wrong to Ink.wrongDeep else tone
            Blob(state.mood(), { graph.controller.level.level }, colors.first, colors.second, Modifier.fillMaxSize(), motion, fill = { lerp(0.80f, 0.70f, morph.value) })
            Glyph(state, Modifier.align(Alignment.Center))
        }
        if (look.open || morph.value > 0.02f) Card(look, state, settings, Modifier.graphicsLayer { alpha = ((morph.value - 0.55f) / 0.45f).coerceIn(0f, 1f) }, onCancel, onDone, onOpenApp)
    }
}

private fun DictationState.mood() = when (this) {
    DictationState.Idle -> BlobMood.BREATHE
    is DictationState.Listening -> BlobMood.LISTEN
    is DictationState.Processing -> BlobMood.THINK
    is DictationState.Success -> BlobMood.DONE
    is DictationState.Failure -> BlobMood.WRONG
}

private fun tone(s: DictationState) = when (s) {
    is DictationState.Failure -> Ink.wrong to Ink.wrongDeep
    is DictationState.Success -> if (s.how == Delivery.NOTHING_HEARD) Ink.dim to Ink.dimDeep else Ink.done to Ink.doneDeep
    else -> Ink.drop to Ink.dropDeep
}

@Composable
private fun Glyph(s: DictationState, modifier: Modifier) {
    val icon = when (s) {
        is DictationState.Success -> if (s.how == Delivery.NOTHING_HEARD) return else R.drawable.ic_check
        is DictationState.Failure -> R.drawable.ic_alert
        else -> return
    }
    Image(painterResource(icon), null, modifier.size(22.dp), colorFilter = ColorFilter.tint(Color.White))
}

@Composable
private fun Card(look: BubbleLook, s: DictationState, settings: Settings, modifier: Modifier, onCancel: () -> Unit, onDone: () -> Unit, onOpenApp: () -> Unit) {
    val trouble = s as? DictationState.Failure
    Column(
        modifier.fillMaxSize().padding(BubbleMetrics.PAD.dp)
            .then(if (trouble != null) Modifier.clickable(remember { MutableInteractionSource() }, null, onClick = onOpenApp) else Modifier),
    ) {
        val message = message(s, look)
        if (settings.livePreview) {
            Box(Modifier.fillMaxWidth().height(BubbleMetrics.previewHeight(LocalDensity.current.fontScale).dp).padding(start = 20.dp, end = 20.dp, top = 12.dp), contentAlignment = Alignment.TopStart) {
                if (message != null) Line(message, Color.White, live = true)
                else Preview(s)
            }
        }
        Row(Modifier.fillMaxWidth().height(72.dp).padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            if (s is DictationState.Listening || s is DictationState.Processing) {
                RoundButton(R.drawable.ic_close, stringResource(R.string.cancel), Color.White.copy(alpha = 0.12f), onCancel)
                Box(Modifier.weight(1f).padding(start = 12.dp), contentAlignment = Alignment.CenterStart) {
                    when {
                        !settings.livePreview && message != null -> Line(message, Color.White, live = true, small = true)
                        s is DictationState.Listening -> Clock(s.since)
                    }
                }
                Spacer(Modifier.width(72.dp))
                Box(Modifier.weight(1f).padding(end = 12.dp), contentAlignment = Alignment.CenterEnd) {
                    val raw = when (s) {
                        is DictationState.Listening -> s.language
                        is DictationState.Processing -> s.language
                        else -> ""
                    }
                    val code = raw.substringBefore('-')
                    val to = settings.translateTo.takeIf { it.isNotEmpty() && it != code }
                    if (code.isNotEmpty() && (to != null || settings.languages.size > 1)) Text(code.uppercase() + to?.let { " → ${it.uppercase()}" }.orEmpty(), maxLines = 1, softWrap = false, color = Ink.faint, fontSize = with(LocalDensity.current) { 13.dp.toSp() }, fontFamily = Anek)
                }
                if (s is DictationState.Listening) RoundButton(R.drawable.ic_check, stringResource(R.string.finish), Ink.drop, onDone)
                else Spacer(Modifier.size(48.dp))
            } else if (!settings.livePreview && message != null) {
                Box(Modifier.fillMaxWidth().padding(horizontal = 10.dp)) { Line(message, Color.White, live = true, small = true) }
            }
        }
    }
}

/** The end of what has been understood: committed words bright, the live guess dimmer. */
@Composable
private fun Preview(s: DictationState) {
    val t = when (s) {
        is DictationState.Listening -> s.transcript
        is DictationState.Processing -> s.transcript
        else -> return
    }
    if (t.text.isEmpty()) return Line(stringResource(if (s is DictationState.Listening) R.string.listening else R.string.writing), Ink.faint)
    // only the end fits; cut at a word so that it does not jitter
    val chars = 78 / LocalDensity.current.fontScale.coerceAtLeast(1f) * minOf(1f, LocalWindowInfo.current.containerSize.width / LocalDensity.current.density / BubbleMetrics.CARD_WIDTH)
    val guess = t.provisional.tail(chars.toInt())
    val firm = t.committed.tail(chars.toInt() - guess.length)
    Text(
        androidx.compose.ui.text.buildAnnotatedString {
            append(firm)
            if (firm.isNotEmpty() && guess.isNotEmpty()) append(' ')
            pushStyle(androidx.compose.ui.text.SpanStyle(color = Ink.faint))
            append(guess)
            pop()
        },
        color = Color.White, fontSize = 15.sp, lineHeight = 20.sp, fontFamily = Anek, maxLines = 2, overflow = TextOverflow.Clip,
    )
}

internal fun String.tail(n: Int): String {
    if (length <= n) return this
    if (n <= 0) return ""
    val at = indexOf(' ', length - n)
    return if (at < 0) substring(length - n) else substring(at + 1)
}

@Composable
private fun Line(text: String, color: Color, live: Boolean = false, small: Boolean = false) {
    Text(text, Modifier.semantics { if (live) liveRegion = LiveRegionMode.Polite }, color = color, fontSize = if (small) 13.sp else 15.sp, lineHeight = if (small) 16.sp else 20.sp, fontFamily = Anek, maxLines = 2, overflow = TextOverflow.Ellipsis)
}

@Composable
private fun message(s: DictationState, look: BubbleLook): String? = when (s) {
    is DictationState.Listening -> if (look.away) stringResource(R.string.release_to_cancel) else null
    is DictationState.Success -> stringResource(when (s.how) {
        Delivery.NOTHING_HEARD -> R.string.nothing_heard
        Delivery.NOT_TRANSLATED -> R.string.not_translated
        else -> R.string.copied_instead
    })
    is DictationState.Failure -> stringResource(when (s.why) {
        Trouble.NO_MIC_PERMISSION -> R.string.trouble_permission
        Trouble.MIC_BUSY -> R.string.trouble_busy
        Trouble.MIC_BLOCKED -> R.string.trouble_blocked
        Trouble.NO_PACK -> R.string.trouble_no_pack
        Trouble.PACK_DAMAGED -> R.string.trouble_pack
        Trouble.ENGINE -> R.string.trouble_engine
    })
    else -> null
}

@Composable
private fun Clock(since: Long) {
    var seconds by remember { mutableIntStateOf(0) }
    LaunchedEffect(since) {
        while (true) {
            val ms = SystemClock.elapsedRealtime() - since
            seconds = (ms / 1000).toInt()
            delay(1000 - ms % 1000)
        }
    }
    Text("%d:%02d".format(seconds / 60, seconds % 60), color = lerp(Color.White, Ink.faint, 0.3f), fontSize = 15.sp, fontFamily = Anek)
}

@Composable
private fun RoundButton(icon: Int, name: String, color: Color, onClick: () -> Unit) {
    Box(
        Modifier.size(48.dp).clip(CircleShape).background(color).clickable(onClickLabel = name, role = Role.Button, onClick = onClick).semantics { contentDescription = name },
        contentAlignment = Alignment.Center,
    ) { Image(painterResource(icon), null, Modifier.size(22.dp), colorFilter = ColorFilter.tint(Color.White)) }
}
