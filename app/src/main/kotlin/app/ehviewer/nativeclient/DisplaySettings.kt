package app.ehviewer.nativeclient
import androidx.compose.runtime.staticCompositionLocalOf

import androidx.compose.foundation.background
import androidx.compose.foundation.Canvas
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.foundation.border
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Slider
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import kotlin.math.roundToInt
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.compose.material3.MaterialTheme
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
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import androidx.compose.runtime.DisposableEffect
import android.content.SharedPreferences
import kotlinx.coroutines.launch
import org.json.JSONObject

internal enum class ReaderLayout(val label: String) {
    Scroll("连续滚动"), Gallery("单页画廊"), ZoomScroll("自由缩放滚动"),
}

internal enum class ReaderDirection(val label: String) {
    Vertical("从上往下"), LeftToRight("从左往右"), RightToLeft("从右往左"),
}

internal enum class AppTheme(val label: String) { Auto("跟随系统"), Light("浅色"), Dark("深色") }

internal enum class ReaderBackground(val label: String, val color: Color) {
    Black("纯黑", FixedColors.black), Gray("深灰", FixedColors.readerGray),
    Light("浅灰", FixedColors.readerLight), Warm("暖白", FixedColors.readerWarm),
}

internal data class DisplaySettings(
    val theme: AppTheme = AppTheme.Auto,
    val layout: ReaderLayout = ReaderLayout.Scroll,
    val direction: ReaderDirection = ReaderDirection.Vertical,
    val startupImage: String? = null,
    val showPageNumber: Boolean = true,
    val original: Boolean = false,
    val immersive: Boolean = true,
    val doubleTap: Boolean = true,
    val pinch: Boolean = true,
    val preloadCount: Int = 8,
    val preloadConcurrency: Int = 0,
    val fixedMargin: Boolean = false,
    val marginPercent: Int = 0,
    val marginDp: Int = 0,
    val backdrop: ReaderBackground = ReaderBackground.Gray,
) {
    fun encode(): String = JSONObject().put("theme", theme.name).put("layout", layout.name)
        .put("direction", direction.name).put("startup", startupImage).put("showPageNumber", showPageNumber)
        .put("doubleTap", doubleTap).put("pinch", pinch)
        .put("fixedMargin", fixedMargin).put("marginPercent", marginPercent)
        .put("marginDp", marginDp).put("backdrop", backdrop.name)
        .put("preloadCount", preloadCount).put("preloadConcurrency", preloadConcurrency).toString()

    companion object {
        val concurrencyOptions = listOf(0, 2, 3, 4, 6, 8)
        val preloadOptions = listOf(2, 4, 8, 12, 16)
        const val key = "display"
        fun decode(raw: String?): DisplaySettings = runCatching {
            fromJson(JSONObject(raw ?: "{}"))
        }.getOrDefault(DisplaySettings())

        fun fromJson(json: JSONObject) =
            DisplaySettings(
                AppTheme.entries.firstOrNull { it.name == json.optString("theme") } ?: AppTheme.Auto,
                if (json.optString("layout") == "Spread") ReaderLayout.Gallery else ReaderLayout.entries.firstOrNull { it.name == json.optString("layout") } ?: ReaderLayout.Scroll,
                ReaderDirection.entries.firstOrNull { it.name == json.optString("direction") } ?: ReaderDirection.Vertical,
                json.optString("startup").takeIf { it.isNotBlank() },
                json.optBoolean("showPageNumber", true),
                doubleTap = json.optBoolean("doubleTap", true),
                pinch = json.optBoolean("pinch", true),
                preloadCount = json.optInt("preloadCount").takeIf { it in preloadOptions } ?: 8,
                preloadConcurrency = json.optInt("preloadConcurrency").takeIf { it in concurrencyOptions } ?: 0,
                fixedMargin = json.optBoolean("fixedMargin", false),
                marginPercent = json.optInt("marginPercent", 0).coerceIn(-3, 10),
                marginDp = json.optInt("marginDp", 0).coerceIn(-6, 40) / 2 * 2,
                backdrop = ReaderBackground.entries.firstOrNull { it.name == json.optString("backdrop") } ?: ReaderBackground.Gray,
            )
    }
}

// Keep the three legacy top-level fields separate from the appearance JSON.
internal fun DisplaySettings.readingBackup() = JSONObject()
    .put("appearance", encode()).put("mode", mode())
    .put("original", original).put("immersive", immersive)

internal fun DisplaySettings.withReadingFields(fields: JSONObject): DisplaySettings {
    val direction = when (fields.optInt("mode", mode())) {
        0 -> ReaderDirection.LeftToRight
        1 -> ReaderDirection.RightToLeft
        else -> ReaderDirection.Vertical
    }
    return copy(direction = direction, original = fields.optBoolean("original", original),
        immersive = fields.optBoolean("immersive", immersive))
}

internal fun DisplaySettings.persist(prefs: SharedPreferences) {
    prefs.edit().putString("appearance", encode()).putInt("mode", mode())
        .putBoolean("original", original).putBoolean("immersive", immersive).apply()
}

