package app.whispr

import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.whispr.ui.WhisprTheme
import app.whispr.ui.Onboarding
import app.whispr.ui.Tabs
import app.whispr.ui.isDark

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            val settings by graph.settings.loaded.collectAsStateWithLifecycle()
            val s = settings ?: return@setContent // a few milliseconds of plain background
            val dark = isDark(s.theme)
            LaunchedEffect(dark) {
                val bars = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT) { dark }
                enableEdgeToEdge(bars, bars)
            }
            WhisprTheme(s.theme) { if (s.onboarded) Tabs(graph, s) else Onboarding(graph, s) }
        }
    }
}
