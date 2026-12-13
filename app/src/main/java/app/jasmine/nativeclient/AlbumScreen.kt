package app.jasmine.nativeclient

import androidx.compose.foundation.combinedClickable
import androidx.compose.runtime.produceState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.foundation.clickable
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow


import androidx.compose.foundation.selection.selectable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.PlainTooltip
import androidx.compose.material3.TooltipBox
import androidx.compose.material3.TooltipDefaults
import androidx.compose.material3.rememberTooltipState
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.foundation.layout.fillMaxHeight
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier

import androidx.compose.ui.platform.LocalDensity

import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withLink
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
internal fun detailChapterTextStyle(): TextStyle = MaterialTheme.typography.bodyLarge.copy(fontSize = 15.sp)

internal class EntryChapterFailure(cause: Exception) : Exception(cause)
internal class EntryImageFailure(cause: Exception) : Exception(cause)

private class ChapterOpening(val targetId: Long, val open: suspend () -> Unit)

@Composable
internal fun AlbumScreen(
    album: Album,
    onRelated: (CatalogItem) -> Unit,
    progress: ReadingProgress,
    toast: JasmineToastState,
    gateway: ReaderGateway,
    enabled: Boolean,
    account: AccountSession?,
    onResume: (suspend () -> Unit)?,
    onChapter: suspend (ChapterLink) -> Unit,
    onPostingChanged: (Boolean) -> Unit,
    onDownload: (List<ChapterLink>) -> Unit,
    onConfirmedDownload: suspend (List<ChapterLink>) -> Unit,
    favoriteBusy: Boolean,
    onFavorite: () -> Unit,
    onMove: () -> Unit,
    onSearchTerm: (String, Int) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    var expanded by remember(album.id) { mutableStateOf(false) }
    var canExpand by remember(album.id) { mutableStateOf(false) }
    var detailTab by rememberSaveable(album.id) { mutableStateOf(0) }
    val comments = detailTab == 1
    val commentScroll = rememberLazyListState()
    val relatedScroll = rememberLazyListState()
    var chapterPage by rememberSaveable(album.id) { mutableStateOf(1) }
    var commentPage by rememberSaveable(album.id) { mutableStateOf(1) }
    var newestFirst by rememberSaveable(album.id) { mutableStateOf(false) }
    var selectedIds by rememberSaveable(album.id) { mutableStateOf(longArrayOf()) }
    val selectedIdSet = remember(selectedIds) { selectedIds.toSet() }
    val selectedChapters = remember(album.chapters, selectedIdSet) { album.chapters.filter { it.id in selectedIdSet } }
    val firstChapter = album.chapters.firstOrNull()
    val chapterPageSize = 30
    var commentPageSize by rememberSaveable(album.id) { mutableStateOf(10) }
    var commentPageCount by rememberSaveable(album.id) { mutableStateOf(1) }
    var posting by remember(album.id) { mutableStateOf(false) }
    val tabsIndex = if (album.description.isBlank()) 1 else 2
    LaunchedEffect(progress,account?.uid,album.id,album.chapters) {
        try { progress.catalog(account?.uid,album) }
        catch(e: CancellationException) {throw e}
        catch(_: Exception) {toast.show("章节目录保存失败",ToastTone.Failure)}
    }
    val chapterRecords by produceState(emptyList<ChapterRecord>(),progress,account?.uid,album.id) {
        ReadingProgress.changes.collect { value=progress.chapters(account?.uid,album.id) }
    }
    var readFilter by rememberSaveable(album.id) { mutableStateOf("全部") }
    var marking by remember { mutableStateOf(false) }
    var chapterMenu by remember { mutableStateOf<ChapterLink?>(null) }
    val recordsById = remember(chapterRecords) { chapterRecords.associateBy { it.chapter } }
    val filtered = album.chapters.filter { when(readFilter) {
        "未读" -> recordsById[it.id]?.read != true
        "已读" -> recordsById[it.id]?.read == true
        else -> true
    } }
    val totalPages = pageCountFor(filtered.size, chapterPageSize)
    val page = chapterPage.coerceIn(1, totalPages)
    val start = (page - 1) * chapterPageSize
    val end = minOf(filtered.size, start + chapterPageSize)
    val chapters = if (newestFirst) filtered.asReversed().subList(start, end) else filtered.subList(start, end)
    val chapterListState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    var pendingChapter by remember(album.id) { mutableStateOf<ChapterOpening?>(null) }
    var chapterJob by remember(album.id) { mutableStateOf<Job?>(null) }

    fun requestChapter(request: ChapterOpening) {
        if (!enabled || pendingChapter?.targetId == request.targetId) return
        chapterJob?.cancel()
        pendingChapter = request
        chapterJob = scope.launch {
            try {
                request.open()
            } catch (canceled: CancellationException) {
                throw canceled
            } catch (error: Exception) {
                if (pendingChapter === request) toast.show(
                    if (error is EntryImageFailure) "页面图片加载失败，可重新点击阅读" else "打开阅读器失败，可重新点击阅读",
                    ToastTone.Failure)
            } finally {
                if (pendingChapter === request) pendingChapter = null
            }
        }
    }

    fun openChapter(chapter: ChapterLink) =
        requestChapter(ChapterOpening(chapter.id) { onChapter(chapter) })

    var downloadRequest by remember(album.id) { mutableStateOf<Pair<Boolean, List<ChapterLink>>?>(null) }
    var confirmingDownload by remember(album.id) { mutableStateOf(false) }
    downloadRequest?.let { (wholeBook, chapters) ->
        JasmineDialog(
            title = if (wholeBook) "下载整本漫画？" else "下载所选章节？",
            onDismissRequest = { downloadRequest = null },
            dismissEnabled = !confirmingDownload,
            actions = { dismiss ->
                TextButton(enabled = !confirmingDownload, onClick = dismiss) { Text("取消") }
                SettingsGlassButton("确认下载", confirmingDownload, "正在加入下载队列",
                    enabled = enabled && !confirmingDownload, modifier = Modifier.width(104.dp)) {
                    if (!confirmingDownload) {
                        confirmingDownload = true
                        scope.launch {
                            try {
                                onConfirmedDownload(chapters)
                                downloadRequest = null
                                toast.show("已加入下载队列", ToastTone.Success)
                            } catch (error: CancellationException) {
                                throw error
                            } catch (_: Exception) {
                                downloadRequest = null
                                toast.show("加入下载队列失败，请重试", ToastTone.Failure)
                            } finally {
                                confirmingDownload = false
                            }
                        }
                    }
                }
            },
            content = {
                Text(album.title, maxLines = 2, overflow = TextOverflow.Ellipsis)
                val count = if (wholeBook) "共" else "已选择"
                Text("$count ${chapters.size} 章，将加入下载队列。")
            },
        )
    }

    val overview: LazyListScope.() -> Unit = {
        item {
            Column(Modifier.fillMaxWidth().padding(bottom = if (comments) 0.dp else 6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Box(Modifier.fillMaxWidth()) {
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.Top) {
                        BookCover(album.id, gateway, format = CoverFormat.Detail)
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
                                val titleStyle = MaterialTheme.typography.headlineSmall
                                Text(
                                    album.title, Modifier.weight(1f),
                                    style = titleStyle.copy(fontSize = 16.sp,
                                        lineHeight = 21.sp),
                                    fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis,
                                )

                            }
                            if (album.authors.isNotEmpty()) AlbumSearchTerms(
                                album.authors, "、", MaterialTheme.typography.bodyMedium, enabled && !posting,
                            ) { onSearchTerm(it, 2) }
                            album.published?.let { Text("发布  $it", fontSize = 12.sp, color = colors.onSurfaceVariant) }
                            album.updated?.let {
                                val date = remember(it) { java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.ROOT).format(java.util.Date(it)) }
                                Text("更新  $date", fontSize = 12.sp, color = colors.onSurfaceVariant)
                            }
                        }
                    }

                }
                AlbumStatistics(album)
                Row(Modifier.fillMaxWidth().height(48.dp), verticalAlignment = Alignment.CenterVertically) {
                    val actionColors = LocalActionIconColors.current
                    AlbumActionIcon(
                        JasmineGlyph.ReadBeginning, "从零开始",
                        enabled && firstChapter != null && pendingChapter?.targetId != firstChapter.id,
                        actionColors.read,
                        waiting = firstChapter != null && pendingChapter?.targetId == firstChapter.id,
                    ) { firstChapter?.let { chapter -> requestChapter(ChapterOpening(chapter.id) { onChapter(chapter) }) } }
                    AlbumActionIcon(
                        JasmineGlyph.Play, "继续阅读",
                        enabled && onResume != null && pendingChapter?.targetId != 0L,
                        actionColors.continueRead, waiting = pendingChapter?.targetId == 0L,
                    ) { onResume?.let { requestChapter(ChapterOpening(0L, it)) } }
                    Spacer(Modifier.weight(1f))
                    val favorite = album.favorite == true
                    val canFavorite = enabled && account != null && album.favorite != null && !favoriteBusy
                    AlbumActionIcon(
                        JasmineGlyph.FolderMove, if (favorite) "移动收藏夹" else "收藏后可移动收藏夹",
                        canFavorite && favorite, actionColors.moveFavorite, onClick = onMove,
                    )
                    AlbumActionIcon(
                        if (favorite) JasmineGlyph.StarFilled else JasmineGlyph.Star,
                        if (favorite) "取消收藏" else "收藏", canFavorite,
                        if (favorite) LocalJasmineColors.current.status.starred else colors.onSurfaceVariant,
                        waiting = favoriteBusy, onClick = onFavorite,
                    )
                    AlbumDownloadIcon(JasmineGlyph.Download, "下载本书", enabled && album.chapters.isNotEmpty(), iconSize = 24.dp) {
                        downloadRequest = true to album.chapters
                    }
                    AlbumDownloadIcon(JasmineGlyph.DownloadBatch, "下载所选章节", enabled && selectedChapters.isNotEmpty(), count = selectedChapters.size, iconSize = 24.dp) {
                        downloadRequest = false to selectedChapters
                    }
                }
                AlbumTerms(album, enabled && !posting, onSearchTerm)
            }
        }
        if (album.description.isNotBlank()) item {
            Column(Modifier.padding(bottom = if (comments) 0.dp else 6.dp).padding(vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("简介", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Row {
                    Text(album.description, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium,
                        color = colors.onSurfaceVariant, maxLines = if (expanded) Int.MAX_VALUE else 2,
                        overflow = TextOverflow.Ellipsis,
                        onTextLayout = { if (!expanded) canExpand = it.hasVisualOverflow })
                    if (canExpand || expanded) ExpandDetail("简介", expanded) { expanded = !expanded }
                }
            }
        }
        stickyHeader(key = "detail-tabs") {
            JasmineGlass(Modifier.fillMaxWidth(), RectangleShape, fillOpacity = 0.9f) {
                Row(Modifier.fillMaxWidth().height(40.dp).selectableGroup()) {
                    val labels = listOfNotNull("章节" to album.chapters.size.toLong(), "评论" to album.commentCount,
                        if (album.authors.isEmpty()) null else "同作者" to null, "推荐" to null)
                    labels.forEachIndexed { index, (label, count) ->
                        val selected = index == detailTab
                        Box(Modifier.weight(1f).height(40.dp).selectable(selected, enabled = !posting, role = Role.Tab) {
                            if (!selected) {
                                chapterJob?.cancel()
                                pendingChapter = null
                                detailTab = index
                            }
                        }, contentAlignment = Alignment.Center) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(label, fontSize = 14.sp, fontWeight = if (selected) FontWeight.Medium else FontWeight.Normal,
                                    color = if (selected) colors.primary else colors.onSurfaceVariant)
                                count?.let { Text(compactCount(it), Modifier.padding(start = 3.dp), fontSize = 11.sp,
                                    color = colors.onSurfaceVariant, maxLines = 1) }
                            }
                            if (selected) Box(Modifier.align(Alignment.BottomCenter).size(24.dp, 3.dp)
                                .background(colors.primary, androidx.compose.foundation.shape.RoundedCornerShape(2.dp)))
                        }
                    }
                }
            }
        }
    }
    val authorLists = remember(gateway, album.id) { mutableMapOf<String, Pair<CatalogState, LazyListState>>() }
    var authorIndex by rememberSaveable(album.id) { mutableStateOf(0) }
    if (detailTab >= 2) {
        val author = album.authors.getOrNull(authorIndex).takeIf { detailTab == 2 }
        val entry = author?.let { name ->
            authorLists.getOrPut(name) {
                CatalogState(gateway, scope, CatalogQuery.Search(name, 2, "mr"),
                    onError = { toast.show(it, ToastTone.Failure) }, onSearch = {}) to LazyListState()
            }
        }
        val state = entry?.first
        val scroll = entry?.second ?: relatedScroll
        val results = state?.items?.filter { it.id != album.id } ?: album.related
        LaunchedEffect(state) {
            if (state == null) return@LaunchedEffect
            if (state.items.isEmpty() && !state.failed) state.fetch()
            var retryArmed = !scroll.isScrollInProgress
            snapshotFlow {
                val info = scroll.layoutInfo
                val nearEnd = (info.visibleItemsInfo.lastOrNull()?.index ?: -1) >= info.totalItemsCount - 3
                Triple(nearEnd && !state.loading && state.hasMore, scroll.isScrollInProgress, state.items.size)
            }.collect { (ready, scrolling, size) ->
                if (!scrolling) retryArmed = true
                if (ready && (!state.failed || (size > 0 && scrolling && retryArmed))) {
                    retryArmed = false
                    state.fetch(fromScroll = true)
                }
            }
        }
        LazyColumn(state = scroll, modifier = Modifier.fillMaxSize(), contentPadding = PaddingValues(start = jasmineGutter, end = jasmineGutter, top = 8.dp, bottom = 14.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)) {
            overview()
            if (author != null && album.authors.size > 1) item {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    items(album.authors.size) { i ->
                        Text(album.authors[i], Modifier.clickable { authorIndex = i }.padding(vertical = 10.dp),
                            color = if (authorIndex == i) colors.primary else colors.onSurfaceVariant)
                    }
                }
            }
            if (state != null && results.isEmpty() && (state.loading || state.hasMore)) item {
                Box(Modifier.fillMaxWidth().height(160.dp), contentAlignment = Alignment.Center) {
                    if (state.failed) JasmineRetryIcon("重新加载同作者作品") { state.fetch() }
                    else JasmineLoadingDots("加载同作者作品")
                }
            } else if (results.isEmpty()) item {
                Box(Modifier.fillMaxWidth().heightIn(min = 120.dp), contentAlignment = Alignment.Center) { Text(if (state == null) "暂无推荐" else "暂无其他作品") }
            }
            items(results.chunked(4), key = { row -> row.first().id }) { row ->
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    row.forEach { related ->
                        Column(Modifier.weight(1f).clickable(enabled = enabled && !posting,
                            interactionSource = null, indication = null) { onRelated(related) }) {
                            BoxWithConstraints(Modifier.fillMaxWidth().aspectRatio(0.79f)) {
                                BookCover(related.id, gateway, Modifier.matchParentSize(), fadeIn = true,
                                    size = androidx.compose.ui.unit.IntSize(constraints.maxWidth, constraints.maxHeight))
                            }
                            Text(related.title, Modifier.padding(top = 6.dp), maxLines = 1, overflow = TextOverflow.Ellipsis,
                                style = MaterialTheme.typography.labelLarge)
                            if (related.author.isNotBlank()) Text(related.author, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                        }
                    }
                    repeat(4 - row.size) { Spacer(Modifier.weight(1f)) }
                }
            }
            if (results.isNotEmpty() && state?.loading == true) item {
                Box(Modifier.fillMaxWidth().height(40.dp), contentAlignment = Alignment.Center) {
                    JasmineLoadingDots("加载下一页")
                }
            }
        }
        return
    }
    if (comments) {
        Discussion(
            gateway, album.id, account, toast,
            page = commentPage, pageSize = commentPageSize, totalPages = commentPageCount,
            onPage = { commentPage = it },
            onPageInfo = { size, total -> commentPageSize = size; commentPageCount = total },
            onPostingChanged = { posting = it; onPostingChanged(it) },
            listState = commentScroll, tabsIndex = tabsIndex, overview = overview,
        )
        return
    }
    fun mark(ids: List<Long>, read: Boolean) {
        if(marking)return
        marking=true
        scope.launch {
            try {progress.mark(account?.uid,album.id,ids,read);chapterMenu=null}
            catch(e: CancellationException){throw e}
            catch(_: Exception){toast.show("标记失败，请重试",ToastTone.Failure)}
            finally{marking=false}
        }
    }
    chapterMenu?.let { chapter ->
        JasmineDialog(chapter.title,{chapterMenu=null},dismissEnabled=!marking,actions={
            TextButton(enabled=!marking,onClick={mark(listOf(chapter.id),true)}){Text("标为已读")}
            TextButton(enabled=!marking,onClick={mark(listOf(chapter.id),false)}){Text("标为未读")}
        })
    }
    DetailPagedLayout(pagination = {
        DetailPagination(page, totalPages, enabled = enabled, onPage = {
            chapterPage = it
            if (chapterListState.firstVisibleItemIndex > tabsIndex) {
                scope.launch { chapterListState.scrollToItem(tabsIndex) }
            }
        })
    }) { footerHeight ->
        Box(Modifier.fillMaxSize()) {
            LazyColumn(
                state = chapterListState,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = jasmineGutter, end = jasmineGutter, top = 8.dp, bottom = footerHeight + 14.dp),
            ) {
                overview()
                item {
                    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically) {
                        if (chapters.isNotEmpty()) {
                            val first = if (newestFirst) filtered.size - start else start + 1
                            val last = if (newestFirst) filtered.size - end + 1 else end
                            Text("第 $first–$last 话", color = colors.onSurfaceVariant, style = MaterialTheme.typography.labelMedium)
                        } else Text("暂无章节", color = colors.onSurfaceVariant)
                        TextButton(onClick = {
                            newestFirst = !newestFirst
                            chapterPage = 1
                            scope.launch { chapterListState.scrollToItem(0) }
                        }, enabled = chapters.isNotEmpty()) { Text(if (newestFirst) "倒序" else "正序") }
                    }
                }
                item {
                    Row(verticalAlignment=Alignment.CenterVertically) {
                        JasmineSelect(listOf("全部","未读","已读").map{it to it},readFilter){readFilter=it;chapterPage=1}
                        if(selectedIds.isNotEmpty()) {
                            TextButton(enabled=!marking,onClick={mark(selectedIds.toList(),true)}){Text("标为已读")}
                            TextButton(enabled=!marking,onClick={mark(selectedIds.toList(),false)}){Text("标为未读")}
                        }
                    }
                }
                items(chapters,key={it.id}) { chapter ->
                    Column(Modifier.fillMaxWidth().padding(horizontal = 5.dp, vertical = 1.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            ChapterCheckbox(chapter.id in selectedIdSet, enabled, "选择 ${chapter.title}") { checked ->
                                selectedIds = if (checked) selectedIds + chapter.id
                                    else selectedIds.filterNot { it == chapter.id }.toLongArray()
                            }
                            Box(
                                Modifier.weight(1f).heightIn(min = 48.dp)
                                    .combinedClickable(enabled = enabled && pendingChapter?.targetId != chapter.id,
                                        role = Role.Button, onLongClick = {chapterMenu=chapter}) { openChapter(chapter) }.padding(horizontal = 4.dp),
                                contentAlignment = Alignment.CenterStart,
                            ) {
                                Box(Modifier.fillMaxWidth()) {
                                    Text((if(recordsById[chapter.id]?.read==true) "✓ " else if(recordsById.containsKey(chapter.id)) "◦ " else "") + chapter.title,
                                        Modifier.fillMaxWidth(), style = detailChapterTextStyle(), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                            }
                            AlbumDownloadIcon(JasmineGlyph.Download, "下载章节", enabled) { onDownload(listOf(chapter)) }
                        }
                        HorizontalDivider(color = colors.outlineVariant)
                    }
                }
            }

        }
    }
}

