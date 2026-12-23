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

private val categories = listOf("其他","同人","漫画","画师 CG","游戏 CG","图集","Cosplay","亚洲写真","非成人","西方")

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
    var jump by rememberSaveable { mutableStateOf<Int?>(null) }
    val backdrop=rememberNavigationGlassBackdrop()
    val rules=LocalContext.current.getSharedPreferences("filters-"+api.storageScope,0)
    val fields = remember { mutableStateMapOf<String,String>() }
    fun block() = rules.getString("block","").orEmpty()
    var filters by remember { mutableStateOf(false) }
    var columns by rememberSaveable { mutableIntStateOf(4) }
    val state = rememberLazyGridState()
    var entries by remember { mutableStateOf(listOf<JSONObject>()) }
    var next by remember { mutableStateOf("") }
    var error by remember { mutableStateOf("") }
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
    var retryAt by remember {mutableLongStateOf(0L)}
    var job by remember { mutableStateOf<Job?>(null) }
    fun fetch(more: Boolean = false, restorePosition: Boolean = false) {
        job?.cancel()
        error = ""
        busy = true
        retryAt=0L
        if (!more) { entries = emptyList(); next = "" }
        var url = next
        job = scope.launch {
            try {
                // Empty results render the skeleton before the grid has a first layout.
                if (!more && !restorePosition) state.requestScrollToItem(0)
                val params=JSONObject(committed)
                val args=params.keys().asSequence().map{it to params.str(it)}.toList()
                val visited=mutableSetOf<String>()
                val previousCount=entries.size
                do {
                    if(!visited.add(url)) {
                        next=""
                        error("分页地址重复，请刷新")
                    }
                    val data=api.call("list","channel" to channel,"rank" to rank,"url" to url,"block" to block(),*args.toTypedArray())
                    entries=(entries+data.rows("items")).distinctBy { it.str("gid") }
                    next=data.str("next")
                    url=next
                } while(entries.size==previousCount && next.isNotBlank())
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                error = e.message.orEmpty()
                if(entries.isNotEmpty()) {
                    retryAt=android.os.SystemClock.elapsedRealtime()+2000L
                    notice.show(error,ToastTone.Failure)
                }
            }
            finally { if (isActive) busy = false }
        }
    }
    data class Source(val entries:List<JSONObject>,val next:String,val index:Int,val offset:Int,val params:Map<String,String>)
    val sources=remember { mutableMapOf<String,Source>() }
    var beforeSearch by remember { mutableStateOf<Pair<String,String>?>(null) }
    var remoteChanged by remember{mutableStateOf(false)}
    fun snapshot() {
        sources[channel+rank.takeIf{channel=="top"}.orEmpty()]=Source(entries,next,state.firstVisibleItemIndex,state.firstVisibleItemScrollOffset,active)
    }
    fun change(c:String,r:String=rank) {
        job?.cancel()
        if(beforeSearch==null) snapshot()
        beforeSearch=null
        channel=c
        rank=r
        filters=false
        val saved=sources[c+r.takeIf{c=="top"}.orEmpty()]
        committed="{}"
        if(saved==null || saved.entries.isEmpty()){fetch();return}
        busy=false
        error=""
        committed=JSONObject(saved.params).toString()
        entries=saved.entries
        next=saved.next
        state.requestScrollToItem(saved.index,saved.offset)
    }
    var local by remember{mutableStateOf(setOf<String>())}
    LaunchedEffect(detail) {
        if(detail==null) runCatching {local=api.records().filter{it.optBoolean("favorite")}.map{it.str("url")}.toSet()}
    }
    fun search() {
        if(beforeSearch==null){
            snapshot()
            beforeSearch=channel to rank
        }
        if(fields.containsKey("block") && fields["block"]!=block()){
            rules.edit().putString("block",fields["block"].orEmpty()).apply()
            sources.clear()
        }
        val submitted=fields.toMap()-"block"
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
    LaunchedEffect(api) { if (detail == null) fetch(restorePosition=true) }
    if (detail != null) {
        Details(api, detail!!, origin, jump, {sources.remove("favorites");remoteChanged=true}, {
            detail=null
            savedOrigin=null; jump=null
            clear()
            if ((remoteChanged && channel=="favorites") || (entries.isEmpty() && !busy)) fetch(restorePosition=true)
            remoteChanged=false
        }) { tag -> clear(); detail=null; savedOrigin=null;jump=null; fields.clear(); fields["query"]=tag; search() }
        return
    }
    if(tab!=MainTab.Discover) BackHandler {tab=MainTab.Discover}
    val inset=WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    Box(Modifier.fillMaxSize().statusBarsPadding()) {
    MainNavigation(tab,true,inset,backdrop,Modifier.align(Alignment.BottomCenter).then(Modifier),{}, {tab=it})
    Column(Modifier.fillMaxSize().padding(bottom=mainNavigationRowHeight+inset).then(navigationBackdrop(mainNavigationRowHeight,backdrop))) {
    if(tab==MainTab.Settings) { Options(api,switch,login);return@Column }
    if(tab!=MainTab.Discover) {
        shelfState.SaveableStateProvider(tab.name) { Shelf(api,tab==MainTab.History,{q->fields.clear();q.keys().forEach{if(it!="block")fields[it]=q.str(it)};search()}) { r,p -> savedOrigin=r.toString();jump=p;detail=r.str("url") } }
        return@Column
    }
    JasmineModal(visible=filters,onDismissRequest={filters=false},
        layout=ModalLayout(width=ModalSize.Fraction(.90f),height=ModalSize.Fraction(.64f),
            maxWidth=null,maxHeight=null,viewport=ModalViewport.Window,keyboardOverlaysPanel=true),
        glass=ModalGlassStyle(fillOpacity=.55f)) {
        Column(Modifier.padding(start=jasmineGutter,top=16.dp,end=jasmineGutter).imePadding()) {
            SearchInput(fields["query"].orEmpty(),{fields["query"]=it},::search)
            Filters(api,fields,::search)
        }
    }
    run {
        val catalog=remember(state){CatalogState(state)}
        catalog.items=remember(entries,local) { entries.map{ CatalogItem(it.getLong("gid"),it.str("title"),it.str("uploader"),it.str("url"),it.str("cover"),it.str("category"),it.str("rating"),it.str("page_count"),it.str("url") in local) } }
        catalog.loading=busy
        catalog.retryAt=retryAt
        catalog.failed=error.isNotBlank()
        catalog.hasMore=next.isNotBlank()
        catalog.load={fetch(next.isNotBlank())}
        if(entries.isEmpty() && error.isNotBlank()) Text(error,Modifier.padding(horizontal=jasmineGutter),color=MaterialTheme.colorScheme.error)
        val query=active["query"].orEmpty().ifBlank {if(active.isEmpty()) "" else "组合筛选"}
        CatalogScreen(catalog,api,columns,channel,rank,query,::change,
            ::editSearch,{columns=if(columns==4)1 else columns+1},{
                val source=beforeSearch
                change(source?.first.orEmpty(),source?.second?:rank)
            },{fetch()}){detail=it.url}
    }
    }
    }
}