@Composable
internal fun rememberDisplayChange(prefs: SharedPreferences): (DisplaySettings) -> Unit {
    val state = LocalDisplay.current
    val scope = rememberCoroutineScope()
    var pending by remember { mutableStateOf<Job?>(null) }
    DisposableEffect(prefs) {
        onDispose {
            pending?.cancel()
            if (pending != null) state.value.persist(prefs)
        }
    }
    return { next ->
        val previous = state.value
        state.value = next
        pending?.cancel()
        pending = null
        if (previous.marginDp != next.marginDp || previous.marginPercent != next.marginPercent) {
            pending = scope.launch {
                delay(250)
                state.value.persist(prefs)
                pending = null
            }
        } else next.persist(prefs)
    }
}

@Composable
internal fun DisplaySettingsDialog(prefs: SharedPreferences, close: () -> Unit) {
    val option = LocalDisplay.current.value
    val change = rememberDisplayChange(prefs)
    JasmineDialog(
        title = "应用与阅读设置", onDismissRequest = close, settingsWidth = true,
        maxHeight = ModalSize.Fraction(0.80f), scrollable = true,
        actions = { dismiss -> TextButton(onClick = dismiss) { Text("关闭") } },
    ) {
        Text("应用外观", style = MaterialTheme.typography.labelLarge)
        PreferenceSelect("主题", AppTheme.entries.map { it to it.label }, option.theme, true) {
            change(option.copy(theme = it))
        }
        if (option.startupImage != null) {
            TextButton(onClick = { change(option.copy(startupImage = null)) }) { Text("移除启动图") }
        }
        Text("阅读与操作", style = MaterialTheme.typography.labelLarge)
        ReaderPreferences(option, offline = false, change = change)
    }
}

@Composable
internal fun ReaderPreferences(option: DisplaySettings, offline: Boolean, change: (DisplaySettings) -> Unit) {
    PreferenceSelect("阅读模式", ReaderLayout.entries.map { it to it.label }, option.layout, true) {
        change(option.copy(layout = it))
    }
    PreferenceSelect("阅读方向", ReaderDirection.entries.map { it to it.label }, option.direction, true) {
        change(option.copy(direction = it))
    }
    ReaderSwitch("原图", option.original && !offline, !offline) { change(option.copy(original = it)) }
    ReaderSwitch("沉浸模式", option.immersive, true) { change(option.copy(immersive = it)) }
    ReaderSwitch("显示阅读进度", option.showPageNumber, true) { change(option.copy(showPageNumber = it)) }
    ReaderSwitch("双击放大与还原", option.doubleTap, true) { change(option.copy(doubleTap = it)) }
    ReaderSwitch("捏合缩放", option.pinch, true) { change(option.copy(pinch = it)) }
    Text("图片显示", style = MaterialTheme.typography.labelLarge)
    ReaderAppearance(option, true, change)
    Text("图片加载", style = MaterialTheme.typography.labelLarge)
    PreferenceSelect("沿滑动方向预加载", DisplaySettings.preloadOptions.map { it to "$it 张" }, option.preloadCount, true,
        spacing = JasmineSelectSpacing.Compact) {
        change(option.copy(preloadCount = it))
    }
    PreferenceSelect("预加载并发", DisplaySettings.concurrencyOptions.map { it to if (it == 0) "自动" else it.toString() },
        option.preloadConcurrency, true, spacing = JasmineSelectSpacing.Compact) {
        change(option.copy(preloadConcurrency = it))
    }
}

@Composable
internal fun <T> PreferenceSelect(
    title: String, options: List<Pair<T, String>>, value: T, enabled: Boolean,
    spacing: JasmineSelectSpacing = JasmineSelectSpacing.Normal, choose: (T) -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    JasmineSelect(options, value, enabled = enabled, spacing = spacing, expanded = open, onExpandedChange = { open = it },
        anchor = { current, canOpen, toggle ->
            val colors = MaterialTheme.colorScheme
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
                .background(if (open) colors.surfaceContainerHigh else colors.surfaceContainerLow, MaterialTheme.shapes.small)
                .clickable(enabled = canOpen, onClick = toggle)
                .semantics { stateDescription = if (open) "已展开" else "已收起" }.padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(title, Modifier.weight(1f))
                Text(current, style = MaterialTheme.typography.bodyMedium)
                SettingsExpandArrow(open)
            }
        }, onSelect = choose)
}


