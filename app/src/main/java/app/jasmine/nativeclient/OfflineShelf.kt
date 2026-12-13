package app.jasmine.nativeclient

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

private val downloadFilters = listOf("全部", "排队中", "下载中", "已暂停", "已完成", "失败", "待恢复")
private val readingFilters = listOf("全部", "未读", "阅读中", "已读")
private val shelfSorts = listOf("默认", "最近下载", "最近阅读", "作品名")

private data class OfflineRemoval(val entries: List<DownloadEntry>, val entireBook: Boolean)

@Composable
internal fun OfflineShelf(
    store: OfflineStore,
    gateway: ReaderGateway,
    account: Long,
    busy: Boolean,
    open: (DownloadEntry) -> Unit,
    openDetails: (Long) -> Unit,
    retry: (DownloadKey) -> Unit,
    delete: suspend (List<DownloadKey>) -> Unit,
    bottomPadding: Dp,
    progress: ReadingProgress, preferences: PrivatePreferences, pause: suspend (List<DownloadKey>) -> Unit,
    resume: suspend (List<DownloadKey>) -> Unit, cancel: suspend (List<DownloadKey>) -> Unit,
) {
    val entries by produceState(emptyList<DownloadEntry>(), store, account) {
        store.observe(account).collect { value = it }
    }
    var query by rememberSaveable(account) { mutableStateOf("") }
    var filter by rememberSaveable(account) { mutableStateOf("全部") }
    var readFilter by rememberSaveable(account) { mutableStateOf("全部") }
    var sorting by rememberSaveable(account) { mutableStateOf("默认") }
    var loadedPreferences by remember(account) { mutableStateOf(false) }
    var showQueue by remember { mutableStateOf(false) }
    var showSearch by rememberSaveable(account) { mutableStateOf(false) }
    var catalogs by remember(account) { mutableStateOf(emptyMap<Long,List<Long>>()) }
    var recent by remember(account) { mutableStateOf(emptyMap<Long, Long>()) }
    val records by produceState(emptyList<ChapterRecord>(),progress,account) {
        ReadingProgress.changes.collect {
            value = progress.chapters(account)
            catalogs = progress.catalogs(account)
            recent = progress.recentReadTimes(account)
        }
    }
    LaunchedEffect(account) {
        val raw = preferences.load("shelf:$account")
        runCatching { org.json.JSONObject(raw ?: "{}") }.getOrNull()?.let {
            val downloaded = it.optString("filter")
            val reading = it.optString("read")
            val order = it.optString("sort")
            filter = if (downloaded == "有失败") "失败" else downloaded.takeIf { value -> value in downloadFilters } ?: "全部"
            readFilter = reading.takeIf { value -> value in readingFilters } ?: "全部"
            sorting = if (order == "标题升序") "作品名" else order.takeIf { value -> value in shelfSorts } ?: "默认"
        }
        loadedPreferences=true
    }
    LaunchedEffect(filter,readFilter,sorting,loadedPreferences) {
        if(loadedPreferences) try { preferences.save("shelf:$account",org.json.JSONObject().put("filter",filter).put("read",readFilter).put("sort",sorting).toString()) }
        catch(e: CancellationException) { throw e }
        catch(_: Exception) { android.util.Log.w("JasmineShelf", "Unable to persist shelf filters") }
    }
    val groups = remember(entries) { entries.groupBy { it.key.album } }
    val byKey = remember(entries) { entries.associateBy { it.key } }
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()
    val candidates = remember(groups, query, filter, readFilter, sorting, records, catalogs, recent) {
        val states = records.associateBy { it.album to it.chapter }
        val matching = groups.mapNotNull { (album, chapters) ->
            if (!chapters.first().albumTitle.contains(query.trim(), ignoreCase = true)) return@mapNotNull null
            val order = catalogs[album]?.withIndex()?.associate { it.value to it.index }.orEmpty()
            chapters.filter { chapter ->
                val state = when (chapter.state) {
                    "queued" -> "排队中"
                    "running" -> "下载中"
                    "paused" -> "已暂停"
                    "ready" -> "已完成"
                    "failed" -> "失败"
                    "account" -> "待恢复"
                    else -> ""
                }
                val record = states[album to chapter.key.chapter]
                val reading = when {
                    record == null -> "未读"
                    record.read -> "已读"
                    else -> "阅读中"
                }
                (filter == "全部" || filter == state) && (readFilter == "全部" || readFilter == reading)
            }.takeIf { it.isNotEmpty() }?.sortedWith(compareBy({ order[it.key.chapter] ?: Int.MAX_VALUE }, { it.key.chapter }))
        }
        val sorted = when (sorting) {
            "作品名" -> matching.sortedBy { it.first().albumTitle.lowercase(java.util.Locale.ROOT) }
            "最近阅读" -> matching.sortedByDescending { recent[it.first().key.album] ?: 0L }
            "最近下载" -> matching.sortedByDescending { group -> groups.getValue(group.first().key.album).maxOf { it.created } }
            else -> matching
        }
        sorted.map { chapters -> chapters.map { it.key } }
    }
    val latestCandidates by rememberUpdatedState(candidates)
    var visibleKeys by remember(account, query, filter, readFilter, sorting) { mutableStateOf(candidates) }
    LaunchedEffect(listState, account, query, filter, readFilter, sorting) {
        snapshotFlow { if (listState.isScrollInProgress) null else latestCandidates }.collect {
            if (it != null) visibleKeys = it
        }
    }
    val books = visibleKeys.mapNotNull { keys -> keys.mapNotNull(byKey::get).takeIf { it.isNotEmpty() } }
    var expandedBooks by rememberSaveable(account) { mutableStateOf(longArrayOf()) }
    val viewConfiguration = LocalViewConfiguration.current
    val coverViewConfiguration = remember(viewConfiguration) {
        object : ViewConfiguration by viewConfiguration {
            // Keep the narrow cover's hit area out of the surrounding gaps.
            override val minimumTouchTargetSize = DpSize.Zero
        }
    }
    var removal by remember(account) { mutableStateOf<OfflineRemoval?>(null) }
    var deleting by remember(account) { mutableStateOf(false) }
    var failed by remember(account) { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    val iconColors = LocalActionIconColors.current
    val canAct = !busy && !deleting

    removal?.let { removing ->
        val entriesToDelete = removing.entries
        val title = if (removing.entireBook) entriesToDelete.first().albumTitle else entriesToDelete.single().chapterTitle
        JasmineDialog(
            title = if (removing.entireBook) "删除离线漫画？" else "删除离线章节？",
            onDismissRequest = { removal = null },
            dismissEnabled = !deleting,
            content = {
                Text(if (removing.entireBook) "删除「$title」的全部 ${entriesToDelete.size} 个离线章节。"
                    else "「$title」将从离线书架移除。")
                if (failed) Text("删除失败，请重试。", color = colors.error)
            },
            actions = { dismiss ->
                TextButton(onClick = dismiss, enabled = !deleting) { Text("取消") }
                Button(
                    onClick = {
                        deleting = true
                        failed = false
                        scope.launch {
                            try {
                                delete(entriesToDelete.map { it.key })
                                if (removing.entireBook) {
                                    expandedBooks = expandedBooks.filterNot { it == entriesToDelete.first().key.album }.toLongArray()
                                }
                                removal = null
                            } catch (canceled: CancellationException) {
                                throw canceled
                            } catch (_: Exception) {
                                failed = true
                            } finally {
                                deleting = false
                            }
                        }
                    },
                    enabled = !deleting,
                    colors = ButtonDefaults.buttonColors(containerColor = colors.error, contentColor = colors.onError),
                ) { JasmineActionLabel("确认删除", deleting, "正在删除离线章节") }
            },
        )
    }

    if (showQueue) DownloadQueue(entries, { showQueue=false }, pause, resume, cancel)
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(horizontal=jasmineGutter),verticalAlignment=Alignment.CenterVertically) {
            Text("离线书架",Modifier.weight(1f),style=MaterialTheme.typography.titleMedium)
            IconButton(onClick={showSearch=!showSearch},modifier=Modifier.semantics{contentDescription="搜索离线书架"}) {JasmineIcon(JasmineGlyph.Search)}
            IconButton(onClick={showQueue=true},modifier=Modifier.semantics{contentDescription="下载队列"}) {JasmineIcon(JasmineGlyph.Download)}
        }
        if (showSearch) OfflineShelfSearch(query, { query = it })
        Row(Modifier.fillMaxWidth().padding(horizontal = jasmineGutter), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            Box(Modifier.weight(1f)) {
                ShelfSelect("下载状态", JasmineGlyph.Download, downloadFilters, filter) { if (it != filter) { filter = it; listState.requestScrollToItem(0) } }
            }
            Box(Modifier.weight(1f)) {
                ShelfSelect("阅读状态", JasmineGlyph.ReadOffline, readingFilters, readFilter) { if (it != readFilter) { readFilter = it; listState.requestScrollToItem(0) } }
            }
            Box(Modifier.weight(1f)) {
                ShelfSelect("排序", JasmineGlyph.SortOrder, shelfSorts, sorting) { if (it != sorting) { sorting = it; listState.requestScrollToItem(0) } }
            }
        }
    if (entries.isEmpty()) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = jasmineGutter, vertical = 36.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            JasmineIcon(JasmineGlyph.Library, color = colors.primary)
            Text("暂无离线书籍", style = MaterialTheme.typography.titleMedium)
            Text("可以从作品详情下载。", color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
        }
    } else {
    if(books.isEmpty()) {
        Text("无匹配书籍",Modifier.padding(jasmineGutter))
        TextButton(onClick={query="";filter="全部";readFilter="全部";listState.requestScrollToItem(0)}){Text("清除条件")}
    }
    LazyColumn(
        modifier = Modifier.weight(1f),
        state = listState,
        contentPadding = PaddingValues(start = jasmineGutter, end = jasmineGutter, top = 8.dp, bottom = 12.dp + bottomPadding),
        verticalArrangement = Arrangement.Top,
    ) {
        for (chapters in books) {
            val book = chapters.first()
            val albumId = book.key.album
            val expanded = albumId in expandedBooks
            val allChapters = groups[albumId].orEmpty()
            val downloaded = allChapters.count { it.state == "ready" }
            item(key = "book:$albumId") {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Row(
                        Modifier.weight(1f).padding(vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        JasmineIcon(JasmineGlyph.Next, Modifier.size(16.dp).rotate(if (expanded) 90f else 0f),
                            color = colors.onSurfaceVariant)
                        Spacer(Modifier.width(8.dp))
                        CompositionLocalProvider(LocalViewConfiguration provides coverViewConfiguration) {
                            Box(Modifier.size(CoverFormat.Small.width, CoverFormat.Small.height)
                                .clickable(enabled = canAct, role = Role.Button) { openDetails(albumId) }
                                .semantics { contentDescription = "查看 ${book.albumTitle} 详情" }) {
                                BookCover(albumId, gateway, Modifier.matchParentSize(), format = CoverFormat.Small, size = IntSize(160, 204))
                            }
                        }
                        Spacer(Modifier.width(16.dp))
                        Column(
                            Modifier.weight(1f).heightIn(min = 50.dp)
                                .clickable(role = Role.Button, onClickLabel = if (expanded) "收起章节" else "展开章节") {
                                    expandedBooks = if (expanded) expandedBooks.filterNot { it == albumId }.toLongArray()
                                    else expandedBooks + albumId
                                }.semantics { stateDescription = if (expanded) "已展开" else "已折叠" },
                            verticalArrangement = Arrangement.Center,
                        ) {
                            Text(book.albumTitle, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold,
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(if (filter != "全部" || readFilter != "全部") "匹配 ${chapters.size} / 共 ${allChapters.size} 章"
                                 else "已下载 $downloaded / ${allChapters.size} 章", color = colors.onSurfaceVariant,
                                style = MaterialTheme.typography.labelMedium)
                        }
                    }
                    ShelfIconButton(JasmineGlyph.BookTrash, "删除漫画 ${book.albumTitle}", canAct, iconColors.delete) {
                        failed = false
                        removal = OfflineRemoval(allChapters, entireBook = true)
                    }
                }
            }
            if (expanded) items(chapters, key = { "chapter:${it.key.album}:${it.key.chapter}" }) { chapter ->
                val (icon, description) = when (chapter.state) {
                    "ready" -> JasmineGlyph.Check to "已下载"
                    "failed" -> JasmineGlyph.Warning to "下载失败"
                    "paused" -> JasmineGlyph.Clock to "已暂停"
                    "account" -> JasmineGlyph.Lock to "账号或线路不匹配"
                    "running" -> JasmineGlyph.Download to "下载中"
                    else -> JasmineGlyph.Clock to "等待下载"
                }
                Row(Modifier.fillMaxWidth().padding(start = 24.dp).heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(18.dp, 20.dp).semantics {
                        contentDescription = if (chapter.state == "running" && chapter.total > 0)
                            "已下载 ${chapter.downloadedPages} / ${chapter.total} 页" else description
                    }, contentAlignment = Alignment.TopCenter) {
                        JasmineIcon(icon, Modifier.size(18.dp), color = when (chapter.state) {
                            "ready" -> iconColors.read
                            "failed" -> LocalJasmineColors.current.status.downloadFailed
                            else -> colors.onSurfaceVariant
                        })
                        if (chapter.state == "running" && chapter.total > 0) LinearProgressIndicator(
                            progress = { (chapter.downloadedPages.toFloat() / chapter.total).coerceIn(0f, 1f) },
                            modifier = Modifier.align(Alignment.BottomCenter).width(18.dp).height(2.dp),
                            drawStopIndicator = {},
                        )
                    }
                    Spacer(Modifier.width(6.dp))
                    Text(chapter.chapterTitle, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.bodyMedium)
                    if (chapter.state == "ready") {
                        ShelfIconButton(JasmineGlyph.Play, "离线阅读 ${chapter.chapterTitle}", canAct, iconColors.read) { open(chapter) }
                    } else if (chapter.state == "failed") {
                        ShelfIconButton(JasmineGlyph.Refresh, "重试下载 ${chapter.chapterTitle}", canAct, iconColors.download) { retry(chapter.key) }
                    } else if (chapter.state in setOf("account","paused")) {
                        ShelfIconButton(JasmineGlyph.Play, "恢复下载 ${chapter.chapterTitle}", canAct) { retry(chapter.key) }
                    } else {
                        Spacer(Modifier.width(48.dp))
                    }
                    ShelfIconButton(JasmineGlyph.Trash, "删除章节 ${chapter.chapterTitle}", canAct, iconColors.delete) {
                        failed = false
                        removal = OfflineRemoval(listOf(chapter), entireBook = false)
                    }
                }
                HorizontalDivider(Modifier.padding(start = 24.dp), color = colors.outlineVariant.copy(alpha = 0.45f))
            }
            item(key = "divider:$albumId") { HorizontalDivider(color = colors.outlineVariant) }
        }
    }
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


@Composable
private fun OfflineShelfSearch(query: String, onChange: (String) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val shape = MaterialTheme.shapes.small
    var focused by remember { mutableStateOf(false) }
    Box(Modifier.fillMaxWidth().padding(horizontal = jasmineGutter).heightIn(min = 48.dp)) {
        Box(Modifier.matchParentSize().padding(vertical = 4.dp)
            .background(colors.surfaceContainerLow, shape)
            .border(1.dp, if (focused) lerp(colors.outlineVariant, colors.outline, 0.25f) else colors.outlineVariant, shape))
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            BasicTextField(query, onChange, Modifier.weight(1f).onFocusChanged { focused = it.isFocused }
                .semantics { contentDescription = "搜索离线书籍" }, singleLine = true,
                textStyle = MaterialTheme.typography.bodyMedium.copy(color = colors.onSurface),
                cursorBrush = SolidColor(colors.primary),
                decorationBox = { input ->
                    Box(Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(horizontal = 12.dp, vertical = 4.dp),
                        contentAlignment = Alignment.CenterStart) {
                        if (query.isEmpty()) Text("搜索离线书籍", color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
                        input()
                    }
                })
            ShelfIconButton(JasmineGlyph.Close, "清除离线书架搜索", query.isNotEmpty()) { onChange("") }
        }
    }
}