@Composable
private fun AlbumSearchTerms(
    terms: List<String>, separator: String, style: TextStyle, enabled: Boolean,
    maxLines: Int = Int.MAX_VALUE, overflowed: (Boolean) -> Unit = {}, onSearch: (String) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val link = TextLinkStyles(style = SpanStyle(color = colors.primary),
        pressedStyle = SpanStyle(color = colors.onPrimaryContainer, background = colors.primaryContainer))
    val text = buildAnnotatedString {
        terms.forEachIndexed { index, term ->
            if (index > 0) append(separator)
            if (enabled && term.isNotBlank()) {
                withLink(LinkAnnotation.Clickable(term, link, linkInteractionListener = { onSearch(term) })) { append(term) }
            } else append(term)
        }
    }
    Text(text, color = colors.onSurfaceVariant, style = style, maxLines = maxLines, overflow = TextOverflow.Ellipsis,
        onTextLayout = { overflowed(it.hasVisualOverflow) })
}

@Composable
private fun AlbumDownloadIcon(icon: JasmineGlyph, description: String, enabled: Boolean, count: Int = 0,
    iconSize: androidx.compose.ui.unit.Dp = 20.dp, onClick: () -> Unit) {
    val colors = LocalActionIconColors.current
    AlbumActionIcon(icon, description, enabled,
        if (icon == JasmineGlyph.DownloadBatch) colors.downloadBatch else colors.download,
        count = count, iconSize = iconSize, onClick = onClick)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AlbumActionIcon(
    icon: JasmineGlyph, description: String, enabled: Boolean, tint: Color,
    waiting: Boolean = false, count: Int = 0, iconSize: androidx.compose.ui.unit.Dp = 24.dp, onClick: () -> Unit,
) {
    val label = if (count > 0) "$description，已选 $count 话" else description
    TooltipBox(
        positionProvider = TooltipDefaults.rememberPlainTooltipPositionProvider(),
        tooltip = { PlainTooltip { Text(label) } },
        state = rememberTooltipState(),
    ) {
        IconButton(onClick = onClick, enabled = enabled,
            modifier = Modifier.size(48.dp).semantics { contentDescription = label }) {
            if (waiting && loadingHasWaited(150)) {
                JasmineLoadingDots("正在$description")
            } else {
                BadgedBox(badge = { if (count > 0) Badge { Text(count.toString()) } }) {
                    JasmineIcon(icon, Modifier.size(iconSize),
                        color = if (enabled) tint else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f))
                }
            }
        }
    }
}

