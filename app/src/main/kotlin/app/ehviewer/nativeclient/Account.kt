package app.ehviewer.nativeclient
import android.text.InputType
import android.text.method.PasswordTransformationMethod
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.material3.IconButton
import androidx.compose.runtime.key
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.widget.doAfterTextChanged
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.json.JSONObject
@Composable
internal fun LoginField(label: String, value: String, change: (String) -> Unit, enabled: Boolean,
    secret: Boolean, submit: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val glassColors = LocalJasmineColors.current.glass
    var focused by remember { mutableStateOf(false) }
    var revealed by remember { mutableStateOf(false) }
    val onSubmit by rememberUpdatedState(submit)
    val shape = RoundedCornerShape(8.dp)
    val border by animateColorAsState(
        if (focused) colors.primary.copy(alpha = glassColors.focusAlpha)
        else colors.onSurface.copy(alpha = glassColors.borderAlpha), tween(150), label = "Login border")
    val tint by animateColorAsState(if (focused) colors.primary else colors.onSurfaceVariant,
        tween(150), label = "Login icon")
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
        .background(glassColors.field, shape)
        .border(1.dp, border, shape).padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        JasmineIcon(if (secret) JasmineGlyph.Lock else JasmineGlyph.Account, Modifier.size(18.dp), tint)
        key(glassColors.handleStyle) {
            AndroidView(
                modifier = Modifier.weight(1f).padding(start = 10.dp).heightIn(min = 48.dp),
                factory = { context ->
                    val theme = glassColors.handleStyle
                    EditText(ContextThemeWrapper(context, theme), null, 0, R.style.JasmineSearchEditor).apply {
                        background = null
                        setPadding(0, 0, 0, 0)
                        isSaveEnabled = false
                        isFocusableInTouchMode = true
                        gravity = Gravity.CENTER_VERTICAL or Gravity.START
                        setSingleLine(true)
                        textSize = 15f
                        hint = label
                        inputType = InputType.TYPE_CLASS_TEXT or (if (secret) InputType.TYPE_TEXT_VARIATION_PASSWORD
                            else InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS)
                        imeOptions = (if (secret) EditorInfo.IME_ACTION_DONE else EditorInfo.IME_ACTION_NEXT) or
                            EditorInfo.IME_FLAG_NO_EXTRACT_UI
                        setOnFocusChangeListener { _, active -> focused = active }
                        doAfterTextChanged { change(it.toString()) }
                        if (secret) setOnEditorActionListener { _, action, _ ->
                            if (action == EditorInfo.IME_ACTION_DONE) onSubmit()
                            action == EditorInfo.IME_ACTION_DONE
                        }
                    }
                },
                update = { editor ->
                    editor.isEnabled = enabled
                    editor.setTextColor(colors.onSurface.toArgb())
                    editor.setHintTextColor(colors.onSurfaceVariant.toArgb())
                    if (editor.text.toString() != value) {
                        editor.setText(value)
                        editor.setSelection(editor.length())
                    }
                    if (secret && (editor.transformationMethod is PasswordTransformationMethod) == revealed) {
                        val start = editor.selectionStart.coerceAtLeast(0)
                        val end = editor.selectionEnd.coerceAtLeast(0)
                        editor.transformationMethod = if (revealed) null else PasswordTransformationMethod.getInstance()
                        editor.setSelection(start, end)
                    }
                },
            )
        }
        Box(Modifier.size(48.dp)) {
            if (secret || value.isNotEmpty()) {
                val action = when {
                    !secret -> "清空用户名"
                    revealed -> "隐藏密码"
                    else -> "显示密码"
                }
                IconButton(enabled = enabled, onClick = { if (secret) revealed = !revealed else change("") },
                    modifier = Modifier.semantics { contentDescription = action }) {
                    JasmineIcon(when {
                        !secret -> JasmineGlyph.Close
                        revealed -> JasmineGlyph.EyeOff
                        else -> JasmineGlyph.Eye
                    }, Modifier.size(18.dp), tint)
                }
            }
        }
    }
}
