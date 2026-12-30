package app.whispr.ui

import androidx.annotation.DrawableRes
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.whispr.R

@Composable
fun Title(text: String, modifier: Modifier = Modifier, onBack: (() -> Unit)? = null, actions: @Composable RowScope.() -> Unit = {}) {
    Row(modifier.fillMaxWidth().heightIn(min = 56.dp).padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        if (onBack != null) IconButton(onBack) { Icon(painterResource(R.drawable.ic_back), stringResource(R.string.back)) }
        Text(text, Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.headlineMedium)
        actions()
    }
}

@Composable
fun Section(title: String) = Text(title, Modifier.padding(start = 4.dp, top = 24.dp, bottom = 8.dp).semantics { heading() }, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.titleSmall)

@Composable
fun Group(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) =
    Surface(modifier.fillMaxWidth(), MaterialTheme.shapes.large, MaterialTheme.colorScheme.surfaceContainer) { Column(content = content) }

@Composable
fun Line() = HorizontalDivider(Modifier.padding(start = 18.dp), color = MaterialTheme.colorScheme.outlineVariant)

@Composable
fun RowText(title: String, text: String?, modifier: Modifier = Modifier) = Column(modifier.padding(vertical = 12.dp)) {
    Text(title, style = MaterialTheme.typography.bodyLarge)
    if (text != null) Text(text, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
}

@Composable
fun SwitchRow(title: String, on: Boolean, text: String? = null, enabled: Boolean = true, onChange: (Boolean) -> Unit) =
    Row(
        Modifier.fillMaxWidth().toggleable(on, enabled, Role.Switch, onValueChange = onChange).padding(horizontal = 18.dp).heightIn(min = 56.dp),
        Arrangement.spacedBy(16.dp), Alignment.CenterVertically,
    ) {
        RowText(title, text, Modifier.weight(1f))
        Switch(on, null, enabled = enabled)
    }

@Composable
fun LinkRow(title: String, text: String? = null, onClick: () -> Unit) =
    Row(Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onClick).padding(horizontal = 18.dp).heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
        RowText(title, text, Modifier.weight(1f))
        Icon(painterResource(R.drawable.ic_next), null, Modifier.size(20.dp), MaterialTheme.colorScheme.onSurfaceVariant)
    }

/** Two to four short choices side by side. */
@Composable
fun <T> Choices(title: String, options: List<Pair<T, String>>, chosen: T, onChoose: (T) -> Unit) = Column(Modifier.padding(horizontal = 18.dp, vertical = 12.dp)) {
    Text(title, style = MaterialTheme.typography.bodyLarge)
    Row(
        Modifier.padding(top = 8.dp).fillMaxWidth().clip(MaterialTheme.shapes.medium).background(MaterialTheme.colorScheme.surfaceVariant).padding(3.dp).selectableGroup(),
        Arrangement.spacedBy(3.dp),
    ) {
        for ((value, name) in options) {
            val on = value == chosen
            Box(
                Modifier.weight(1f).clip(MaterialTheme.shapes.medium).background(if (on) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant)
                    .selectable(on, role = Role.RadioButton) { onChoose(value) }.heightIn(min = 48.dp).padding(horizontal = 6.dp, vertical = 6.dp),
                Alignment.Center,
            ) { Text(name, color = if (on) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelMedium, textAlign = TextAlign.Center) }
        }
    }
}

@Composable
fun RadioRow(title: String, text: String?, on: Boolean, onClick: () -> Unit) =
    Row(Modifier.fillMaxWidth().selectable(on, role = Role.RadioButton, onClick = onClick).padding(horizontal = 18.dp).heightIn(min = 56.dp), Arrangement.spacedBy(14.dp), Alignment.CenterVertically) {
        RadioButton(on, null)
        RowText(title, text, Modifier.weight(1f))
    }

@Composable
fun IconAction(@DrawableRes icon: Int, name: String, onClick: () -> Unit) =
    IconButton(onClick) { Icon(painterResource(icon), name, Modifier.size(20.dp), MaterialTheme.colorScheme.onSurfaceVariant) }

@Composable
fun Hint(text: String, modifier: Modifier = Modifier) = Text(text, modifier, MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
