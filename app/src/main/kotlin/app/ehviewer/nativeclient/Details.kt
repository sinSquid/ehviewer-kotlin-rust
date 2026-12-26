package app.ehviewer.nativeclient

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import org.json.*

private class DetailContent(origin: JSONObject?) {
    var record by mutableStateOf(origin)
    var data by mutableStateOf<JSONObject?>(null)
    var comments: CommentSection? = null
}

@Composable
internal fun Details(api: Api, url: String, origin: JSONObject?, prepared: JSONObject?, jump: Int?, jumpFraction: Float,
    back: () -> Unit, search: (String) -> Unit) {
    val content = remember(api, url) { DetailContent(origin) }
    val data = content.data
    var failure by remember { mutableStateOf<LoadFailure?>(null) }
    var retry by remember { mutableIntStateOf(0) }
    var targetFraction by rememberSaveable { mutableFloatStateOf(jumpFraction) }
    var target by rememberSaveable { mutableStateOf(jump) }
    val list = rememberLazyListState()
    var tagsExpanded by rememberSaveable { mutableStateOf(false) }
    val canonical = data?.getJSONObject("gallery")?.str("url") ?: url
    val scope = rememberCoroutineScope()
    var download by remember { mutableStateOf(false) }
    val ctx=LocalContext.current
    val notice=LocalNotice.current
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
    LaunchedEffect(data,target) { if(target==null) data?.let{update("",it.getJSONObject("gallery"))} }
    LaunchedEffect(url, retry) {
        if (content.data != null) return@LaunchedEffect
        failure = null
        try {
            val result = prepared ?: if (origin?.str("state") == "complete")
                api.call("library", "action" to "offline", "entry" to origin.toString())
                else api.call("detail", "url" to url)
            content.comments = withContext(Dispatchers.Default) { CommentSection(result) }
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
        val loadedComments = requireNotNull(comments)
        LazyColumn(state=list, verticalArrangement=Arrangement.spacedBy(8.dp)) {
            item(key="header") {
                Column(verticalArrangement=Arrangement.spacedBy(8.dp)) {
                    val record = content.record
                    val saved=record?.str("page")?.toIntOrNull()
                    val favorite=record?.optBoolean("favorite")==true
                    AlbumOverview(g, api, authors, saved, favorite, previews.isNotEmpty(), !updating, { index, resume ->
                        targetFraction = if (resume) record?.optDouble("fraction", 0.0)?.toFloat() ?: 0f else 0f
                        target = index
                    },search,
                        {update(if(favorite)"unfavorite" else "favorite",g)},{download=true})
                    if (saved != null) TextButton({ update("reset",g) }, enabled = !updating) { Text("重置进度") }
                    if (tags.isNotEmpty()) GalleryTags(tags, tagsExpanded, { tagsExpanded = it }, search)
                }
            }
            commentItems(loadedComments, canonical) {
                scope.launch { loadedComments.expand(api, canonical, notice) }
            }
        }
    }
}
