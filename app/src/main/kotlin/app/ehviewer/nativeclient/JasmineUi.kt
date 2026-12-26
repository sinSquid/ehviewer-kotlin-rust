package app.ehviewer.nativeclient

import android.graphics.Bitmap
import android.os.Build
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.IconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.imageResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

internal val jasmineGutter = 18.dp

internal val canBlurBackdrop: Boolean
    get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S

@Composable
internal fun jasmineTextFieldColors() = LocalJasmineColors.current.glass.panel.let { fill ->
    OutlinedTextFieldDefaults.colors(
        focusedContainerColor = fill,
        unfocusedContainerColor = fill,
        disabledContainerColor = fill,
        errorContainerColor = fill,
    )
}

@Composable
internal fun SettingsGlassButton(label: String, busy: Boolean, waiting: String, enabled: Boolean,
    modifier: Modifier = Modifier, accented: Boolean = false, onClick: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val shape = RoundedCornerShape(if (accented) 8.dp else 10.dp)
    val muted = !enabled && !busy
    val palette = LocalJasmineColors.current.gradient
    val (start, end) = if (accented) palette.primary else if (muted) palette.muted else palette.secondary
    val opacity = if (!accented) 0.65f else if (muted) 0.55f else 0.9f
    Box(modifier.heightIn(min = 48.dp).clickable(interactionSource = interaction, indication = null,
        enabled = enabled && !busy, role = Role.Button, onClick = onClick), contentAlignment = Alignment.Center) {
        Box(Modifier.fillMaxWidth().heightIn(min = if (accented) 44.dp else 40.dp)
            .background(Brush.horizontalGradient(listOf(start, end).map {
                lerp(it, palette.press, if (accented && muted) 0.45f else if (pressed) 0.16f else 0f).copy(alpha = opacity)
            }), shape).then(if (accented) Modifier else Modifier.border(1.dp, palette.border, shape))
            .padding(horizontal = 8.dp, vertical = 4.dp), contentAlignment = Alignment.Center) {
            if (accented) {
                JasmineWaitingContent(busy, waiting) {
                    Text(label, color = palette.primaryText, fontSize = 15.sp, fontWeight = FontWeight.Medium)
                }
            } else CompositionLocalProvider(androidx.compose.material3.LocalContentColor provides palette.secondaryText) {
                JasmineActionLabel(label, busy, waiting)
            }
        }
    }
}

