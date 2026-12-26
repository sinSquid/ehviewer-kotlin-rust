package app.ehviewer.nativeclient
import android.graphics.Bitmap
import android.os.SystemClock
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.Velocity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.random.Random
import org.json.JSONObject
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.material3.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.*

internal data class CatalogItem(val id:Long,val title:String,val author:String,val url:String,val cover:String,
    val category:String,val rating:String,val pages:String,val favorite:Boolean) {
    val info get() = listOfNotNull(category.takeIf { it.isNotBlank() },rating.takeIf { it.isNotBlank() }?.let{"★ $it"},pages.takeIf { it.isNotBlank() }?.let{"$it 页"}).joinToString(" · ")
}
internal class CatalogState(val gridState: LazyGridState) {
    var opening by mutableStateOf<Long?>(null)
    var items by mutableStateOf(emptyList<CatalogItem>())
    var failure by mutableStateOf<LoadFailure?>(null)
    val failed get() = failure != null
    var onBack: () -> Unit = {}
    var loading by mutableStateOf(false)
    var hasMore by mutableStateOf(false)
    var load:()->Unit={}
    fun fetch(fromScroll:Boolean=false) {
        if (!loading && (!fromScroll || hasMore && !failed)) load()
    }
}

@Composable
internal fun CatalogScreen(state:CatalogState,gateway:Api,columns:Int,channel:String,rank:String,
    query:String,change:(String,String)->Unit,onSearch:()->Unit,
    reset:()->Unit, refresh:()->Unit, onOpen:(CatalogItem)->Unit) {
    val layout=Modifier
    val statusBarInset=0.dp
    val controls:@Composable ()->Unit={
            val categoryScroll = rememberScrollState()
            
            val background = MaterialTheme.colorScheme.surface
            Row(
                Modifier.fillMaxWidth().heightIn(min = 52.dp)
                    .padding(start = jasmineGutter, end = jasmineGutter - 6.dp),
                // The search icon's 48 dp target adds 6 dp around its visible button.
                horizontalArrangement = Arrangement.spacedBy(2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(modifier = Modifier.weight(1f).drawWithCache {
                        val fadeWidth = 14.dp.toPx().coerceAtMost(size.width)
                        val rtl = layoutDirection == LayoutDirection.Rtl
                        val left = if (rtl) 0f else size.width - fadeWidth
                        val right = left + fadeWidth
                        val tint = background.copy(alpha = 0.93f)
                        val clear = background.copy(alpha = 0f)
                        val fade = Brush.horizontalGradient(
                            colors = if (rtl) listOf(tint, clear) else listOf(clear, tint),
                            startX = left,
                            endX = right,
                        )
                        onDrawWithContent {
                            drawContent()
                            if (categoryScroll.canScrollForward && fadeWidth > 0f) {
                                drawRect(fade, Offset(left, 0f), Size(fadeWidth, size.height))
                            }
                        }
                    },
                    ) {
                    Row(Modifier.heightIn(min=48.dp).horizontalScroll(categoryScroll).selectableGroup(),
                        horizontalArrangement=Arrangement.spacedBy(8.dp),verticalAlignment=Alignment.CenterVertically) {
                        listOf("" to "最新","popular" to "热门","top" to "排行").forEach { (id,name) ->
                            DiscoverCategoryTab("eh$id",name,channel==id) {if(id!=channel) change(id,rank)}
                        }
                    }
                }
                ShelfIconButton(JasmineGlyph.Refresh,"刷新",onClick=refresh)
                DiscoverSearchButton(onSearch)
            }
            if (channel == "top" || query.isNotBlank()) {
                HorizontalDivider(Modifier.padding(horizontal=jasmineGutter),color=MaterialTheme.colorScheme.outlineVariant)
                Row(Modifier.fillMaxWidth().heightIn(min=40.dp).padding(horizontal=jasmineGutter),
                    verticalAlignment=Alignment.CenterVertically) {
                    if(channel=="top") JasmineSelect(listOf("11" to "总榜","12" to "年榜","13" to "月榜","15" to "日榜"),rank,plain=true){change(channel,it)}
                    if(query.isNotBlank()) {
                        Text(query,Modifier.weight(1f),maxLines=1,overflow=TextOverflow.Ellipsis)
                        ShelfIconButton(JasmineGlyph.Close,"清除当前搜索",onClick=reset)
                    }
                }
            }
    }
        val colors = MaterialTheme.colorScheme
        val glassColors = LocalJasmineColors.current.glass
        val scrollingUnderHeader = state.gridState.canScrollBackward
        SubcomposeLayout(layout.fillMaxSize()) { constraints ->
            val header = subcompose("header") {
                val tint = if (canBlurBackdrop) colors.surface.copy(alpha = glassColors.headerAlpha) else colors.surface
                val statusGlass = Modifier.drawWithCache {
                    val statusBottom = statusBarInset.toPx().coerceAtMost(size.height)
                    val fadeBottom = (statusBottom + 8.dp.toPx()).coerceAtMost(size.height)
                    val statusTint = if (scrollingUnderHeader) {
                        colors.background.copy(alpha = glassColors.headerAlpha)
                    } else {
                        colors.background
                    }
                    val protection = Brush.verticalGradient(
                        0f to statusTint.copy(alpha = if (scrollingUnderHeader) 0.86f else 1f),
                        (statusBottom / fadeBottom.coerceAtLeast(1f)) to statusTint,
                        1f to tint,
                        endY = fadeBottom,
                    )
                    onDrawBehind {
                        if (statusBottom > 0f) {
                            drawRect(protection, size = Size(size.width, fadeBottom))
                            drawRect(tint, topLeft = Offset(0f, fadeBottom), size = Size(size.width, size.height - fadeBottom))
                        } else {
                            drawRect(tint)
                        }
                    }
                }
                Surface(
                    modifier = Modifier.fillMaxWidth().then(statusGlass),
                    color = Color.Transparent,
                    contentColor = colors.onSurface,
                ) {
                    Column(Modifier.padding(top = statusBarInset)) {
                        controls()
                        HorizontalDivider(color = colors.outlineVariant.copy(alpha = 0.65f))
                    }
                }
            }.single().measure(constraints.copy(minHeight = 0))
            val content = subcompose("grid") {
                val topPadding = with(LocalDensity.current) { header.height.toDp() }
                val capture = if (scrollingUnderHeader) topBarBackdrop(topPadding) else Modifier
                CatalogGrid(state, gateway, state.opening == null, columns, true, Modifier.fillMaxSize().then(capture),
                    topPadding=topPadding, openingAlbum=state.opening, onOpen=onOpen)
            }.single().measure(constraints)
            layout(constraints.maxWidth, constraints.maxHeight) {
                content.placeRelative(0, 0)
                header.placeRelative(0, 0)
            }
        }
}
@Composable
internal fun topBarBackdrop(headerHeight: Dp, bottomCorner: Dp = 0.dp): Modifier {
    if (!canBlurBackdrop || headerHeight <= 0.dp) return Modifier
    val content = rememberGraphicsLayer()
    val backdrop = rememberGraphicsLayer()
    val background = MaterialTheme.colorScheme.background
    return Modifier.drawWithCache {
        val clipBottom = headerHeight.toPx().coerceAtMost(size.height)
        val clip = androidx.compose.ui.graphics.Path().apply {
            val corner = CornerRadius(bottomCorner.toPx())
            addRoundRect(androidx.compose.ui.geometry.RoundRect(
                androidx.compose.ui.geometry.Rect(0f, 0f, size.width, clipBottom),
                bottomLeft = corner, bottomRight = corner,
            ))
        }
        val sampleSize = IntSize(size.width.toInt(), minOf(size.height.toInt(), clipBottom.toInt() + 36.dp.roundToPx()))
        val radius = 14.dp.toPx()
        backdrop.renderEffect = BlurEffect(radius, radius, TileMode.Clamp)
        onDrawWithContent {
            if (sampleSize.width <= 0 || sampleSize.height <= 0) {
                drawContent()
            } else {
                content.record {
                    drawRect(background)
                    this@onDrawWithContent.drawContent()
                }
                drawLayer(content)
                backdrop.record(size = sampleSize) { drawLayer(content) }
                clipPath(clip) { drawLayer(backdrop) }
            }
        }
    }
}

@Composable
internal fun CatalogGrid(
    state: CatalogState, gateway: Api, canOpen: Boolean, columns: Int,
    autoLoad: Boolean, modifier: Modifier = Modifier, horizontalPadding: Dp = jasmineGutter,
    onReauthenticate: (() -> Unit)? = null, bottomPadding: Dp = 0.dp, topPadding: Dp = 0.dp,
    openingAlbum: Long? = null,
    onOpen: (CatalogItem) -> Unit,
) {
    val empty = state.items.isEmpty()
    val weekly = false
    val discover = autoLoad && !weekly
    val listingAlpha = animateFloatAsState(if (empty) 0f else 1f, tween(150), label = "Catalog reveal")
    if (empty) {
        if (!state.failed && state.loading) {
            CatalogGridSkeleton(columns, modifier, horizontalPadding, topPadding, bottomPadding)
            return
        }
        Box(modifier.fillMaxWidth().fillMaxHeight().padding(top = topPadding, bottom = bottomPadding), contentAlignment = Alignment.Center) {
            if (discover && state.failed) {
                state.failure?.let { PageFailure(it, state.onBack) { state.fetch() } }
            } else {
                CatalogLoadStatus(state, onReauthenticate)
            }
        }
        return
    }
    val pagingScroll = remember(state) {
        object : NestedScrollConnection {
            private var scrolledForward = false

            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (source == NestedScrollSource.UserInput && available.y != 0f) {
                    scrolledForward = available.y < 0f
                }
                return Offset.Zero
            }

            override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity {
                val shouldCheck = scrolledForward
                scrolledForward = false
                if (shouldCheck && state.items.isNotEmpty()) {
                    val lastVisible = state.gridState.layoutInfo.visibleItemsInfo.maxOfOrNull { it.index }
                    if (lastVisible != null && lastVisible >= state.items.size - 8 && !state.failed) {
                        state.fetch(fromScroll = true)
                    }
                }
                return Velocity.Zero
            }
        }
    }
    val visible = remember(gateway) { mutableMapOf<String, android.graphics.Bitmap>() }
    val returned = remember(gateway) { gateway.returningCovers.toMutableMap() }
    LaunchedEffect(returned) {
        withFrameNanos { }
        returned.clear()
        gateway.returningCovers = emptyMap()
    }
    fun open(item: CatalogItem) {
        val urls = state.gridState.layoutInfo.visibleItemsInfo.mapNotNull { state.items.getOrNull(it.index)?.cover }
        gateway.returningCovers = visible.filterKeys { it in urls }
        onOpen(item)
    }
    val gridModifier = modifier.fillMaxWidth().graphicsLayer { alpha = listingAlpha.value }

    LazyVerticalGrid(
        columns = GridCells.Fixed(columns),
        state = state.gridState,
        modifier = if (autoLoad) gridModifier.nestedScroll(pagingScroll) else gridModifier,
        contentPadding = PaddingValues(start = horizontalPadding, end = horizontalPadding, top = topPadding + 4.dp, bottom = 18.dp + bottomPadding),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        items(state.items, key = CatalogItem::id, contentType = { "cover" }) { item ->
            if(columns==1){
                Row(Modifier.fillMaxWidth().clickable(role=Role.Button,enabled=canOpen){open(item)},
                    horizontalArrangement=Arrangement.spacedBy(12.dp)){
                    BookCover(item.cover, gateway, format = CoverFormat.Detail,
                        returnedImage = returned[item.cover],
                        onImage = { if (it == null) visible.remove(item.cover) else visible[item.cover] = it })
                    Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(6.dp)){
                        Text(item.title,maxLines=2,overflow=TextOverflow.Ellipsis,style=MaterialTheme.typography.titleMedium)
                        if(item.author.isNotBlank()) Text(item.author,maxLines=1,overflow=TextOverflow.Ellipsis)
                        Text(item.info,style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
                        if(item.favorite) JasmineIcon(JasmineGlyph.StarFilled,Modifier.size(16.dp),LocalJasmineColors.current.status.starred)
                    }
                }
                return@items
            }
            Card(
                modifier = Modifier.clickable(
                    interactionSource = null, indication = null, enabled = canOpen, role = Role.Button,
                ) {
                    open(item)
                },
                shape = RoundedCornerShape(CoverFormat.Grid.radius),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.background),
            ) {
                BoxWithConstraints(Modifier.fillMaxWidth().aspectRatio(0.79f)) {
                    BookCover(item.cover, gateway, Modifier.matchParentSize(), fadeIn = true,
                        size = IntSize(constraints.maxWidth, constraints.maxHeight),
                        returnedImage = returned[item.cover],
                        onImage = { if (it == null) visible.remove(item.cover) else visible[item.cover] = it },
                        isScrolling = { state.gridState.isScrollInProgress })
                    if (item.favorite) {
                        JasmineIcon(JasmineGlyph.StarFilled,
                            Modifier.align(Alignment.TopEnd).padding(4.dp).size(16.dp)
                                .semantics { contentDescription = "已加入本地收藏" },
                            LocalJasmineColors.current.status.starred)
                    }
                    if (openingAlbum == item.id && loadingHasWaited(150)) {
                        Box(Modifier.matchParentSize().background(FixedColors.black.copy(alpha = 0.16f)),
                            contentAlignment = Alignment.Center) {
                            JasmineLoadingDots("正在打开${item.title}", 24.dp, delayMillis = 0)
                        }
                    }
                }
                Column(Modifier.fillMaxWidth().padding(top = 6.dp, bottom = 3.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    val typography = MaterialTheme.typography
                    val secondary = MaterialTheme.colorScheme.onSurfaceVariant
                    Text(item.title, style = typography.labelLarge, fontWeight = FontWeight.SemiBold,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    val category = listOf(item.category, item.author).filter(String::isNotBlank).joinToString(" · ")
                    val rating = item.rating.toBigDecimalOrNull()
                        ?.setScale(1, java.math.RoundingMode.HALF_UP)?.toPlainString()
                    val counts = listOfNotNull(rating?.let { "★$it" },
                        item.pages.takeIf(String::isNotBlank)?.let { "$it 页" }).joinToString(" ")
                    Text(category, style = typography.labelSmall, color = secondary,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(counts, style = typography.labelSmall, color = secondary,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        val retryFooter = state.failed
        if (state.loading || state.hasMore || retryFooter) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                Box(Modifier.fillMaxWidth().heightIn(min = 60.dp), contentAlignment = Alignment.Center) {
                    // A short first page cannot generate a fling to request the next one.
                    val canScroll = state.gridState.canScrollForward || state.gridState.canScrollBackward
                    if (discover && !state.failed && autoLoad && canScroll) {
                        if (state.loading) JasmineLoadingDots("正在加载下一页列表", 24.dp)
                    } else if (state.loading || !autoLoad || retryFooter || !canScroll) {
                        CatalogLoadStatus(state, onReauthenticate)
                    }
                }
            }
        }
    }
}

@Composable
internal fun CatalogGridSkeleton(
    columns: Int, modifier: Modifier, horizontal: Dp, top: Dp, bottom: Dp,
    description: String = "正在加载作品",
) {
    val typography = MaterialTheme.typography
    val (titleHeight, metaHeight) = with(LocalDensity.current) {
        typography.labelLarge.lineHeight.toDp() to typography.labelSmall.lineHeight.toDp()
    }
    JasmineLoadingSurface(description, modifier.fillMaxSize()
        .padding(start = horizontal, end = horizontal, top = top + 4.dp, bottom = bottom + 18.dp)) { brush ->
        val gap = 8.dp.toPx()
        val coverWidth = ((size.width - gap * (columns - 1)) / columns).coerceAtLeast(0f)
        val coverHeight = coverWidth / 0.79f
        val rowHeight = coverHeight + (27.dp + titleHeight + metaHeight * 2).toPx()
        val titleTop = coverHeight + 6.dp.toPx() + (titleHeight.toPx() - 8.dp.toPx()) / 2
        clipRect {
            for (row in 0 until 4) {
                val y = row * rowHeight
                if (y >= size.height) break
                for (column in 0 until columns) {
                    val x = column * (coverWidth + gap)
                    drawRoundRect(brush, Offset(x, y), Size(coverWidth, coverHeight), CornerRadius(CoverFormat.Grid.radius.toPx()))
                    drawRoundRect(brush, Offset(x, y + titleTop), Size(coverWidth * 0.64f, 8.dp.toPx()), CornerRadius(4.dp.toPx()))
                    val metadataTop = coverHeight + (8.dp + titleHeight + (metaHeight - 6.dp) / 2).toPx()
                    for (line in 0..1) {
                        drawRoundRect(brush, Offset(x, y + metadataTop + line * (metaHeight + 2.dp).toPx()),
                            Size(coverWidth * .4f, 6.dp.toPx()), CornerRadius(3.dp.toPx()))
                    }
                }
            }
        }
    }
}

@Composable
private fun CatalogLoadStatus(state: CatalogState, onReauthenticate: (() -> Unit)?) {
    when {
        state.loading -> JasmineLoadingDots("正在加载下一页列表")
        state.failed -> {
            val issue = state.failure ?: return
            val login = LocalSignIn.current
            when {
                issue.needsLogin -> TextButton(onClick = onReauthenticate ?: login) { Text("登录后继续加载") }
                issue.unavailable -> Text(issue.reason, color = MaterialTheme.colorScheme.onSurfaceVariant)
                else -> TextButton(onClick = { state.fetch() }) { Text("${issue.reason}，点击重试") }
            }
        }
        state.items.isEmpty() -> Text("暂无结果", color = MaterialTheme.colorScheme.onSurfaceVariant)
        else -> TextButton(onClick = { state.fetch() }) { Text("加载下一页") }
    }
}
