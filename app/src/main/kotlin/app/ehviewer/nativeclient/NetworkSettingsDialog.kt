package app.ehviewer.nativeclient

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun NetworkSettingsDialog(
    current: NetworkSettings,
    close: () -> Unit,
    saved: (NetworkSettings) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val focus = LocalFocusManager.current
    val scope = rememberCoroutineScope()
    var mode by remember { mutableStateOf(current.mode) }
    var address by remember { mutableStateOf(current.address) }
    var seconds by remember { mutableStateOf(TextFieldValue(current.timeout)) }
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val value = seconds.text.toIntOrNull()
    val valid = value in 5..90
    val custom = mode == ProxyMode.Custom
    val canSave = valid && (!custom || address.isNotBlank())
    val done = KeyboardActions(onDone = { focus.clearFocus() })

    JasmineDialog("代理与超时", close, settingsWidth = true, scrollable = true,
        dismissEnabled = !saving, actions = { dismiss ->
            TextButton(enabled = !saving, contentPadding = PaddingValues(horizontal = 4.dp), onClick = {
                focus.clearFocus()
                mode = ProxyMode.System
                address = ""
                seconds = TextFieldValue("18")
                error = null
            }) { Text("恢复默认", color = colors.onSurfaceVariant) }
            Spacer(Modifier.weight(1f))
            TextButton(enabled = !saving, onClick = dismiss) { Text("取消") }
            SettingsGlassButton("保存", saving, "正在保存网络设置", canSave,
                Modifier.width(80.dp), accented = true) {
                focus.clearFocus()
                val next = NetworkSettings(mode, address.trim(), value.toString())
                saving = true
                scope.launch {
                    try {
                        NetworkSettingsManager.save(next)
                        saved(next)
                    } catch (e: CancellationException) { throw e }
                    catch (_: Exception) { error = "保存失败，请检查代理地址和端口" }
                    finally { saving = false }
                }
            }
        }) {
        PreferenceSelect("代理模式", ProxyMode.entries.map { it to it.label }, mode, !saving) {
            focus.clearFocus()
            mode = it
            error = null
        }
        AnimatedVisibility(visible = custom) {
            BasicTextField(address, { address = it; error = null }, enabled = !saving, singleLine = true,
                textStyle = MaterialTheme.typography.bodyMedium.copy(color = colors.onSurface),
                cursorBrush = SolidColor(colors.primary),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Done),
                keyboardActions = done,
                modifier = Modifier.fillMaxWidth().semantics { contentDescription = "代理地址" },
                decorationBox = { input ->
                    Box(Modifier.fillMaxWidth().heightIn(min = 48.dp)
                        .background(LocalJasmineColors.current.glass.field, MaterialTheme.shapes.small)
                        .padding(horizontal = 12.dp), contentAlignment = Alignment.CenterStart) {
                        if (address.isEmpty()) Text("代理地址，如 http://主机:端口",
                            color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
                        input()
                    }
                })
        }
        Row(Modifier.fillMaxWidth().padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("请求超时", Modifier.weight(1f))
            val tint = if (valid) colors.primary else colors.error
            BasicTextField(seconds, { next ->
                if (next.text.length <= 2 && next.text.all { it in '0'..'9' }) {
                    seconds = next
                    error = null
                }
            }, enabled = !saving, singleLine = true,
                modifier = Modifier.width(84.dp).heightIn(min = 48.dp)
                    .semantics { contentDescription = "超时秒数" }
                    .onFocusChanged { if (it.isFocused) seconds = seconds.copy(selection = TextRange(0, seconds.text.length)) },
                textStyle = MaterialTheme.typography.titleMedium.copy(color = tint),
                cursorBrush = SolidColor(tint),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done),
                keyboardActions = done,
                decorationBox = { input ->
                    Box(contentAlignment = Alignment.Center) {
                        Row(Modifier.fillMaxWidth().background(tint.copy(alpha = .1f), MaterialTheme.shapes.small)
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                            horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.widthIn(min = 18.dp)) { input() }
                            Text(" 秒", color = tint, style = MaterialTheme.typography.labelLarge)
                        }
                    }
                })
        }
        Column(Modifier.fillMaxWidth().padding(horizontal = 4.dp)) {
            Slider(value = (value ?: 5).coerceIn(5, 90).toFloat(), valueRange = 5f..90f,
                enabled = !saving, modifier = Modifier.fillMaxWidth().semantics { contentDescription = "请求超时（秒）" },
                steps = 84,
                thumb = { Box(Modifier.size(16.dp).background(colors.primary, CircleShape)) },
                track = { slider ->
                    Box(Modifier.fillMaxWidth().height(4.dp).background(colors.outlineVariant, CircleShape)) {
                        Box(Modifier.fillMaxWidth((slider.value - 5f) / 85f).fillMaxHeight()
                            .background(colors.primary, CircleShape))
                    }
                },
                onValueChange = {
                    focus.clearFocus()
                    seconds = TextFieldValue(it.roundToInt().toString())
                    error = null
                })
            Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("5 秒", style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
                Text("90 秒", style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
            }
        }
        val message = when {
            !valid -> "超时应为 5 到 90 秒"
            else -> error
        }
        if (message != null) Text(message, color = colors.error, style = MaterialTheme.typography.bodySmall)
    }
}