@Composable
private fun Filters(api: Api, f: MutableMap<String,String>, search: ()->Unit) {
    var clearHistory by remember {mutableStateOf(false)}
    var kind by remember { mutableStateOf("history") }
    var saved by remember { mutableStateOf(listOf<String>()) }
    var suggestions by remember { mutableStateOf(listOf<JSONArray>()) }
    val scope = rememberCoroutineScope()
    fun update(action: String, entry: String = "", previous: String = "") {
        scope.launch {
            val group=kind
            val result=runCatching { api.call("searches","kind" to group,"action" to action,"entry" to entry,"previous" to previous) }.getOrNull()
            if(kind==group) saved=result?.labels("items").orEmpty()
        }
    }
    if(clearHistory) ConfirmAction("清空搜索历史？","仅清空当前账号在本站的搜索历史，快捷搜索将保留。","确认清空",{clearHistory=false}){
        clearHistory=false
        update("clear")
    }
    LaunchedEffect(kind) {update("list")}
    LaunchedEffect(f["query"]) {
        delay(150)
        val a=api.call("suggest","query" to f["query"].orEmpty()).getJSONArray("items")
        suggestions=List(a.length()){a.getJSONArray(it)}
    }
    Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(6.dp)) {
        Row(Modifier.horizontalScroll(rememberScrollState())) {
            suggestions.forEach { a -> TextButton({f["query"]=a.getString(1)}) {Text(a.getString(0)+" · "+a.getString(1))} }
        }
        Row(Modifier.horizontalScroll(rememberScrollState())) {
            listOf("" to "全部语言","chinese" to "中文","japanese" to "日文","english" to "英文").forEach { (k,n) ->
                JasmineTab(n,f["language"].orEmpty()==k,{f["language"]=k})
            }
        }
        Text("排除分类")
        Row(Modifier.horizontalScroll(rememberScrollState())) {
            categories.forEachIndexed { i,n ->
                val mask=f["exclude"]?.toIntOrNull() ?: 0
                val bit=1 shl i
                DiscoverCategoryTab("category$i",n,mask and bit != 0){f["exclude"]=(mask xor bit).toString()}
            }
        }
        Row {
            listOf("min" to "最少页","max" to "最多页","rating" to "最低星级").forEach { (k,n) ->
                OutlinedTextField(f[k].orEmpty(),{s->f[k]=s.filter{it.isDigit()}.take(if(k=="rating") 1 else 5)},
                    Modifier.weight(1f),label={ Text(n) },singleLine=true)
            }
        }
        OutlinedTextField(f["block"].orEmpty(),{f["block"]=it},label={Text("屏蔽规则，每行一条，# 开头停用")},maxLines=5)
        Row(Modifier.horizontalScroll(rememberScrollState())) {
            TextButton({ val b=f["block"].orEmpty(); f.clear(); f["block"]=b; search() }) { Text("重置") }
            TextButton({search()}){Text("应用")}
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
