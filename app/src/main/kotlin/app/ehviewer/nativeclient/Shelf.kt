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
import kotlinx.coroutines.sync.withLock
import org.json.*

import androidx.work.*
import java.util.concurrent.TimeUnit

internal suspend fun Api.records(action:String="", item:JSONObject=JSONObject(), page:Int=0, vararg extra:Pair<String,String>) =
    call("library","action" to action,"entry" to item.toString(),"page" to page.toString(),*extra).rows("items")

internal fun schedule(ctx:Context,site:String, recover:Boolean = false) {
    val req=OneTimeWorkRequestBuilder<QueueWorker>()
        .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
        .setInputData(workDataOf("site" to site)).build()
    WorkManager.getInstance(ctx).enqueueUniqueWork("download-$site",
        if (recover) ExistingWorkPolicy.KEEP else ExistingWorkPolicy.APPEND_OR_REPLACE, req)
}

class QueueWorker(ctx:Context, params:WorkerParameters):CoroutineWorker(ctx,params) {
    override suspend fun doWork(): Result {
        val site=inputData.getString("site") ?: return Result.failure()
        val ctx=applicationContext
        val session = try { PrivatePreferences(ctx).readStored("session").orEmpty() }
        catch (_: Exception) { return Result.retry() }
        val api=Api(site,session,ctx.filesDir.resolve("gallery.db").path)
        return try {
            repeat(16) {
                if(isStopped) return Result.retry()
                if(PrivatePreferences(ctx).readStored("session").orEmpty()!=session)return Result.success()
                val result = api.withImageLease { lease ->
                    val step = api.call("step", lease)
                    if (step.has("tree")) externalStep(ctx, api, step, lease)
                    step
                }
                if(result.optBoolean("idle")) return Result.success()
                delay(if(result.str("state")=="waiting") 550 else 1800)
            }
            schedule(ctx,site)
            Result.success()
        } catch(e:CancellationException){throw e}
        catch(_:Exception){if(runAttemptCount<3) Result.retry() else Result.failure()}
    }
}

internal fun JSONObject.shelfCover() =
    if (optInt("done") > 0) "local:${str("id")}:0" else str("cover")

internal class ShelfSnapshot {
    var rows by mutableStateOf<List<JSONObject>?>(null)
    val updates = kotlinx.coroutines.sync.Mutex()
    var historyTerms by mutableStateOf<List<String>?>(null)
    val historyUpdates = kotlinx.coroutines.sync.Mutex()
}

