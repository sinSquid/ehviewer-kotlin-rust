package app.ehviewer.nativeclient

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.AbsoluteRoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.ModalBottomSheetProperties
import androidx.compose.material3.SheetValue
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import kotlinx.coroutines.launch

internal sealed interface ModalSize {
    data object Content : ModalSize
    data class Fraction(val value: Float) : ModalSize
    data class Fixed(val value: Dp) : ModalSize

    fun resolve(available: Dp): Dp? = when (this) {
        Content -> null
        is Fraction -> available * value.coerceIn(0f, 1f)
        is Fixed -> value.coerceAtLeast(0.dp)
    }
}

internal enum class ModalDirection { Center, Top, Bottom, Left, Right }

internal enum class ModalPosition(
    val alignment: Alignment,
    val direction: ModalDirection,
    val top: Boolean = false,
    val bottom: Boolean = false,
    val left: Boolean = false,
    val right: Boolean = false,
) {
    Center(Alignment.Center, ModalDirection.Center),
    Top(Alignment.TopCenter, ModalDirection.Top, top = true),
    Bottom(Alignment.BottomCenter, ModalDirection.Bottom, bottom = true),
    Left(AbsoluteAlignment.CenterLeft, ModalDirection.Left, left = true),
    Right(AbsoluteAlignment.CenterRight, ModalDirection.Right, right = true),
    TopLeft(AbsoluteAlignment.TopLeft, ModalDirection.Left, top = true, left = true),
    TopRight(AbsoluteAlignment.TopRight, ModalDirection.Right, top = true, right = true),
    BottomLeft(AbsoluteAlignment.BottomLeft, ModalDirection.Left, bottom = true, left = true),
    BottomRight(AbsoluteAlignment.BottomRight, ModalDirection.Right, bottom = true, right = true),
}

internal enum class ModalViewport { Window, SafeArea }

internal data class ModalLayout(
    val width: ModalSize = ModalSize.Fraction(0.93f),
    val height: ModalSize = ModalSize.Content,
    val maxWidth: Dp? = 480.dp,
    val maxHeight: ModalSize? = ModalSize.Fraction(0.88f),
    val position: ModalPosition = ModalPosition.Center,
    val enterFrom: ModalDirection = position.direction,
    val viewport: ModalViewport = ModalViewport.SafeArea,
    val keyboardOverlaysPanel: Boolean = false,
    val margins: PaddingValues = PaddingValues(0.dp),
    val contentPadding: PaddingValues = PaddingValues(0.dp),
)

internal data class ModalGlassStyle(
    val tint: Color? = null,
    val gradientEnd: Color? = null,
    val fillOpacity: Float? = 0.60f,
    val scrimOpacity: Float? = null,
    val blurRadius: Dp = 18.dp,
    val cornerRadius: Dp = 12.dp,
)

internal class JasmineModalBackdrop {
    private val active = mutableStateMapOf<Any, Dp>()
    val radius: Dp get() = active.values.maxOrNull() ?: 0.dp

    fun add(key: Any, radius: Dp) { active[key] = radius }
    fun remove(key: Any) { active.remove(key) }
}

internal val LocalJasmineModalBackdrop = staticCompositionLocalOf<JasmineModalBackdrop?> { null }

private fun ModalDirection.enter() = when (this) {
    ModalDirection.Center -> fadeIn(tween(160)) + scaleIn(tween(180), initialScale = 0.97f)
    ModalDirection.Top -> slideInVertically(tween(240)) { -it }
    ModalDirection.Bottom -> slideInVertically(tween(240)) { it }
    ModalDirection.Left -> slideInHorizontally(tween(240)) { -it }
    ModalDirection.Right -> slideInHorizontally(tween(240)) { it }
}