@Composable
internal fun SettingsExpandArrow(open: Boolean) {
    val angle by androidx.compose.animation.core.animateFloatAsState(if (open) -90f else 90f,
        animationSpec = tween(150), label = "Settings expansion")
    JasmineIcon(JasmineGlyph.Next, Modifier.size(16.dp).graphicsLayer { rotationZ = angle },
        color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
internal fun JasmineGlass(
    modifier: Modifier = Modifier,
    shape: Shape,
    dialog: Boolean = false,
    tint: Color = MaterialTheme.colorScheme.surface,
    gradientEnd: Color? = null,
    fillOpacity: Float? = null,
    content: @Composable () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val glass = LocalJasmineColors.current.glass
    val center = fillOpacity ?: if (dialog) glass.dialogAlpha else 0.90f
    val edge = if (dialog && fillOpacity == null) 0.75f else center
    val highlight = glass.highlight
    val drawGlass = dialog || canBlurBackdrop || gradientEnd != null || fillOpacity != null
    Surface(
        modifier = modifier,
        shape = shape,
        color = if (drawGlass) Color.Transparent else tint,
        contentColor = colors.onSurface,
        border = BorderStroke(1.dp, colors.outlineVariant),
    ) {
        if (drawGlass) {
            Box(Modifier.drawWithCache {
                val rim = (14.dp.toPx() / size.height.coerceAtLeast(1f)).coerceAtMost(0.25f)
                val fill = if (gradientEnd != null) Brush.linearGradient(
                    listOf(tint.copy(alpha = center), gradientEnd.copy(alpha = center)),
                    end = Offset(size.width, size.height),
                ) else Brush.verticalGradient(
                    0f to tint.copy(alpha = edge),
                    rim to tint.copy(alpha = center),
                    (1f - rim) to tint.copy(alpha = center),
                    1f to tint.copy(alpha = edge),
                )
                val sheen = Brush.verticalGradient(
                    0f to highlight.copy(alpha = 0.24f),
                    rim to highlight.copy(alpha = 0f),
                )
                onDrawBehind {
                    drawRect(fill)
                    drawRect(sheen)
                }
            }) { content() }
        } else {
            content()
        }
    }
}

@Composable
internal fun JasminePageLoading(modifier: Modifier = Modifier) {
    androidx.compose.ui.window.Popup(
        alignment = Alignment.Center,
        properties = androidx.compose.ui.window.PopupProperties(
            focusable = false, dismissOnBackPress = false, dismissOnClickOutside = false,
        ),
    ) {
        JasmineLoadingOverlay(modifier)
    }
}

@Composable
internal fun JasmineLoadingOverlay(modifier: Modifier = Modifier) {
    Box(
        modifier.fillMaxSize()
            .background(FixedColors.black.copy(alpha = 0.12f))
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) {
                        awaitPointerEvent().changes.forEach { it.consume() }
                    }
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        JasmineGlass(shape = RoundedCornerShape(18.dp), dialog = true) {
            Box(Modifier.size(84.dp, 44.dp), contentAlignment = Alignment.Center) {
                JasmineLoadingDots("正在加载", width = 44.dp, delayMillis = 0)
            }
        }
    }
}

internal enum class JasmineGlyph {
    Clock, Lock, Eye, EyeOff, Warning, Pause, ClearGroup,
    Discover, Library, History, Settings, Search, Book, Back, Next, Play, Account, Network, CheckIn, Close,
    Favorite, FavoriteFilled, Bookmark, BookmarkFilled, Download, DownloadBatch, ChapterList, Info,
    FolderManage, FolderMove, FolderAdd, Edit, Trash, BookTrash, ReadOffline,
    CalendarTime, SortOrder, Star, StarFilled, Photo, Refresh, Check, ReadBeginning,
}

internal enum class MainTab(val label: String, val icon: JasmineGlyph) {
    Discover("发现", JasmineGlyph.Discover),
    Library("书架", JasmineGlyph.Library),
    History("历史", JasmineGlyph.History),
    Settings("设置", JasmineGlyph.Settings),
}

@Composable
internal fun JasmineIcon(glyph: JasmineGlyph, modifier: Modifier = Modifier, color: Color = MaterialTheme.colorScheme.onSurface) {
    Canvas(modifier.size(24.dp)) {
        val scale = size.minDimension / 24f
        val stroke = Stroke(1.65f * scale, cap = StrokeCap.Round, join = StrokeJoin.Round)
        fun point(x: Float, y: Float) = Offset(x * scale, y * scale)
        fun shape(vararg pairs: Pair<Float, Float>, closed: Boolean = false) {
            val path = Path().apply {
                moveTo(pairs.first().first * scale, pairs.first().second * scale)
                for ((x, y) in pairs.drop(1)) lineTo(x * scale, y * scale)
                if (closed) close()
            }
            drawPath(path, color, style = stroke)
        }
        fun circle(x: Float, y: Float, radius: Float) = drawCircle(color, radius * scale, point(x, y), style = stroke)
        fun box(x: Float, y: Float, w: Float, h: Float, r: Float = 2f) = drawRoundRect(color, point(x, y), Size(w * scale, h * scale), CornerRadius(r * scale), style = stroke)
        when (glyph) {
            JasmineGlyph.Check -> shape(5f to 12f, 10f to 17f, 19f to 7f)
            JasmineGlyph.Info -> {
                circle(12f, 12f, 9f)
                shape(12f to 11f, 12f to 16f)
                drawCircle(color, scale, point(12f, 8f))
            }
            JasmineGlyph.Discover -> { circle(12f, 12f, 9f); shape(15.8f to 8.2f, 13.6f to 13.6f, 8.2f to 15.8f, 10.4f to 10.4f, closed = true) }
            JasmineGlyph.Library -> { box(4f, 4f, 5f, 16f, 1f); box(10.5f, 4f, 4.5f, 16f, 1f); shape(16.8f to 5f, 20.3f to 19.5f) }
            JasmineGlyph.History -> { circle(12f, 12f, 9f); shape(12f to 7f, 12f to 12f, 15.6f to 14.5f) }
            JasmineGlyph.Settings -> {
                shape(4f to 6f, 20f to 6f); shape(4f to 12f, 20f to 12f); shape(4f to 18f, 20f to 18f)
                drawCircle(color, 2f * scale, point(9f, 6f)); drawCircle(color, 2f * scale, point(15f, 12f)); drawCircle(color, 2f * scale, point(10f, 18f))
            }
            JasmineGlyph.Search -> { circle(10.5f, 10.5f, 6.2f); shape(15.2f to 15.2f, 20f to 20f) }
            JasmineGlyph.CalendarTime -> {
                shape(7f to 3f, 7f to 7f)
                shape(15f to 3f, 15f to 7f)
                shape(19f to 10f, 19f to 5f, 4f to 5f, 4f to 20f, 10f to 20f)
                shape(4f to 9f, 19f to 9f)
                circle(16.5f, 16.5f, 4.5f)
                shape(16.5f to 14f, 16.5f to 16.5f, 18.5f to 17.5f)
            }
            JasmineGlyph.SortOrder -> {
                shape(4f to 6f, 13f to 6f)
                shape(4f to 12f, 11f to 12f)
                shape(4f to 18f, 8f to 18f)
                shape(18f to 5f, 18f to 19f)
                shape(14.5f to 15.5f, 18f to 19f, 21.5f to 15.5f)
            }
            JasmineGlyph.Photo -> {
                box(2f, 4f, 20f, 16f)
                circle(8f, 9f, 1.5f)
                shape(3f to 18f, 9f to 13f, 12f to 16f, 17f to 10f, 22f to 15f)
            }
            JasmineGlyph.Star, JasmineGlyph.StarFilled -> {
                val star = Path().apply {
                    moveTo(12f * scale, 2.5f * scale)
                    val points = arrayOf(15f to 8.6f, 21.8f to 9.6f, 16.9f to 14.4f,
                        18f to 21.2f, 12f to 18f, 6f to 21.2f, 7.1f to 14.4f, 2.2f to 9.6f, 9f to 8.6f)
                    for ((x, y) in points) lineTo(x * scale, y * scale)
                    close()
                }
                if (glyph == JasmineGlyph.StarFilled) drawPath(star, color)
                drawPath(star, color, style = stroke)
            }
            JasmineGlyph.ClearGroup -> {
                shape(3f to 15f, 3f to 3f, 15f to 3f)
                shape(10f to 19f, 6f to 19f, 6f to 6f, 18f to 6f, 18f to 9f)
                shape(11f to 13f, 22f to 13f)
                shape(13f to 13f, 14f to 21f, 20f to 21f, 21f to 13f)
                shape(15f to 13f, 15f to 11f, 18f to 11f, 18f to 13f)
            }
            JasmineGlyph.Pause -> {
                shape(9f to 5f, 9f to 19f)
                shape(15f to 5f, 15f to 19f)
            }
            JasmineGlyph.Clock -> {
                drawCircle(color, 8f * scale, point(12f, 12f), style = stroke)
                shape(12f to 7f, 12f to 12f, 15f to 14f)
            }
            JasmineGlyph.Eye, JasmineGlyph.EyeOff -> {
                drawPath(Path().apply {
                    moveTo(2f * scale, 12f * scale)
                    cubicTo(7f * scale, 2f * scale, 17f * scale, 2f * scale, 22f * scale, 12f * scale)
                    cubicTo(17f * scale, 22f * scale, 7f * scale, 22f * scale, 2f * scale, 12f * scale)
                }, color, style = stroke)
                circle(12f, 12f, 3f)
                if (glyph == JasmineGlyph.EyeOff) shape(3f to 3f, 21f to 21f)
            }
            JasmineGlyph.Lock -> {
                box(5f, 10f, 14f, 11f)
                drawArc(color, 180f, 180f, false, point(8f, 4f), Size(8f * scale, 12f * scale), style = stroke)
            }
            JasmineGlyph.Warning -> {
                shape(12f to 3f, 22f to 20f, 2f to 20f, 12f to 3f)
                shape(12f to 9f, 12f to 13f)
                drawCircle(color, scale, point(12f, 16f))
            }
            JasmineGlyph.Refresh -> {
                drawArc(color, -65f, 270f, false, point(4.5f, 4.5f), Size(15f * scale, 15f * scale), style = stroke)
                shape(15f to 2.5f, 15f to 7f, 19.5f to 7f)
            }
            JasmineGlyph.Book -> { box(5f, 3.5f, 14f, 17f); shape(9f to 4f, 9f to 20f); shape(12f to 8.5f, 16f to 8.5f) }
            JasmineGlyph.Back -> { shape(14f to 5f, 7f to 12f, 14f to 19f); shape(7f to 12f, 21f to 12f) }
            JasmineGlyph.Next -> shape(9f to 6f, 15f to 12f, 9f to 18f)
            JasmineGlyph.Close -> {
                shape(6f to 6f, 18f to 18f)
                shape(18f to 6f, 6f to 18f)
            }
            JasmineGlyph.ReadBeginning -> {
                drawArc(color, 217f, -307f, false, point(4f, 4f), Size(16f * scale, 16f * scale), style = stroke)
                shape(15.5f to 0.8f, 12f to 4f, 15.5f to 7.2f)
            }
            JasmineGlyph.Play -> shape(8f to 5f, 19f to 12f, 8f to 19f, closed = true)
            JasmineGlyph.Favorite, JasmineGlyph.FavoriteFilled -> {
                val heart = Path().apply {
                    moveTo(12f * scale, 20f * scale)
                    cubicTo(9f * scale, 17.5f * scale, 3.5f * scale, 13.5f * scale, 3.5f * scale, 9f * scale)
                    cubicTo(3.5f * scale, 4.5f * scale, 9f * scale, 3f * scale, 12f * scale, 7.5f * scale)
                    cubicTo(15f * scale, 3f * scale, 20.5f * scale, 4.5f * scale, 20.5f * scale, 9f * scale)
                    cubicTo(20.5f * scale, 13.5f * scale, 15f * scale, 17.5f * scale, 12f * scale, 20f * scale)
                    close()
                }
                if (glyph == JasmineGlyph.FavoriteFilled) drawPath(heart, color)
                else drawPath(heart, color, style = stroke)
            }
            JasmineGlyph.Bookmark, JasmineGlyph.BookmarkFilled -> {
                val bookmark = Path().apply {
                    moveTo(6f * scale, 3f * scale)
                    lineTo(18f * scale, 3f * scale)
                    lineTo(18f * scale, 21f * scale)
                    lineTo(12f * scale, 17f * scale)
                    lineTo(6f * scale, 21f * scale)
                    close()
                }
                if (glyph == JasmineGlyph.BookmarkFilled) drawPath(bookmark, color)
                else drawPath(bookmark, color, style = stroke)
            }
            JasmineGlyph.Download -> {
                shape(12f to 3.5f, 12f to 14.5f)
                shape(8f to 10.5f, 12f to 14.5f, 16f to 10.5f)
                shape(4.5f to 15f, 4.5f to 20f, 19.5f to 20f, 19.5f to 15f)
            }
            JasmineGlyph.DownloadBatch -> {
                shape(4f to 15f, 4f to 4f, 13f to 4f)
                box(7.5f, 7.5f, 8.5f, 12.5f, 1f)
                shape(19f to 8f, 19f to 17.5f)
                shape(16.5f to 15f, 19f to 17.5f, 21.5f to 15f)
            }
            JasmineGlyph.FolderManage, JasmineGlyph.FolderAdd -> {
                shape(3f to 19.5f, 3f to 6f, 9f to 6f, 11f to 8.5f, 20.5f to 8.5f,
                    20.5f to 19.5f, 3f to 19.5f)
                if (glyph == JasmineGlyph.FolderAdd) {
                    shape(12f to 11f, 12f to 17f)
                    shape(9f to 14f, 15f to 14f)
                } else {
                    shape(7f to 12f, 17f to 12f)
                    shape(7f to 16f, 17f to 16f)
                    drawCircle(color, 1.3f * scale, point(10f, 12f))
                    drawCircle(color, 1.3f * scale, point(14f, 16f))
                }
            }
            JasmineGlyph.Edit -> {
                shape(4f to 20f, 5f to 15f, 16.8f to 3.5f, 20.5f to 7.2f, 9f to 19f, 4f to 20f)
                shape(14.5f to 5.8f, 18.2f to 9.5f)
            }
            JasmineGlyph.Trash -> {
                shape(4f to 7f, 20f to 7f)
                shape(8.5f to 7f, 8.5f to 4f, 15.5f to 4f, 15.5f to 7f)
                shape(6f to 8f, 7f to 20f, 17f to 20f, 18f to 8f)
                shape(10f to 10f, 10f to 16.5f)
                shape(14f to 10f, 14f to 16.5f)
            }
            JasmineGlyph.FolderMove -> {
                shape(3f to 19f, 3f to 5f, 9f to 5f, 12f to 8f, 21f to 8f, 21f to 19f, 3f to 19f)
                shape(8f to 13.5f, 16f to 13.5f)
                shape(13f to 11f, 16f to 13.5f, 13f to 16f)
            }
            JasmineGlyph.BookTrash -> {
                shape(11f to 20f, 4f to 20f, 4f to 4f, 18f to 4f, 18f to 9f)
                shape(7.5f to 4f, 7.5f to 20f)
                shape(12f to 13f, 21f to 13f)
                shape(13.5f to 13f, 14f to 21f, 19f to 21f, 19.5f to 13f)
                shape(15.5f to 13f, 15.5f to 11f, 18f to 11f, 18f to 13f)
            }
            JasmineGlyph.ReadOffline -> {
                shape(12f to 7f, 8f to 5.5f, 3.5f to 5.5f, 3.5f to 18f, 8f to 18f, 12f to 19.5f,
                    16f to 18f, 20.5f to 18f, 20.5f to 5.5f, 16f to 5.5f, 12f to 7f, 12f to 19.5f)
            }
            JasmineGlyph.ChapterList -> {
                for (y in listOf(6f, 12f, 18f)) {
                    drawCircle(color, scale, point(5f, y))
                    shape(9f to y, 20f to y)
                }
            }
            JasmineGlyph.Account -> { circle(12f, 7.7f, 3.4f); box(5f, 13.5f, 14f, 6.5f, 3f) }
            JasmineGlyph.Network -> { shape(4f to 17f, 4f to 19f); shape(9f to 13f, 9f to 19f); shape(14f to 9f, 14f to 19f); shape(19f to 5f, 19f to 19f) }
            JasmineGlyph.CheckIn -> {
                box(3.5f, 5f, 17f, 15.5f)
                shape(7.5f to 3f, 7.5f to 7f)
                shape(16.5f to 3f, 16.5f to 7f)
                shape(4f to 9f, 20f to 9f)
                shape(8f to 14.5f, 11f to 17f, 16f to 12.5f)
            }
        }
    }
}

internal val mainNavigationRowHeight = 52.dp

@Composable
internal fun navigationBackdrop(height: Dp, surface: NavigationGlassBackdrop): Modifier {
    if (!canBlurBackdrop || height <= 0.dp) return Modifier
    val content = rememberGraphicsLayer()
    val backdrop = surface.layer
    val background = MaterialTheme.colorScheme.background
    return Modifier.drawWithCache {
        val top = (size.height - height.toPx()).roundToInt().coerceAtLeast(0)
        // Include the content above the bar so the blur does not end at a hard edge.
        val sampleTop = (top - 48.dp.roundToPx()).coerceAtLeast(0)
        surface.samplePadding = top - sampleTop
        val sampleSize = IntSize(size.width.roundToInt(), size.height.roundToInt() - sampleTop)
        val radius = 24.dp.toPx()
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
                backdrop.record(size = sampleSize) {
                    translate(top = -sampleTop.toFloat()) { drawLayer(content) }
                }
            }
        }
    }
}

