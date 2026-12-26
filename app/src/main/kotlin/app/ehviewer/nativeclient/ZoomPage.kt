package app.ehviewer.nativeclient

import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Rect
import android.util.Log
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.foundation.lazy.LazyListState
import kotlinx.coroutines.flow.collectLatest
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt

private data class Tile(val source: IntRect, val image: ImageBitmap)

private data class ImageTransform(val scale: Float, val topLeft: Offset)

internal class ReaderZoom(
    val page: ReaderPage,
    val index: Int,
    val viewport: IntSize,
    private val initialScale: Float,
    initialOrigin: Offset,
) {
    private var transform by mutableStateOf(ImageTransform(initialScale, initialOrigin))
    val scale: Float get() = transform.scale
    val topLeft: Offset get() = transform.topLeft

    fun snapshot() = floatArrayOf(scale / initialScale,
        (viewport.width / 2f - topLeft.x) / (page.width * scale),
        (viewport.height / 2f - topLeft.y) / (page.height * scale))

    companion object {
        fun restore(page: ReaderPage, index: Int, size: IntSize, width: Int, saved: FloatArray): ReaderZoom {
            val base = minOf(width.toFloat() / page.width, size.height.toFloat() / page.height)
            val scale = base * saved[0]
            val origin = Offset(size.width / 2f - page.width * scale * saved[1],
                size.height / 2f - page.height * scale * saved[2])
            return ReaderZoom(page, index, size, base, origin).also {
                it.transform = ImageTransform(scale, origin)
                it.apply(Offset.Zero, Offset.Zero, 1f)
            }
        }
    }

    fun resized(size: IntSize, fit: Boolean): ReaderZoom {
        if (size == viewport || size.height <= 0) return this
        val base = if (fit) minOf(size.width.toFloat() / page.width, size.height.toFloat() / page.height)
            else size.width.toFloat() / page.width
        val center = Offset(size.width / 2f, size.height / 2f)
        val oldCenter = Offset(viewport.width / 2f, viewport.height / 2f)
        val origin = center + (topLeft - oldCenter) * (base / initialScale)
        return ReaderZoom(page, index, size, base, origin).also {
            it.transform = ImageTransform(scale * base / initialScale, origin)
            it.apply(center, Offset.Zero, 1f)
        }
    }

    fun refreshed(next: ReaderPage, nextIndex: Int): ReaderZoom {
        val ratio = minOf(page.width.toFloat() / next.width, page.height.toFloat() / next.height)
        val replacement = ReaderZoom(next, nextIndex, viewport, initialScale * ratio, topLeft)
        replacement.transform = ImageTransform(scale * ratio, topLeft)
        replacement.apply(Offset(viewport.width / 2f, viewport.height / 2f), Offset.Zero, 1f)
        return replacement
    }

    fun apply(anchor: Offset, pan: Offset, factor: Float): Boolean {
        val next = (scale * factor).coerceIn(initialScale, initialScale * 8f)
        if (next <= initialScale * 1.001f) return false
        val origin = anchor + (topLeft - anchor) * (next / scale) + pan
        fun constrain(position: Float, imageSize: Float, available: Int): Float =
            if (imageSize <= available) (available - imageSize) / 2f
            else position.coerceIn(available - imageSize, 0f)
        transform = ImageTransform(next, Offset(
            constrain(origin.x, page.width * next, viewport.width),
            constrain(origin.y, page.height * next, viewport.height),
        ))
        return true
    }
}

// One finger still belongs to the surrounding Compose list or pager.
internal fun Modifier.readerPinch(key: Any, onPinch: (Offset, Offset, Float) -> Unit): Modifier =
    pointerInput(key) {
        awaitEachGesture {
            awaitFirstDown(requireUnconsumed = false)
            var pinching = false
            do {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                val fingers = event.changes.count { it.pressed }
                if (fingers >= 2) pinching = true
                if (pinching) {
                    val factor = event.calculateZoom()
                    val anchor = event.calculateCentroid(useCurrent = false)
                    if (fingers >= 2 && anchor != Offset.Unspecified) {
                        onPinch(anchor, event.calculatePan(), factor)
                    }
                    event.changes.forEach { it.consume() }
                }
            } while (event.changes.any { it.pressed })
        }
    }

