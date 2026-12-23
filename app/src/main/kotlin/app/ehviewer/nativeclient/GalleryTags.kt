package app.ehviewer.nativeclient

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.Placeable
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private val categoryNames = mapOf(
    "artist" to "作者", "group" to "社团", "parody" to "原作", "character" to "角色",
    "language" to "语言", "female" to "女性", "male" to "男性", "mixed" to "混合",
    "cosplayer" to "扮演者", "location" to "地点", "reclass" to "分类", "other" to "其他",
)

internal data class GalleryTag(val raw: String, val label: String)

internal fun groupTags(values: List<String>): Map<String, List<GalleryTag>> {
    val groups = linkedMapOf<String, MutableList<GalleryTag>>()
    for (raw in values.distinct()) {
        val prefix = raw.substringBefore(':', "").trim().lowercase()
        val label = raw.substringAfter(':').trim()
        if (label.isEmpty()) continue
        val group = prefix.takeIf { it in categoryNames } ?: "other"
        groups.getOrPut(group) { mutableListOf() }.add(GalleryTag(raw, label))
    }
    return groups
}

private const val collapsedRows = 5

@Composable
internal fun GalleryTags(book: String, groups: Map<String, List<GalleryTag>>, search: (String) -> Unit) {
    var expanded by rememberSaveable(book) { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    val fills = listOf(colors.primaryContainer, colors.secondaryContainer, colors.tertiaryContainer)
    // Measure the chips at the actual screen width and font scale, sharing one row budget.
    SubcomposeLayout(Modifier.fillMaxWidth()) { constraints ->
        val width = constraints.maxWidth
        val gap = 6.dp.roundToPx()
        val labelWidth = 52.dp.roundToPx().coerceAtMost(width / 3)
        val start = (labelWidth + gap).coerceAtMost(width)
        val chipBounds = Constraints(maxWidth = width - start)
        val positions = mutableListOf<Triple<Placeable, Int, Int>>()
        var rows = 0
        var y = 0
        var height = 0
        fun nextRow() {
            if (rows > 0) y += height + gap
            height = 0
            rows++
        }
        groupsLoop@ for ((name, tags) in groups) {
            if (!expanded && rows == collapsedRows) {
                rows++
                break
            }
            nextRow()
            val label = subcompose("group:$name") {
                Text(categoryNames.getValue(name), Modifier.padding(vertical = 4.dp),
                    color = colors.onSurfaceVariant, fontSize = 13.sp, lineHeight = 18.sp)
            }.single().measure(Constraints.fixedWidth(labelWidth))
            positions.add(Triple(label, 0, y))
            height = label.height
            val fill = fills[categoryNames.keys.indexOf(name) % fills.size].copy(alpha = .58f)
            var x = start
            for (tag in tags) {
                val chip = subcompose(tag) {
                    Text(tag.label, Modifier.clip(RoundedCornerShape(6.dp)).background(fill)
                        .clickable { search(tag.raw) }.padding(horizontal = 8.dp, vertical = 4.dp),
                        fontSize = 13.sp, lineHeight = 18.sp, color = colors.onSurface,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                }.single().measure(chipBounds)
                if (x > start && x + chip.width > width) {
                    if (!expanded && rows == collapsedRows) {
                        rows++
                        break@groupsLoop
                    }
                    nextRow()
                    x = start
                }
                positions.add(Triple(chip, x, y))
                height = maxOf(height, chip.height)
                x += chip.width + gap
            }
        }
        var bottom = y + height
        if (rows > collapsedRows) {
            val toggle = subcompose("toggle") {
                TextButton(onClick = { expanded = !expanded }) { Text(if (expanded) "收起" else "展开") }
            }.single().measure(Constraints(maxWidth = width))
            positions.add(Triple(toggle, (width - toggle.width) / 2, bottom))
            bottom += toggle.height
        }
        layout(width, bottom) { positions.forEach { (child, left, top) -> child.placeRelative(left, top) } }
    }
}
