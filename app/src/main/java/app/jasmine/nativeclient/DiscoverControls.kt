package app.jasmine.nativeclient

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.json.JSONObject

internal class DiscoverWeeklyState(private val gateway: ReaderGateway, private val scope: CoroutineScope) {
    var isOpen by mutableStateOf(false)
        private set
    var loading by mutableStateOf(false)
        private set
    var failed by mutableStateOf(false)
        private set
    var weeks by mutableStateOf(emptyList<Pair<String, String>>())
        private set
    var topics by mutableStateOf(emptyList<Pair<String, String>>())
        private set
    var week by mutableStateOf("")
        private set
    var topic by mutableStateOf("")
        private set
    var catalog by mutableStateOf<CatalogState?>(null)
        private set

    fun open() {
        isOpen = true
        if (catalog == null) loadOptions()
    }

    fun close() {
        isOpen = false
    }

    fun loadOptions() {
        if (loading) return
        loading = true
        failed = false
        scope.launch {
            try {
                val options = gateway.weekly()
                weeks = weekPairs(options, "categories", "time")
                topics = weekPairs(options, "type", "title")
                val firstWeek = weeks.firstOrNull()
                val firstTopic = topics.firstOrNull()
                if (firstWeek != null && firstTopic != null) {
                    week = firstWeek.first
                    topic = firstTopic.first
                    catalog = CatalogState(gateway, scope, CatalogQuery.Weekly(week, topic)) {}.also { it.fetch() }
                }
            } catch (canceled: CancellationException) {
                throw canceled
            } catch (_: Exception) {
                failed = true
            } finally {
                loading = false
            }
        }
    }

    fun selectWeek(value: String) {
        if (week == value) return
        week = value
        catalog?.submit(CatalogQuery.Weekly(week, topic))
    }

    fun selectTopic(value: String) {
        if (topic == value) return
        topic = value
        catalog?.submit(CatalogQuery.Weekly(week, topic))
    }
}

private fun weekPairs(data: JSONObject, key: String, label: String): List<Pair<String, String>> {
    val items = data.optJSONArray(key) ?: return emptyList()
    return List(items.length()) { index ->
        val item = items.getJSONObject(index)
        val id = item.getString("id")
        val title = item.optString(label, id)
        val displayTitle = if (key == "type" && id == "hanman" && (item.isNull(label) || title.isBlank())) {
            "韩漫"
        } else {
            title
        }
        id to displayTitle
    }.distinctBy { it.first }
}

@Composable
internal fun DiscoverControlIcon(icon: JasmineGlyph, description: String, active: Boolean = false, enabled: Boolean = true,
    onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    IconButton(onClick = onClick, enabled = enabled, modifier = Modifier.size(48.dp).semantics { contentDescription = description }) {
        Box(
            Modifier.size(36.dp).background(
                if (active) colors.primaryContainer else colors.surfaceContainerLow,
                RoundedCornerShape(10.dp),
            ),
            contentAlignment = Alignment.Center,
        ) {
            JasmineIcon(icon, Modifier.size(20.dp), color = if (active) colors.onPrimaryContainer else colors.onSurfaceVariant)
        }
    }
}

@Composable
internal fun DiscoverFilterMenu(
    icon: JasmineGlyph,
    label: String,
    options: List<Pair<String, String>>,
    selected: String,
    expanded: Boolean,
    onOpen: () -> Unit,
    onDismiss: () -> Unit,
    onSelect: (String) -> Unit,
) {
    JasmineSelect(
        options, selected, expanded = expanded,
        spacing = if (icon == JasmineGlyph.SortOrder) JasmineSelectSpacing.Compact else JasmineSelectSpacing.Normal,
        onExpandedChange = { if (it) onOpen() else onDismiss() },
        anchor = { current, enabled, open ->
            DiscoverControlIcon(icon, "$label，$current", active = expanded, enabled = enabled, onClick = open)
        },
    ) { if (it != selected) onSelect(it) }
}

@Composable
internal fun DiscoverWeeklyPanel(
    state: DiscoverWeeklyState,
    gateway: ReaderGateway,
    canOpen: Boolean,
    onOpen: (Long, () -> Unit) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    JasmineModal(
        onDismissRequest = state::close,
        visible = state.isOpen,
        layout = ModalLayout(
            width = ModalSize.Fraction(0.90f), height = ModalSize.Fraction(0.90f),
            maxWidth = null, maxHeight = null, position = ModalPosition.BottomRight,
        ),
        glass = ModalGlassStyle(
            tint = lerp(colors.surface, colors.primary, 0.08f),
            gradientEnd = colors.surfaceContainerHigh,
            scrimOpacity = 0.12f,
            blurRadius = 12.dp,
        ),
        dismissLabel = "关闭每周必看",
    ) {
        val catalog = state.catalog
        if (catalog == null) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                when {
                    state.failed -> JasmineRetryButton("筛选条件", onRetry = state::loadOptions)
                    state.loading -> CatalogGridSkeleton(3, Modifier, 10.dp, 110.dp, 0.dp, "正在加载每周必看")
                    else -> Text("暂无专题")
                }
            }
        } else {
            Column(Modifier.fillMaxSize().padding(horizontal = 10.dp, vertical = 8.dp)) {
                DiscoverWeeklySelect("期次", state.weeks, state.week, state::selectWeek)
                DiscoverWeeklySelect("类型", state.topics, state.topic, state::selectTopic)
                CatalogGrid(
                    state = catalog, gateway = gateway, canOpen = canOpen && state.isOpen,
                    columns = 3, autoLoad = true, horizontalPadding = 0.dp,
                    modifier = Modifier.weight(1f).padding(top = 6.dp), onOpen = onOpen,
                )
            }
        }
    }
}

@Composable
private fun DiscoverWeeklySelect(label: String, options: List<Pair<String, String>>, selected: String, onSelect: (String) -> Unit) {
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, Modifier.width(48.dp), style = MaterialTheme.typography.labelLarge)
        BoxWithConstraints(Modifier.weight(1f)) {
            JasmineSelect(options, selected, width = maxWidth, onSelect = onSelect, anchor = { current, enabled, open ->
                OutlinedButton(
                    onClick = open,
                    enabled = enabled,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).semantics { contentDescription = "$label，$current" },
                    shape = RoundedCornerShape(10.dp),
                    contentPadding = PaddingValues(horizontal = 10.dp),
                ) {
                    Text(current, Modifier.weight(1f).padding(end = 6.dp), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    JasmineIcon(JasmineGlyph.Next, Modifier.size(16.dp).rotate(90f))
                }
            })
        }
    }
}
