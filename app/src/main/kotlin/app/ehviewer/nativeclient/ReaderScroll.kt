package app.ehviewer.nativeclient

import android.util.Log
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput

internal fun LazyListState.pageFraction(): Float {
    val size = layoutInfo.visibleItemsInfo.firstOrNull { it.index == firstVisibleItemIndex }?.size ?: return 0f
    return (firstVisibleItemScrollOffset.toFloat() / size.coerceAtLeast(1)).coerceIn(0f, 1f)
}

private const val traceTag = "ReaderScroll"

internal fun LazyListState.traceScroll(event: String) {
    if (!BuildConfig.DEBUG) return
    val sizes = layoutInfo.visibleItemsInfo.joinToString(",") { "${it.index + 1}=${it.size}" }
    Log.d(traceTag, "$event page=${firstVisibleItemIndex + 1} offset=$firstVisibleItemScrollOffset " +
        "sizes=[$sizes] forward=$canScrollForward")
}

@Composable
internal fun Modifier.traceReaderScroll(list: LazyListState): Modifier {
    LaunchedEffect(list) {
        snapshotFlow { list.layoutInfo }.collect { list.traceScroll("layout") }
    }
    return pointerInput(list) {
        awaitEachGesture {
            awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            do {
                val event = awaitPointerEvent(PointerEventPass.Initial)
            } while (event.changes.any { it.pressed })
            list.traceScroll("release")
        }
    }
}
