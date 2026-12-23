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

private enum class DetailSection(val label: String) {
    Comments("评论"), Authors("同作者"), Related("关联")
}

@Composable
internal fun Details(api: Api, initial: String, origin:JSONObject?, jump:Int?, jumpFraction:Float, remoteUpdated:()->Unit, back: ()->Unit, search: (String)->Unit) {
    var url by rememberSaveable { mutableStateOf(initial) }
    var data by remember(url) { mutableStateOf<JSONObject?>(null) }
    var failure by remember(url) { mutableStateOf<LoadFailure?>(null) }
    var retry by remember { mutableIntStateOf(0) }
    var targetFraction by rememberSaveable { mutableFloatStateOf(jumpFraction) }
    var target by rememberSaveable { mutableStateOf<Int?>(jump) }
    var section by rememberSaveable(url) { mutableStateOf(DetailSection.Comments) }
    val list = key(url) { rememberLazyListState() }
    val canonical = data?.getJSONObject("gallery")?.str("url") ?: initial
    val scope = key(url) { rememberCoroutineScope() }
    var record by remember(url) { mutableStateOf(origin?.takeIf { url == initial }) }
    var remote by remember(url) {mutableStateOf<JSONObject?>(null)}
    var download by remember(url) {mutableStateOf(false)}
    var sending by remember(url) {mutableStateOf(false)}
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
                if (request == revision) record=rows.find {it.str("url")==g.str("url")}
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
    fun favorite(category:String="") {
        if(sending)return
        sending=true
        scope.launch {
            try {
                val refreshed=api.call("remote","book" to canonical,"category" to category)
                if(category.isNotBlank()) remoteUpdated()
                if(category.isBlank() || remote!=null) remote=refreshed
            }
            catch(e:CancellationException) { throw e }
            catch(e:Exception) {
                val issue = e.loadFailure("站点收藏操作失败")
                if (issue.needsLogin) {
                    remote = null
                    notice.failure(issue.reason,"登录",signIn)
                } else notice.show(issue.reason,ToastTone.Failure)
            }
            finally{sending=false}
        }
    }
    LaunchedEffect(data,target) { if(target==null) data?.let{update("",it.getJSONObject("gallery"))} }
    remote?.let{r->
        ActionDialog({remote=null},title="站点收藏",text={Column(Modifier.verticalScroll(rememberScrollState())){
            (0..9).forEach { n ->
                JasmineTab(r.labels("names").getOrNull(n)?:"收藏分类 ${n+1}",r.str("current")==n.toString(),{favorite(n.toString())},!sending)
            }
        }},confirmButton={TextButton({remote=null}){Text("关闭")}},dismissButton={
            TextButton({favorite("favdel")},enabled=!sending){Text("移除收藏")}
        })
    }
    LaunchedEffect(url,retry) {
        failure=null
        data=null

        try {
            data=if(origin!=null && origin.str("state")=="complete" && url==initial)
                api.call("library","action" to "offline","entry" to origin.toString())
                else api.call("detail","url" to url)
        }
        catch(e: CancellationException) {throw e}
        catch(e:Exception){failure=e.loadFailure("详情加载失败")}
    }
    val comments = remember(data) { data?.let(::CommentSection) }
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
                    val saved=record?.str("page")?.toIntOrNull()
                    val favorite=record?.optBoolean("favorite")==true
                    AlbumOverview(g,api,authors,saved,favorite,previews.isNotEmpty(), !updating, { index, resume ->
                        targetFraction = if (resume) record?.optDouble("fraction", 0.0)?.toFloat() ?: 0f else 0f
                        target = index
                    },search,
                        {favorite()},{update(if(favorite)"unfavorite" else "favorite",g)},{download=true})
                    if (saved != null) TextButton({ update("reset",g) }, enabled = !updating) { Text("重置进度") }
                    if (tags.isNotEmpty()) GalleryTags(canonical, tags, search)
                    HorizontalDivider()
                    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceEvenly){
                        DetailSection.entries.forEach { tab ->
                            JasmineTab(tab.label, section == tab, { section = tab })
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
                    TextButton({ url = link.str("url") }) {
                        Text(link.str("label").ifBlank { "关联画廊 " + link.str("gid") })
                    }
                }
            }
        }
    }
}
