package app.ehviewer.nativeclient

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import org.json.*

private enum class DetailSection(val label: String) {
    Comments("评论"), Authors("同作者"), Related("关联")
}

private class DetailContent(origin: JSONObject?) {
    var record by mutableStateOf(origin)
    var data by mutableStateOf<JSONObject?>(null)
    var comments: CommentSection? = null
}

@Composable
internal fun Details(api: Api, initial: String, origin: JSONObject?, jump: Int?, jumpFraction: Float,
    siteFavorite: (String) -> Boolean, remoteUpdated: (String, Boolean) -> Unit, back: () -> Unit, search: (String) -> Unit) {
    var path by rememberSaveable { mutableStateOf(arrayListOf(initial)) }
    val states = rememberSaveableStateHolder()
    val contents = remember { mutableMapOf<Int, DetailContent>() }
    val depth = path.lastIndex
    val url = path.last()
    fun pop() {
        if (depth == 0) back()
        else {
            states.removeState(depth)
            contents.remove(depth)
            path = ArrayList(path.dropLast(1))
        }
    }
    states.SaveableStateProvider(depth) {
        GalleryDetails(api, url, origin.takeIf { depth == 0 }, jump.takeIf { depth == 0 }, jumpFraction,
            contents.getOrPut(depth) { DetailContent(origin.takeIf { depth == 0 }) }, siteFavorite, remoteUpdated, ::pop, search) { link ->
            path = ArrayList(path + link)
        }
    }
}

