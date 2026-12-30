package app.bolipi.overlay

import android.graphics.RuntimeShader
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.foundation.layout.Spacer
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.toArgb
import kotlinx.coroutines.delay
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin

enum class BlobMood {
    REST,
    /** Waiting, but alive. */
    BREATHE,
   LISTEN, THINK, DONE, WRONG,
}

/** The liquid's own clock and energy, moved on once per drawn frame. Holds plain numbers: nothing is allocated. */
class BlobMotion {
    var time = 0f
        private set
    /** 0 still, 1 as lively as it gets. */
    var energy = 0f
        private set
    var spin = 0f
        private set

    fun step(seconds: Float, level: Float, mood: BlobMood, motion: Float) {
        val dt = seconds.coerceIn(0f, 0.05f)
        val want = when (mood) {
            BlobMood.LISTEN -> 0.10f + 0.90f * level
            BlobMood.THINK -> 0.22f
            BlobMood.BREATHE -> 0.20f + 0.10f * sin(0.9f * time)
            else -> 0f
        } * motion
        // up fast with the voice, down slowly like something heavy
        energy += (want - energy) * (1f - exp(-dt / if (want > energy) 0.045f else 0.22f))
        time += dt * (0.7f + 2.6f * energy) * (if (motion > 0f) 1f else 0f)
        spin = (spin + dt * 260f) % 360f
    }

    /** The outline's radius at [angle], as a share of the resting radius. The shader has the same formula. */
    fun radius(angle: Float): Float {
        val w = 0.42f * sin(2 * angle + 1.3f * time) + 0.33f * sin(3 * angle - 1.9f * time) + 0.25f * sin(5 * angle + 2.7f * time)
        return 1f + (0.035f + 0.27f * energy) * w * (if (energy > 0.001f) 1f else 0f) + 0.10f * energy
    }
}

/**
 * A drop of ink that moves with the voice. Runs only while [active]; each frame redraws this one node and
 * recomposes nothing. [level] is read once per frame.
 */
@Composable
fun Blob(mood: BlobMood, level: () -> Float, inner: Color, outer: Color, modifier: Modifier = Modifier, motion: Float = 1f, fill: () -> Float = { 0.62f }, active: Boolean = mood == BlobMood.LISTEN || mood == BlobMood.THINK || mood == BlobMood.BREATHE) {
    val state = remember { BlobMotion() }
    val frame = remember { mutableLongStateOf(0L) }
    val nowMood by rememberUpdatedState(mood)
    val nowMotion by rememberUpdatedState(motion)
    val nowLevel by rememberUpdatedState(level)
    LaunchedEffect(active) {
        var last = 0L
        var still = 0
        while (active || still < 30) { // after the end, let the drop come to rest
            withFrameNanos { t ->
                if (last != 0L) state.step((t - last) / 1e9f, nowLevel(), nowMood, nowMotion)
                last = t
                frame.longValue = t
            }
            // slow movement needs few pictures, and this one is there as long as the keyboard is
            if (nowMood == BlobMood.BREATHE) delay(if (nowMotion == 0f) 500 else 30)
            if (!active) still++
        }
    }
    val ink = remember { if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) ShaderInk() else PathInk() }
    Spacer(modifier.drawBehind {
        frame.longValue
        val r = size.minDimension / 2 * fill()
        with(ink) { draw(state, r, inner, outer) }
        if (nowMood == BlobMood.THINK) {
            val s = r * 1.42f
            drawArc(outer, state.spin, 80f, false, Offset(center.x - s, center.y - s), Size(2 * s, 2 * s), style = Stroke(r * 0.09f, cap = StrokeCap.Round))
        }
    })
}

private interface Ink { fun DrawScope.draw(m: BlobMotion, r: Float, inner: Color, outer: Color) }

@RequiresApi(Build.VERSION_CODES.TIRAMISU)
private class ShaderInk : Ink {
    private val shader = RuntimeShader(SOURCE)
    private val brush = ShaderBrush(shader)

    override fun DrawScope.draw(m: BlobMotion, r: Float, inner: Color, outer: Color) {
        shader.setFloatUniform("c", center.x, center.y)
        shader.setFloatUniform("r", r)
        shader.setFloatUniform("t", m.time)
        shader.setFloatUniform("e", m.energy)
        shader.setColorUniform("inner", inner.toArgb())
        shader.setColorUniform("outer", outer.toArgb())
        drawRect(brush)
    }

    private companion object {
        const val SOURCE = """
uniform float2 c;
uniform float r;
uniform float t;
uniform float e;
layout(color) uniform half4 inner;
layout(color) uniform half4 outer;

half4 main(float2 p) {
    float2 d = p - c;
    float len = length(d);
    float a = len > 0.001 ? atan(d.y, d.x) : 0.0;
    float w = 0.42 * sin(2.0 * a + 1.3 * t) + 0.33 * sin(3.0 * a - 1.9 * t) + 0.25 * sin(5.0 * a + 2.7 * t);
    float edge = r * (1.0 + (0.035 + 0.27 * e) * w * step(0.001, e) + 0.10 * e);
    float cover = clamp(edge - len + 0.5, 0.0, 1.0);
    if (cover <= 0.0) return half4(0.0);
    float k = clamp(len / edge, 0.0, 1.0);
    float2 q = d / r;
    float flow = 0.5 + 0.5 * sin(2.6 * q.x + 0.9 * t + 1.4 * sin(2.1 * q.y - 0.7 * t));
    half4 col = mix(inner, outer, half(clamp(0.62 * k * k + 0.42 * flow, 0.0, 1.0)));
    float2 l = q - float2(-0.34, -0.42);
    col.rgb += half3(half(0.30 * exp(-7.0 * dot(l, l))));
    return half4(min(col.rgb, half3(1.0)) * half(cover), half(cover));
}
"""
    }
}

/** The same drop for phones before Android 13. */
private class PathInk : Ink {
    private val path = Path()
    private val xs = FloatArray(POINTS)
    private val ys = FloatArray(POINTS)

    override fun DrawScope.draw(m: BlobMotion, r: Float, inner: Color, outer: Color) {
        outline(m, r, center.x, center.y)
        drawPath(path, outer)
        outline(m, r * 0.72f, center.x - r * 0.06f, center.y - r * 0.08f)
        drawPath(path, inner, alpha = 0.55f)
        outline(m, r * 0.42f, center.x - r * 0.14f, center.y - r * 0.18f)
        drawPath(path, inner, alpha = 0.55f)
    }

    private fun outline(m: BlobMotion, r: Float, cx: Float, cy: Float) {
        for (i in 0 until POINTS) {
            val a = (2 * PI * i / POINTS).toFloat()
            val k = r * m.radius(a)
            xs[i] = cx + k * cos(a)
            ys[i] = cy + k * sin(a)
        }
        path.rewind()
        path.moveTo((xs[POINTS - 1] + xs[0]) / 2, (ys[POINTS - 1] + ys[0]) / 2)
        for (i in 0 until POINTS) {
            val n = (i + 1) % POINTS
            path.quadraticTo(xs[i], ys[i], (xs[i] + xs[n]) / 2, (ys[i] + ys[n]) / 2)
        }
        path.close()
    }

    private companion object { const val POINTS = 36 }
}
