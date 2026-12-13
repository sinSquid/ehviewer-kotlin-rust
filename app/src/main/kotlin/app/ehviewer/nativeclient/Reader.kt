package app.ehviewer.nativeclient

import android.content.Intent
import android.content.pm.ActivityInfo
import android.graphics.BitmapFactory
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.compose.*
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.pager.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.core.view.*
import kotlinx.coroutines.*
import org.json.JSONObject
import java.io.File
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.semantics.*
import kotlinx.coroutines.flow.first
import androidx.lifecycle.lifecycleScope
import androidx.compose.ui.draw.clipToBounds

@Composable
internal fun Reader(api: Api, data: JSONObject, start: Int, fraction:Float, close: () -> Unit) {
    val activity = androidx.activity.compose.LocalActivity.current as MainActivity
    val notice=LocalNotice.current
    val gallery = data.getJSONObject("gallery")
    val count = maxOf(gallery.optInt("page_count"), start+1)
    val previews=remember(data){mutableStateMapOf<Int,JSONObject>().apply{data.rows("previews").forEach{put(it.getInt("index"),it)}}}
    val offline=data.optBoolean("offline")
    val batch = remember(data) { if(offline)"[]" else data.getJSONArray("previews").toString() }
    val scope = rememberCoroutineScope()
    val prefs=remember {activity.getSharedPreferences("reading",0)}
    var page by rememberSaveable { mutableIntStateOf(start) }
    val appearance=LocalDisplay.current
    val display=appearance.value
    val mode=display.mode()
    var showDisplay by remember {mutableStateOf(false)}
    if(showDisplay) DisplaySettingsDialog(display,true,{showDisplay=false}){ saveDisplay(prefs,appearance,it) }
    var original by rememberSaveable { mutableStateOf(!offline && prefs.getBoolean("original",false)) }
    var marks by remember { mutableStateOf(listOf<String>()) }
    suspend fun updateMarks(action:String="") {
        marks=api.records(action,gallery,page).find{it.str("url")==gallery.str("url")}?.labels("marks").orEmpty()
    }
    LaunchedEffect(Unit){runCatching { updateMarks() }}
    var menu by remember { mutableStateOf(false) }
    var settings by remember { mutableStateOf(false) }
    var brightness by remember { mutableFloatStateOf(prefs.getFloat("brightness",-1f)) }
    var awake by remember { mutableStateOf(prefs.getBoolean("awake",true)) }
    var volume by remember { mutableStateOf(prefs.getBoolean("volume",true)) }
    var immersive by remember { mutableStateOf(prefs.getBoolean("immersive",true)) }
    var orientation by remember { mutableIntStateOf(prefs.getInt("orientation",-1)) }
    var quota by remember { mutableStateOf("额度未知") }
    var saving by remember { mutableStateOf<PageSource?>(null) }
    val reloads=remember(original){mutableStateMapOf<Int,Int>()}
    val paths = remember(original) { mutableStateMapOf<Int,PageSource>() }
    val saver = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("image/*")) { uri ->
        val file = saving
        if (uri != null && file != null) scope.launch {
            val ok = withContext(Dispatchers.IO) {
                runCatching {
                    activity.contentResolver.openOutputStream(uri)!!.use { out -> file.inputStream().use { it.copyTo(out) } }
                }.isSuccess
            }
            notice.show(if(ok) "已保存" else "保存失败")
        }
    }
    BackHandler { if(settings) settings=false else if(menu) menu=false else close() }
    DisposableEffect(awake,brightness,immersive,orientation) {
        val w = activity.window
        val previous = w.attributes.screenBrightness
        val controller = WindowCompat.getInsetsController(w,w.decorView)
        val bars = WindowInsetsCompat.Type.systemBars()
        if(awake) w.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        w.attributes = w.attributes.apply { screenBrightness=brightness }
        if(immersive) controller.hide(bars)
        activity.requestedOrientation = orientation
        onDispose {
            w.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            w.attributes = w.attributes.apply { screenBrightness=previous }
            controller.show(bars)
            activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
    }
    LaunchedEffect(mode,original,awake,volume,immersive,orientation,brightness){
        prefs.edit().putInt("mode",mode).apply{if(!offline)putBoolean("original",original)}.putBoolean("awake",awake)
            .putBoolean("volume",volume).putBoolean("immersive",immersive).putInt("orientation",orientation)
            .putFloat("brightness",brightness).apply()
    }
    var backward by remember {mutableStateOf(false)}
    val quality = if(original) "original" else "normal"
    suspend fun request(op:String,index:Int,retry:Boolean=false) = api.call(op,
        "book" to gallery.str("url"), "index" to index.toString(), "count" to count.toString(),
        "cap" to activity.getSharedPreferences("ui",0).getString("cap","512").orEmpty(),"offline" to offline.toString(),"backward" to backward.toString(),"quality" to quality, "previews" to batch, "retry" to if(retry) "yes" else "no")
    LaunchedEffect(page,quality) {
        request("focus",page)
        snapshotFlow { paths[page] }.first { it != null }

        delay(200)
        runCatching { request("preload",page) }
    }
    DisposableEffect(api) {
        onDispose { activity.lifecycleScope.launch { runCatching { api.call("stop") } } }
    }
    Box(Modifier.fillMaxSize().background(display.backdrop.color)) {
        val margin=if(display.fixedMargin) display.marginDp.dp else (androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp*display.marginPercent/100f).dp
        key(mode) {
            val list = rememberLazyListState(page)
            val pager = rememberPagerState(page) { count }
            var restoring by remember {mutableStateOf(mode==2 && fraction>0 && start==page)}
            LaunchedEffect(mode,quality){
                if(restoring){
                    snapshotFlow { paths[start] }.first { it!=null }
                    withFrameNanos {}
                    val h=list.layoutInfo.visibleItemsInfo.firstOrNull{it.index==start}?.size?:0
                    if(list.firstVisibleItemIndex==start)list.scrollToItem(start,(fraction*h).toInt())
                    restoring=false
                }
                snapshotFlow {
                    val current=if(mode==2)list.firstVisibleItemIndex else pager.settledPage
                    val h=list.layoutInfo.visibleItemsInfo.firstOrNull()?.size?:0
                    val offset=if(mode==2&&h>0)list.firstVisibleItemScrollOffset.toFloat()/h else 0f
                    if(paths[current]!=null) current to offset else null
                }.collect { pos->
                    if(pos!=null) runCatching {api.records("progress",gallery,pos.first,"fraction" to pos.second.toString())}
                }
            }
            LaunchedEffect(mode) {
                snapshotFlow { if(mode==2) list.firstVisibleItemIndex else pager.currentPage }.collect { if(it!=page) backward=it<page;page=it }
            }
            fun jump(i:Int) {
                if(i !in 0 until count) return
                scope.launch { if(mode==2) list.scrollToItem(i) else pager.scrollToPage(i) }
            }
            DisposableEffect(volume) {
                if(volume) activity.volumeTurn = { jump(page+it) }
                onDispose { activity.volumeTurn=null }
            }
            val render: @Composable (Int)->Unit = { index ->
                key(index,quality) {
                    var bitmap by remember { mutableStateOf<ReaderPage?>(null) }
                    var error by remember { mutableStateOf("") }
                    var attempt by remember { mutableIntStateOf(0) }
                    var loading by remember { mutableStateOf(false) }
                    val current = page == index
                    val refresh=reloads[index]?:0
                    LaunchedEffect(refresh){
                        if(refresh>0 && bitmap!=null){
                            try {
                                val file=PageSource(activity.contentResolver,request("reader",index,true).getString("path"))
                                bitmap=withContext(Dispatchers.IO){decode(file)}
                                paths[index]=file
                            } catch(e:CancellationException){throw e}
                            catch(_:Exception){notice.show("刷新失败，已保留原画面",ToastTone.Failure)}
                        }
                    }
                    LaunchedEffect(attempt,current) {
                        if(bitmap!=null || error.isNotEmpty()) return@LaunchedEffect
                        if(!current) delay(400)
                        try {
                            val file = PageSource(activity.contentResolver,request("reader",index,attempt>0).getString("path"))
                            bitmap = withContext(Dispatchers.IO) { decode(file) }
                            paths[index] = file
                        } catch(e:CancellationException) { throw e }
                        catch(e:Exception) { error=e.message ?: "加载失败" }
                    }
                    LaunchedEffect(current,attempt) { loading=false; if(current){delay(300);loading=true} }
                    var zoom by remember {mutableStateOf<ReaderZoom?>(null)}
                    var viewport by remember {mutableStateOf(IntSize.Zero)}
                    BackHandler(zoom!=null) {zoom=null}
                    val image = bitmap
                    fun zoomAt(anchor:Offset,pan:Offset,factor:Float) {
                        if(image==null || viewport.width<=0 || viewport.height<=0)return
                        val scale=minOf(viewport.width.toFloat()/image.width, viewport.height.toFloat()/image.height)
                        val origin=Offset((viewport.width-image.width*scale)/2,(viewport.height-image.height*scale)/2)
                        val active=zoom ?: ReaderZoom(image,index,viewport,scale,origin)
                        zoom=if(active.apply(anchor,pan,factor)) active else null
                    }
                    val frame = if(mode!=2) Modifier.fillMaxSize() else Modifier.fillMaxWidth()
                        .aspectRatio(if(image==null) .72f else image.width.toFloat()/image.height)
                    Box(frame.clipToBounds().onSizeChanged {viewport=it}.then(
                        if(zoom!=null) Modifier else Modifier.readerPinch(image?:index,::zoomAt)
                        .pointerInput(image,viewport,display.doubleTap) {
                            detectTapGestures(onDoubleTap=if(display.doubleTap)({zoomAt(it,Offset.Zero,2f)})else null,onTap={ p ->
                                val dir=if(mode==1) -1 else 1
                                when {
                                    p.x<size.width*.3 -> jump(page-dir)
                                    p.x>size.width*.7 -> jump(page+dir)
                                    else -> menu=!menu
                                }
                            })
                        }),contentAlignment=Alignment.Center) {
                        if(zoom!=null) ZoomedReaderPage(zoom!!.resized(viewport,true),Modifier.fillMaxSize(),{menu=!menu},true){zoom=null}
                        else if(image!=null) Image(image.bitmap.asImageBitmap(),"正文第 ${index+1} 页",Modifier.fillMaxSize(),contentScale=ContentScale.Fit)
                        else if(error.isNotEmpty()) Button({ error="";attempt++ }) { Text("$error · 重试") }
                        else if(loading) JasmineImageLoading("正在加载")
                    }
                }
            }
            if(mode==2) LazyColumn(state=list,modifier=Modifier.padding(horizontal=margin)) { items(count) { render(it) } }
            else HorizontalPager(state=pager,modifier=Modifier.padding(horizontal=margin),reverseLayout=mode==1) { render(it) }
            var bookmarks by remember {mutableStateOf(false)}
            if(bookmarks) JasmineDialog("本书书签",{bookmarks=false},scrollable=true){
                if(marks.isEmpty()) Text("暂无书签")
                marks.forEach{p->TextButton({jump(p.toInt());bookmarks=false;menu=false}){previews[p.toInt()]?.let{Cover(api,it.str("thumbnail"),Modifier.size(40.dp,51.dp),it.optJSONArray("crop"))};Text("第 ${p.toInt()+1} 页")}}
            }
            if(menu) {
                val controlInsets=WindowInsets.safeDrawing
                val title=gallery.str("title")
            JasmineGlass(Modifier.align(Alignment.TopCenter).fillMaxWidth()
,
                fillOpacity = 0.65f,
                shape = RoundedCornerShape(bottomStart = 16.dp, bottomEnd = 16.dp)) {
                Row(Modifier.fillMaxWidth()
                    .windowInsetsPadding(controlInsets.only(WindowInsetsSides.Horizontal))
                    .heightIn(min = 48.dp).padding(end = 16.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = { close() },
                        modifier = Modifier.size(48.dp).semantics { contentDescription = "返回" }) {
                        Box(Modifier.padding(top = 8.dp).height(40.dp), contentAlignment = Alignment.Center) {
                            JasmineIcon(JasmineGlyph.Back, color = MaterialTheme.colorScheme.onSurface)
                        }
                    }
                    Box(Modifier.weight(1f).padding(top = 8.dp).heightIn(min = 40.dp),
                        contentAlignment = Alignment.CenterStart) {
                        Text(title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
            JasmineGlass(Modifier.align(Alignment.BottomCenter).fillMaxWidth(),
                shape = RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp)) {

                Column(Modifier.navigationBarsPadding().padding(horizontal=12.dp).verticalScroll(rememberScrollState())) {
                    var drag by remember { mutableStateOf<Float?>(null) }
                    Slider(drag ?: page.toFloat(),{drag=it},enabled=count>1,valueRange=0f..maxOf(count-1,1).toFloat(),
                        onValueChangeFinished={drag?.let {jump(it.toInt())};drag=null})
                    if(settings) {
                        LaunchedEffect(Unit) {
                            if(!offline && api.session.isNotEmpty()) runCatching {
                                val q=api.call("quota")
                                quota="已用 "+q.str("used")+" · 剩余 "+q.str("left")
                            }
                        }
                        Row(verticalAlignment=Alignment.CenterVertically) {
                            Text("亮度")
                            Slider(brightness.coerceAtLeast(0f),{brightness=it.coerceAtLeast(.02f)},Modifier.weight(1f))
                            TextButton({brightness=-1f}) {Text("系统")}
                        }
                        TextButton({showDisplay=true}){Text("外观与阅读偏好")}
                        ReaderSwitch("原图",original,!offline){original=it}
                        ReaderSwitch("音量键翻页",volume,true){volume=it}
                        ReaderSwitch("保持常亮",awake,true){awake=it}
                        ReaderSwitch("沉浸模式",immersive,true){immersive=it}
                        Row(Modifier.horizontalScroll(rememberScrollState())) {
                            TextButton({orientation=when(orientation){-1->1;1->0;else->-1}}) {
                                Text(when(orientation){1->"竖屏";0->"横屏";else->"自动旋转"})
                            }
                            val file=paths[page]
                            TextButton({
                                saving=file
                                scope.launch { val ext=withContext(Dispatchers.IO){runCatching {extension(file!!)}.getOrDefault("img")};saver.launch("EH-${gallery.str("gid")}-${page+1}.$ext") }
                            },enabled=file!=null){Text("保存")}
                            TextButton({
                                scope.launch {
                                    runCatching {
                                        val out=withContext(Dispatchers.IO){
                                            val dir=File(activity.cacheDir,"shared").apply{mkdirs()}
                                            file!!.copyTo(File(dir,"${gallery.str("gid")}-${page+1}."+extension(file)))
                                        }
                                        val uri=FileProvider.getUriForFile(activity,activity.packageName+".images",out)
                                        val intent=Intent(Intent.ACTION_SEND).setType("image/*")
                                            .putExtra(Intent.EXTRA_STREAM,uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                        activity.startActivity(Intent.createChooser(intent,null))
                                    }.onFailure {notice.show("分享失败")}
                                }
                            },enabled=file!=null){Text("分享")}
                            Text(quota,Modifier.align(Alignment.CenterVertically))
                        }
                    } else if(display.thumbnails) {
                        val thumbnails=rememberLazyListState(page)
                        LaunchedEffect(page){if(thumbnails.layoutInfo.visibleItemsInfo.none{it.index==page}) thumbnails.scrollToItem(page)}
                        LaunchedEffect(thumbnails.firstVisibleItemIndex,page){
                            delay(180)
                            val missing=thumbnails.layoutInfo.visibleItemsInfo.firstOrNull{!previews.containsKey(it.index)}
                            if(!offline && missing!=null)runCatching{
                                request("preview_batch",missing.index).rows("items").forEach{previews[it.getInt("index")]=it}
                            }
                        }
                        LazyRow(state=thumbnails,horizontalArrangement=Arrangement.spacedBy(4.dp)){
                            items(count){ i->
                                val p=previews[i]
                                Box(Modifier.size(48.dp).then(if(i==page) Modifier.border(2.dp,MaterialTheme.colorScheme.primary,RoundedCornerShape(5.dp)) else Modifier)
                                    .clickable{jump(i);menu=false}.semantics{contentDescription="跳到第 ${i+1} 页"}.padding(3.dp),contentAlignment=Alignment.Center){
                                    if(p==null) Text("${i+1}") else Cover(api,p.str("thumbnail"),Modifier.fillMaxSize(),p.optJSONArray("crop"))
                                }
                            }
                        }
                    }
                    Row(Modifier.fillMaxWidth().heightIn(min=48.dp),verticalAlignment=Alignment.CenterVertically){
                        ShelfIconButton(JasmineGlyph.Refresh,"刷新当前页",paths.containsKey(page)){reloads[page]=(reloads[page]?:0)+1}
                        TextButton({showDisplay=true}){Text(listOf("向右","向左","纵滚")[mode])}
                        Text("${(drag?.toInt()?:page)+1}/$count",Modifier.weight(1f))
                        val marked=page.toString() in marks
                        ShelfIconButton(if(marked) JasmineGlyph.BookmarkFilled else JasmineGlyph.Bookmark,if(marked)"移除当前页书签" else "添加当前页书签"){
                            scope.launch {runCatching{updateMarks(if(marked)"unmark" else "mark")}}
                        }
                        ShelfIconButton(JasmineGlyph.Book,"本书书签"){bookmarks=true}
                        ShelfIconButton(JasmineGlyph.Settings,"阅读设置"){settings=!settings}
                    }
                }
            }
            }
            else if(display.showPageNumber) Text("${page+1} / $count",Modifier.align(Alignment.BottomEnd).safeDrawingPadding()
                .background(Color.Black.copy(alpha=.6f)).padding(6.dp),color=Color.White,style=MaterialTheme.typography.labelSmall)
        }
    }
}

private fun extension(file:PageSource):String {
    val o=BitmapFactory.Options().apply { inJustDecodeBounds=true }
    file.decode(o)
    return o.outMimeType?.substringAfter('/') ?: "jpg"
}

private fun decode(file:PageSource):ReaderPage {
    val o=BitmapFactory.Options().apply { inJustDecodeBounds=true }
    file.decode(o)
    val width=o.outWidth
    val height=o.outHeight
    o.inSampleSize = 1
    while(maxOf(o.outHeight,o.outWidth)/o.inSampleSize>4096) o.inSampleSize*=2
    o.inJustDecodeBounds=false
    return ReaderPage(file,file.decode(o) ?: error("解码失败"),width,height)
}

@Composable
private fun ReaderSwitch(label: String, checked: Boolean, enabled: Boolean, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f))
        androidx.compose.material3.Switch(checked, onChange, enabled = enabled,
            modifier = Modifier.semantics { contentDescription = label })
    }
}