private fun ModalDirection.exit() = when (this) {
    ModalDirection.Center -> fadeOut(tween(140)) + scaleOut(tween(160), targetScale = 0.97f)
    ModalDirection.Top -> slideOutVertically(tween(200)) { -it }
    ModalDirection.Bottom -> slideOutVertically(tween(200)) { it }
    ModalDirection.Left -> slideOutHorizontally(tween(200)) { -it }
    ModalDirection.Right -> slideOutHorizontally(tween(200)) { it }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun JasmineModal(
    onDismissRequest: () -> Unit,
    visible: Boolean = true,
    layout: ModalLayout = ModalLayout(),
    glass: ModalGlassStyle = ModalGlassStyle(),
    dismissEnabled: Boolean = true,
    dismissOnBack: Boolean = true,
    dismissOnScrim: Boolean = true,
    dismissLabel: String? = null,
    draggable: Boolean = false,
    inWindow: Boolean = false,
    onStartHide: () -> Unit = {},
    scrollBody: Boolean = false,
    contentSpacing: Dp = 0.dp,
    header: (@Composable () -> Unit)? = null,
    footer: (@Composable (() -> Unit) -> Unit)? = null,
    overlay: (@Composable () -> Unit)? = null,
    content: (@Composable ColumnScope.(() -> Unit) -> Unit)? = null,
) {
    val colors = MaterialTheme.colorScheme
    val currentDismiss by rememberUpdatedState(onDismissRequest)
    val currentStartHide by rememberUpdatedState(onStartHide)
    val canDismiss by rememberUpdatedState(dismissEnabled)
    val sheetState = if (draggable) {
        rememberModalBottomSheetState(skipPartiallyExpanded = true, confirmValueChange = { value ->
            if (value == SheetValue.Hidden && canDismiss) currentStartHide()
            value != SheetValue.Hidden || canDismiss
        })
    } else null
    var closing by remember { mutableStateOf(false) }
    val transition = remember { MutableTransitionState(false) }
    transition.targetState = visible && !closing
    val bodyVisible = if (sheetState == null) !transition.isIdle || transition.currentState else visible
    val scope = rememberCoroutineScope()
    val requestClose: () -> Unit = {
        if (dismissEnabled && visible && !closing) {
            closing = true
            if (sheetState != null) {
                scope.launch {
                    sheetState.hide()
                    if (!sheetState.isVisible) currentDismiss() else closing = false
                }
            } else {
                currentStartHide()
            }
        }
    }
    LaunchedEffect(visible, closing, transition.isIdle, transition.currentState) {
        if (sheetState == null && visible && closing && transition.isIdle && !transition.currentState) {
            currentDismiss()
        }
        if (!visible && !bodyVisible) closing = false
    }
    if (!bodyVisible) return

    val backdrop = if(inWindow) null else LocalJasmineModalBackdrop.current
    val key = remember { Any() }
    DisposableEffect(backdrop, glass.blurRadius) {
        backdrop?.add(key, glass.blurRadius)
        onDispose { backdrop?.remove(key) }
    }
    val scrim = (glass.scrimOpacity ?: LocalJasmineColors.current.glass.scrimAlpha).coerceIn(0f, 1f)
    val panel: @Composable (Modifier) -> Unit = { modifier ->
        // Dialog and ModalBottomSheet draw outside the activity's content layer.
        val hidden = (sheetState != null || !inWindow) && LocalBackgroundShield.current
        JasmineModalSurface(if (hidden) modifier.alpha(0f) else modifier, layout, glass, scrollBody, contentSpacing, requestClose, header, footer, overlay, content)
    }
    if (sheetState != null) {
        ModalBottomSheet(
            onDismissRequest = { if (dismissEnabled) currentDismiss() },
            sheetState = sheetState,
            sheetMaxWidth = Dp.Unspecified,
            shape = RectangleShape,
            containerColor = Color.Transparent,
            scrimColor = FixedColors.black.copy(alpha = scrim),
            dragHandle = null,
            sheetGesturesEnabled = dismissEnabled,
            contentWindowInsets = {
                if (layout.viewport == ModalViewport.SafeArea) BottomSheetDefaults.windowInsets
                else WindowInsets(0, 0, 0, 0)
            },
            properties = ModalBottomSheetProperties(
                shouldDismissOnBackPress = dismissEnabled && dismissOnBack,
                shouldDismissOnClickOutside = dismissEnabled && dismissOnScrim,
            ),
        ) {
            BoxWithConstraints(Modifier.fillMaxWidth(), contentAlignment = layout.position.alignment) {
                panel(Modifier.padding(layout.margins).then(modalSizeModifier(layout, maxWidth, maxHeight)))
            }
        }
        return
    }

    val alpha by animateFloatAsState(if (transition.targetState) scrim else 0f, tween(180), label = "Modal scrim")
    val body: @Composable () -> Unit = {
        Box(Modifier.fillMaxSize()) {
            val description = if (dismissLabel != null) Modifier.semantics { contentDescription = dismissLabel }
                else Modifier.clearAndSetSemantics {}
            Box(
                Modifier.matchParentSize().background(FixedColors.black.copy(alpha = alpha))
                    .clickable(interactionSource = null, indication = null,
                        enabled = inWindow || dismissOnScrim && dismissEnabled,
                        onClick = { if (dismissOnScrim) requestClose() })
                    .then(description),
            )
            val insets = if (layout.viewport == ModalViewport.SafeArea) Modifier.windowInsetsPadding(WindowInsets.safeDrawing)
                else Modifier
            BoxWithConstraints(
                Modifier.fillMaxSize().then(insets).then(if (layout.keyboardOverlaysPanel) Modifier else Modifier.imePadding()).clipToBounds(),
                contentAlignment = layout.position.alignment,
            ) {
                AnimatedVisibility(
                    visibleState = transition,
                    modifier = Modifier.padding(layout.margins).then(modalSizeModifier(layout, maxWidth, maxHeight)),
                    enter = layout.enterFrom.enter(),
                    exit = layout.enterFrom.exit(),
                ) {
                    panel(Modifier)
                }
            }
            if (closing || !visible) {
                Box(Modifier.matchParentSize().pointerInput(Unit) {
                    awaitPointerEventScope {
                        while (true) awaitPointerEvent().changes.forEach { it.consume() }
                    }
                })
            }
        }
    }
    if (inWindow) {
        BackHandler { if (dismissOnBack) requestClose() }
        body()
    } else {
        Dialog(
            onDismissRequest = requestClose,
            properties = DialogProperties(
                dismissOnBackPress = dismissOnBack && dismissEnabled,
                dismissOnClickOutside = false,
                usePlatformDefaultWidth = false,
                decorFitsSystemWindows = false,
            ),
        ) {
            val window = (LocalView.current.parent as? DialogWindowProvider)?.window
            SideEffect {
                window?.setDimAmount(0f)
                if (layout.keyboardOverlaysPanel) {
                    window?.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING)
                }
            }
            body()
        }
    }
}