@Composable
internal fun ZoomedReaderPage(
    zoom: ReaderZoom,
    modifier: Modifier,
    onTap: (Offset) -> Unit,
    doubleTap: Boolean, pinch: Boolean, enabled: Boolean, onReset: () -> Unit,
) {
    val page = zoom.page
    val scale = zoom.scale
    val topLeft = zoom.topLeft
    val width = zoom.viewport.width
    val height = zoom.viewport.height
    val crop = IntRect(
        floor(-topLeft.x / scale).toInt().coerceIn(0, page.width),
        floor(-topLeft.y / scale).toInt().coerceIn(0, page.height),
        ceil((width - topLeft.x) / scale).toInt().coerceIn(0, page.width),
        ceil((height - topLeft.y) / scale).toInt().coerceIn(0, page.height),
    )
    val tile by produceState<Tile?>(null, page.file, crop) {
        if (crop.width > 0 && crop.height > 0) {
            delay(130)
            value = decodeTile(page.file, crop)
        }
    }
    val preview = remember(page.bitmap) { page.bitmap.asImageBitmap() }
    Canvas(
        modifier.clipToBounds()
            .pointerInput(zoom, doubleTap, enabled) {
                if (enabled) detectTapGestures(onTap = onTap, onDoubleTap = if (doubleTap) ({ onReset() }) else null)
            }
            .pointerInput(zoom, pinch, enabled) {
                if (!enabled) return@pointerInput
                if (pinch) detectTransformGestures { anchor, pan, factor, _ ->
                    if (!zoom.apply(anchor, pan, factor)) onReset()
                } else detectDragGestures { change, delta -> zoom.apply(change.position, delta, 1f) }
            },
    ) {
        scaledImage(preview, topLeft, page.width * scale, page.height * scale)
        tile?.let { region ->
            val source = region.source
            scaledImage(region.image, topLeft + Offset(source.left * scale, source.top * scale),
                source.width * scale, source.height * scale)
        }
    }
}

// The strip scales its cross axis in a graphics layer. Decode only the exposed
// source rectangle after the gesture settles, keeping the base bitmap in place.
@Composable
internal fun Modifier.stripDetail(
    page: ReaderPage, list: LazyListState, index: Int, vertical: Boolean,
    reverse: Boolean, scale: Float, pan: Float, crossSize: Int, inset: Int,
): Modifier {
    if (page.bitmap.width >= page.width && page.bitmap.height >= page.height) return this
    val tile = produceState<Tile?>(null, page, list, Triple(scale, pan, crossSize)) {
        snapshotFlow {
            val layout = list.layoutInfo
            val item = layout.visibleItemsInfo.firstOrNull { it.index == index } ?: return@snapshotFlow null
            val start = if (reverse) layout.viewportEndOffset - item.offset - item.size else item.offset
            val length = item.size - if (vertical) 0 else 2 * inset
            val cross = crossSize * scale
            if (length <= 0 || cross <= 0f) return@snapshotFlow null
            val alongStart = start + if (vertical) 0 else inset
            val a = (-alongStart.toFloat() / length).coerceIn(0f, 1f)
            val b = ((layout.viewportEndOffset - alongStart).toFloat() / length).coerceIn(0f, 1f)
            val c = ((cross / 2 - crossSize / 2f - pan) / cross).coerceIn(0f, 1f)
            val d = ((cross / 2 + crossSize / 2f - pan) / cross).coerceIn(0f, 1f)
            if (vertical) IntRect(floor(c * page.width).toInt(), floor(a * page.height).toInt(),
                ceil(d * page.width).toInt(), ceil(b * page.height).toInt())
            else IntRect(floor(a * page.width).toInt(), floor(c * page.height).toInt(),
                ceil(b * page.width).toInt(), ceil(d * page.height).toInt())
        }.collectLatest { crop ->
            if (crop == null || crop.width <= 0 || crop.height <= 0) return@collectLatest
            delay(130)
            value = decodeTile(page.file, crop)
        }
    }
    return drawWithContent {
        drawContent()
        val detail = tile.value ?: return@drawWithContent
        val source = detail.source
        val sx = size.width / page.width
        val sy = size.height / page.height
        scaledImage(detail.image, Offset(source.left * sx, source.top * sy), source.width * sx, source.height * sy)
    }
}

private fun DrawScope.scaledImage(image: ImageBitmap, origin: Offset, width: Float, height: Float) {
    drawImage(
        image,
        dstOffset = IntOffset(origin.x.roundToInt(), origin.y.roundToInt()),
        dstSize = IntSize(width.roundToInt().coerceAtLeast(1), height.roundToInt().coerceAtLeast(1)),
    )
}

@Suppress("DEPRECATION")
private suspend fun decodeTile(file: PageSource, crop: IntRect): Tile? = withContext(Dispatchers.IO) {
    try {
        val decoder = file.inputStream().use { BitmapRegionDecoder.newInstance(it, false) } ?: return@withContext null
        try {
            var sample = 1
            while (crop.width / sample > 2048 || crop.height / sample > 2048 ||
                (crop.width / sample).toLong() * (crop.height / sample) > 2_097_152
            ) sample *= 2
            val bitmap = decoder.decodeRegion(
                Rect(crop.left, crop.top, crop.right, crop.bottom),
                BitmapFactory.Options().apply { inSampleSize = sample },
            ) ?: return@withContext null
            if (BuildConfig.DEBUG) Log.d("JasmineReader", "Tile ready ${bitmap.width} × ${bitmap.height}")
            Tile(crop, bitmap.asImageBitmap())
        } finally {
            decoder.recycle()
        }
    } catch (_: IOException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    }
}

internal data class ReaderPage(
    val file: PageSource, val bitmap: android.graphics.Bitmap, val width: Int, val height: Int,
    val timing: ImageTiming? = null,
)