@Composable
private fun ChapterCheckbox(checked: Boolean, enabled: Boolean, description: String, onChecked: (Boolean) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val outline = when {
        !enabled -> colors.onSurface.copy(alpha = 0.38f)
        checked -> colors.primary
        else -> colors.outline
    }
    val shape = RoundedCornerShape(2.dp)
    Box(
        Modifier.size(48.dp)
            .toggleable(value = checked, enabled = enabled, role = Role.Checkbox,
                interactionSource = interaction, indication = null, onValueChange = onChecked)
            .clearAndSetSemantics {
                role = Role.Checkbox
                contentDescription = description
                toggleableState = if (checked) ToggleableState.On else ToggleableState.Off
                if (enabled) onClick {
                    onChecked(!checked)
                    true
                } else disabled()
            },
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.size(18.dp).background(if (checked) outline else Color.Transparent, shape)
            .border(1.5.dp, outline, shape), contentAlignment = Alignment.Center) {
            if (pressed && enabled) {
                val tint = if (checked) colors.onPrimary else colors.primary
                Box(Modifier.size(14.dp).background(tint.copy(alpha = 0.20f), RoundedCornerShape(1.dp)))
            }
            if (checked) JasmineIcon(JasmineGlyph.Check, Modifier.size(16.dp), color = colors.onPrimary)
        }
    }
}
private fun compactCount(value: Long): String =
    if (value < 10000) value.toString() else String.format(java.util.Locale.ROOT, "%.1f万", value / 10000.0)