private const val navigationWaveExpansionMillis = 520

private enum class NavigationWavePhase { Pressed, Released, Canceled }

private class NavigationWave(val tab: MainTab, val press: PressInteraction.Press) {
    val expansion = Animatable(0f)
    val opacity = Animatable(1f)
    var phase by mutableStateOf(NavigationWavePhase.Pressed)
}

@Composable
internal fun MainNavigation(
    selected: MainTab,
    enabled: Boolean,
    bottomInset: Dp,
    backdrop: NavigationGlassBackdrop,
    modifier: Modifier = Modifier,
    onSizeChanged: (IntSize) -> Unit,
    onSelect: (MainTab) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val nav = LocalJasmineColors.current.navigation
    val dividerColor = nav.divider
    val glassAlpha = if (canBlurBackdrop) nav.glassAlpha else 0.96f
    val glass = Brush.verticalGradient(
        listOf(colors.surface.copy(alpha = glassAlpha), colors.surfaceContainerLow.copy(alpha = glassAlpha + 0.04f)),
    )
    var glassCoordinates by remember { mutableStateOf<LayoutCoordinates?>(null) }
    var wave by remember { mutableStateOf<NavigationWave?>(null) }
    val activeWave = wave
    LaunchedEffect(activeWave) {
        if (activeWave != null) {
            val expansion = launch {
                activeWave.expansion.animateTo(1f, tween(navigationWaveExpansionMillis, easing = LinearEasing))
            }
            val phase = snapshotFlow { activeWave.phase }.first { it != NavigationWavePhase.Pressed }
            if (phase == NavigationWavePhase.Canceled) {
                expansion.cancel()
                activeWave.opacity.animateTo(0f, tween(70))
            } else {
                expansion.join()
            }
            if (wave === activeWave) wave = null
        }
    }
    Box(
        modifier.fillMaxWidth().onSizeChanged(onSizeChanged)
            .onGloballyPositioned { glassCoordinates = it }
            .clipToBounds().drawWithContent {
                if (canBlurBackdrop && backdrop.layer.size != IntSize.Zero) {
                    // Only composite the sampled strip inside the navigation bar.
                    translate(top = backdrop.offsetY) { drawLayer(backdrop.layer) }
                }
                drawContent()
            }.background(glass),
    ) {
        Column(Modifier.padding(bottom = bottomInset)) {
            HorizontalDivider(color = dividerColor)
            Row(Modifier.fillMaxWidth().selectableGroup().padding(horizontal = 6.dp)) {
                for (tab in MainTab.entries) {
                    val interaction = remember { MutableInteractionSource() }
                    LaunchedEffect(interaction) {
                        interaction.interactions.collect { event ->
                            when (event) {
                                is PressInteraction.Press -> wave = NavigationWave(tab, event)
                                is PressInteraction.Release -> wave?.takeIf { it.press === event.press }
                                    ?.phase = NavigationWavePhase.Released
                                is PressInteraction.Cancel -> wave?.takeIf { it.press === event.press }
                                    ?.phase = NavigationWavePhase.Canceled
                            }
                        }
                    }
                    val active = selected == tab
                    val tabColor = if (active) nav[tab].icon else nav.inactive
                    val glow = nav[tab].glow
                    Box(
                        Modifier.weight(1f).heightIn(min = mainNavigationRowHeight)
                            .selectable(active, interaction, indication = null, enabled = enabled, role = Role.Tab) { onSelect(tab) },
                        contentAlignment = Alignment.Center,
                    ) {
                        if (active) {
                            val spread = remember { Animatable(0f) }
                            LaunchedEffect(tab) {
                                spread.animateTo(1f, tween(800, easing = LinearEasing))
                            }
                            Box(Modifier.matchParentSize().drawWithCache {
                                val origin = Offset(size.width / 2f, size.height)
                                val radius = (size.width * 0.45f).coerceAtLeast(1f)
                                val height = minOf(radius, size.height)
                                fun wash(x: Float, y: Float, reach: Float, opacity: Float) =
                                    Brush.radialGradient(
                                        0f to glow.copy(alpha = opacity),
                                        nav.glowStop to glow.copy(alpha = opacity * nav.glowAlpha),
                                        1f to glow.copy(alpha = 0f),
                                        center = origin + Offset(x * radius, -y * radius),
                                        radius = radius * reach,
                                    )
                                val base = wash(0f, 0f, 1f, 0.23f)
                                val left = wash(-0.33f, 0.28f, 0.65f, 0.17f)
                                val right = wash(0.39f, 0.12f, 0.60f, 0.16f)
                                onDrawBehind {
                                    val t = spread.value
                                    if (t == 0f) return@onDrawBehind
                                    val reach = t * (2f - t)
                                    val swell = kotlin.math.sin(t * 2f * Math.PI).toFloat() * (1f - t)
                                    clipRect {
                                        scale(reach, reach * height / radius, origin) {
                                            drawRect(base, alpha = reach)
                                            scale(1f - 0.32f * swell, 1f + 0.38f * swell, origin) {
                                                drawRect(left, alpha = reach)
                                            }
                                            scale(1f + 0.23f * swell, 1f - 0.42f * swell, origin) {
                                                drawRect(right, alpha = reach)
                                            }
                                        }
                                    }
                                }
                            })
                        }
                        if (activeWave?.tab == tab) {
                            NavigationWaterRipple(
                                modifier = Modifier.matchParentSize(),
                                position = activeWave.press.pressPosition,
                                progress = { activeWave.expansion.value },
                                opacity = { activeWave.opacity.value },
                                backdrop = backdrop,
                                glass = glass,
                                glassCoordinates = glassCoordinates,
                                palette = nav,
                            )
                        }
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(3.dp),
                        ) {
                            Box(Modifier.height(26.dp), contentAlignment = Alignment.Center) {
                                JasmineIcon(tab.icon, Modifier.size(20.dp), color = tabColor)
                            }
                            Text(tab.label, color = tabColor, style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun JasmineTab(label: String, selected: Boolean, onClick: () -> Unit, enabled: Boolean = true) {
    val colors = MaterialTheme.colorScheme
    Box(
        Modifier.heightIn(min = 48.dp).selectable(selected, enabled = enabled, role = Role.Tab, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, Modifier.padding(horizontal = 10.dp), maxLines = 1,
            color = if (selected) colors.primary else colors.onSurfaceVariant,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = if (selected) FontWeight.Medium else FontWeight.Normal)
        if (selected) Box(Modifier.align(Alignment.BottomCenter).width(24.dp).height(3.dp)
            .background(colors.primary, RoundedCornerShape(1.dp)))
    }
}

private val discoverCategoryShape = RoundedCornerShape(8.dp)
internal val discoverCategorySpacing = 2.dp

@Composable
internal fun DiscoverCategoryTab(categoryId: String, label: String, selected: Boolean, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val interaction = remember { MutableInteractionSource() }
    val pressed = interaction.collectIsPressedAsState()
    val palette = LocalJasmineColors.current.gradient
    val gradients = palette.categories
    val (startColor, endColor) = gradients[Math.floorMod(categoryId.hashCode(), gradients.size)]
    val shade = (if (selected) 0.08f else 0f) + (if (pressed.value) 0.10f else 0f)
    val bringIntoView = remember { BringIntoViewRequester() }
    LaunchedEffect(selected) { if (selected) bringIntoView.bringIntoView() }
    Box(
        Modifier.heightIn(min = 48.dp).widthIn(min = 48.dp).bringIntoViewRequester(bringIntoView)
            .selectable(
                selected = selected,
                interactionSource = interaction,
                indication = null,
                role = Role.Tab,
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        JasmineGlass(
            shape = discoverCategoryShape,
            tint = lerp(startColor, palette.categoryPress, shade),
            gradientEnd = lerp(endColor, palette.categoryPress, shade),
        ) {
            Box(
                Modifier.heightIn(min = 34.dp).widthIn(min = 48.dp).padding(horizontal = 10.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    label, maxLines = 1,
                    color = if (selected) colors.onSurface else colors.onSurfaceVariant,
                    style = MaterialTheme.typography.labelLarge,
                )
            }
        }
    }
}

@Composable
internal fun JasmineRetryButton(label: String, enabled: Boolean = true, onRetry: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(8.dp)
    Box(
        Modifier.heightIn(min = 48.dp).widthIn(min = 48.dp)
            .semantics { contentDescription = "${label}加载失败，点击重试" }
            .clickable(interactionSource = null, indication = null, enabled = enabled, role = Role.Button, onClick = onRetry),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            Modifier.heightIn(min = 34.dp).background(colors.surfaceContainerHigh, shape).padding(horizontal = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            JasmineIcon(JasmineGlyph.Refresh, Modifier.size(16.dp), color = colors.onSurfaceVariant)
            Text(label, color = colors.onSurfaceVariant, style = MaterialTheme.typography.labelLarge)
        }
    }
}

@Composable
internal fun loadingHasWaited(millis: Long): Boolean {
    var ready by remember(millis) { mutableStateOf(millis == 0L) }
    LaunchedEffect(millis) {
        delay(millis)
        ready = true
    }
    return ready
}

@Composable
internal fun JasmineLoadingSurface(
    description: String,
    modifier: Modifier,
    delayMillis: Long = 150,
    draw: DrawScope.(Brush) -> Unit,
) {
    val ready = loadingHasWaited(delayMillis)
    val label = if (ready) Modifier.semantics {
        contentDescription = description
        liveRegion = LiveRegionMode.Polite
    } else Modifier
    val colors = MaterialTheme.colorScheme
    val phase = if (ready) rememberInfiniteTransition(label = "Loading sweep").animateFloat(
        initialValue = 0f, targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(1450, easing = LinearEasing)), label = "Sweep position",
    ) else null
    Canvas(modifier.then(label)) {
        if (phase != null && size.width > 0f) {
            val base = lerp(colors.onSurface, colors.surface, 0.85f)
            val highlight = lerp(base, colors.primary, 0.28f)
            val radius = size.width * 0.30f
            val center = (size.width + 2 * radius) * phase.value - radius
            val brush = Brush.horizontalGradient(listOf(base, highlight, base), center - radius, center + radius)
            draw(brush)
        }
    }
}

@Composable
internal fun JasmineLoadingDots(
    description: String,
    width: Dp = 28.dp,
    delayMillis: Long = 150,
) {
    val ready = loadingHasWaited(delayMillis)
    val dotColors = FixedColors.loading
    val phase = if (ready) rememberInfiniteTransition(label = "Loading dots").animateFloat(
        initialValue = 0f, targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(1000, easing = LinearEasing)), label = "Dot wave",
    ) else null
    val label = if (ready) Modifier.semantics {
        contentDescription = description
        liveRegion = LiveRegionMode.Polite
    } else Modifier
    Canvas(Modifier.size(width.coerceAtLeast(28.dp), 16.dp).then(label)) {
        val time = phase?.value ?: return@Canvas
        val radii = floatArrayOf(3f, 4f, 2.5f)
        val centers = floatArrayOf(3f, 14f, 24.5f)
        val start = (size.width - 27.dp.toPx()) / 2
        for (index in 0..2) {
            val beat = ((time - index * 0.15f + 1f) % 1f) / 0.55f
            val lift = if (beat <= 1f) kotlin.math.sin(beat * kotlin.math.PI).toFloat().coerceAtLeast(0f) else 0f
            drawCircle(dotColors[index].copy(alpha = 0.75f + lift * 0.25f), radii[index].dp.toPx(),
                Offset(start + centers[index].dp.toPx(), size.height / 2 - 3.dp.toPx() * lift))
        }
    }
}

@Composable
internal fun JasmineImageLoading(description: String) {
    val tint = MaterialTheme.colorScheme.onSurface
    val opacity = rememberInfiniteTransition(label = "Image placeholder").animateFloat(
        initialValue = 0.035f, targetValue = 0.075f,
        animationSpec = infiniteRepeatable(tween(900), RepeatMode.Reverse), label = "Placeholder opacity",
    )
    Canvas(Modifier.fillMaxSize().semantics { contentDescription = description }) {
        drawRect(tint, alpha = opacity.value)
    }
}

@Composable
internal fun JasmineWaitingContent(
    waiting: Boolean, description: String, modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val visible = waiting && loadingHasWaited(150)
    Box(modifier, contentAlignment = Alignment.Center) {
        Box(if (visible) Modifier.alpha(0f).clearAndSetSemantics {} else Modifier) { content() }
        if (visible) JasmineLoadingDots(description, delayMillis = 0)
    }
}

@Composable
internal fun JasmineActionLabel(label: String, waiting: Boolean, description: String) {
    JasmineWaitingContent(waiting, description) { Text(label) }
}

@Composable
internal fun JasmineRetryIcon(description: String, enabled: Boolean = true, onRetry: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Box(
        Modifier.size(48.dp).clickable(enabled = enabled, onClick = onRetry)
            .clearAndSetSemantics {
                contentDescription = description
                role = Role.Button
                if (enabled) onClick {
                    onRetry()
                    true
                } else disabled()
            },
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.size(34.dp).background(colors.surfaceContainerHigh, CircleShape), contentAlignment = Alignment.Center) {
            JasmineIcon(JasmineGlyph.Refresh, Modifier.size(18.dp), color = colors.onSurfaceVariant)
        }
    }
}

@Composable
internal fun DiscoverCategorySkeleton() {
    JasmineLoadingSurface("正在加载分类", Modifier.fillMaxWidth().height(48.dp)) { brush ->
        var x = 0f
        clipRect {
            for (width in listOf(52.dp, 64.dp, 78.dp, 56.dp)) {
                drawRoundRect(brush, Offset(x, 7.dp.toPx()), Size(width.toPx(), 34.dp.toPx()), CornerRadius(8.dp.toPx()))
                x += (width + discoverCategorySpacing).toPx()
            }
        }
    }
}

@Composable
internal fun DiscoverSearchButton(onSearch: () -> Unit) {
    val shape = RoundedCornerShape(10.dp)
    val interaction = remember { MutableInteractionSource() }
    val pressed = interaction.collectIsPressedAsState()
    val scale = animateFloatAsState(if (pressed.value) 0.96f else 1f, tween(130), label = "Search press")
    val sweep = remember { Animatable(1f) }
    LaunchedEffect(interaction) {
        interaction.interactions.filterIsInstance<PressInteraction.Press>().collectLatest {
            sweep.snapTo(0f)
            sweep.animateTo(1f, tween(250))
        }
    }
    val palette = LocalJasmineColors.current.gradient
    val edge = palette.searchEdge
    val fill = palette.searchFill
    Box(
        Modifier.size(48.dp).clip(shape).semantics(mergeDescendants = true) { contentDescription = "搜索" }
            .clickable(interactionSource = interaction, indication = null, role = Role.Button, onClick = onSearch),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier.size(36.dp).graphicsLayer { scaleX = scale.value; scaleY = scale.value }
                .background(fill, shape).border(1.dp, edge, shape).drawWithCache {
                    val inset = 1.dp.toPx()
                    val outline = Path().apply {
                        addRoundRect(RoundRect(
                            Rect(inset, inset, size.width - inset, size.height - inset),
                            CornerRadius(10.dp.toPx() - inset),
                        ))
                    }
                    val measure = PathMeasure().apply { setPath(outline, true) }
                    val segment = Path()
                    val glow = Stroke(2.dp.toPx(), cap = StrokeCap.Round)
                    onDrawWithContent {
                        drawContent()
                        val progress = sweep.value
                        if (progress < 1f) {
                            val start = progress * measure.length
                            val end = start + measure.length * 0.18f
                            segment.reset()
                            measure.getSegment(start, minOf(end, measure.length), segment)
                            if (end > measure.length) measure.getSegment(0f, end - measure.length, segment)
                            drawPath(segment, palette.searchGlow, alpha = 1f - progress, style = glow)
                        }
                    }
                },
            contentAlignment = Alignment.Center,
        ) {
            JasmineIcon(JasmineGlyph.Search, Modifier.size(20.dp), color = palette.searchIcon)
        }
    }
}

@Composable
internal fun BackIcon(onBack: () -> Unit) {
    IconButton(onClick = onBack, modifier = Modifier.semantics { contentDescription = "返回" }) {
        JasmineIcon(JasmineGlyph.Back, color = MaterialTheme.colorScheme.onSurface)
    }
}

@Composable
internal fun SettingsRow(title: String, detail: String, icon: JasmineGlyph, enabled: Boolean, waiting: String? = null,
    trailing: JasmineGlyph = JasmineGlyph.Next, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(onClick = onClick, enabled = enabled, modifier = Modifier.fillMaxWidth(), color = Color.Transparent) {
        Row(Modifier.heightIn(min = if (detail.isEmpty() && waiting == null) 48.dp else 64.dp).padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            JasmineIcon(icon, Modifier.size(22.dp), color = colors.onSurfaceVariant)
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                if (detail.isNotEmpty() && waiting == null) {
                    Text(detail, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                } else if (waiting != null) {
                    Box(Modifier.height(16.dp), contentAlignment = Alignment.CenterStart) {
                        JasmineLoadingDots(waiting, width = 38.dp)
                    }
                }
            }
            JasmineIcon(trailing, color = colors.onSurfaceVariant)
        }
    }
}

@Composable
internal fun SettingsGroup(title: String, content: @Composable () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(title, Modifier.padding(start = 12.dp).semantics { heading() },
            color = colors.onSurfaceVariant, style = MaterialTheme.typography.labelLarge)
        Surface(shape = RoundedCornerShape(14.dp), color = colors.surface) {
            Column { content() }
        }
    }
}

internal enum class CoverFormat(val width: Dp, val height: Dp, val radius: Dp) {
    Grid(Dp.Unspecified, Dp.Unspecified, 6.dp), Detail(83.dp, 117.dp, 6.dp), Small(40.dp, 51.dp, 3.dp)
}

@Composable
internal fun BookCover(
    albumId: String, gateway: Api, modifier: Modifier = Modifier, fadeIn: Boolean = false,
    format: CoverFormat = CoverFormat.Grid, size: IntSize = with(androidx.compose.ui.platform.LocalDensity.current) {
        IntSize(format.width.roundToPx(), format.height.roundToPx())
    }, returnedImage: Bitmap? = null, onImage: ((Bitmap?) -> Unit)? = null,
    placeholderColor: Color? = null, fadeInMillis: Int = 160, isScrolling: (() -> Boolean)? = null,
) {
    var attempt by remember(albumId, gateway, size) { mutableStateOf(0) }
    var failed by remember(albumId, gateway, size) { mutableStateOf(false) }
    val cached = remember(albumId, gateway, size) { returnedImage ?: gateway.cachedCover(albumId, size) }
    var image by remember(albumId, gateway, size) { mutableStateOf<Bitmap?>(cached) }
    val started = remember(albumId, gateway, size, attempt) { android.os.SystemClock.elapsedRealtime() }
    var timing by remember(albumId, gateway, size) { mutableStateOf<ImageTiming?>(null) }
    var showPlaceholder by remember(albumId, gateway, size) { mutableStateOf(false) }
    var fading by remember(albumId, gateway, size, fadeIn) { mutableStateOf(false) }
    val opacity = remember(albumId, gateway, size, fadeIn) { Animatable(0f) }
    DisposableEffect(onImage, image) {
        onImage?.invoke(image)
        onDispose { onImage?.invoke(null) }
    }
    LaunchedEffect(albumId, gateway, size, fadeIn, attempt) {
        if (image != null) return@LaunchedEffect
        try {
            showPlaceholder = true
            val loaded = gateway.cover(albumId, size)
            failed = loaded == null && albumId.isNotBlank()
            fading = loaded != null && !loaded.cached && fadeIn && isScrolling?.invoke() != true
            timing = loaded?.timing
            image = loaded?.bitmap
        } catch (canceled: CancellationException) {
            throw canceled
        } catch (_: Exception) {
            failed = true
        }
        if (fading) {
            opacity.animateTo(1f, tween(fadeInMillis)) {
                if (fading && isScrolling?.invoke() == true) fading = false
            }
            fading = false
        }
    }
    val shape = RoundedCornerShape(format.radius)
    val bounds = if (format == CoverFormat.Grid) modifier else modifier.size(format.width, format.height)
    Box(bounds.clip(shape).then(if (placeholderColor != null) Modifier.background(placeholderColor) else Modifier)) {
        if (failed) {
            Box(Modifier.matchParentSize().background(MaterialTheme.colorScheme.surfaceVariant),
                contentAlignment = Alignment.Center) {
                JasmineRetryIcon("封面加载失败，点击重试") { failed = false; attempt++ }
            }
        } else if (placeholderColor == null && ((showPlaceholder && image == null) || fading)) {
            Image(
                bitmap = LocalBookCoverPlaceholder.current.value,
                contentDescription = null,
                modifier = Modifier.matchParentSize(),
                contentScale = ContentScale.Crop,
            )
        }
        image?.let { bitmap ->
            Image(
                bitmap.asImageBitmap(),
                contentDescription = null,
                modifier = Modifier.matchParentSize()
                    .then(if (fading) Modifier.graphicsLayer { alpha = opacity.value } else Modifier)
                    .drawWithContent {
                        drawContent()
                        timing?.firstDraw(started, cover = true)
                    },
                contentScale = ContentScale.Crop,
            )
        }
    }
}
