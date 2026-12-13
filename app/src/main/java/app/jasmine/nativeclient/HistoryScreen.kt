package app.jasmine.nativeclient

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import android.database.sqlite.SQLiteException
import kotlinx.coroutines.launch

internal enum class HistoryGroup(val label: String, val records: String, val table: String) {
    Reading("阅读", "阅读进度", "reading_progress"), Viewed("浏览", "浏览记录", "viewed_albums"), Searches("搜索", "搜索记录", "searches")
}

@Composable
internal fun HistoryScreen(gateway: ReaderGateway, progress: ReadingProgress, account: Long?, cached: MutableState<HistorySnapshot?>, onAlbum: (Long) -> Unit,
    onSearch: (SearchEntry) -> Unit, onResume: (ReadingPosition) -> Unit, bottomPadding: Dp,
    toast: JasmineToastState, onCleared: (ReadingProgress.ClearedGroup) -> Unit,
    refreshKey: Int = 0) {
    var revision by remember { mutableIntStateOf(0) }
    var snapshot by cached
    var readFailed by remember { mutableStateOf(false) }
    LaunchedEffect(account, revision, refreshKey) {
        try {
            val fresh = progress.history(account)
            // Refresh page numbers in place while this history view is open.
            val oldOrder = snapshot?.positions?.mapIndexed { index, p -> p.albumId to index }?.toMap().orEmpty()
            snapshot = fresh.copy(positions = fresh.positions.sortedBy { oldOrder[it.albumId] ?: Int.MAX_VALUE })
            readFailed = false
        } catch (_: SQLiteException) { readFailed = true }
    }
    val data = snapshot
    val readingState = rememberLazyListState()
    val viewedState = rememberLazyListState()
    val searchState = rememberLazyListState()
    var selected by rememberSaveable { mutableStateOf(HistoryGroup.Reading) }
    var keepEmpty by remember(account) { mutableStateOf<HistoryGroup?>(null) }
    var saving by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    if (data == null) {
        Box(Modifier.fillMaxSize().padding(bottom = bottomPadding), contentAlignment = Alignment.Center) {
            if (readFailed) JasmineRetryIcon("历史记录加载失败，点击重试") { revision++ }
            else JasmineLoadingDots("正在读取历史")
        }
        return
    }
    val available = buildList {
        if (data.positions.isNotEmpty()) add(HistoryGroup.Reading)
        if (data.albums.isNotEmpty()) add(HistoryGroup.Viewed)
        if (data.searches.isNotEmpty()) add(HistoryGroup.Searches)
    }
    val current = if (keepEmpty == selected || selected in available) selected else available.firstOrNull()
    if (current == null) {
        Box(Modifier.fillMaxSize().padding(bottom = bottomPadding), contentAlignment = Alignment.Center) { Text("暂无历史记录") }
        return
    }
    LaunchedEffect(current) { selected = current }
    fun mutate(action: suspend () -> Unit) {
        if (saving) return
        saving = true
        scope.launch {
            try {
                action()
                keepEmpty = current
                revision++
            } catch (_: SQLiteException) {
                toast.show("删除失败，请重试", ToastTone.Failure)
            } finally { saving = false }
        }
    }
    Column(Modifier.fillMaxSize().padding(horizontal = jasmineGutter)) {
        Row(Modifier.fillMaxWidth().selectableGroup(), verticalAlignment = Alignment.CenterVertically) {
            HistoryGroup.entries.filter { it in available || it == current }.forEach { group ->
                JasmineTab(group.label, current == group, onClick = { if (selected != group) keepEmpty = null; selected = group }, enabled = !saving)
            }
            Spacer(Modifier.weight(1f))
            ShelfIconButton(JasmineGlyph.ClearGroup, "清空全部${current.records}", enabled = !saving && current in available) {
                mutate {
                    val batch = progress.clearGroup(account, current)
                    if (batch.rows.isNotEmpty()) onCleared(batch)
                }
            }
        }
        HorizontalDivider()
        if (current !in available) {
            Box(Modifier.fillMaxSize().padding(bottom = bottomPadding), contentAlignment = Alignment.Center) { Text("暂无${current.records}") }
        } else {
            val listState = when (current) {
                HistoryGroup.Reading -> readingState
                HistoryGroup.Viewed -> viewedState
                HistoryGroup.Searches -> searchState
            }
            val isScrolling = remember(listState) { { listState.isScrollInProgress } }
            LazyColumn(state = listState, contentPadding = PaddingValues(top = 4.dp, bottom = bottomPadding + 6.dp)) {
                when (current) {
                    HistoryGroup.Reading -> items(data.positions, key = { "p${it.albumId}" }) { item ->
                        HistoryRow(!saving, "删除《${item.albumTitle}》的阅读进度", {
                            mutate { progress.deletePosition(account, item.albumId) }
                        }) {
                            Box(Modifier.width(48.dp).height(CoverFormat.Small.height)
                                .clickable(enabled = !saving, role = Role.Button) { onAlbum(item.albumId) }
                                .semantics { contentDescription = "查看 ${item.albumTitle} 详情" }, contentAlignment = Alignment.Center) {
                                HistoryCover(gateway, item.albumId, isScrolling)
                            }
                            Box(
                                Modifier.weight(1f).heightIn(min = 51.dp)
                                    .clickable(enabled = !saving, role = Role.Button) { onResume(item) }.padding(horizontal = 8.dp)) {
                                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    HistoryTitle(item.albumTitle, Modifier.weight(1f))
                                    Text("第 ${item.page + 1} 页", style = MaterialTheme.typography.labelMedium)
                                }
                            }
                        }
                    }
                    HistoryGroup.Viewed -> items(data.albums, key = { "a${it.id}" }) { item ->
                        HistoryRow(!saving, "删除《${item.title}》的浏览记录", {
                            mutate { progress.deleteAlbum(account, item.id) }
                        }) {
                            Row(Modifier.weight(1f).clickable(enabled = !saving) { onAlbum(item.id) }.padding(start = 4.dp),
                                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                HistoryCover(gateway, item.id, isScrolling)
                                HistoryTitle(item.title, Modifier.weight(1f))
                            }
                        }
                    }
                    HistoryGroup.Searches -> items(data.searches, key = { "${it.field}:${it.order}:${it.query}" }) { item ->
                        val field = catalogSearchFields.firstOrNull { it.first == item.field }?.second.orEmpty()
                        val order = catalogOrders.firstOrNull { it.first == item.order }?.second.orEmpty()
                        val conditions = listOf(field, order).filter { it.isNotBlank() }.joinToString(" · ")
                        HistoryRow(!saving, "删除搜索 ${item.query} $conditions", {
                            mutate { progress.deleteSearch(account, item) }
                        }) {
                            Row(Modifier.weight(1f).heightIn(min = 48.dp).clickable(enabled = !saving) { onSearch(item) },
                                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                HistoryTitle(item.query, Modifier.weight(1f))
                                Text(conditions, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                }
            }
        }
    }

}

@Composable
private fun HistoryCover(gateway: ReaderGateway, id: Long, isScrolling: () -> Boolean) {
    val colors = MaterialTheme.colorScheme
    BookCover(
        id, gateway, format = CoverFormat.Small, size = IntSize(160, 204),
        placeholderColor = colors.onSurface.copy(alpha = 0.06f),
        fadeIn = true, fadeInMillis = 100, isScrolling = isScrolling,
    )
}

@Composable
private fun HistoryTitle(title: String, modifier: Modifier) {
    Text(title, modifier, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
}

@Composable
private fun HistoryRow(enabled: Boolean, deleteLabel: String, onDelete: () -> Unit, content: @Composable RowScope.() -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
        content()
        ShelfIconButton(JasmineGlyph.Trash, deleteLabel, enabled, tint = LocalActionIconColors.current.delete, onClick = onDelete)
    }
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
}
