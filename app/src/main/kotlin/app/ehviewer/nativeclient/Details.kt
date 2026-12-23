package app.ehviewer.nativeclient

import android.content.*
import android.graphics.BitmapFactory
import android.util.Base64
import android.webkit.*
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.*
import org.json.*

@Composable
internal fun Details(api: Api, initial: String, origin:JSONObject?, jump:Int?, remoteUpdated:()->Unit, back: ()->Unit, search: (String)->Unit) {
    var url by rememberSaveable { mutableStateOf(initial) }
    var data by remember { mutableStateOf<JSONObject?>(null) }
    var error by remember { mutableStateOf("") }
    var retry by remember { mutableIntStateOf(0) }
    var target by rememberSaveable { mutableStateOf<Int?>(jump) }
    val grid = rememberLazyGridState()
    val canonical = data?.getJSONObject("gallery")?.str("url") ?: initial
    val scope=rememberCoroutineScope()
    var record by remember {mutableStateOf<JSONObject?>(origin)}
    var remote by remember {mutableStateOf<JSONObject?>(null)}
    var download by remember {mutableStateOf(false)}
    var sending by remember {mutableStateOf(false)}
    val ctx=LocalContext.current
    val notice=LocalNotice.current
    BackHandler { back() }
    fun update(op:String, g:JSONObject) {
        scope.launch {
            try {
                val rows=api.records(op,g,0,"detail" to data.toString(),"tree" to ctx.getSharedPreferences("ui",0).getString("tree-"+api.storageScope,"").orEmpty(),"folder" to ctx.getSharedPreferences("ui",0).getString("folder","").orEmpty())
                record=rows.find {it.str("url")==g.str("url")}
                if(op=="enqueue") {schedule(ctx,api.site); notice.show("已加入下载")}
            } catch(_:Exception){notice.show("本地操作失败")}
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
            catch(e:Exception){notice.show(e.message.orEmpty())}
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
        error=""
        data=null

        try {
            data=if(origin!=null && origin.str("state")=="complete" && url==initial)
                api.call("library","action" to "offline","entry" to origin.toString())
                else api.call("detail","url" to url)
        }
        catch(e: CancellationException) {throw e}
        catch(e:Exception){error=e.message.orEmpty()}
    }
    val current = data
    val start = target
    if (start != null && current != null) {
        Reader(api, current, start, if(record?.optInt("page",-1)==start)record?.optDouble("fraction",0.0)?.toFloat()?:0f else 0f) { target = null }
        return
    }
    Column(Modifier.safeDrawingPadding().padding(horizontal=jasmineGutter)) {
        Row {
            BackIcon(back)
            TextButton({
                ctx.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("画廊",canonical))
            }){Text("复制链接")}
            TextButton({
                ctx.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT,canonical),null))
            }){Text("分享")}
        }
        val d=data
        if (d==null) {
            if(error.isEmpty()) JasminePageLoading() else TextButton({retry++}) {Text("$error · 重试")}
            return@Column
        }
        val g=d.getJSONObject("gallery")
        if(download) ConfirmAction("下载整本画廊？","《${g.str("title")}》共 ${g.str("page_count")} 页，将加入下载队列。",
            "确认下载",{download=false},destructive=false){
            download=false
            update("enqueue",g)
        }
        val previews=d.rows("previews")
        val comments=d.labels("comments")
        var section by rememberSaveable { mutableIntStateOf(0) }
        val full=GridItemSpan(3)
        LazyVerticalGrid(GridCells.Fixed(3),state=grid,horizontalArrangement=Arrangement.spacedBy(6.dp),verticalArrangement=Arrangement.spacedBy(8.dp)) {
            item(span={full}) {
                Column(verticalArrangement=Arrangement.spacedBy(8.dp)) {
                    val saved=record?.str("page")?.toIntOrNull()
                    val favorite=record?.optBoolean("favorite")==true
                    val authors=d.labels("tags").filter{it.startsWith("artist:")}
                    AlbumOverview(g,api,authors,saved,favorite,previews.isNotEmpty(),{target=it},search,
                        {favorite()},{update(if(favorite)"unfavorite" else "favorite",g)},{download=true})
                    Row(Modifier.horizontalScroll(rememberScrollState())) {
                        d.labels("tags").forEach{tag-> JasmineTab(tag,false,{search(tag)})}
                    }
                    HorizontalDivider()
                    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceEvenly){
                        listOf("预览","评论","同作者","关联").forEachIndexed {i,name->
                            JasmineTab(name,section==i,{section=i})
                        }
                    }
                    when(section){
                        1 -> {
                            if(comments.isEmpty()) Text("暂无评论")
                            comments.forEach{Text(it);HorizontalDivider()}
                            if(!url.contains("hc=1")) TextButton({url=g.str("url")+"?hc=1"}){Text("展开全部评论")}
                        }
                        2 -> {
                            authors.forEach{a->TextButton({search(a)}){Text(a)}}
                            TextButton({search("uploader:"+g.str("uploader"))}){Text("同上传者")}
                        }
                        3 -> {
                            d.rows("related").forEach{r->TextButton({url=r.str("url");section=0}){Text(r.str("label").ifEmpty{"关联画廊 "+r.str("gid")})}}
                            TextButton({search(g.str("title").substringBefore("(").trim())}){Text("相似画廊")}
                        }
                    }
                    if(section==0) Row(Modifier.horizontalScroll(rememberScrollState())) {
                        if(saved!=null) TextButton({update("reset",g)}){Text("重置进度")}
                        d.labels("pages").distinct().forEachIndexed { i,p -> TextButton({url=p}) {Text("第 ${i+1} 组")} }
                    }
                }
            }
            if(section==0) items(previews) { p ->
                Column(Modifier.clickable {target=p.getInt("index")}) {
                    Cover(api,p.str("thumbnail"),Modifier.fillMaxWidth().aspectRatio(.75f),p.optJSONArray("crop"))
                    Text("第 "+(p.getInt("index")+1)+" 页",color=LocalContentColor.current)
                }
            }
        }
    }
}
