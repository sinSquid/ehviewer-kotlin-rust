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

import androidx.work.*
import java.util.concurrent.TimeUnit

internal suspend fun Api.records(action:String="", item:JSONObject=JSONObject(), page:Int=0, vararg extra:Pair<String,String>) =
    call("library","action" to action,"entry" to item.toString(),"page" to page.toString(),*extra).rows("items")

internal fun schedule(ctx:Context,site:String) {
    val req=OneTimeWorkRequestBuilder<QueueWorker>()
        .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
        .setInputData(workDataOf("site" to site)).build()
    WorkManager.getInstance(ctx).enqueueUniqueWork("download-$site",ExistingWorkPolicy.APPEND_OR_REPLACE,req)
}

class QueueWorker(ctx:Context, params:WorkerParameters):CoroutineWorker(ctx,params) {
    override suspend fun doWork(): Result {
        val site=inputData.getString("site") ?: return Result.failure()
        val ctx=applicationContext
        val session=PrivatePreferences(ctx).load("session").orEmpty()
        val api=Api(site,session,ctx.filesDir.resolve("gallery.db").path)
        return try {
            repeat(16) {
                if(isStopped) return Result.retry()
                if(api.call("step").optBoolean("idle")) return Result.success()
                delay(550)
            }
            schedule(ctx,site)
            Result.success()
        } catch(e:CancellationException){throw e}
        catch(_:Exception){if(runAttemptCount<3) Result.retry() else Result.failure()}
    }
}