@Composable
internal fun Shelf(api:Api, snapshot:ShelfSnapshot, history:Boolean, replay:(JSONObject)->Unit, open:(JSONObject,Int?,Float)->Unit) {
    val ctx=LocalContext.current
    val notice=LocalNotice.current
    val scope=rememberCoroutineScope()
    var section by rememberSaveable(history) {mutableIntStateOf(0)}
    val records = snapshot.rows.orEmpty()
    var filter by rememberSaveable {mutableStateOf("")}
    var confirm by remember {mutableStateOf<Pair<String,JSONObject>?>(null)}
    var pending by remember {mutableStateOf<Pair<String,List<JSONObject>>?>(null)}
    var selected by remember {mutableStateOf(setOf<Long>())}
    var managing by remember {mutableStateOf(false)}
    var rename by remember {mutableStateOf(false)}
    var group by remember {mutableStateOf("")}
    var edit by remember {mutableStateOf<JSONObject?>(null)}
    var failed by remember { mutableStateOf(false) }
    // Serialize snapshots and mutations so a slow read cannot overwrite a newer action.
    fun refresh(action: String = "", entry: JSONObject = JSONObject(), page: Int = 0): Job {
        val label = group
        return scope.launch {
            snapshot.updates.withLock {
                failed = false
                try {
                    snapshot.rows = if (action == "delete") removeDownload(ctx, api, entry)
                        else api.records(action, entry, page, "label" to label)
                    if (action == "resume" || action == "repair") schedule(ctx, api.site)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    failed = action.isEmpty()
                    if (snapshot.rows != null) notice.show(
                        if (failed) "读取失败，已保留原列表" else "操作失败，请检查存储",
                        ToastTone.Failure
                    )
                }
            }
        }
    }
    suspend fun applyBatch(op: String, ids: Set<Long>) = snapshot.updates.withLock {
        val items = snapshot.rows.orEmpty().filter {
            it.getLong("id") in ids && (history || canDownload(op, it.str("state")))
        }
        var resumed = false
        try {
            for (item in items) {
                snapshot.rows = api.records(op, item)
                if (op == "resume") resumed = true
            }
            selected = emptySet()
        } finally {
            if (resumed) schedule(ctx, api.site)
        }
    }
    fun batchAction(op: String, batch: List<JSONObject>) {
        scope.launch {
            try {
                applyBatch(op, batch.map { it.getLong("id") }.toSet())
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                notice.show("部分操作未完成，请检查任务状态", ToastTone.Failure)
            }
        }
    }
    LaunchedEffect(Unit) { refresh() }
    val polling = !history && records.any { canDownload("pause", it.str("state")) }
    LaunchedEffect(polling, failed) {
        while (polling && !failed) {
            delay(1500)
            refresh().join()
        }
    }
    val tabs=if(history) listOf("阅读","书签","搜索") else listOf("收藏","离线书架")
    val downloads=!history && section==1
    var showSearch by rememberSaveable {mutableStateOf(false)}
    var showQueue by remember {mutableStateOf(false)}
    var status by rememberSaveable {mutableStateOf("全部")}
    var reading by rememberSaveable {mutableStateOf("阅读状态")}
    var sort by rememberSaveable {mutableStateOf("默认排序")}
    if(showQueue){
        DownloadQueue(records.filter { it.str("state") !in setOf("", "cancelled", "complete") }.map {
            DownloadEntry(it.getLong("id"), it.str("title"), it.str("state"), it.optInt("total"), it.optInt("done"))
        }, { showQueue = false }, { applyBatch("pause", it.toSet()) },
            { applyBatch("resume", it.toSet()) }, { applyBatch("cancel", it.toSet()) })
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
        val recent=records.firstOrNull{!it.isNull("page")}
        if(!history && recent!=null){
            Row(Modifier.fillMaxWidth().heightIn(min=68.dp),verticalAlignment=Alignment.CenterVertically){
                Box(Modifier.width(48.dp).height(51.dp).clickable{open(recent,null,0f)}){
                    BookCover(recent.shelfCover(),api,format=CoverFormat.Small)
                }
                Column(Modifier.weight(1f).clickable{open(recent,recent.getInt("page"),recent.optDouble("fraction",0.0).toFloat())}){
                    HistoryTitle(recent.str("title"),Modifier.fillMaxWidth())
                    Text("最近阅读 · 第 ${recent.getInt("page")+1} 页",style=MaterialTheme.typography.bodySmall)
                }
                ShelfIconButton(JasmineGlyph.Play,"继续阅读",tint=LocalActionIconColors.current.read){open(recent,recent.getInt("page"),recent.optDouble("fraction",0.0).toFloat())}
            }
            HorizontalDivider()
        }
        Row(verticalAlignment=Alignment.CenterVertically) {
            tabs.forEachIndexed {i,t->JasmineTab(t,section==i,{section=i;selected=emptySet()})}
            Spacer(Modifier.weight(1f))
            if(!history){
                ShelfIconButton(JasmineGlyph.Search,"搜索书架"){showSearch=!showSearch;if(!showSearch)filter=""}
                ShelfIconButton(JasmineGlyph.Download,"下载队列"){showQueue=true}
            }
            if(history && section==0 && rows.isNotEmpty()) TextButton({managing=!managing;selected=emptySet()}){Text(if(managing)"完成" else "管理")}
            if(history && section==0 && rows.isNotEmpty()) ShelfIconButton(JasmineGlyph.ClearGroup,"清空历史"){confirm="clear" to JSONObject()}
        }
        HorizontalDivider()
        if(history && section==2) {
            val terms = snapshot.historyTerms
            var retry by remember { mutableIntStateOf(0) }
            var readFailed by remember { mutableStateOf(false) }
            LaunchedEffect(retry) {
                readFailed = false
                try {
                    snapshot.historyUpdates.withLock {
                        snapshot.historyTerms = api.call("searches","kind" to "history").labels("items")
                    }
                }
                catch(e:CancellationException) { throw e }
                catch(_:Exception) { readFailed = true }
            }
            if (readFailed && terms != null) TextButton({ retry++ }) { Text("刷新失败，点击重试") }
            if (terms.isNullOrEmpty()) {
                Box(Modifier.fillMaxSize(),contentAlignment=Alignment.Center) {
                    when {
                        terms != null -> Text("暂无搜索记录")
                        readFailed -> JasmineErrorState("无法读取搜索历史") { retry++ }
                        else -> JasmineLoadingDots("正在加载搜索历史", delayMillis = 300)
                    }
                }
                return@Column
            }
            LazyVerticalGrid(GridCells.Fixed(1)){
                items(terms){term->
                    HistoryRow(true,"删除搜索记录",{
                        scope.launch {
                            try {
                                snapshot.historyUpdates.withLock {
                                    snapshot.historyTerms = api.call("searches", "kind" to "history",
                                        "action" to "delete", "entry" to term).labels("items")
                                }
                            }
                            catch(e:CancellationException) { throw e }
                            catch(_:Exception) { notice.show("删除搜索记录失败", ToastTone.Failure) }
                        }
                    }){
                        val q=JSONObject(term)
                        HistoryTitle(q.str("query").ifBlank{"组合筛选"},Modifier.weight(1f).clickable{replay(q)}.padding(vertical=10.dp))
                    }
                }
            }
            return@Column
        }
        if(!history) {
            if(showSearch) OfflineShelfSearch(filter){filter=it}
            if(downloads) Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(4.dp)){
                Box(Modifier.weight(1f)){ShelfSelect("下载状态",JasmineGlyph.Download,listOf("全部","已完成","未完成"),status){status=it}}
                Box(Modifier.weight(1f)){ShelfSelect("阅读状态",JasmineGlyph.ReadOffline,listOf("阅读状态","已读","未读"),reading){reading=it}}
                Box(Modifier.weight(1f)){ShelfSelect("排序",JasmineGlyph.SortOrder,listOf("默认排序","按名称"),sort){sort=it}}
            }
        }
        if(history && managing && selected.isNotEmpty()) TextButton({
            val batch=rows.filter{it.getLong("id") in selected}
            pending="reset" to batch
        }){ Text("删除选中记录（${selected.size}）") }
        if(downloads && selected.isNotEmpty()) Row {
            listOf("pause" to "暂停","resume" to "恢复","cancel" to "取消任务","forget" to "移除").forEach{(op,label)->
                TextButton({
                    val batch=rows.filter{it.optLong("id") in selected && canDownload(op,it.str("state"))}
                    if(op in setOf("cancel","forget")) pending=op to batch else batchAction(op,batch)
                },enabled=rows.any{it.optLong("id") in selected && canDownload(op,it.str("state"))}){Text(label)}
            }
        }
        if (failed && snapshot.rows != null) {
            TextButton(onClick = { refresh() }) { Text("刷新失败，点击重试") }
        }
        if (snapshot.rows == null) {
            Box(Modifier.fillMaxSize(),contentAlignment=Alignment.Center) {
                if (failed) JasmineErrorState("无法读取本地记录") { refresh() }
                else JasmineLoadingDots("正在加载", delayMillis = 300)
            }
            return@Column
        }
        else if(rows.isEmpty()) Box(Modifier.fillMaxSize(),contentAlignment=Alignment.Center){Text("暂无记录")}
        LazyVerticalGrid(GridCells.Fixed(1)) {
            itemsIndexed(rows,key={_,r->r.getLong("id")}) {index,r->
                val id=r.getLong("id")
                val mark=history && section==1
                if(history && !mark) {
                    Column {
                    val date=java.text.SimpleDateFormat("yyyy-MM-dd",java.util.Locale.ROOT)
                    val day=date.format(java.util.Date(r.optLong("time")))
                    val previous=rows.getOrNull(index-1)
                    if(previous==null||date.format(java.util.Date(previous.optLong("time")))!=day)Text(day,Modifier.padding(vertical=6.dp),style=MaterialTheme.typography.labelSmall)
                    HistoryRow(true, "删除《${r.str("title")}》的阅读进度", { pending = "reset" to listOf(r) }) {
                        if(managing)Checkbox(id in selected,{selected=if(it)selected+id else selected-id})
                        Box(Modifier.width(48.dp).height(51.dp).clickable{open(r,null,0f)}) {
                            BookCover(r.shelfCover(),api,format=CoverFormat.Small)
                        }
                        Column(Modifier.weight(1f).clickable {open(r,r.getInt("page"),r.optDouble("fraction",0.0).toFloat())}.padding(vertical=6.dp)){
                            HistoryTitle(r.str("title"),Modifier.fillMaxWidth())
                            Text("第 ${r.getInt("page")+1} 页",style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    }
                    return@itemsIndexed
                }
                Row(Modifier.fillMaxWidth().clickable {open(r,null,0f)}
                    .padding(vertical=4.dp),verticalAlignment=Alignment.CenterVertically) {
                    BookCover(r.shelfCover(),api,format=CoverFormat.Small)
                    Spacer(Modifier.width(8.dp))
                    if (downloads && r.str("state") != "complete") Checkbox(id in selected, { selected = if (it) selected + id else selected - id })
                    Column(Modifier.weight(1f)) {
                        HistoryTitle(r.str("title"),Modifier.fillMaxWidth())
                        if(downloads) {
                            val state = downloadLabel(r.str("state"))
                            val damaged = r.optInt("damaged")
                            Text(listOf(r.str("group"), state, "${r.str("done")} / ${r.str("total")} 页",
                                if (damaged > 0) "损坏 $damaged 页" else "")
                                .filter { it.isNotBlank() }.joinToString(" · "), style = MaterialTheme.typography.bodySmall)
                        }
                        
                        if(mark)Row(Modifier.horizontalScroll(rememberScrollState())){
                            r.labels("marks").forEach {p->
                                TextButton({open(r,p.toInt(),0f)}){Text("第 ${p.toInt()+1} 页")}
                                IconButton({refresh("unmark",r,p.toInt())}){JasmineIcon(JasmineGlyph.Close,Modifier.size(16.dp))}
                            }
                        }
                    }
                    if(downloads){
                        var expanded by remember{mutableStateOf(false)}
                        ShelfIconButton(JasmineGlyph.FolderManage,"管理下载"){expanded=true}
                        DropdownMenu(expanded && !LocalBackgroundShield.current,{expanded=false}){
                            listOf("repair" to "校验并修复","resume" to "恢复或重试","pause" to "暂停","cancel" to "取消下载","pin" to "置顶","group" to "移动分组","rename_group" to "重命名或解散分组","promote_group" to "分组置顶","forget" to "仅移除记录","delete" to "删除文件").filter{canDownload(it.first,r.str("state"))}.forEach{(op,t)->
                                DropdownMenuItem({Text(t)},onClick={expanded=false;when(op){
                                    "group","rename_group"->{rename=op=="rename_group";group=r.str("group");if(rename&&group.isBlank())notice.show("当前未分组") else edit=r}
                                    "delete"->confirm=op to r
                                    "cancel","forget"->pending=op to listOf(r)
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
    pending?.let { (op,batch) ->
        val target = batch.joinToString("、") { "《${it.str("title")}》" }
        val action=when(op){"cancel"->"取消下载";"forget"->"移除记录";else->"删除历史"}
        val impact = when (op) {
            "cancel" -> "停止所选下载任务，保留已下载文件。"
            "forget" -> "移除所选下载记录，保留已下载文件。"
            else -> "删除所选阅读进度，保留书签与下载。"
        }
        ConfirmAction("确认$action？", "$target\n$impact", action, { pending = null }){
            pending=null
            batchAction(op,batch)
        }
    }
    confirm?.let{(op,r)->
        val clear=op=="clear"
        val historyRows = records.filter { !it.isNull("page") }
        val sample = historyRows.take(3).joinToString("、") { "《${it.str("title")}》" }
        val affected = if (historyRows.size > 3) "$sample 等 ${historyRows.size} 部作品" else sample
        ConfirmAction(if(clear)"清空阅读历史？" else "删除整本画廊？",
            if(clear)"$affected\n清空当前账号在本站的全部阅读进度，保留书签与下载。" else "将删除《${r.str("title")}》的下载记录及整本离线文件。",
            if(clear)"确认清空" else "确认删除",{confirm=null}){confirm=null; refresh(op,r)}
    }
    edit?.let{r->ActionDialog({edit=null},title=if(rename)"重命名分组，留空解散" else "移动到分组",text={OutlinedTextField(group,{group=it})},
        confirmButton={TextButton({refresh(if(rename)"rename_group" else "group",r);edit=null}){Text("保存")}})}
}