@Composable
private fun GalleryDetails(api: Api, url: String, origin: JSONObject?, jump: Int?, jumpFraction: Float,
    content: DetailContent, siteFavorite: (String) -> Boolean, remoteUpdated: (String, Boolean) -> Unit, back: () -> Unit,
    search: (String) -> Unit, open: (String) -> Unit) {
    val data = content.data
    var failure by remember { mutableStateOf<LoadFailure?>(null) }
    var retry by remember { mutableIntStateOf(0) }
    var targetFraction by rememberSaveable { mutableFloatStateOf(jumpFraction) }
    var target by rememberSaveable { mutableStateOf(jump) }
    var section by rememberSaveable { mutableStateOf(DetailSection.Comments) }
    val list = rememberLazyListState()
    val positions = rememberSaveable { IntArray(2 * DetailSection.entries.size) }
    fun select(tab: DetailSection) {
        if (section == tab) return
        positions[section.ordinal * 2] = list.firstVisibleItemIndex
        positions[section.ordinal * 2 + 1] = list.firstVisibleItemScrollOffset
        val index = positions[tab.ordinal * 2]
        val offset = positions[tab.ordinal * 2 + 1]
        if (list.firstVisibleItemIndex > 0 || index > 0) list.requestScrollToItem(index, offset)
        section = tab
    }
    var tagsExpanded by rememberSaveable { mutableStateOf(false) }
    val canonical = data?.getJSONObject("gallery")?.str("url") ?: url
    val scope = rememberCoroutineScope()
    var remote by remember { mutableStateOf<JSONObject?>(null) }
    var remoteOpen by remember { mutableStateOf(false) }
    var remoteFailure by remember { mutableStateOf<LoadFailure?>(null) }
    var failedCategory by remember { mutableStateOf("") }
    var download by remember { mutableStateOf(false) }
    var sending by remember { mutableStateOf(false) }
    val ctx=LocalContext.current
    val notice=LocalNotice.current
    val signIn = LocalSignIn.current
    BackHandler { back() }
    var updating by remember(url) { mutableStateOf(false) }
    var revision by remember(url) { mutableIntStateOf(0) }
    fun update(op:String, g:JSONObject) {
        val writing = op.isNotEmpty()
        if (updating) return
        if (writing) updating = true
        val request = ++revision
        scope.launch {
            try {
                val rows=api.records(op,g,0,"detail" to data.toString(),"tree" to ctx.getSharedPreferences("ui",0).getString("tree-"+api.storageScope,"").orEmpty(),"folder" to ctx.getSharedPreferences("ui",0).getString("folder","").orEmpty())
                if (request == revision) content.record=rows.find {it.str("url")==g.str("url")}
                if(op=="enqueue") {schedule(ctx,api.site); notice.show("已加入下载")}
            } catch(e:CancellationException) { throw e }
            catch(_:Exception) {
                val reason = when(op) {
                    "enqueue" -> "下载任务创建失败"
                    "favorite" -> "收藏失败，请稍后重试"
                    "unfavorite" -> "取消收藏失败"
                    "reset" -> "重置进度失败"
                    else -> "读取本地记录失败"
                }
                if (request == revision) notice.show(reason,ToastTone.Failure)
            } finally {
                if (writing) updating = false
            }
        }
    }
    fun favorite(category: String = "") {
        if (sending) return
        remoteOpen = true
        remoteFailure = null
        sending = true
        scope.launch {
            try {
                val refreshed = api.siteFavorites.get(canonical, category)
                remote = refreshed
                if (category.isNotBlank()) {
                    val selected = refreshed.str("current")
                    remoteUpdated(canonical, selected.isNotBlank() && selected != "favdel")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val issue = e.loadFailure("站点收藏操作失败")
                failedCategory = category
                remoteFailure = issue
            } finally {
                sending = false
            }
        }
    }
    LaunchedEffect(data,target) { if(target==null) data?.let{update("",it.getJSONObject("gallery"))} }
    if (remoteOpen) {
        ActionDialog({ if (!sending) remoteOpen = false }, title = "站点收藏", text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                remote?.let { result ->
                    (0..9).forEach { n ->
                        JasmineTab(result.labels("names").getOrNull(n)?.takeIf(String::isNotBlank) ?: "收藏分类 ${n + 1}",
                            result.str("current") == n.toString(), { favorite(n.toString()) }, !sending)
                    }
                }
                val issue = remoteFailure
                when {
                    sending -> JasmineLoadingDots("正在读取站点收藏")
                    issue?.needsLogin == true -> JasmineErrorState(issue.reason, "登录", JasmineGlyph.Account, onAction = signIn)
                    issue != null -> JasmineErrorState(issue.reason) { favorite(failedCategory) }
                }
            }
        }, dismissEnabled = !sending, confirmButton = { TextButton({ remoteOpen = false }, enabled = !sending) { Text("关闭") } },
            dismissButton = {
                if (remote?.str("current").orEmpty().let { it.isNotBlank() && it != "favdel" }) {
                    TextButton({ favorite("favdel") }, enabled = !sending) { Text("移除收藏") }
                }
            })
    }
    LaunchedEffect(url, retry) {
        if (content.data != null) return@LaunchedEffect
        failure = null
        try {
            val result = if (origin?.str("state") == "complete")
                api.call("library", "action" to "offline", "entry" to origin.toString())
                else api.call("detail", "url" to url)
            content.comments = CommentSection(result)
            content.data = result
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            failure = e.loadFailure("详情加载失败")
        }
    }
    val comments = content.comments
    val current = data
    val start = target
    if (start != null && current != null) {
        Reader(api, current, start, targetFraction) { target = null }
        return
    }
    Column(Modifier.safeDrawingPadding().padding(horizontal=jasmineGutter)) {
        BackIcon(back)
        val d=data
        if (d==null) {
            Box(Modifier.fillMaxSize(),contentAlignment=Alignment.Center) {
                val issue = failure
                if (issue == null) JasmineLoadingDots("正在加载详情")
                else PageFailure(issue, back) { failure = null; retry++ }
            }
            return@Column
        }
        val g=d.getJSONObject("gallery")
        if(download) ConfirmAction("下载整本画廊？","《${g.str("title")}》共 ${g.str("page_count")} 页，将加入下载队列。",
            "确认下载",{download=false},destructive=false){
            download=false
            update("enqueue",g)
        }
        val previews=d.rows("previews")
        val tags = remember(d) { groupTags(d.labels("tags")) }
        val authors = tags["artist"].orEmpty()
        val related = remember(d) {
            d.rows("related").filter {
                it.str("url").isNotBlank() && it.str("url") != canonical && it.str("gid") != g.str("gid")
            }.distinctBy { it.str("url") }
        }
        val loadedComments = requireNotNull(comments)
        LazyColumn(state=list, verticalArrangement=Arrangement.spacedBy(8.dp)) {
            item(key="header") {
                Column(verticalArrangement=Arrangement.spacedBy(8.dp)) {
                    val record = content.record
                    val saved=record?.str("page")?.toIntOrNull()
                    val favorite=record?.optBoolean("favorite")==true
                    val favCategory = remote?.str("current")
                    val onSite = if (favCategory == null) siteFavorite(canonical) else favCategory.isNotBlank() && favCategory != "favdel"
                    AlbumOverview(g, api, authors, saved, favorite, onSite, previews.isNotEmpty(), !updating, { index, resume ->
                        targetFraction = if (resume) record?.optDouble("fraction", 0.0)?.toFloat() ?: 0f else 0f
                        target = index
                    },search,
                        {favorite()},{update(if(favorite)"unfavorite" else "favorite",g)},{download=true})
                    if (saved != null) TextButton({ update("reset",g) }, enabled = !updating) { Text("重置进度") }
                    if (tags.isNotEmpty()) GalleryTags(tags, tagsExpanded, { tagsExpanded = it }, search)
                    HorizontalDivider()
                    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceEvenly){
                        DetailSection.entries.filter { tab ->
                            when (tab) {
                                DetailSection.Comments -> true
                                DetailSection.Authors -> authors.isNotEmpty()
                                DetailSection.Related -> related.isNotEmpty()
                            }
                        }.forEach { tab ->
                            JasmineTab(tab.label, section == tab, { select(tab) })
                        }
                    }
                }
            }
            when (section) {
                DetailSection.Comments -> commentItems(loadedComments, canonical) {
                    scope.launch { loadedComments.expand(api, canonical, notice) }
                }
                DetailSection.Authors -> items(authors.size) { index ->
                    val author = authors[index]
                    TextButton({ search(author.raw) }) { Text(author.label) }
                }
                DetailSection.Related -> items(related.size) { index ->
                    val link = related[index]
                    TextButton({ open(link.str("url")) }) {
                        Text(link.str("label").ifBlank { "关联画廊 " + link.str("gid") })
                    }
                }
            }
        }
    }
}
