package app.ehviewer.nativeclient
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.lerp
import androidx.compose.material3.IconButton
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.platform.ViewConfiguration
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
@Composable
internal fun OfflineShelfSearch(query: String, onChange: (String) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val shape = MaterialTheme.shapes.small
    var focused by remember { mutableStateOf(false) }
    Box(Modifier.fillMaxWidth().padding(horizontal = jasmineGutter).heightIn(min = 48.dp)) {
        Box(Modifier.matchParentSize().padding(vertical = 4.dp)
            .background(colors.surfaceContainerLow, shape)
            .border(1.dp, if (focused) lerp(colors.outlineVariant, colors.outline, 0.25f) else colors.outlineVariant, shape))
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            BasicTextField(query, onChange, Modifier.weight(1f).onFocusChanged { focused = it.isFocused }
                .semantics { contentDescription = "搜索书架" }, singleLine = true,
                textStyle = MaterialTheme.typography.bodyMedium.copy(color = colors.onSurface),
                cursorBrush = SolidColor(colors.primary),
                decorationBox = { input ->
                    Box(Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(horizontal = 12.dp, vertical = 4.dp),
                        contentAlignment = Alignment.CenterStart) {
                        if (query.isEmpty()) Text("搜索书架", color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
                        input()
                    }
                })
            ShelfIconButton(JasmineGlyph.Close, "清除离线书架搜索", query.isNotEmpty()) { onChange("") }
        }
    }
}

@Composable
internal fun ShelfSelect(label: String, icon: JasmineGlyph, options: List<String>, selected: String, enabled: Boolean = true, compact: Boolean = false, choose: (String) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    val tint = if (selected == options.first()) colors.onSurfaceVariant else colors.primary
    JasmineSelect(options.map { it to it }, selected, enabled = enabled, expanded = expanded, onExpandedChange = { expanded = it },
        anchor = { current, enabled, open ->
            Row((if (compact) Modifier else Modifier.fillMaxWidth()).heightIn(min = 48.dp)
                .clickable(interactionSource = null, indication = null, enabled = enabled, role = Role.Button, onClick = open)
                .semantics { contentDescription = "$label，$current"; stateDescription = if (expanded) "已展开" else "已收起" }
                .padding(horizontal = 2.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                JasmineIcon(icon, Modifier.size(16.dp), color = tint)
                Text(current, if (compact) Modifier else Modifier.weight(1f), color = tint, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.labelMedium)
                SettingsExpandArrow(expanded)
            }
        }, onSelect = choose)
}
