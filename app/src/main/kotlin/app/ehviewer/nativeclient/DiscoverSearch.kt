package app.ehviewer.nativeclient
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.rememberScrollState
import android.text.InputFilter
import android.util.TypedValue
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.KeyEvent
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import androidx.core.widget.doAfterTextChanged
import androidx.compose.foundation.interaction.FocusInteraction
import androidx.compose.runtime.key
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.graphics.toArgb
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ButtonDefaults
import androidx.compose.foundation.layout.widthIn
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.semantics.heading
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.layout.Spacer
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalView
import kotlin.math.roundToInt
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
@Composable
private fun SearchSubmitButton(enabled: Boolean, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val panel = LocalJasmineColors.current.gradient.searchPanel
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val start = panel.first
    val end = panel.second
    val strength = if (enabled) 0.90f else 0.32f
    val alpha = if (enabled) 0.86f else 0.68f
    val fill = Brush.linearGradient(
        listOf(
            lerp(colors.surface, start, strength).copy(alpha = alpha),
            lerp(colors.surface, end, strength).copy(alpha = alpha),
        ),
    )
    val shape = RoundedCornerShape(8.dp)
    Box(
        Modifier.padding(end = 6.dp).heightIn(min = 48.dp)
            .clickable(interactionSource = interaction, indication = null, enabled = enabled, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier.size(62.dp, 34.dp).clip(shape).background(fill)
                .border(1.dp, colors.outlineVariant.copy(alpha = if (enabled) 0.78f else 0.40f), shape),
            contentAlignment = Alignment.Center,
        ) {
            if (pressed && enabled) Box(Modifier.matchParentSize().padding(1.dp)
                .background(FixedColors.black.copy(alpha = 0.14f), RoundedCornerShape(7.dp)))
            Text("搜索", style = MaterialTheme.typography.labelLarge,
                color = if (enabled) colors.onSurface else colors.onSurfaceVariant.copy(alpha = 0.60f))
        }
    }
}

@Composable
internal fun SearchInput(value: String, onValueChange: (String) -> Unit, onSubmit: () -> Unit, canApply: Boolean = value.isNotBlank()) {
    val colors = MaterialTheme.colorScheme
    val interaction = remember { MutableInteractionSource() }
    val shape = RoundedCornerShape(12.dp)
    val labelInset = with(LocalDensity.current) { MaterialTheme.typography.bodySmall.lineHeight.toDp() / 2 }
    val fieldColors = OutlinedTextFieldDefaults.colors(
        focusedContainerColor = Color.Transparent,
        unfocusedContainerColor = Color.Transparent,
        focusedBorderColor = lerp(colors.outlineVariant, colors.primary, 0.18f).copy(alpha = 0.80f),
        unfocusedBorderColor = colors.outlineVariant.copy(alpha = 0.64f),
    )
    val textSizeSp = MaterialTheme.typography.bodyLarge.fontSize.value
    val glassColors = LocalJasmineColors.current.glass
    val change by rememberUpdatedState(onValueChange)
    val submit by rememberUpdatedState(onSubmit)
    Box(Modifier.fillMaxWidth().padding(top = labelInset).height(40.dp)) {
        OutlinedTextFieldDefaults.DecorationBox(
            value = value,
            innerTextField = {
                key(glassColors.handleStyle) {
                    AndroidView(
                        modifier = Modifier.fillMaxWidth().fillMaxHeight(),
                        factory = { context ->
                            val theme = glassColors.handleStyle
                            EditText(ContextThemeWrapper(context, theme), null, 0, R.style.JasmineSearchEditor).apply {
                                background = null
                                setPadding(0, 0, 0, 0)
                                setSingleLine(true)
                                isFocusableInTouchMode = true
                                gravity = Gravity.CENTER_VERTICAL or Gravity.START
                                contentDescription = "搜作品名或标签"
                                setTextSize(TypedValue.COMPLEX_UNIT_SP, textSizeSp)
                                setTextColor(colors.onSurface.toArgb())
                                highlightColor = colors.primary.copy(alpha = glassColors.selectionAlpha).toArgb()
                                filters = arrayOf(InputFilter.LengthFilter(200))
                                imeOptions = EditorInfo.IME_ACTION_SEARCH or EditorInfo.IME_FLAG_NO_EXTRACT_UI
                                setText(value)
                                setSelection(length())
                                doAfterTextChanged { change(it.toString()) }
                                var focus: FocusInteraction.Focus? = null
                                setOnFocusChangeListener { _, focused ->
                                    if (focused) {
                                        focus = FocusInteraction.Focus().also { interaction.tryEmit(it) }
                                    } else {
                                        focus?.let { interaction.tryEmit(FocusInteraction.Unfocus(it)) }
                                        focus = null
                                    }
                                }
                                setOnEditorActionListener { _, action, event ->
                                    val enter = event?.keyCode == KeyEvent.KEYCODE_ENTER
                                    if (action == EditorInfo.IME_ACTION_SEARCH || enter && event?.action == KeyEvent.ACTION_DOWN) submit()
                                    action == EditorInfo.IME_ACTION_SEARCH || enter
                                }
                            }
                        },
                        update = { editor ->
                            if (editor.text.toString() != value) {
                                val cursor = editor.selectionEnd
                                editor.setText(value)
                                editor.setSelection(cursor.coerceIn(0, editor.length()))
                            }
                        },
                    )
                }
            },
            enabled = true, singleLine = true, visualTransformation = VisualTransformation.None,
            interactionSource = interaction, label = { Text("搜作品名或标签") },
            trailingIcon = { SearchSubmitButton(enabled = canApply, onClick = onSubmit) },
            colors = fieldColors,
            contentPadding = PaddingValues(start = 12.dp, end = 6.dp),
            container = {
                OutlinedTextFieldDefaults.Container(true, false, interaction, colors = fieldColors, shape = shape,
                    focusedBorderThickness = 1.dp, unfocusedBorderThickness = 1.dp)
            },
        )
    }
}
