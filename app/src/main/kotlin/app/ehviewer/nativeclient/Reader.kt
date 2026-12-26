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
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Constraints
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
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import android.util.Size
import java.util.concurrent.atomic.AtomicLong
import androidx.compose.ui.draw.drawWithContent
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.blur

// Assign before dispatching to IO so delayed native calls cannot supersede a newer viewport.
private val nextFocus = AtomicLong()

private fun tracePage(index: Int, phase: String) {
    if (BuildConfig.DEBUG) android.util.Log.d("EHPage", "page=${index + 1} $phase")
}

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
    var menu by rememberSaveable { mutableStateOf(false) }
    var settings by rememberSaveable { mutableStateOf(false) }
    var edgeStretch by remember { mutableStateOf(true) }
    var resumeFraction by rememberSaveable { mutableFloatStateOf(if (fraction.isFinite()) fraction.coerceIn(0f, 1f) else 0f) }
    val reloads = remember(original) { mutableStateMapOf<Int, Int>() }
    val handledReloads = remember(original) { mutableMapOf<Int, Int>() }
    val loaded = remember(original) { mutableStateMapOf<Int, Boolean>() }
    val restartable = remember(original) { mutableStateMapOf<Int, Boolean>() }
    val displayed = remember(original) { mutableStateMapOf<Int, Boolean>() }
    // Retain dimensions across lazy item disposal, including failed reloads.
    val ratios = remember(original) { mutableStateMapOf<Int, Float>() }
    LaunchedEffect(api, data) {
        if (offline) {
            val first = snapshotFlow { page.takeIf { loaded[it] != null } }.first { it != null } ?: return@LaunchedEffect
            try {
                auditOffline(activity, api, data, first, count)
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { notice.show("离线校验未完成", ToastTone.Failure) }
        }
    }
    fun toggleMenu() {
        if (menu) settings = false
        menu = !menu
    }
    val writer = remember(api, gallery) { ProgressWriter { (index, offset) ->
        api.records("progress", gallery, index, "fraction" to offset.toString())
    } }
    var leaving by remember { mutableStateOf(false) }
    fun leave() {
        if (leaving) return
        leaving = true
        scope.launch {
            if (!writer.flush()) notice.show("阅读进度保存失败", ToastTone.Failure)
            close()
        }
    }
    BackHandler { if (settings) settings = false else if (menu) menu = false else leave() }
    DisposableEffect(display.immersive) {
        val window = activity.window
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        val bars = WindowInsetsCompat.Type.systemBars()
        if (display.immersive) controller.hide(bars) else controller.show(bars)
        onDispose { if (display.immersive) controller.show(bars) }
    }
    val quality = if (original) "original" else "normal"
    val cap = activity.getSharedPreferences("ui", 0).getString("cap", "512").orEmpty()
    val viewer = remember(api, quality, gallery) { nextFocus.incrementAndGet() }
    val activeFocus = remember(viewer) { mutableLongStateOf(viewer) }
    val memory = api.memory
    ObserveReaderMemory(memory)
    val budget = memory.budget
    val foreground = memory.foreground
    val decodeSlots = remember(budget.decoders) { Semaphore(budget.decoders) }
    val concurrency = display.preloadConcurrency
    val preloadSlots = remember(concurrency) { Semaphore(if (concurrency == 0) 8 else concurrency) }
    val preloadDecode = remember { Mutex() }
    val decodeLocks = remember(quality) { Array(64) { Mutex() } }
    LaunchedEffect(viewer) {
        try {
            awaitCancellation()
        } finally {
            withContext(NonCancellable) {
                runCatching { api.call("stop", "focusId" to activeFocus.longValue.toString()) }
            }
        }
    }
    BoxWithConstraints(Modifier.fillMaxSize().background(display.backdrop.color)) {
        val width = maxWidth
        val viewportHeight = maxHeight
        val density=androidx.compose.ui.platform.LocalDensity.current
        val (left,right)=display.readerEdges(with(density){width.roundToPx()})
        val crop = (-display.horizontalMargin(constraints.maxWidth, density.density)).coerceAtLeast(0)
        val inset = with(density) { Modifier.absolutePadding(left = left.toDp(), right = right.toDp()) }
            .clipToBounds().layout { measurable, limits ->
                val child = measurable.measure(Constraints.fixed(limits.maxWidth + crop * 2, limits.maxHeight))
                layout(limits.maxWidth, limits.maxHeight) { child.place(-crop, 0) }
            }
        val insets = with(density) { (left + right - crop * 2).toDp() }
        val contentWidth = (width - insets).coerceAtLeast(1.dp)
        val sampleWidth = with(density) { contentWidth.roundToPx() }
        val sampleHeight = with(density) { viewportHeight.roundToPx() }
        val warm = remember(viewer, sampleWidth, sampleHeight, vertical, paged) { Any() }
        fun cached(index: Int) = memory.page(PageKey(warm, index))
        DisposableEffect(warm) {
            memory.keep(warm, page..page, IntRange.EMPTY, emptyList())
            onDispose { memory.release(warm) }
        }

        suspend fun loadPage(index: Int, anchor: Int = index, focus: Long = 0L,
                             refresh: Boolean = false, decodeTurn: (suspend () -> Boolean)? = null): ReaderPage? {
            val background = focus != 0L
            if (!refresh) cached(index)?.let { return it }
            return api.withImageLease { lease ->
                var skipLocal = refresh && !offline
                var retry = refresh
                // One attempt per source: downloaded page, private cache, fresh network file.
                repeat(3) {
                    currentCoroutineContext().ensureActive()
                    suspend fun requestFile(): JSONObject {
                        tracePage(index, if (background) "prefetch" else "visible-request")
                        return api.call(if (background) "preload" else "reader", lease,
                            "viewer" to viewer.toString(), "focusId" to focus.toString(), "distance" to kotlin.math.abs(index - anchor).toString(),
                            "backward" to (index < anchor).toString(), "book" to gallery.str("url"),
                            "index" to anchor.toString(), "count" to count.toString(), "quality" to quality,
                            "stage" to if (refresh && !offline) "yes" else "no",
                            "cap" to cap, "offline" to offline.toString(), "previews" to batch,
                            "skipLocal" to if (skipLocal) "yes" else "no", "retry" to if (retry) "yes" else "no")
                    }
                    // A downloaded page waiting for its decode turn must not hold a network permit.
                    val result = if (background) preloadSlots.withPermit { requestFile() } else requestFile()
                    if (!result.has("path")) return@withImageLease null
                    tracePage(index, if (result.optBoolean("cacheHit")) "disk" else "downloaded")
                    val file = PageSource(activity.contentResolver, result.getString("path"))
                    try {
                        val bounds = withContext(Dispatchers.IO) { result.imageBounds(file) }
                        if (!refresh) ratios[index] = bounds.width.toFloat() / bounds.height
                        if (decodeTurn != null && !decodeTurn()) return@withImageLease null
                        suspend fun decode(): ReaderPage? = decodeLocks[index % decodeLocks.size].withLock {
                            if (!refresh) cached(index)?.let { return@withLock it }
                            decodeSlots.withPermit {
                                val sample = readerSample(bounds.width, bounds.height, sampleWidth, sampleHeight, vertical, paged)
                                val key = PageKey(warm, index)
                                val bytes = ((bounds.width.toLong() + sample - 1) / sample) *
                                    ((bounds.height.toLong() + sample - 1) / sample) * 4
                                if (!memory.reserve(key, bytes, background)) return@withPermit null
                                var accepted: ReaderPage? = null
                                try {
                                    val decoded = withContext(Dispatchers.IO) {
                                        val start = android.os.SystemClock.elapsedRealtime()
                                        checkNotNull(decodeWithinBudget(file, bounds, sample, null))
                                            .copy(timing = ImageTiming.from(result, start, index + 1))
                                    }
                                    currentCoroutineContext().ensureActive()
                                    val ready = if (result.optBoolean("staged")) {
                                        val committed = api.call("promote_page", lease)
                                        decoded.copy(file = PageSource(activity.contentResolver, committed.getString("path")))
                                    } else decoded
                                    ratios[index] = bounds.width.toFloat() / bounds.height
                                    tracePage(index, if (background) "predecoded" else "decoded")
                                    accepted = ready
                                    ready
                                } finally {
                                    memory.finish(key, accepted?.bitmap, accepted)
                                }
                            }
                        }
                        return@withImageLease if (background) preloadDecode.withLock { decode() } else decode()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        if (offline) throw ApiError("missing", "离线文件无法解码，请校验并修复")
                        if (result.optBoolean("local") && !skipLocal) skipLocal = true
                        else if (!retry && result.optBoolean("cacheHit")) retry = true
                        else throw e
                    }
                }
                throw ApiError("missing", "图片无法解码")
            }
        }
        key(mode,display.layout) {
            val restorePage = remember { page }
            val restoreFraction = remember { resumeFraction }
            var restoring by remember { mutableStateOf(!paged && restoreFraction > 0f) }
            val list = rememberLazyListState(page)
            val pager = rememberPagerState(page) { count }
            var stripScale by rememberSaveable {mutableFloatStateOf(1f)}
            var panX by rememberSaveable {mutableFloatStateOf(0f)}
            val transform = rememberTransformableState { factor,pan,_ ->
                stripScale=(stripScale*factor).coerceIn(1f,3f)
                val size=if(vertical) width else viewportHeight
                val limit=with(density){size.toPx()}*(stripScale-1f)/2
                panX=(panX+if(vertical)pan.x else pan.y).coerceIn(-limit,limit)
            }
            val stripGesture=if(strip && display.pinch) Modifier.transformable(transform,canPan={delta->
                stripScale>1 && if(vertical) kotlin.math.abs(delta.x)>kotlin.math.abs(delta.y) else kotlin.math.abs(delta.y)>kotlin.math.abs(delta.x)
            }) else if (strip && stripScale > 1f) {
                Modifier.draggable(orientation = if (vertical) Orientation.Horizontal else Orientation.Vertical,
                    state = rememberDraggableState { delta ->
                        val limit = (if (vertical) sampleWidth else sampleHeight) * (stripScale - 1) / 2
                        panX = (panX + delta).coerceIn(-limit, limit)
                    })
            } else Modifier
            BackHandler(!settings && strip && stripScale>1f){stripScale=1f;panX=0f}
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
            var planned by remember(viewer, warm) { mutableStateOf(IntRange.EMPTY) }
            var rapid by remember(viewer, warm) { mutableStateOf(false) }
            LaunchedEffect(viewer, display.preloadCount, warm, budget, foreground, concurrency) {
                rapid = false
                var previous = page
                var lastChange = 0L
                var settle: Job? = null
                val running = mutableStateMapOf<Int, Job>()
                val filesOnly = mutableSetOf<Int>()
                var promoted by mutableStateOf(emptyList<Int>())
                snapshotFlow {
                    if (paged) {
                        val visible = pager.layoutInfo.visiblePagesInfo
                        Triple(visible.firstOrNull()?.index ?: page, visible.lastOrNull()?.index ?: page,
                            jumpBackward ?: pager.lastScrolledBackward)
                    } else {
                        val visible = list.layoutInfo.visibleItemsInfo
                        Triple(visible.firstOrNull()?.index ?: page, visible.lastOrNull()?.index ?: page,
                            jumpBackward ?: list.lastScrolledBackward)
                    } to Triple(page, rapid, if (paged) 0 else {
                        val items = list.layoutInfo.visibleItemsInfo
                        if (items.isEmpty()) 0 else items.sumOf { it.size } / items.size
                    })
                }.collect { (range, state) ->
                    val (first, last, backward) = range
                    val anchor = state.first
                    if (anchor !in first..last) return@collect
                    if (previous != anchor) {
                        val now = android.os.SystemClock.elapsedRealtime()
                        rapid = now - lastChange < 135 || kotlin.math.abs(previous - anchor) > 1
                        previous = anchor
                        lastChange = now
                        settle?.cancel()
                        if (rapid) settle = launch { delay(160); rapid = false }
                        if (rapid != state.second) return@collect
                    }
                    val focus = nextFocus.incrementAndGet()
                    activeFocus.longValue = focus
                    val plan = try {
                        api.call("focus", "focusId" to focus.toString(), "book" to gallery.str("url"),
                            "preloadConcurrency" to concurrency.toString(), "foreground" to foreground.toString(),
                            "lowMemory" to (budget == ReaderBudget.Critical).toString(),
                            "quality" to quality, "index" to anchor.toString(), "count" to count.toString(),
                            "first" to first.toString(), "last" to last.toString(), "rapid" to rapid.toString(),
                            "viewport" to (if (vertical) sampleHeight else sampleWidth).toString(),
                            "meanExtent" to (if (paged || state.third == 0) {
                                if (vertical) sampleHeight else sampleWidth
                            } else state.third).toString(),
                            "backward" to backward.toString(), "preloadCount" to display.preloadCount.toString())
                    } catch (_: ApiError) { return@collect }
                    planned = first..last
                    ImageTiming.resources = "网络并发上限 ${plan.getInt("networkLimit")} · 解码 ${budget.decoders} · 正文缓存 ${budget.pages} MiB"
                    val order = plan.getJSONArray("targets")
                    val targets = List(order.length()) { order.getInt(it) }
                    if (BuildConfig.DEBUG) android.util.Log.d("EHPage", "visible=$first..$last prefetch=$targets concurrency=$concurrency tier=$budget")
                    // Keep one screen behind the viewport for immediate reverse scrolling.
                    val back = (last - first + 1).coerceAtLeast(1)
                    val retained = if (backward) first..(last + back) else (first - back)..last
                    memory.keep(warm, first..last, retained, targets)
                    for ((index, job) in running.toMap()) {
                        if (index !in targets && index !in first..last) job.cancel()
                    }
                    filesOnly.retainAll(targets.toSet())
                    promoted = targets.take(plan.getInt("decodeCount"))
                    var blocked = false
                    // Let visible-item effects issue their requests first, without waiting for network completion.
                    yield()
                    targets.forEachIndexed { rank, index ->
                        val fileOnly = rank >= plan.getInt("decodeCount")
                        if ((fileOnly && index in filesOnly) || cached(index) != null ||
                            loaded[index] == true || running[index]?.isActive == true)
                            return@forEachIndexed
                        val job = launch(start = CoroutineStart.LAZY) preload@{
                            try {
                                if (rapid && rank >= 2) delay(160)
                                if (blocked || loaded[index] == true || index in planned || !memory.foreground)
                                    return@preload
                                loadPage(index, anchor, focus) {
                                    // Re-evaluate the live window after each move or completion.
                                    // A failed nearer page leaves running and releases the next one.
                                    snapshotFlow {
                                        val distance = promoted.indexOf(index)
                                        distance <= 0 || index in planned ||
                                            (planned.none { loaded[it] == null } &&
                                                (0 until distance).none { promoted[it] in running })
                                    }.first { it }
                                    if (index !in promoted || index in planned) {
                                        filesOnly.add(index)
                                        false
                                    } else true
                                }
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: ApiError) {
                                if (e.code in setOf("limit", "rate_limited", "denied", "login", "guest")) blocked = true
                            } catch (_: Exception) {
                                // Report failures only when the user actually opens this page.
                            } finally {
                                if (running[index] === coroutineContext[Job]) running.remove(index)
                            }
                        }
                        running[index] = job
                        job.start()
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
            LaunchedEffect(quality, list, pager) {
                try {
                    snapshotFlow {
                        val current = if (paged) pager.settledPage else list.firstVisibleItemIndex
                        val offset = if (!paged) list.pageFraction() else if (current == restorePage) restoreFraction else 0f
                        if (!restoring && !leaving && displayed[current] == true) current to offset else null
                    }.conflate().collect { pos ->
                        if (pos != null && !leaving) {
                            resumeFraction = pos.second
                            writer.save(pos)
                        }
                    }
                } finally {
                    if (!leaving) withContext(NonCancellable) { writer.flush() }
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
                var savedZoom by rememberSaveable(index, quality) { mutableStateOf<FloatArray?>(null) }
                key(index,quality,warm) {
                    var bitmap by remember { mutableStateOf(cached(index)) }
                    var failure by remember { mutableStateOf<LoadFailure?>(null) }
                    var attempt by remember { mutableIntStateOf(0) }
                    val visible by remember { derivedStateOf {
                        if (paged) pager.layoutInfo.visiblePagesInfo.any { it.index == index }
                        else list.layoutInfo.visibleItemsInfo.any { it.index == index }
                    } }
                    var progress by remember { mutableStateOf<PageProgress?>(null) }
                    suspend fun updateProgress() {
                        progress = PageProgress.from(api.call("page_status", "book" to gallery.str("url"),
                            "quality" to quality, "offline" to offline.toString(),
                            "index" to index.toString(), "count" to count.toString()))
                        restartable[index] = !offline && !original && progress?.canRetry == true
                    }
                    fun restartTransfer() {
                        scope.launch {
                            try { api.call("retry_page", "book" to gallery.str("url"), "quality" to quality,
                                "index" to index.toString(), "count" to count.toString()) }
                            catch (_: ApiError) { notice.show("重试失败，请稍后再试", ToastTone.Failure) }
                        }
                    }
                    DisposableEffect(index, quality) {
                        onDispose {
                            loaded.remove(index)
                            restartable.remove(index)
                            displayed.remove(index)
                        }
                    }
                    val current = page == index
                    var zoom by remember { mutableStateOf<ReaderZoom?>(null) }
                    val refresh=reloads[index]?:0
                    LaunchedEffect(refresh){
                        if (refresh == 0 || handledReloads[index] == refresh) return@LaunchedEffect
                        handledReloads[index] = refresh
                        if (failure == null && bitmap == null) {
                            restartTransfer()
                        } else if (refresh > 0 && failure != null) {
                            failure = null
                            attempt++
                        } else if (refresh > 0 && bitmap != null) {
                            try {
                                bitmap = checkNotNull(loadPage(index, refresh = true))
                                zoom = zoom?.refreshed(checkNotNull(bitmap), index)
                                loaded[index]=true
                            } catch(e:CancellationException){throw e}
                            catch(_:Exception){notice.show("刷新失败，已保留原画面",ToastTone.Failure)}
                        }
                    }
                    val started = remember(attempt, visible) { android.os.SystemClock.elapsedRealtime() }
                    LaunchedEffect(attempt, visible) {
                        if (!visible || failure != null) return@LaunchedEffect
                        tracePage(index, if (bitmap != null || cached(index) != null) "visible-hit" else "visible-miss")
                        if (bitmap != null) {
                            loaded[index] = true
                            return@LaunchedEffect
                        }
                        try {
                            snapshotFlow { index in planned }.first { it }
                            while (true) {
                                try {
                                    bitmap = checkNotNull(loadPage(index, refresh = attempt > 0))
                                    break
                                } catch (e: ApiError) {
                                    if (e.code != "cancelled") throw e
                                    delay(100)
                                    snapshotFlow { index in planned }.first { it }
                                }
                            }
                            loaded[index] = true
                        } catch(e:CancellationException) { throw e }
                        catch(e:Exception) {
                            loaded[index] = false
                            ImageTiming.failed(index + 1, started, (e as? ApiError)?.code ?: "decode")
                            failure = when {
                                offline && e is java.io.IOException -> LoadFailure("离线文件无法读取，请检查目录授权", "missing")
                                else -> e.loadFailure("图片加载失败")
                            }
                        }
                    }
                    LaunchedEffect(visible, attempt, bitmap != null, failure != null) {
                        progress = null
                        restartable.remove(index)
                        if (!visible || bitmap != null || failure != null) return@LaunchedEffect
                        delay(300)
                        while (isActive) {
                            try { updateProgress() } catch (_: ApiError) { break }
                            delay(350)
                        }
                    }
                    var viewport by remember {mutableStateOf(IntSize.Zero)}
                    LaunchedEffect(viewport, bitmap, savedZoom != null) {
                        val saved = savedZoom
                        val active = bitmap
                        if (saved != null && active != null && viewport.width > 0 && viewport.height > 0) {
                            zoom = ReaderZoom.restore(active, index, viewport,
                                (viewport.width - left - right + 2 * crop).coerceAtLeast(1), saved)
                        }
                    }
                    val activeZoom = zoom
                    if (activeZoom != null) {
                        LaunchedEffect(activeZoom) { snapshotFlow { activeZoom.scale to activeZoom.topLeft }.collect {
                            savedZoom = activeZoom.snapshot()
                        } }
                    }
                    fun clearZoom() { savedZoom = null; zoom = null }
                    BackHandler(!settings && zoom!=null) { clearZoom() }
                    val image = bitmap
                    fun zoomAt(anchor:Offset,pan:Offset,factor:Float) {
                        if(image==null || viewport.width<=0 || viewport.height<=0)return
                        val scale=minOf((viewport.width - left - right + 2 * crop).coerceAtLeast(1).toFloat()/image.width, viewport.height.toFloat()/image.height)
                        val origin=Offset((viewport.width-image.width*scale)/2,(viewport.height-image.height*scale)/2)
                        val active=zoom ?: ReaderZoom(image,index,viewport,scale,origin)
                        if (active.apply(anchor,pan,factor)) zoom = active else clearZoom()
                    }
                    val ratio = ratios[index] ?: .72f
                    val frame = when{
                        paged->Modifier.fillMaxSize()
                        vertical->Modifier.fillMaxWidth().height(contentWidth / ratio * stripScale)
                        else->Modifier.fillMaxHeight().width((viewportHeight * ratio * stripScale + insets).coerceAtLeast(1.dp))
                    }
                    val displayPage = if (image != null) Modifier.drawWithContent {
                        drawContent()
                        image.timing?.firstDraw(started, cover = false)
                        if (displayed[index] != true) displayed[index] = true
                    }.onGloballyPositioned {
                        if (restoring && index == restorePage) measuredSize = if (vertical) it.size.height else it.size.width
                    } else Modifier
                    Box(frame.then(displayPage).clipToBounds().onSizeChanged {viewport=it}.then(
                        if(settings || zoom!=null) Modifier else (if(strip) Modifier else if (display.pinch) Modifier.readerPinch((image ?: index) to viewport, ::zoomAt) else Modifier)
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
                        if(zoom!=null) ZoomedReaderPage(zoom!!.resized(viewport,true),Modifier.fillMaxSize(),{toggleMenu()},display.doubleTap, display.pinch, enabled = !settings){clearZoom()}
                        else if (image != null) {
                            val detail = if (strip && stripScale > 1f) {
                                Modifier.stripDetail(image, list, index, vertical, mode == 1, stripScale, panX,
                                    if (vertical) sampleWidth else sampleHeight, left - crop)
                            } else Modifier
                            Image(image.bitmap.asImageBitmap(), "正文第 ${index+1} 页",
                                Modifier.fillMaxSize().then(inset).graphicsLayer {
                                    if (strip && vertical) { scaleX = stripScale; translationX = panX }
                                    else if (strip) { scaleY = stripScale; translationY = panX }
                                }.then(detail),
                                contentScale = if (strip) ContentScale.FillBounds else ContentScale.Fit)
                        }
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
                                issue.unavailable -> JasmineErrorState(issue.reason, "返回详情", JasmineGlyph.Back, foreground, ::leave)
                                else -> JasmineErrorState(issue.reason, "点击重试", tint = foreground) { failure=null; attempt++ }
                            }
                        }
                        else progress?.let { status ->
                            PageWaiting(index + 1, status, current, !offline && !original, ::restartTransfer)
                        }
                    }
                }
            }
            val lastRatio = ratios[count - 1] ?: .72f
            val trailing = if (vertical) (viewportHeight - contentWidth / lastRatio * stripScale).coerceAtLeast(0.dp)
                else (width - (viewportHeight * lastRatio * stripScale + insets)).coerceAtLeast(0.dp)
            LaunchedEffect(settings) {
                if (settings) {
                    if (paged) pager.stopScroll() else list.stopScroll()
                }
            }
            val canvas = if (settings) Modifier.clearAndSetSemantics { }
                .then(if (canBlurBackdrop) Modifier.blur(24.dp) else Modifier) else Modifier
            val scrolling = if (settings) canvas else canvas.then(if (BuildConfig.DEBUG && vertical && !paged) stripGesture.traceReaderScroll(list)
                else stripGesture)
            when {
                paged && vertical -> VerticalPager(state = pager, userScrollEnabled = !settings, modifier = canvas) { render(it) }
                paged -> HorizontalPager(state = pager, userScrollEnabled = !settings, modifier = canvas, reverseLayout = mode == 1) { render(it) }
                vertical -> LazyColumn(
                    state = list, userScrollEnabled = !settings, modifier = scrolling, contentPadding = PaddingValues(bottom = trailing),
                    overscrollEffect = if (edgeStretch) rememberOverscrollEffect() else null,
                ) { items(count) { render(it) } }
                else -> LazyRow(state = list, userScrollEnabled = !settings, reverseLayout = mode == 1, modifier = scrolling,
                    contentPadding = if (mode == 1) PaddingValues(start = trailing) else PaddingValues(end = trailing)) {
                    items(count) { render(it) }
                }
            }
            if (menu) {
                val controlInsets=WindowInsets.safeDrawing
                val title=gallery.str("title")
                if (!settings) JasmineGlass(Modifier.align(Alignment.TopCenter).fillMaxWidth(),
                    fillOpacity = 0.65f,
                    shape = RoundedCornerShape(bottomStart = 16.dp, bottomEnd = 16.dp)) {
                    Row(Modifier.fillMaxWidth()
                        .windowInsetsPadding(controlInsets.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Top))
                        .heightIn(min = 48.dp).padding(end = 16.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        IconButton(onClick = ::leave, modifier = Modifier.semantics { contentDescription = "返回" }) {
                            JasmineIcon(JasmineGlyph.Back, color = MaterialTheme.colorScheme.onSurface)
                        }
                        Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                if (settings) {
                    Box(Modifier.matchParentSize()
                        .background(Color.Black.copy(alpha = if (canBlurBackdrop) .22f else .42f))
                        .clickable(interactionSource = null, indication = null, onClickLabel = "关闭阅读设置") {
                            settings = false
                        })
                }
                JasmineGlass(Modifier.align(Alignment.BottomCenter).fillMaxWidth(),
                    shape = RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp)) {
                    Column(Modifier.fillMaxWidth().heightIn(max = viewportHeight * .75f)
                        .windowInsetsPadding(controlInsets.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom))
                        .padding(horizontal = 12.dp)) {
                        if (settings) {
                            Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(start = 8.dp),
                                verticalAlignment = Alignment.CenterVertically) {
                                JasmineDialogTitle("应用与阅读设置", Modifier.weight(1f))
                                ShelfIconButton(JasmineGlyph.Close, "关闭阅读设置") { settings = false }
                            }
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
                            ShelfIconButton(JasmineGlyph.Refresh, "刷新当前页", loaded[page] != null || restartable[page] == true) {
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

internal fun readerSample(width: Int, height: Int, viewWidth: Int, viewHeight: Int, vertical: Boolean, paged: Boolean): Int {
    val acrossWidth = if (paged) width.toLong() * viewHeight >= height.toLong() * viewWidth else vertical
    val source = if (acrossWidth) width else height
    val target = (if (acrossWidth) viewWidth else viewHeight).coerceAtLeast(1)
    var sample = 1
    while (source / sample / 2 >= target || width.toLong() * height / sample / sample > 4_194_304L ||
        maxOf(width, height) / sample > 8192) sample *= 2
    return sample
}

internal fun decodeWithinBudget(file: PageSource, bounds: Size, sampleSize: Int, budget: Int?): ReaderPage? {
    val width = bounds.width
    val height = bounds.height
    val options = BitmapFactory.Options().apply { inPreferredConfig = android.graphics.Bitmap.Config.ARGB_8888 }
    options.inSampleSize = sampleSize
    if (budget != null) {
        val sample = options.inSampleSize.toLong()
        val w = (width + sample - 1) / sample
        val h = (height + sample - 1) / sample
        if (w * h * 4L > budget) return null
    }
    return ReaderPage(file, file.decode(options) ?: error("解码失败"), width, height)
}
