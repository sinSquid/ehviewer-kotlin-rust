package app.jasmine.nativeclient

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

internal enum class LoginStatus(val label: String) {
    SignedOut("登录账号"),
    Checking("账号状态"),
    ReadFailed("登录信息读取失败"),
    OtherRoute("当前线路需要登录"),
    Authenticated("已登录"),
    Expired("登录已失效"),
    Unverified("登录状态待验证"),
}

internal class AccountSession private constructor(val uid: Long, val username: String, @Volatile var payload: JSONObject) {
    internal val validationLock = Any()
    internal var checkedRevision = -1L
    internal var checkedThrough = 0L
    internal var checkedFailure: ApiFailure? = null
    fun encode(): String = payload.toString()

    companion object {
        const val key = "account"

        fun decode(raw: String?): AccountSession? = raw?.let {
            runCatching {
                val json = JSONObject(it)
                val uid = json.getLong("uid")
                val username = json.getString("username")
                if (uid <= 0 || username.isBlank() || (json.optJSONObject("cookie_jar") == null && json.optString("cookies").isBlank())) null
                else AccountSession(uid, username, json)
            }.getOrNull()
        }
    }
}

@Composable
internal fun AccountDialog(
    session: AccountSession?,
    onClose: () -> Unit,
    login: suspend (String, String) -> Unit,
    logout: suspend () -> Unit,
    reauthenticate: Boolean = false,
) {
    var username by remember(session, reauthenticate) {
        mutableStateOf(if (reauthenticate) session?.username.orEmpty() else "")
    }
    var password by remember { mutableStateOf("") }
    var switching by remember(session, reauthenticate) { mutableStateOf(session == null || reauthenticate) }
    val toast = remember { JasmineToastState() }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val colors = MaterialTheme.colorScheme
    val canLogin = !busy && username.isNotBlank() && password.isNotEmpty()

    fun request(failureMessage: String, action: suspend () -> Unit) {
        if (busy) return
        busy = true
        scope.launch {
            try {
                action()
                password = ""
            } catch (canceled: CancellationException) {
                throw canceled
            } catch (_: Exception) {
                toast.show(failureMessage, ToastTone.Failure)
            } finally {
                busy = false
            }
        }
    }

    fun submit() {
        if (canLogin) request("登录失败，请检查账号、密码或网络。") { login(username, password) }
    }

    JasmineModal(
        layout = ModalLayout(width = ModalSize.Fraction(0.85f), maxWidth = null, contentPadding = PaddingValues(20.dp)),
        onDismissRequest = onClose,
        dismissEnabled = !busy,
        scrollBody = true,
        contentSpacing = 16.dp,
        header = {
            Text(if (switching) "账号登录" else "JM 账号", Modifier.semantics { heading() },
                fontSize = 18.sp, fontWeight = FontWeight.Medium)
        },
        overlay = { JasmineToastHost(toast, abovePanel = true) },
        footer = {
            Column(Modifier.fillMaxWidth().padding(top = 2.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                val button = Modifier.fillMaxWidth()
                if (switching) {
                    SettingsGlassButton("登录", busy, "正在登录", canLogin, button, accented = true, onClick = ::submit)
                    if (session != null) {
                        TextButton(enabled = !busy, onClick = {
                            username = ""
                            password = ""
                            switching = false
                        }) { Text("取消切换") }
                    }
                } else {
                    SettingsGlassButton("切换账号", false, "切换账号", !busy, button, accented = true) {
                        switching = true
                    }
                    TextButton(enabled = !busy, onClick = {
                        request("退出失败，请重试。") { logout() }
                    }) { Text("退出账号", color = if (busy) colors.onSurfaceVariant else colors.error) }
                }
            }
        },
    ) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (session != null) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    JasmineIcon(JasmineGlyph.Account, Modifier.size(18.dp), colors.onSurfaceVariant)
                    Text(session.username, fontSize = 16.sp, fontWeight = FontWeight.Medium,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            if (switching) {
                LoginField("用户名", username, { username = it }, !busy, false, ::submit)
                LoginField("密码", password, { password = it }, !busy, true, ::submit)
            }
        }
    }
}

@Composable
private fun LoginField(label: String, value: String, change: (String) -> Unit, enabled: Boolean,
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
