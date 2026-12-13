package app.ehviewer.nativeclient

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import kotlinx.coroutines.delay

internal enum class ToastTone { Info, Success, Failure }

internal class JasmineToastState {
    internal class Message(val text: String, val tone: ToastTone, val undo: (() -> Unit)?)

    internal var message by mutableStateOf<Message?>(null)
        private set

    fun show(text: String, tone: ToastTone = ToastTone.Info, undo: (() -> Unit)? = null) {
        message = Message(text, tone, undo)
    }

    internal fun dismiss(item: Message) {
        if (message === item) message = null
    }
}

@Composable
internal fun JasmineToastHost(state: JasmineToastState, abovePanel: Boolean = false) {
    val message = state.message ?: return
    val colors = MaterialTheme.colorScheme
    val status = LocalJasmineColors.current.status
    val accent = when (message.tone) {
        ToastTone.Info -> colors.primary
        ToastTone.Success -> status.success
        ToastTone.Failure -> status.failure
    }
    val glyph = when (message.tone) {
        ToastTone.Info -> JasmineGlyph.Info
        ToastTone.Success -> JasmineGlyph.Check
        ToastTone.Failure -> JasmineGlyph.Close
    }
    val entrance = remember(message) { Animatable(0f) }
    LaunchedEffect(message) {
        entrance.animateTo(1f, tween(140))
        delay(if (message.undo != null) 6000 else if (message.tone == ToastTone.Failure) 3000 else 2000)
        state.dismiss(message)
    }

    val density = LocalDensity.current
    val margin = with(density) { 12.dp.roundToPx() }
    val topInset = WindowInsets.safeDrawing.getTop(density)
    val bottomInset = maxOf(WindowInsets.safeDrawing.getBottom(density), WindowInsets.ime.getBottom(density))
    val position = remember(abovePanel, margin, topInset, bottomInset) {
        object : PopupPositionProvider {
            override fun calculatePosition(
                anchorBounds: IntRect, windowSize: IntSize,
                layoutDirection: LayoutDirection, popupContentSize: IntSize,
            ): IntOffset {
                val bottom = windowSize.height - bottomInset - margin
                val target = if (abovePanel) minOf(anchorBounds.top - margin, bottom) else bottom
                return IntOffset(
                    (windowSize.width - popupContentSize.width) / 2,
                    (target - popupContentSize.height).coerceAtLeast(topInset + margin),
                )
            }
        }
    }
    Popup(
        popupPositionProvider = position,
        properties = PopupProperties(focusable = false, dismissOnBackPress = false, dismissOnClickOutside = false),
    ) {
        Surface(
            modifier = Modifier.padding(horizontal = 16.dp).widthIn(max = 340.dp)
                .graphicsLayer {
                    alpha = entrance.value
                    translationY = (1f - entrance.value) * 6.dp.toPx()
                }
                .semantics { liveRegion = LiveRegionMode.Polite },
            shape = RoundedCornerShape(12.dp),
            color = colors.surfaceContainerHighest.copy(alpha = 0.96f),
            contentColor = colors.onSurface,
            border = BorderStroke(1.dp, accent.copy(alpha = 0.35f)),
        ) {
            Row(
                Modifier.padding(horizontal = 13.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                JasmineIcon(glyph, Modifier.size(18.dp), color = accent)
                Text(message.text, Modifier.weight(1f, fill = false), style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                message.undo?.let { undo ->
                    androidx.compose.material3.TextButton(onClick = {
                        if (state.message === message) { state.dismiss(message); undo() }
                    }) { Text("撤销") }
                }
            }
        }
    }
}
