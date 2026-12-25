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
import androidx.compose.foundation.interaction.DragInteraction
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
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import android.util.Size
import androidx.lifecycle.lifecycleScope
import java.util.concurrent.atomic.AtomicLong
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.blur

// Assign before dispatching to IO so delayed native calls cannot supersede a newer viewport.
private val nextFocus = AtomicLong()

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
    val original = !offline && display.original
    var menu by remember { mutableStateOf(false) }
    var settings by remember { mutableStateOf(false) }
    var edgeStretch by remember { mutableStateOf(true) }
    var resumeFraction by rememberSaveable { mutableFloatStateOf(if (fraction.isFinite()) fraction.coerceIn(0f, 1f) else 0f) }
    val reloads = remember(original) { mutableStateMapOf<Int, Int>() }
    val loaded = remember(original) { mutableStateMapOf<Int, Boolean>() }
    val displayed = remember(original) { mutableStateMapOf<Int, Boolean>() }
    // Retain dimensions across lazy item disposal, including failed reloads.
    val ratios = remember(original) { mutableStateMapOf<Int, Float>() }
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
    val quality = if (original) "original" else "normal"
    val cap = activity.getSharedPreferences("ui", 0).getString("cap", "512").orEmpty()
    val activeFocus = remember(api) { mutableLongStateOf(0L) }
    suspend fun request(op: String, index: Int, retry: Boolean = false, target: Int = index, focus: Long = 0L) = api.call(op,
        "focusId" to focus.toString(),
        "distance" to kotlin.math.abs(target - index).toString(), "backward" to (target < index).toString(),
        "book" to gallery.str("url"), "index" to index.toString(), "count" to count.toString(),
        "cap" to cap, "offline" to offline.toString(), "quality" to quality,
        "previews" to batch, "retry" to if (retry) "yes" else "no")
    val warm=remember(quality){object:android.util.LruCache<Int,ReaderPage>(32*1024*1024){
        override fun sizeOf(key:Int,value:ReaderPage)=value.bitmap.allocationByteCount
    }}
    val decodeLocks = remember(quality) { mutableMapOf<Int, Mutex>() }
    val preloadDecode = remember(quality) { Mutex() }
    suspend fun decodePage(index: Int, response: JSONObject, budget: Int? = null, refresh: Boolean = false): ReaderPage? =
        decodeLocks.getOrPut(index) { Mutex() }.withLock {
            if (!refresh) warm.get(index)?.let { return@withLock it }
            val file = PageSource(activity.contentResolver, response.getString("path"))
            val width = response.optInt("width")
            val height = response.optInt("height")
            val bounds = if (width > 0 && height > 0) Size(width, height)
                else withContext(Dispatchers.IO) { file.bounds() }
            if (!refresh) ratios[index] = bounds.width.toFloat() / bounds.height
            // Publish a started decode even if its page moves outside the viewport.
            withContext(NonCancellable) {
                val available = budget?.coerceAtMost(warm.maxSize() - warm.size())
                val decoded = withContext(Dispatchers.IO) { decodeWithinBudget(file, bounds, available) }
                    ?: return@withContext null
                if (refresh) warm.remove(index)
                if (decoded.bitmap.allocationByteCount <= warm.maxSize()) warm.put(index, decoded)
                ratios[index] = bounds.width.toFloat() / bounds.height
                decoded
            }
        }
    DisposableEffect(api) {
        onDispose {
            val last = activeFocus.longValue
            if (last != 0L) activity.lifecycleScope.launch {
                runCatching { api.call("stop", "focusId" to last.toString()) }
            }
        }
    }
    BoxWithConstraints(Modifier.fillMaxSize().background(display.backdrop.color)) {
        val width = maxWidth
        val viewportHeight = maxHeight
        val density=androidx.compose.ui.platform.LocalDensity.current
        val (left,right)=display.readerEdges(with(density){width.roundToPx()})
        val inset=with(density){Modifier.absolutePadding(left=left.toDp(),right=right.toDp())}
        val insets = with(density) { (left + right).toDp() }
        val contentWidth = (width - insets).coerceAtLeast(1.dp)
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
                val limit=with(density){size.toPx()}*(stripScale-1f)/2
                panX=(panX+if(vertical)pan.x else pan.y).coerceIn(-limit,limit)
            }
            val stripGesture=if(strip && display.pinch) Modifier.transformable(transform,canPan={delta->
                stripScale>1 && if(vertical) kotlin.math.abs(delta.x)>kotlin.math.abs(delta.y) else kotlin.math.abs(delta.y)>kotlin.math.abs(delta.x)
            }) else Modifier
            BackHandler(strip && stripScale>1f){stripScale=1f;panX=0f}
            var jumpBackward by remember { mutableStateOf<Boolean?>(null) }
            val interactions = if (paged) pager.interactionSource else list.interactionSource
            LaunchedEffect(interactions) {
                interactions.interactions.collect {
                    if (it is DragInteraction.Start) {
                        jumpBackward = null
                        restoring = false
                    }
                }
            }
            LaunchedEffect(page, quality, display.preloadCount) {
                val anchor = page
                snapshotFlow {
                    if (paged) {
                        val visible = pager.layoutInfo.visiblePagesInfo
                        Triple(visible.firstOrNull()?.index ?: anchor, visible.lastOrNull()?.index ?: anchor,
                            jumpBackward ?: pager.lastScrolledBackward)
                    } else {
                        val visible = list.layoutInfo.visibleItemsInfo
                        Triple(visible.firstOrNull()?.index ?: anchor, visible.lastOrNull()?.index ?: anchor,
                            jumpBackward ?: list.lastScrolledBackward)
                    }
                }.collectLatest { (first, last, backward) ->
                    if (anchor !in first..last) return@collectLatest
                    val focus = nextFocus.incrementAndGet()
                    activeFocus.longValue = focus
                    val order = try {
                        api.call("focus", "focusId" to focus.toString(), "book" to gallery.str("url"), "quality" to quality,
                            "index" to anchor.toString(), "count" to count.toString(),
                            "first" to first.toString(), "last" to last.toString(),
                            "backward" to backward.toString(), "preloadCount" to display.preloadCount.toString()
                        ).optJSONArray("targets") ?: return@collectLatest
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: ApiError) {
                        return@collectLatest
                    }
                    val targets = List(order.length()) { order.getInt(it) }
                    warm.snapshot().keys.filter { it !in targets && it !in first..last }.forEach { warm.remove(it) }
                    if (targets.isEmpty()) return@collectLatest
                    // Visible requests have priority. Failure must not block either side.
                    snapshotFlow { loaded[anchor] }.first { it != null }
                    delay(200)
                    // Keep the closest decoded pages in RAM. Farther pages still get a disk fetch.
                    var remaining = warm.maxSize() - warm.size()
                    for (index in targets) {
                        ensureActive()
                        if (page != anchor) break
                        if (loaded[index] == true) continue
                        if (warm.get(index) != null) continue
                        try {
                            val response = request("preload", anchor, target = index, focus = focus)
                            if (!response.has("path")) break
                            if (remaining <= 0 || loaded[index] == true) continue
                            val image = preloadDecode.withLock { decodePage(index, response, remaining) } ?: continue
                            if (loaded[index] != true && image.bitmap.allocationByteCount <= remaining) {
                                remaining -= image.bitmap.allocationByteCount
                            }
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (e: ApiError) {
                            if (e.code in setOf("limit", "denied", "login", "guest", "cancelled")) break
                            // A missing or broken page should not prevent prefetch on the other side.
                        } catch (_: Exception) {
                            // Decode and storage errors are shown only when the page becomes visible.
                            continue
                        }
                    }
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
                    if (!restoring && displayed[current] == true) current to offset else null
                }.collect { pos ->
                    if (pos != null) {
                        resumeFraction = pos.second
                        try {
                            api.records("progress", gallery, pos.first, "fraction" to pos.second.toString())
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            // A future displayed page can still save progress.
                        }
                    }
                }
            }
            LaunchedEffect(list, pager) {
                snapshotFlow { if (paged) pager.currentPage else list.firstVisibleItemIndex }.collect {
                    if (it != page) {
                        page = it
                        if (!restoring) resumeFraction = 0f
                    }
                }
            }
            fun jump(i: Int) {
                if (i !in 0 until count) return
                restoring = false
                if (i != page) jumpBackward = i < page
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
                    DisposableEffect(index, quality) {
                        onDispose {
                            loaded.remove(index)
                            displayed.remove(index)
                        }
                    }
                    val current = page == index
                    var zoom by remember { mutableStateOf<ReaderZoom?>(null) }
                    val refresh=reloads[index]?:0
                    LaunchedEffect(refresh){
                        if (refresh > 0 && failure != null) {
                            failure = null
                            attempt++
                        } else if (refresh > 0 && bitmap != null) {
                            try {
                                bitmap = checkNotNull(decodePage(index, request("reader", index, true), refresh = true))
                                zoom = null
                                loaded[index]=true
                            } catch(e:CancellationException){throw e}
                            catch(_:Exception){notice.show("刷新失败，已保留原画面",ToastTone.Failure)}
                        }
                    }
                    LaunchedEffect(attempt,current) {
                        if(bitmap!=null || failure!=null) return@LaunchedEffect
                        try {
                            if (attempt == 0) warm.get(index)?.let {
                                bitmap = it
                                loaded[index] = true
                                return@LaunchedEffect
                            }
                            if (!current) delay(400)
                            val response = request("reader", index, attempt > 0)
                            bitmap = checkNotNull(decodePage(index, response, refresh = attempt > 0))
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
                    val ratio = ratios[index] ?: .72f
                    val frame = when{
                        paged->Modifier.fillMaxSize()
                        vertical->Modifier.fillMaxWidth().height(contentWidth / ratio * stripScale)
                        else->Modifier.fillMaxHeight().width(viewportHeight * ratio * stripScale + insets)
                    }
                    val displayPage = if (image != null) Modifier.onGloballyPositioned {
                        displayed[index] = true
                        if (restoring && index == restorePage) measuredSize = if (vertical) it.size.height else it.size.width
                    } else Modifier
                    Box(frame.then(displayPage).clipToBounds().onSizeChanged {viewport=it}.then(
                        if(zoom!=null) Modifier else (if(strip) Modifier else if (display.pinch) Modifier.readerPinch((image ?: index) to viewport, ::zoomAt) else Modifier)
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
                        if(zoom!=null) ZoomedReaderPage(zoom!!.resized(viewport,true),Modifier.fillMaxSize(),{toggleMenu()},display.doubleTap, display.pinch){zoom=null}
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
            val lastRatio = ratios[count - 1] ?: .72f
            val trailing = if (vertical) (viewportHeight - contentWidth / lastRatio * stripScale).coerceAtLeast(0.dp)
                else (width - (viewportHeight * lastRatio * stripScale + insets)).coerceAtLeast(0.dp)
            val canvas = if (settings && canBlurBackdrop) Modifier.blur(24.dp) else Modifier
            val scrolling = canvas.then(if (BuildConfig.DEBUG && vertical && !paged) stripGesture.traceReaderScroll(list)
                else stripGesture)
            when {
                paged && vertical -> VerticalPager(state = pager, modifier = canvas) { render(it) }
                paged -> HorizontalPager(state = pager, modifier = canvas, reverseLayout = mode == 1) { render(it) }
                vertical -> LazyColumn(
                    state = list, modifier = scrolling, contentPadding = PaddingValues(bottom = trailing),
                    overscrollEffect = if (edgeStretch) rememberOverscrollEffect() else null,
                ) { items(count) { render(it) } }
                else -> LazyRow(state = list, reverseLayout = mode == 1, modifier = scrolling,
                    contentPadding = if (mode == 1) PaddingValues(start = trailing) else PaddingValues(end = trailing)) {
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
                    Column(Modifier.fillMaxWidth().heightIn(max = viewportHeight * .75f)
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

private fun decodeWithinBudget(file: PageSource, bounds: Size, budget: Int?): ReaderPage? {
    val width = bounds.width
    val height = bounds.height
    val options = BitmapFactory.Options().apply { inPreferredConfig = android.graphics.Bitmap.Config.ARGB_8888 }
    options.inSampleSize = 1
    while (maxOf(height, width) / options.inSampleSize > 4096) options.inSampleSize *= 2
    if (budget != null) {
        val sample = options.inSampleSize.toLong()
        val w = (width + sample - 1) / sample
        val h = (height + sample - 1) / sample
        if (w * h * 4L > budget) return null
    }
    return ReaderPage(file, file.decode(options) ?: error("解码失败"), width, height)
}