@Composable
private fun AlbumStatistics(album: Album) {
    val colors = MaterialTheme.colorScheme
    val status = LocalJasmineColors.current.status
    if (album.views == null && album.likes == null && album.photos == null) return
    Row(Modifier.fillMaxWidth().height(32.dp), verticalAlignment = Alignment.CenterVertically) {
        @Composable
        fun Stat(label: String, value: Long?, glyph: JasmineGlyph, tint: Color) {
            if (value == null) return
            Row(Modifier.weight(1f).semantics(mergeDescendants = true) { contentDescription = "$label $value" },
                horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
                JasmineIcon(glyph, Modifier.size(16.dp), tint)
                Text(compactCount(value), Modifier.padding(start = 4.dp), color = colors.onSurfaceVariant,
                    fontSize = 12.sp, maxLines = 1)
            }
        }
        Stat("观看", album.views, JasmineGlyph.Eye, status.views)
        Stat("点赞", album.likes, if (album.liked == true) JasmineGlyph.FavoriteFilled else JasmineGlyph.Favorite,
            status.likes)
        Stat("图片", album.photos, JasmineGlyph.Photo, status.photos)
    }
}

@Composable
private fun ExpandDetail(label: String, open: Boolean, toggle: () -> Unit) {
    Box(Modifier.size(48.dp, 32.dp).clickable(onClickLabel = if (open) "收起$label" else "展开$label",
        onClick = toggle), contentAlignment = Alignment.Center) {
        SettingsExpandArrow(open)
    }
}

@Composable
private fun AlbumTerms(album: Album, enabled: Boolean, search: (String, Int) -> Unit) {
    @Composable
    fun Group(label: String, values: List<String>, field: Int) {
        if (values.isEmpty()) return
        var open by rememberSaveable(album.id, label) { mutableStateOf(false) }
        var overflow by remember(album.id, label) { mutableStateOf(false) }
        Row(Modifier.fillMaxWidth().heightIn(min = 32.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(label, Modifier.width(36.dp), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Box(Modifier.weight(1f)) {
                AlbumSearchTerms(values, "    ", MaterialTheme.typography.bodySmall.copy(fontSize = 13.sp, lineHeight = 26.sp),
                    enabled, maxLines = if (open) Int.MAX_VALUE else 1,
                    overflowed = { if (!open) overflow = it }) { search(it, field) }
            }
            if (open || overflow) ExpandDetail(label, open) { open = !open }
        }
    }
    Group("标签", album.tags, 3)
    Group("作品", album.works, 1)
    Group("角色", album.actors, 4)
}
