@file:OptIn(ExperimentalTextApi::class)

package app.whispr.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.whispr.R
import app.whispr.data.ThemeChoice

/** The colours of the bubble, the same in light and dark. */
object Ink {
    val pill = Color(0xFF12141C)
    val drop = Color(0xFF5B6CFF)
    val dropDeep = Color(0xFF2A3BD9)
    val done = Color(0xFF3CC79A)
    val doneDeep = Color(0xFF13805E)
    val wrong = Color(0xFFFF7A6B)
    val wrongDeep = Color(0xFFC8362B)
    val dim = Color(0xFF8A90A6)
    val dimDeep = Color(0xFF565C72)
    val faint = Color(0xFFA6ABC0)
}

/** Latin and Devanagari drawn by the same hand (Anek, OFL). */
val Anek = FontFamily(listOf(400, 500, 600, 700).map { Font(R.font.anek_devanagari, FontWeight(it), variationSettings = FontVariation.Settings(FontVariation.weight(it))) })

private val light = lightColorScheme(
    primary = Color(0xFF2A3BD9), onPrimary = Color.White, primaryContainer = Color(0xFFE1E5FF), onPrimaryContainer = Color(0xFF101B7A),
    secondary = Color(0xFF4D5470), onSecondary = Color.White, secondaryContainer = Color(0xFFE3E6F2), onSecondaryContainer = Color(0xFF1A1E2E),
    background = Color(0xFFF6F7FB), onBackground = Color(0xFF12141C), surface = Color(0xFFF6F7FB), onSurface = Color(0xFF12141C),
    surfaceVariant = Color(0xFFE8EAF2), onSurfaceVariant = Color(0xFF565C72), surfaceContainerLowest = Color.White, surfaceContainerLow = Color.White,
    surfaceContainer = Color.White, surfaceContainerHigh = Color(0xFFFFFFFF), surfaceContainerHighest = Color(0xFFE8EAF2),
    outline = Color(0xFF868CA2), outlineVariant = Color(0xFFDBDEE9), error = Color(0xFFB3261E), onError = Color.White,
)
private val dark = darkColorScheme(
    primary = Color(0xFF9AA6FF), onPrimary = Color(0xFF0C1566), primaryContainer = Color(0xFF26317F), onPrimaryContainer = Color(0xFFE1E5FF),
    secondary = Color(0xFFBFC4DA), onSecondary = Color(0xFF1A1E2E), secondaryContainer = Color(0xFF2B2F40), onSecondaryContainer = Color(0xFFE3E6F2),
    background = Color(0xFF0E1016), onBackground = Color(0xFFEDEFF7), surface = Color(0xFF0E1016), onSurface = Color(0xFFEDEFF7),
    surfaceVariant = Color(0xFF262A38), onSurfaceVariant = Color(0xFFA6ABC0), surfaceContainerLowest = Color(0xFF0A0B10), surfaceContainerLow = Color(0xFF171A23),
    surfaceContainer = Color(0xFF171A23), surfaceContainerHigh = Color(0xFF1E222E), surfaceContainerHighest = Color(0xFF262A38),
    outline = Color(0xFF7A8097), outlineVariant = Color(0xFF2B2F40), error = Color(0xFFFFB4AB), onError = Color(0xFF690005),
)

private fun style(size: Int, line: Int, weight: Int, spacing: Float = 0f) = TextStyle(fontFamily = Anek, fontSize = size.sp, lineHeight = line.sp, fontWeight = FontWeight(weight), letterSpacing = spacing.sp)

private val type = Typography(
    displaySmall = style(40, 42, 700, -0.8f),
    headlineMedium = style(30, 34, 700, -0.4f),
    titleLarge = style(22, 28, 600, -0.1f),
    titleMedium = style(17, 24, 600),
    titleSmall = style(15, 20, 600),
    bodyLarge = style(17, 24, 400),
    bodyMedium = style(15, 21, 400),
    bodySmall = style(13, 18, 400),
    labelLarge = style(16, 20, 600),
    labelMedium = style(13, 16, 500),
    labelSmall = style(12, 14, 500),
)

@Composable
fun WhisprTheme(choice: ThemeChoice, content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = if (isDark(choice)) dark else light,
        typography = type,
        shapes = Shapes(small = RoundedCornerShape(10.dp), medium = RoundedCornerShape(16.dp), large = RoundedCornerShape(22.dp)),
        content = content,
    )
}

@Composable
fun isDark(choice: ThemeChoice) = when (choice) {
    ThemeChoice.SYSTEM -> isSystemInDarkTheme()
    ThemeChoice.LIGHT -> false
    ThemeChoice.DARK -> true
}