@Composable
private fun modalSizeModifier(layout: ModalLayout, width: Dp, height: Dp): Modifier {
    val direction = LocalLayoutDirection.current
    val widthLimit = (width - layout.margins.calculateLeftPadding(direction) -
        layout.margins.calculateRightPadding(direction)).coerceAtLeast(0.dp)
    val heightLimit = (height - layout.margins.calculateTopPadding() -
        layout.margins.calculateBottomPadding()).coerceAtLeast(0.dp)
    val maxWidth = minOf(widthLimit, layout.maxWidth ?: widthLimit)
    val maxHeight = minOf(heightLimit, layout.maxHeight?.resolve(height) ?: heightLimit)
    val requestedWidth = layout.width.resolve(width)
    val requestedHeight = layout.height.resolve(height)
    return (if (requestedWidth == null) Modifier.widthIn(max = maxWidth) else Modifier.width(minOf(requestedWidth, maxWidth)))
        .then(if (requestedHeight == null) Modifier.heightIn(max = maxHeight) else Modifier.height(minOf(requestedHeight, maxHeight)))
}

@Composable
private fun JasmineModalSurface(
    modifier: Modifier,
    layout: ModalLayout,
    glass: ModalGlassStyle,
    scrollBody: Boolean,
    contentSpacing: Dp,
    requestClose: () -> Unit,
    header: (@Composable () -> Unit)?,
    footer: (@Composable (() -> Unit) -> Unit)?,
    overlay: (@Composable () -> Unit)?,
    content: (@Composable ColumnScope.(() -> Unit) -> Unit)?,
) {
    val dock = layout.position
    val radius = glass.cornerRadius.coerceAtLeast(0.dp)
    val shape = AbsoluteRoundedCornerShape(
        topLeft = if (dock.top || dock.left) 0.dp else radius,
        topRight = if (dock.top || dock.right) 0.dp else radius,
        bottomLeft = if (dock.bottom || dock.left) 0.dp else radius,
        bottomRight = if (dock.bottom || dock.right) 0.dp else radius,
    )
    JasmineGlass(
        modifier, shape, dialog = true,
        tint = glass.tint ?: LocalJasmineColors.current.glass.panel,
        gradientEnd = glass.gradientEnd,
        fillOpacity = glass.fillOpacity?.coerceIn(0f, 1f),
    ) {
        Column(Modifier.padding(layout.contentPadding), verticalArrangement = Arrangement.spacedBy(contentSpacing)) {
            if (header != null) header()
            if (content != null) {
                val body = Modifier.weight(1f, fill = layout.height != ModalSize.Content).fillMaxWidth()
                Column(if (scrollBody) body.verticalScroll(rememberScrollState()) else body) { content(requestClose) }
            }
            if (footer != null) footer(requestClose)
        }
        if (overlay != null) overlay()
    }
}