@Composable
internal fun Shelf(api:Api, history:Boolean, open:(JSONObject,Int?)->Unit) {
    val ctx=LocalContext.current
    val notice=LocalNotice.current
    val scope=rememberCoroutineScope()
    var section by rememberSaveable(history) {mutableIntStateOf(0)}
    var records by remember {mutableStateOf(emptyList<JSONObject>())}
    var filter by rememberSaveable {mutableStateOf("")}
    var confirm by remember {mutableStateOf<Pair<String,JSONObject>?>(null)}
    var selected by remember {mutableStateOf(setOf<Long>())}
    var group by remember {mutableStateOf("")}
    var edit by remember {mutableStateOf<JSONObject?>(null)}
    var busy by remember {mutableStateOf(true)}
    fun refresh(action:String="",entry:JSONObject=JSONObject(),page:Int=0) {
        scope.launch {
            try {
                records=api.records(action,entry,page,"label" to group)
                if(action=="resume") schedule(ctx,api.site)
            }catch(_:Exception){notice.show("操作失败，请检查存储")}
            finally{busy=false}
        }
    }
    LaunchedEffect(Unit) {
        do {
            refresh()
            delay(1500)
        }while(!history && records.any{it.str("state")=="queued"})
    }
    val tabs=if(history) listOf("最近阅读","书签") else listOf("本地收藏","下载")
    val downloads=!history && section==1
    var showSearch by remember {mutableStateOf(false)}
    var showQueue by remember {mutableStateOf(false)}
    var status by remember {mutableStateOf("全部")}
    var reading by remember {mutableStateOf("阅读状态")}
    var sort by remember {mutableStateOf("默认排序")}
    if(showQueue){
        suspend fun applyTask(op:String,ids:List<Long>){
            records.filter{it.getLong("id") in ids}.forEach{api.records(op,it)}
            if(op=="resume") schedule(ctx,api.site)
            refresh()
        }
        DownloadQueue(records.filter{it.str("state") !in setOf("","cancelled","complete")}.map{
            DownloadEntry(it.getLong("id"),it.str("title"),if(it.str("state")=="blocked") "account" else it.str("state"),it.optInt("total"),it.optInt("done"))
        },{showQueue=false},{applyTask("pause",it)},{applyTask("resume",it)},{applyTask("cancel",it)})
    }
    val rows=records.filter {
        when {
            history && section==0 -> it.has("page") && !it.isNull("page")
            history -> it.getJSONArray("marks").length()>0
            downloads -> it.str("state").isNotBlank() &&
                when(status) {"已完成"->it.str("state")=="complete"; "未完成"->it.str("state")!="complete";else->true} &&
                when(reading) {"已读"->!it.isNull("page"); "未读"->it.isNull("page");else->true}
            else -> it.optBoolean("favorite")
        } && (it.str("title").contains(filter,true)||it.str("group").contains(filter,true))
    }.let{if(downloads && sort=="按名称") it.sortedBy { r->r.str("title") } else if(downloads) it.sortedByDescending{r->r.optLong("position")} else it}
    Column(Modifier.fillMaxSize().padding(horizontal=jasmineGutter)) {
        Row(verticalAlignment=Alignment.CenterVertically) {
            tabs.forEachIndexed {i,t->JasmineTab(t,section==i,{section=i;selected=emptySet()})}
            Spacer(Modifier.weight(1f))
            if(!history){
                ShelfIconButton(JasmineGlyph.Search,"搜索书架"){showSearch=!showSearch;if(!showSearch)filter=""}
                ShelfIconButton(JasmineGlyph.Download,"下载队列"){showQueue=true}
            }
            if(history && section==0 && rows.isNotEmpty()) ShelfIconButton(JasmineGlyph.ClearGroup,"清空历史"){confirm="clear" to JSONObject()}
        }
        HorizontalDivider()
        if(!history) {
            if(showSearch) OfflineShelfSearch(filter){filter=it}
            if(downloads) Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(4.dp)){
                Box(Modifier.weight(1f)){ShelfSelect("下载状态",JasmineGlyph.Download,listOf("全部","已完成","未完成"),status){status=it}}
                Box(Modifier.weight(1f)){ShelfSelect("阅读状态",JasmineGlyph.ReadOffline,listOf("阅读状态","已读","未读"),reading){reading=it}}
                Box(Modifier.weight(1f)){ShelfSelect("排序",JasmineGlyph.SortOrder,listOf("默认排序","按名称"),sort){sort=it}}
            }
        }
        if(downloads && selected.isNotEmpty()) Row {
            listOf("pause" to "暂停","resume" to "恢复","cancel" to "取消任务","forget" to "移除").forEach{(op,label)->
                TextButton({
                    val batch=rows.filter{it.optLong("id") in selected}
                    selected=emptySet()
                    scope.launch {runCatching {batch.forEach{api.records(op,it)};if(op=="resume")schedule(ctx,api.site)};refresh()}
                }){Text(label)}
            }
        }
        if(busy) JasminePageLoading()
        else if(rows.isEmpty()) Box(Modifier.fillMaxSize(),contentAlignment=Alignment.Center){Text("暂无记录")}
        LazyVerticalGrid(GridCells.Fixed(1)) {
            items(rows,key={it.getLong("id")}) {r->
                val id=r.getLong("id")
                val mark=history && section==1
                if(history && !mark) {
                    HistoryRow(true,"删除阅读进度",{refresh("reset",r)}) {
                        Box(Modifier.width(48.dp).height(51.dp).clickable{open(r,null)}) {
                            BookCover(r.str("cover"),api,format=CoverFormat.Small)
                        }
                        Column(Modifier.weight(1f).clickable {open(r,r.getInt("page"))}.padding(vertical=6.dp)){
                            HistoryTitle(r.str("title"),Modifier.fillMaxWidth())
                            Text("第 ${r.getInt("page")+1} 页",style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    return@items
                }
                Row(Modifier.fillMaxWidth().clickable {open(r,null)}
                    .padding(vertical=4.dp),verticalAlignment=Alignment.CenterVertically) {
                    BookCover(r.str("cover"),api,format=CoverFormat.Small)
                    Spacer(Modifier.width(8.dp))
                    if(downloads) Checkbox(id in selected,{selected=if(it)selected+id else selected-id})
                    Column(Modifier.weight(1f)) {
                        HistoryTitle(r.str("title"),Modifier.fillMaxWidth())
                        if(downloads) {
                            val state=when(r.str("state")){
                                "queued"->"下载中";"paused"->"已暂停";"complete"->"已完成";"cancelled"->"已取消"
                                "blocked"->"站点受限";else->"下载失败"
                            }
                            Text("${r.str("group")}  $state  ${r.str("done")} / ${r.str("total")}",style=MaterialTheme.typography.bodySmall)
                        }
                        
                        if(mark)Row(Modifier.horizontalScroll(rememberScrollState())){
                            r.labels("marks").forEach {p->
                                TextButton({open(r,p.toInt())}){Text("第 ${p.toInt()+1} 页")}
                                IconButton({refresh("unmark",r,p.toInt())}){JasmineIcon(JasmineGlyph.Close,Modifier.size(16.dp))}
                            }
                        }
                    }
                    if(downloads){
                        var expanded by remember{mutableStateOf(false)}
                        ShelfIconButton(JasmineGlyph.FolderManage,"管理下载"){expanded=true}
                        DropdownMenu(expanded,{expanded=false}){
                            listOf("resume" to "恢复或重试","pause" to "暂停","cancel" to "取消下载","pin" to "置顶","group" to "移动分组","forget" to "仅移除记录","delete" to "删除文件").forEach{(op,t)->
                                DropdownMenuItem({Text(t)},onClick={expanded=false;when(op){
                                    "group"->{group=r.str("group");edit=r}
                                    "delete"->confirm=op to r
                                    else->refresh(op,r)
                                }})
                            }
                        }
                    } else if(!mark) IconButton({refresh(if(history)"reset" else "unfavorite",r)}) {
                        JasmineIcon(if(history) JasmineGlyph.Trash else JasmineGlyph.FavoriteFilled,Modifier.size(21.dp))
                    }
                }
            }
        }
    }
    confirm?.let{(op,r)-> ActionDialog({confirm=null},confirmButton={TextButton({refresh(op,r);confirm=null}){Text("确认")}},
        dismissButton={TextButton({confirm=null}){Text("取消")}},title=if(op=="clear")"清空当前账号的阅读历史？" else "删除这本画廊的离线文件？")}
    edit?.let{r->ActionDialog({edit=null},title="下载分组",text={OutlinedTextField(group,{group=it})},
        confirmButton={TextButton({refresh("group",r);edit=null}){Text("保存")}})}
}
