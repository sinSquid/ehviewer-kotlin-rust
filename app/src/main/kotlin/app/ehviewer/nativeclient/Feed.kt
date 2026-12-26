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

private val categories = listOf(
    "其他" to 0x001,
    "同人" to 0x002,
    "漫画" to 0x004,
    "画师 CG" to 0x008,
    "游戏 CG" to 0x010,
    "图集" to 0x020,
    "Cosplay" to 0x040,
    "亚洲写真" to 0x080,
    "非成人" to 0x100,
    "西方" to 0x200,
)

@Composable
internal fun Feed(api: Api, external: String?, clear: ()->Unit, switch: ()->Unit, login: ()->Unit) {
    val shelfState=androidx.compose.runtime.saveable.rememberSaveableStateHolder()
    val notice=LocalNotice.current
    var detail by rememberSaveable { mutableStateOf(external) }
    var tab by rememberSaveable { mutableStateOf(MainTab.Discover) }
    var channel by rememberSaveable {mutableStateOf("")}
    var rank by rememberSaveable {mutableStateOf("11")}
    var savedOrigin by rememberSaveable { mutableStateOf<String?>(null) }
    val origin=remember(savedOrigin){savedOrigin?.let(::JSONObject)}
    var jumpFraction by rememberSaveable { mutableFloatStateOf(0f) }
    var jump by rememberSaveable { mutableStateOf<Int?>(null) }
    val backdrop=rememberNavigationGlassBackdrop()
    val rules=LocalContext.current.getSharedPreferences("filters-"+api.storageScope,0)
    val fields = remember { mutableStateMapOf<String,String>() }
    fun block() = rules.getString("block","").orEmpty()
    var filters by remember { mutableStateOf(false) }
    val shelfSnapshot = remember(api) { ShelfSnapshot() }
    val state = rememberLazyGridState()
    var entries by remember { mutableStateOf(listOf<JSONObject>()) }
    var next by remember { mutableStateOf("") }
    var failure by remember { mutableStateOf<LoadFailure?>(null) }
    var busy by remember { mutableStateOf(false) }
    var committed by rememberSaveable { mutableStateOf("{}") }
    val active=remember(committed) {
        val params=JSONObject(committed)
        params.keys().asSequence().associateWith{params.str(it)}
    }
    fun editSearch(){
        fields.clear()
        fields.putAll(active)
        fields["block"]=block()
        filters=true
    }
    val scope = rememberCoroutineScope()
    val signIn = LocalSignIn.current
    var job by remember { mutableStateOf<Job?>(null) }
    var retryMessage by remember { mutableStateOf<JasmineToastState.Message?>(null) }
    fun clearRetry() {
        retryMessage?.let(notice::dismiss)
        retryMessage = null
    }
    var opening by remember { mutableStateOf<Long?>(null) }
    var openJob by remember { mutableStateOf<Job?>(null) }
    var prepared by remember { mutableStateOf<JSONObject?>(null) }
    fun cancelOpen() {
        openJob?.cancel()
        openJob = null
        opening = null
        api.returningCovers = emptyMap()
    }
    fun openItem(item: CatalogItem) {
        if (opening != null) return
        opening = item.id
        openJob = scope.launch {
            try {
                val result = api.call("detail", "url" to item.url)
                ensureActive()
                if (tab == MainTab.Discover && opening == item.id) {
                    prepared = result
                    detail = item.url
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val issue = e.loadFailure("详情加载失败")
                if (issue.needsLogin) notice.failure(issue.reason, "登录", signIn)
                else notice.failure(issue.reason, "重试") {
                    if (tab == MainTab.Discover && detail == null && entries.any { it.str("url") == item.url }) openItem(item)
                }
                api.returningCovers = emptyMap()
            } finally {
                if (openJob === coroutineContext[Job]) { opening = null; openJob = null }
            }
        }
    }
    BackHandler(opening != null) { cancelOpen() }
    fun fetch(more: Boolean = false, restorePosition: Boolean = false, refresh: Boolean = false,
        restoredOffset: IntArray? = null) {
        if (!more && opening != null) cancelOpen()
        val keep = refresh && entries.isNotEmpty()
        clearRetry()
        job?.cancel()
        failure = null
        busy = true
        if (!more && !keep) {
            entries = emptyList()
            next = ""
        }
        var url = if (more) next else ""
        val previous = if (more) entries else emptyList()
        job = scope.launch {
            try {
                if (!more && !restorePosition && !keep) state.requestScrollToItem(0)
                val params=JSONObject(committed)
                val args=params.keys().asSequence().map{it to params.str(it)}.toList()
                val visited=mutableSetOf<String>()
                while (true) {
                    if (!visited.add(url)) throw ApiError("pagination", "分页地址重复")
                    val data=api.call("list","channel" to channel,"rank" to rank,"url" to url,"block" to block(),*args.toTypedArray())
                    val incoming = data.rows("items")
                    val result = (previous + incoming).distinctBy { it.str("gid") }
                    url=data.str("next")
                    if (result.size != previous.size || url.isBlank()) {
                        entries = result
                        next = url
                        if (keep && !restorePosition) state.requestScrollToItem(0)
                        if (restoredOffset != null && result.isNotEmpty()) {
                            state.requestScrollToItem(restoredOffset[0].coerceAtMost(result.lastIndex), restoredOffset[1])
                        }
                        break
                    }
                }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                val issue = e.loadFailure("列表加载失败")
                if (!keep) {
                    if (more && issue.code != "pagination") next = url
                    failure = issue
                } else if (tab == MainTab.Discover && detail == null) {
                    val request = coroutineContext[Job]
                    when {
                        issue.needsLogin -> notice.failure(issue.reason,"登录",signIn)
                        issue.unavailable -> notice.show(issue.reason,ToastTone.Failure)
                        else -> {
                            notice.failure(if (issue.code == "timeout") "连接超时，刷新失败" else "刷新失败，已保留原列表","重试") {
                                if (job === request && tab == MainTab.Discover && detail == null && !busy) fetch(refresh=true)
                            }
                            retryMessage = notice.message
                        }
                    }
                }
            } finally { if (isActive) busy = false }
        }
    }
    data class Source(val entries: List<JSONObject>, val next: String, val index: Int, val offset: Int,
        val params: String, val failure: LoadFailure?, val loading: Boolean)
    fun capture() = Source(entries, next, state.firstVisibleItemIndex, state.firstVisibleItemScrollOffset, committed, failure, busy)
    val sources=remember { mutableMapOf<String,Source>() }
    var beforeSearchChannel by rememberSaveable { mutableStateOf<String?>(null) }
    var beforeSearchRank by rememberSaveable { mutableStateOf<String?>(null) }
    var beforeSearch by remember { mutableStateOf<Source?>(null) }
    var beforeSearchOffset by rememberSaveable { mutableStateOf<IntArray?>(null) }
    fun snapshot() {
        sources[channel + rank.takeIf { channel == "top" }.orEmpty()] = capture()
    }
    fun change(c: String, r: String = rank, restore: Source? = null, position: IntArray? = null) {
        cancelOpen()
        job?.cancel()
        clearRetry()
        if (beforeSearchChannel == null) snapshot()
        beforeSearch = null
        beforeSearchChannel = null
        beforeSearchRank = null
        beforeSearchOffset = null
        channel = c
        rank = r
        filters = false
        val saved = restore ?: sources[c + r.takeIf { c == "top" }.orEmpty()]
        committed = saved?.params ?: "{}"
        if (saved == null || (saved.entries.isEmpty() && saved.loading)) {
            fetch(restorePosition = position != null, restoredOffset = position)
            return
        }
        busy = false
        failure = saved.failure
        entries = saved.entries
        next = saved.next
        state.requestScrollToItem(saved.index, saved.offset)
    }
    var local by remember{mutableStateOf(setOf<String>())}
    LaunchedEffect(detail) {
        if(detail==null) runCatching {local=api.records().filter{it.optBoolean("favorite")}.map{it.str("url")}.toSet()}
    }
    fun search() {
        if (searchValidation(fields) != null) { tab = MainTab.Discover; filters = true; return }
        if (beforeSearchChannel == null) {
            snapshot()
            beforeSearch = capture()
            beforeSearchChannel = channel
            beforeSearchRank = rank
            beforeSearchOffset = intArrayOf(state.firstVisibleItemIndex, state.firstVisibleItemScrollOffset)
        }
        if(fields.containsKey("block") && fields["block"]!=block()){
            rules.edit().putString("block",fields["block"].orEmpty()).apply()
            sources.clear()
        }
        val submitted = fields.filter { (key, value) ->
            key != "block" && value.isNotBlank() && (key != "exclude" || value != "0")
        }
        committed=JSONObject(submitted).toString()
        filters = false
        channel=""
        tab=MainTab.Discover
        fetch()
        val query = committed
        if (submitted.values.any { it.isNotBlank() }) scope.launch {
            runCatching { api.call("searches","kind" to "history","action" to "save","entry" to query) }
        }
    }
    LaunchedEffect(api) { if (detail == null && tab == MainTab.Discover) fetch(restorePosition=true) }
    DisposableEffect(tab, detail, api) {
        onDispose {
            clearRetry()
        }
    }
    if (detail != null) {
        Details(api, detail!!, origin, prepared, jump, jumpFraction, {
            detail=null
            prepared = null
            savedOrigin=null; jump=null
            clear()
            if (entries.isEmpty() && !busy) fetch(restorePosition=true,refresh=true)
        }) { tag -> clear(); detail=null; prepared=null; savedOrigin=null;jump=null; fields.clear(); fields["query"]=tag; search() }
        return
    }
    DisposableEffect(notice) {
        onDispose { notice.navigationHeight = 0 }
    }
    if(tab!=MainTab.Discover) BackHandler {tab=MainTab.Discover}
    val inset=WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val barHeight = with(androidx.compose.ui.platform.LocalDensity.current) {
        if (notice.navigationHeight == 0) mainNavigationRowHeight + inset else notice.navigationHeight.toDp()
    }
    Box(Modifier.fillMaxSize().statusBarsPadding()) {
    Column(Modifier.fillMaxSize().padding(bottom=barHeight).then(navigationBackdrop(barHeight,backdrop))) {
    if(tab==MainTab.Settings) { Options(api,switch,login);return@Column }
    if(tab!=MainTab.Discover) {
        shelfState.SaveableStateProvider(tab.name) { Shelf(api,shelfSnapshot,tab==MainTab.History,{q->fields.clear();q.keys().forEach{if(it!="block")fields[it]=q.str(it)};search()}) { r,p,offset -> savedOrigin=r.toString();jump=p;jumpFraction=offset;detail=r.str("url") } }
        return@Column
    }
    JasmineModal(visible=filters,onDismissRequest={filters=false;fields.clear()},
        layout=ModalLayout(width=ModalSize.Fraction(.90f),height=ModalSize.Fraction(.64f),
            maxWidth=null,maxHeight=null,viewport=ModalViewport.Window,keyboardOverlaysPanel=true),
        glass=ModalGlassStyle(fillOpacity=.55f)) {
        Column(Modifier.padding(start=jasmineGutter,top=16.dp,end=jasmineGutter).imePadding()) {
            SearchInput(fields["query"].orEmpty(), { fields["query"] = it }, ::search,
                canApply = fields.any { (key, value) -> key != "block" && value.isNotBlank() } || fields["block"] != block())
            Filters(api,fields)
        }
    }
    run {
        val catalog=remember(state){CatalogState(state)}
        catalog.items = remember(entries, local) {
            entries.map {
                val url = it.str("url")
                CatalogItem(it.getLong("gid"), it.str("title"), it.str("uploader"), url, it.str("cover"),
                    it.str("category"), it.str("rating"), it.str("page_count"), url in local)
            }
        }
        catalog.opening = opening
        catalog.loading=busy
        catalog.failure=failure
        catalog.hasMore=next.isNotBlank()
        catalog.load={fetch(next.isNotBlank())}
        catalog.onBack = { change("", "11") }
        val query=active["query"].orEmpty().ifBlank {if(active.isEmpty()) "" else "组合筛选"}
        CatalogScreen(catalog,api,4,channel,rank,query,{ c, r -> change(c, r) },
            { cancelOpen(); editSearch() },{
                change(beforeSearchChannel.orEmpty(), beforeSearchRank ?: rank, beforeSearch, beforeSearchOffset)
            },{if (!busy) fetch(refresh=true)}, ::openItem)
    }
    }
    MainNavigation(tab,true,inset,backdrop,Modifier.align(Alignment.BottomCenter),{ notice.navigationHeight = it.height }, { nextTab ->
        if (tab != nextTab) {
            cancelOpen()
            job?.cancel()
            busy = false
            tab = nextTab
            if (tab == MainTab.Discover && entries.isEmpty()) fetch(restorePosition = true)
        }
    })
    }
}

private fun searchValidation(fields: Map<String,String>): String? {
    val min = fields["min"]?.toIntOrNull()
    val max = fields["max"]?.toIntOrNull()
    val rating = fields["rating"]?.toIntOrNull()
    return when {
        min != null && max != null && min > max -> "最少页数不能大于最多页数"
        rating != null && rating !in 1..5 -> "最低星级应为 1 到 5"
        else -> null
    }
}

@Composable
private fun Filters(api: Api, f: MutableMap<String,String>) {
    val notice = LocalNotice.current
    var clearHistory by remember {mutableStateOf(false)}
    var kind by remember { mutableStateOf("history") }
    var saved by remember { mutableStateOf(listOf<String>()) }
    var suggestions by remember { mutableStateOf(listOf<JSONArray>()) }
    val scope = rememberCoroutineScope()
    fun update(action: String, entry: String = "", previous: String = "") {
        scope.launch {
            val group=kind
            try {
                val result=api.call("searches","kind" to group,"action" to action,"entry" to entry,"previous" to previous)
                if(kind==group) saved=result.labels("items")
            } catch(e:CancellationException) { throw e }
            catch(_:Exception) {
                if (group == kind) notice.show(if(action=="list") "无法读取搜索记录" else "搜索记录更新失败",ToastTone.Failure)
            }
        }
    }
    if(clearHistory) ConfirmAction("清空搜索历史？","仅清空当前账号在本站的搜索历史，快捷搜索将保留。","确认清空",{clearHistory=false}){
        clearHistory=false
        update("clear")
    }
    LaunchedEffect(kind) {saved=emptyList(); update("list")}
    LaunchedEffect(f["query"]) {
        delay(150)
        suggestions = try {
            val a=api.call("suggest","query" to f["query"].orEmpty()).getJSONArray("items")
            List(a.length()){a.getJSONArray(it)}
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { emptyList() }
    }
    Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(6.dp)) {
        Row(Modifier.horizontalScroll(rememberScrollState())) {
            suggestions.forEach { a -> TextButton({f["query"]=a.getString(1)}) {Text(a.getString(0)+" · "+a.getString(1))} }
        }
        PreferenceSelect("语言", listOf("" to "全部语言", "chinese" to "中文", "japanese" to "日文", "english" to "英文"),
            f["language"].orEmpty(), true, spacing = JasmineSelectSpacing.Compact) { f["language"] = it }
        Text("排除分类")
        Row(Modifier.horizontalScroll(rememberScrollState())) {
            categories.forEach { (name, bit) ->
                val mask=f["exclude"]?.toIntOrNull() ?: 0
                DiscoverCategoryTab("category$bit",name,mask and bit != 0){f["exclude"]=(mask xor bit).toString()}
            }
        }
        Row {
            listOf("min" to "最少页","max" to "最多页","rating" to "最低星级").forEach { (k,n) ->
                OutlinedTextField(f[k].orEmpty(),{s->f[k]=s.filter{it.isDigit()}.take(if(k=="rating") 1 else 5)},
                    Modifier.weight(1f),label={ Text(n) },singleLine=true)
            }
        }
        searchValidation(f)?.let { Text(it, color=MaterialTheme.colorScheme.error, style=MaterialTheme.typography.bodySmall) }
        OutlinedTextField(f["block"].orEmpty(),{f["block"]=it},label={Text("屏蔽规则，每行一条，# 开头停用")},maxLines=5)
        Row(Modifier.horizontalScroll(rememberScrollState())) {
            TextButton({ val b=f["block"].orEmpty(); f.clear(); f["block"]=b }) { Text("重置") }
            TextButton({kind="history"}) {Text("历史")}
            TextButton({kind="quick"}) {Text("快捷搜索")}
            TextButton({
                if(kind=="quick") update("save",JSONObject(f.toMap()-"block").toString()) else clearHistory=true
            }) { Text(if(kind=="quick") "保存" else "清空") }
        }
        saved.forEachIndexed { index,s ->
            Row(verticalAlignment=Alignment.CenterVertically) {
                val obj=JSONObject(s)
                Text(obj.keys().asSequence().joinToString("  "){obj.str(it)},Modifier.weight(1f).clickable {
                    val rules=f["block"].orEmpty();f.clear();obj.keys().forEach{if(it!="block")f[it]=obj.str(it)};f["block"]=rules
                }.padding(8.dp))
                if(kind=="quick") TextButton({update("update",JSONObject(f.toMap()-"block").toString(),s)}) {Text("更新")}
                if(kind=="quick" && index>0) TextButton({update("swap",s,saved[index-1])}) {Text("上移")}
                TextButton({update("delete",s)}) {Text("删除")}
            }
        }
    }
}
