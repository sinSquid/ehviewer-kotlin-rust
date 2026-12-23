package app.ehviewer.nativeclient

import android.graphics.BitmapFactory
import androidx.activity.compose.BackHandler
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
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
import androidx.compose.ui.unit.dp
import androidx.core.view.*
import kotlinx.coroutines.*
import org.json.JSONObject
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.onGloballyPositioned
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
    val offline=data.optBoolean("offline")
    val batch = remember(data) { if(offline)"[]" else data.getJSONArray("previews").toString() }
    val scope = rememberCoroutineScope()
    val prefs=remember {activity.getSharedPreferences("reading",0)}
    var page by rememberSaveable { mutableIntStateOf(start) }
    val display = LocalDisplay.current.value
    val mode=display.mode()
    val vertical=mode==2
    val paged=display.layout==ReaderLayout.Gallery
    val strip=display.layout==ReaderLayout.ZoomScroll
    val screens=if(offline)display.offlineScreens else display.onlineScreens
    val original = !offline && display.original
    var menu by remember { mutableStateOf(false) }
    var settings by remember { mutableStateOf(false) }
    var edgeStretch by remember { mutableStateOf(true) }
    var resumeFraction by rememberSaveable { mutableFloatStateOf(if (fraction.isFinite()) fraction.coerceIn(0f, 1f) else 0f) }
    val reloads = remember(original) { mutableStateMapOf<Int, Int>() }
    val loaded = remember(original) { mutableStateMapOf<Int, Boolean>() }
    // Retain dimensions across lazy item disposal, including failed reloads.
    val ratios = remember(data) { mutableMapOf<Int, Float>() }
    fun toggleMenu() {
        if (menu) settings = false
        menu = !menu
    }
    BackHandler { if (settings) settings = false else if (menu) menu = false else close() }
    DisposableEffect(display.immersive) {
        val window = activity.window
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        val bars = WindowInsetsCompat.Type.systemBars()
        if (display.immersive) controller.hide(bars) else controller.show(bars)
        onDispose { if (display.immersive) controller.show(bars) }
    }
    var backward by remember {mutableStateOf(false)}
    val quality = if(original) "original" else "normal"
    suspend fun request(op:String,index:Int,retry:Boolean=false,distance:Int=1) = api.call(op,
        "distance" to distance.toString(),
        "book" to gallery.str("url"), "index" to index.toString(), "count" to count.toString(),
        "cap" to activity.getSharedPreferences("ui",0).getString("cap","512").orEmpty(),"offline" to offline.toString(),"backward" to backward.toString(),"quality" to quality, "previews" to batch, "retry" to if(retry) "yes" else "no")
    val warm=remember(quality){object:android.util.LruCache<Int,ReaderPage>(32*1024*1024){
        override fun sizeOf(key:Int,value:ReaderPage)=value.bitmap.allocationByteCount
    }}
    DisposableEffect(api) {
        onDispose { activity.lifecycleScope.launch { runCatching { api.call("stop") } } }
    }
    Box(Modifier.fillMaxSize().background(display.backdrop.color)) {
        val width=androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp
        val viewportHeight=androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp
        val density=androidx.compose.ui.platform.LocalDensity.current
        val (left,right)=display.readerEdges(with(density){width.dp.roundToPx()})
        val inset=with(density){Modifier.absolutePadding(left=left.toDp(),right=right.toDp())}
        key(mode,display.layout) {
            val restorePage = remember { page }
            val restoreFraction = remember { resumeFraction }
            var restoring by remember { mutableStateOf(!paged && restoreFraction > 0f) }
            val list = rememberLazyListState(page)
            val pager = rememberPagerState(page) { count }
            var stripScale by remember {mutableFloatStateOf(1f)}
            var panX by remember {mutableFloatStateOf(0f)}
            val transform = rememberTransformableState { factor,pan,_ ->
                stripScale=(stripScale*factor).coerceIn(1f,3f)
                val size=if(vertical) width else viewportHeight
                val limit=with(density){size.dp.toPx()}*(stripScale-1f)/2
                panX=(panX+if(vertical)pan.x else pan.y).coerceIn(-limit,limit)
            }
            val stripGesture=if(strip) Modifier.transformable(transform,canPan={delta->
                stripScale>1 && if(vertical) kotlin.math.abs(delta.x)>kotlin.math.abs(delta.y) else kotlin.math.abs(delta.y)>kotlin.math.abs(delta.x)
            }) else Modifier
            BackHandler(strip && stripScale>1f){stripScale=1f;panX=0f}
            LaunchedEffect(page,quality,screens,stripScale) {
                val anchor=page
                try {
                    request("focus", anchor)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: ApiError) {
                    return@LaunchedEffect
                }
                // Both success and failure allow preloading past the visible pages.
                snapshotFlow { loaded[anchor] }.first { it != null }
                delay(200)
                val view=list.layoutInfo
                val extent=(view.viewportEndOffset-view.viewportStartOffset).coerceAtLeast(1)
                val edge=if(paged)null else if(backward)view.visibleItemsInfo.firstOrNull() else view.visibleItemsInfo.lastOrNull()
                val beyond=if(edge==null)0 else if(backward) view.viewportStartOffset-edge.offset else edge.offset+edge.size-view.viewportEndOffset
                var covered=beyond.coerceAtLeast(0).toFloat()/extent
                var distance=kotlin.math.abs((edge?.index?:anchor)-anchor)
                while(covered<screens && isActive && page==anchor){
                    distance++
                    val index=anchor+if(backward)-distance else distance
                    if(index !in 0 until count)break
                    try {
                        val image=warm.get(index) ?: run {
                            val response=request("preload",anchor,distance=distance)
                            if(!response.has("path"))break
                            val file=PageSource(activity.contentResolver,response.getString("path"))
                            withContext(Dispatchers.IO){decode(file)}.also{warm.put(index,it)}
                        }
                        covered+=when{
                            paged->1f
                            vertical->(view.viewportSize.width-left-right).coerceAtLeast(1)*stripScale*image.height/image.width/extent
                            else->view.viewportSize.height*stripScale*image.width/image.height/extent
                        }
                    }catch(e:CancellationException){throw e}
                    catch(_:Exception){break}
                }
            }
            var measuredSize by remember(quality) { mutableIntStateOf(0) }
            LaunchedEffect(quality, restoring) {
                if (!restoring) return@LaunchedEffect
                // A decoded image can be ready before its lazy item has been laid out.
                snapshotFlow { measuredSize > 0 || loaded[restorePage] == false }.first { it }
                try {
                    if (restoring && measuredSize > 0 && !list.isScrollInProgress) {
                        val offset = (restoreFraction * measuredSize).toInt().coerceIn(0, measuredSize - 1)
                        if (vertical) list.traceScroll("restore(${restorePage + 1},$offset)")
                        list.scrollToItem(restorePage, offset)
                    }
                } finally {
                    restoring = false
                }
            }
            LaunchedEffect(quality) {
                snapshotFlow {
                    val current = if (paged) pager.settledPage else list.firstVisibleItemIndex
                    val offset = if (!paged) list.pageFraction() else if (current == restorePage) restoreFraction else 0f
                    if (!restoring && loaded[current] == true) current to offset else null
                }.collect { pos ->
                    if (pos != null) {
                        resumeFraction = pos.second
                        runCatching { api.records("progress", gallery, pos.first, "fraction" to pos.second.toString()) }
                    }
                }
            }
            LaunchedEffect(list, pager) {
                snapshotFlow { if (paged) pager.currentPage else list.firstVisibleItemIndex }.collect {
                    if (it != page) {
                        backward = it < page
                        page = it
                        if (!restoring) resumeFraction = 0f
                    }
                }
            }
            fun jump(i: Int) {
                if (i !in 0 until count) return
                restoring = false
                scope.launch {
                    if (paged) pager.scrollToPage(i)
                    else {
                        if (vertical) list.traceScroll("jump(${i + 1})")
                        list.scrollToItem(i)
                    }
                }
            }
            val render: @Composable (Int)->Unit = { index ->
                key(index,quality) {
                    var bitmap by remember { mutableStateOf<ReaderPage?>(null) }
                    var failure by remember { mutableStateOf<LoadFailure?>(null) }
                    var attempt by remember { mutableIntStateOf(0) }
                    var loading by remember { mutableStateOf(false) }
                    DisposableEffect(index,quality) { onDispose { loaded.remove(index) } }
                    val current = page == index
                    var zoom by remember { mutableStateOf<ReaderZoom?>(null) }
                    val refresh=reloads[index]?:0
                    LaunchedEffect(refresh){
                        if (refresh > 0 && failure != null) {
                            failure = null
                            attempt++
                        } else if (refresh > 0 && bitmap != null) {
                            try {
                                val file=PageSource(activity.contentResolver,request("reader",index,true).getString("path"))
                                bitmap=withContext(Dispatchers.IO){decode(file)}
                                zoom = null
                                loaded[index]=true
                            } catch(e:CancellationException){throw e}
                            catch(_:Exception){notice.show("刷新失败，已保留原画面",ToastTone.Failure)}
                        }
                    }
                    LaunchedEffect(attempt,current) {
                        if(bitmap!=null || failure!=null) return@LaunchedEffect
                        if(!current) delay(400)
                        try {
                            if(attempt==0)warm.remove(index)?.let{bitmap=it;loaded[index]=true;return@LaunchedEffect}
                            val file = PageSource(activity.contentResolver,request("reader",index,attempt>0).getString("path"))
                            bitmap = withContext(Dispatchers.IO) { decode(file) }
                            loaded[index] = true
                        } catch(e:CancellationException) { throw e }
                        catch(e:Exception) {
                            loaded[index] = false
                            failure = when {
                                offline && e is java.io.IOException -> LoadFailure("离线文件无法读取，请检查目录授权", "missing")
                                else -> e.loadFailure("图片加载失败")
                            }
                        }
                    }
                    LaunchedEffect(current,attempt) { loading=false; if(current){delay(300);loading=true} }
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
                    val ratio = if (image == null) ratios[index] ?: .72f else image.width.toFloat() / image.height
                    if (image != null) SideEffect { ratios[index] = ratio }
                    val frame = when{
                        paged->Modifier.fillMaxSize()
                        vertical->Modifier.fillMaxWidth().aspectRatio(ratio/stripScale)
                        else->Modifier.fillMaxHeight().aspectRatio(ratio*stripScale)
                    }
                    val measureRestore = if (restoring && index == restorePage && image != null) {
                        Modifier.onGloballyPositioned { measuredSize = if (vertical) it.size.height else it.size.width }
                    } else Modifier
                    Box(frame.then(measureRestore).clipToBounds().onSizeChanged {viewport=it}.then(
                        if(zoom!=null) Modifier else (if(strip) Modifier else Modifier.readerPinch(image?:index,::zoomAt))
                        .pointerInput(image,viewport,display.doubleTap) {
                            detectTapGestures(onDoubleTap=if(display.doubleTap)({if(strip){stripScale=if(stripScale>1f)1f else 2f;panX=0f}else zoomAt(it,Offset.Zero,2f)})else null,onTap={ p ->
                                val dir=if(mode==1) -1 else 1
                                when {
                                    p.x<size.width*.3 -> jump(page-dir)
                                    p.x>size.width*.7 -> jump(page+dir)
                                    else -> toggleMenu()
                                }
                            })
                        }),contentAlignment=Alignment.Center) {
                        if(zoom!=null) ZoomedReaderPage(zoom!!.resized(viewport,true),Modifier.fillMaxSize(),{toggleMenu()},display.doubleTap){zoom=null}
                        else if(image!=null) Image(image.bitmap.asImageBitmap(),"正文第 ${index+1} 页",Modifier.fillMaxSize().then(inset).graphicsLayer { if(strip && vertical){scaleX=stripScale;translationX=panX} else if(strip){scaleY=stripScale;translationY=panX} },contentScale=if(strip) ContentScale.FillBounds else ContentScale.Fit)
                        else if (failure != null) {
                            val issue = requireNotNull(failure)
                            val foreground = if (display.backdrop == ReaderBackground.Black || display.backdrop == ReaderBackground.Gray) Color.White else Color.Black
                            when {
                                issue.code == "original" && original -> {
                                    val change = rememberDisplayChange(prefs)
                                    JasmineErrorState("原图不可用", "切换普通图", JasmineGlyph.Photo, foreground) {
                                        change(display.copy(original = false))
                                    }
                                }
                                issue.needsLogin -> JasmineErrorState(issue.reason, "前往登录", JasmineGlyph.Account, foreground, LocalSignIn.current)
                                issue.code == "missing" && offline -> JasmineErrorState(issue.reason, "校验并修复", JasmineGlyph.Refresh, foreground) {
                                    scope.launch {
                                        try {
                                            api.records("repair",gallery)
                                            schedule(activity,api.site)
                                            notice.show("已提交校验，请在离线书架查看进度")
                                        } catch (e: CancellationException) { throw e }
                                        catch (_: Exception) { notice.show("校验任务提交失败",ToastTone.Failure) }
                                    }
                                }
                                issue.unavailable -> JasmineErrorState(issue.reason, "返回详情", JasmineGlyph.Back, foreground, close)
                                else -> JasmineErrorState(issue.reason, "点击重试", tint = foreground) { failure=null; attempt++ }
                            }
                        }
                        else if(loading) JasmineImageLoading("正在加载")
                    }
                }
            }
            val scrolling = if (paged) Modifier else stripGesture.readerScrollInput(list, BuildConfig.DEBUG && vertical) {
                restoring = false
            }
            when {
                paged && vertical -> VerticalPager(state = pager) { render(it) }
                paged -> HorizontalPager(state = pager, reverseLayout = mode == 1) { render(it) }
                vertical -> LazyColumn(
                    state = list, modifier = scrolling,
                    overscrollEffect = if (edgeStretch) rememberOverscrollEffect() else null,
                ) { items(count) { render(it) } }
                else -> LazyRow(state = list, reverseLayout = mode == 1, modifier = scrolling) {
                    items(count) { render(it) }
                }
            }
            if (menu) {
                val controlInsets=WindowInsets.safeDrawing
                val title=gallery.str("title")
                JasmineGlass(Modifier.align(Alignment.TopCenter).fillMaxWidth(),
                    fillOpacity = 0.65f,
                    shape = RoundedCornerShape(bottomStart = 16.dp, bottomEnd = 16.dp)) {
                    Row(Modifier.fillMaxWidth()
                        .windowInsetsPadding(controlInsets.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Top))
                        .heightIn(min = 48.dp).padding(end = 16.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        IconButton(onClick = close, modifier = Modifier.semantics { contentDescription = "返回" }) {
                            JasmineIcon(JasmineGlyph.Back, color = MaterialTheme.colorScheme.onSurface)
                        }
                        Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                JasmineGlass(Modifier.align(Alignment.BottomCenter).fillMaxWidth(),
                    shape = RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp)) {
                    Column(Modifier.fillMaxWidth().heightIn(max = viewportHeight.dp * .75f)
                        .windowInsetsPadding(controlInsets.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom))
                        .padding(horizontal = 12.dp)) {
                        if (settings) {
                            val change = rememberDisplayChange(prefs)
                            Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
                                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                ReaderPreferences(display, offline) { next ->
                                    if (next.layout != display.layout || next.direction != display.direction) {
                                        if (!restoring) {
                                            page = if (paged) pager.currentPage else list.firstVisibleItemIndex
                                            resumeFraction = if (!paged) list.pageFraction()
                                                else if (page == restorePage) restoreFraction else 0f
                                        }
                                    }
                                    change(next)
                                }
                                if (BuildConfig.DEBUG && vertical && !paged) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text("边缘拉伸（调试）", Modifier.weight(1f))
                                        Switch(checked = edgeStretch, onCheckedChange = { edgeStretch = it })
                                    }
                                }
                            }
                        }
                        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                            ShelfIconButton(JasmineGlyph.Refresh, "刷新当前页", loaded[page] != null) {
                                reloads[page] = (reloads[page] ?: 0) + 1
                            }
                            Text("${page + 1} / $count", Modifier.weight(1f))
                            ShelfIconButton(JasmineGlyph.Settings, if (settings) "收起阅读设置" else "阅读设置") {
                                settings = !settings
                            }
                        }
                    }
                }
            } else if (display.showPageNumber) {
                Row(Modifier.align(Alignment.BottomEnd).safeDrawingPadding().padding(end = 12.dp, bottom = 8.dp)
                    .background(Color.Black.copy(alpha = .55f), RoundedCornerShape(50))
                    .padding(horizontal = 10.dp, vertical = 4.dp)) {
                    Text("${page + 1}", color = Color.White, fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Medium, fontSize = 12.sp, lineHeight = 16.sp)
                    Text(" / $count", color = Color.White.copy(alpha = .7f),
                        fontFamily = FontFamily.Monospace, fontSize = 12.sp, lineHeight = 16.sp)
                }
            }
        }
    }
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
