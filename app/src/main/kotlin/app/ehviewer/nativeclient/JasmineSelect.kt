package app.ehviewer.nativeclient

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

private val selectOptionHeight = 48.dp

internal enum class JasmineSelectSpacing(val gap: Dp) {
    Compact(3.dp), Normal(6.dp), Relaxed(8.dp),
}

@Composable
internal fun <T> JasmineSelect(
    options: List<Pair<T, String>>,
    selected: T,
    width: Dp = 168.dp,
    plain: Boolean = false,
    enabled: Boolean = true,
    expanded: Boolean? = null,
    onExpandedChange: (Boolean) -> Unit = {},
    anchor: (@Composable (label: String, enabled: Boolean, onOpen: () -> Unit) -> Unit)? = null,
    spacing: JasmineSelectSpacing = JasmineSelectSpacing.Normal,
    onSelect: (T) -> Unit,
) {
    var localExpanded by remember { mutableStateOf(false) }
    val canOpen = enabled && options.isNotEmpty()
    val label = options.firstOrNull { it.first == selected }?.second ?: options.firstOrNull()?.second ?: "—"
    val colors = MaterialTheme.colorScheme
    val selectMenuHeight = selectOptionHeight * 6 + spacing.gap * 5 + 16.dp
    val shape = RoundedCornerShape(14.dp)
    val fill = Brush.linearGradient(
        listOf(lerp(colors.surface, colors.primary, 0.08f).copy(alpha = 0.92f),
            colors.surfaceContainerHigh.copy(alpha = 0.92f)),
    )
    fun setExpanded(open: Boolean) {
        if (open && !canOpen) return
        if (expanded == null) localExpanded = open
        onExpandedChange(open)
    }
    LaunchedEffect(canOpen) {
        if (!canOpen && (expanded ?: localExpanded)) setExpanded(false)
    }

    Box {
        val open = { setExpanded(true) }
        if (anchor != null) {
            anchor(label, canOpen, open)
        } else if (plain) {
            Row(
                Modifier.heightIn(min = 40.dp)
                    .clickable(interactionSource = null, indication = null, enabled = canOpen, role = Role.Button, onClick = open)
                    .padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(label, color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                JasmineIcon(JasmineGlyph.Next, Modifier.size(12.dp).rotate(if (expanded ?: localExpanded) -90f else 90f),
                    color = colors.onSurfaceVariant.copy(alpha = 0.68f))
            }
        } else {
            TextButton(onClick = open, enabled = canOpen) {
                Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        DropdownMenu(
            expanded = !LocalBackgroundShield.current && canOpen && (expanded ?: localExpanded),
            onDismissRequest = { setExpanded(false) },
            // The Material menu owns scrolling, including when the keyboard reduces the viewport.
            modifier = Modifier.width(width).heightIn(max = selectMenuHeight).background(fill, shape).selectableGroup(),
            shape = shape,
            containerColor = Color.Transparent,
            tonalElevation = 0.dp,
            shadowElevation = 0.dp,
            border = BorderStroke(1.dp, colors.outlineVariant),
        ) {
            options.forEachIndexed { index, (value, title) ->
                if (index > 0) Spacer(Modifier.height(spacing.gap))
                val active = value == selected
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 6.dp).heightIn(min = selectOptionHeight)
                        .clip(RoundedCornerShape(10.dp))
                        .background(if (active) colors.primaryContainer.copy(alpha = 0.70f) else Color.Transparent)
                        .selectable(active, role = Role.RadioButton) {
                            setExpanded(false)
                            onSelect(value)
                        }
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(title, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                    if (active) JasmineIcon(JasmineGlyph.Check, Modifier.size(18.dp), color = colors.primary)
                }
            }
        }
    }
}