@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ReaderMargin(value: DisplaySettings, enabled: Boolean, change: (DisplaySettings) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val fixed = value.fixedMargin
    val amount = if (fixed) "${value.marginDp} dp" else "${value.marginPercent}%"
    val maximum = if (fixed) 20 else 10
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val compact = maxWidth < 280.dp || LocalDensity.current.fontScale > 1.2f
        val gap = if (compact) 4.dp else 8.dp
        // Reserve room for the track in the narrower settings dialog and at large font scales.
        val titleWidth = if (compact) 36.dp else 68.dp
        val amountWidth = if (compact) 28.dp else 48.dp
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(gap)) {
            BasicText(if (compact) "留白" else "两侧留白", Modifier.width(titleWidth),
                style = MaterialTheme.typography.bodyMedium.copy(color = colors.onSurface), maxLines = 1,
                autoSize = TextAutoSize.StepBased(8.sp, 14.sp))
            // Keep the 48 dp selection targets around a slimmer visible capsule.
            Box(contentAlignment = Alignment.Center) {
                Box(Modifier.width(96.dp).height(28.dp).background(colors.surfaceVariant, CircleShape))
                Row(Modifier.selectableGroup()) {
                    listOf(false, true).forEach { useDp ->
                        val selected = fixed == useDp
                        Box(Modifier.size(48.dp).clip(CircleShape)
                            .selectable(selected, enabled = enabled, role = Role.RadioButton) {
                                if (!selected) change(value.copy(fixedMargin = useDp))
                            }.semantics { contentDescription = if (useDp) "固定值" else "百分比" },
                            contentAlignment = Alignment.Center) {
                            Box(Modifier.width(44.dp).height(24.dp)
                                .background(if (selected) colors.primary else Color.Transparent, CircleShape),
                                contentAlignment = Alignment.Center) {
                                Text(if (useDp) "dp" else "%", style = MaterialTheme.typography.labelMedium,
                                    color = if (selected) colors.onPrimary else colors.onSurfaceVariant, maxLines = 1)
                            }
                        }
                    }
                }
            }
            Slider(
                value = if (fixed) value.marginDp / 2f else value.marginPercent.toFloat(),
                onValueChange = { change(if (fixed) value.copy(marginDp = it.roundToInt() * 2)
                    else value.copy(marginPercent = it.roundToInt())) },
                valueRange = -3f..maximum.toFloat(), steps = maximum + 2, enabled = enabled,
                modifier = Modifier.weight(1f).heightIn(min = 48.dp).semantics {
                    contentDescription = "两侧留白"
                    stateDescription = "左右各 $amount"
                },
                thumb = { Box(Modifier.size(14.dp).background(colors.primary, CircleShape)) },
                track = { slider ->
                    Canvas(Modifier.fillMaxWidth().height(4.dp)) {
                        val zero = size.width * 3f / (maximum + 3)
                        val at = size.width * (slider.value + 3) / (maximum + 3)
                        val y = size.height / 2
                        drawLine(colors.outlineVariant, Offset(0f,y), Offset(size.width,y), size.height, StrokeCap.Round)
                        drawLine(colors.primary, Offset(zero,y), Offset(at,y), size.height, StrokeCap.Round)
                        drawCircle(colors.onSurface, 2.dp.toPx(), Offset(zero,y))
                    }
                },
            )
            val number = if (fixed) value.marginDp else value.marginPercent
            BasicText(if (compact) number.toString() else amount, Modifier.width(amountWidth),
                style = MaterialTheme.typography.labelMedium.copy(color = colors.onSurfaceVariant, textAlign = TextAlign.End),
                maxLines = 1, autoSize = TextAutoSize.StepBased(8.sp, 12.sp))
        }
    }
}

@Composable
private fun ReaderAppearance(value: DisplaySettings, enabled: Boolean, change: (DisplaySettings) -> Unit) {
    ReaderMargin(value, enabled, change)
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("阅读背景", Modifier.weight(1f))
        ReaderBackground.entries.forEach { item ->
            val selected = item == value.backdrop
            Box(Modifier.size(48.dp).selectable(selected, enabled = enabled) { change(value.copy(backdrop = item)) }
                .semantics { contentDescription = item.label }, contentAlignment = Alignment.Center) {
                Box(Modifier.size(32.dp).border(if (selected) 2.dp else 1.dp,
                    if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
                    CircleShape).padding(3.dp).background(item.color, CircleShape), contentAlignment = Alignment.Center) {
                    if (selected) Text("✓", color = if (item.color.luminance() > .5f) FixedColors.black else FixedColors.white)
                }
            }
        }
    }
}

internal fun DisplaySettings.horizontalMargin(width: Int, density: Float): Int =
    if (fixedMargin) (marginDp * density).roundToInt() else (width * marginPercent / 100f).roundToInt()

@Composable
internal fun DisplaySettings.readerEdges(width: Int): Pair<Int, Int> {
    val density = LocalDensity.current
    val direction = LocalLayoutDirection.current
    val cutout = WindowInsets.displayCutout
    val margin = horizontalMargin(width, density.density).coerceAtLeast(0)
    val limit = (width - 1).coerceAtLeast(0) / 2
    return maxOf(margin, cutout.getLeft(density, direction)).coerceAtMost(limit) to
        maxOf(margin, cutout.getRight(density, direction)).coerceAtMost(limit)
}

@Composable
internal fun ReaderSwitch(label: String, checked: Boolean, enabled: Boolean, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f))
        androidx.compose.material3.Switch(checked, onChange, enabled = enabled,
            modifier = Modifier.semantics { contentDescription = label })
    }
}

internal val LocalDisplay = staticCompositionLocalOf { mutableStateOf(DisplaySettings()) }
internal fun DisplaySettings.mode()=when(direction){
    ReaderDirection.Vertical->2
    ReaderDirection.RightToLeft->1
    ReaderDirection.LeftToRight->0
}
