package app.ehviewer.nativeclient
import androidx.compose.runtime.staticCompositionLocalOf

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Slider
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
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
    val onlineScreens: Int = 1,
    val offlineScreens: Int = 1,
    val fixedMargin: Boolean = false,
    val marginPercent: Int = 0,
    val marginDp: Int = 0,
    val backdrop: ReaderBackground = ReaderBackground.Gray,
) {
    fun encode(): String = JSONObject().put("theme", theme.name).put("layout", layout.name)
        .put("direction", direction.name).put("startup", startupImage).put("showPageNumber", showPageNumber)
        .put("doubleTap", doubleTap)
        .put("fixedMargin", fixedMargin).put("marginPercent", marginPercent)
        .put("marginDp", marginDp).put("backdrop", backdrop.name)
        .put("onlineScreens", onlineScreens).put("offlineScreens", offlineScreens).toString()

    companion object {
        val screenOptions = listOf(1, 3, 5, 8)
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
                onlineScreens = json.optInt("onlineScreens").takeIf { it in screenOptions } ?: 1,
                offlineScreens = json.optInt("offlineScreens").takeIf { it in screenOptions } ?: 1,
                fixedMargin = json.optBoolean("fixedMargin", false),
                marginPercent = json.optInt("marginPercent", 0).coerceIn(0, 10),
                marginDp = json.optInt("marginDp", 0).coerceIn(0, 40) / 2 * 2,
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
        ReaderPreferences(option, offline = false, change = change)
    }
}

@Composable
internal fun ReaderPreferences(option: DisplaySettings, offline: Boolean, change: (DisplaySettings) -> Unit) {
    Text("阅读与操作", style = MaterialTheme.typography.labelLarge)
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
    ReaderAppearance(option, true, change)
    Text("图片预载", style = MaterialTheme.typography.labelLarge)
    SettingsNumberSelect("在线预载距离", DisplaySettings.screenOptions, option.onlineScreens, true, "屏", false) {
        change(option.copy(onlineScreens = it))
    }
    SettingsNumberSelect("本地预载距离", DisplaySettings.screenOptions, option.offlineScreens, true, "屏", false) {
        change(option.copy(offlineScreens = it))
    }
}

@Composable
private fun <T> PreferenceSelect(title: String, options: List<Pair<T, String>>, value: T, enabled: Boolean, choose: (T) -> Unit) {
    var open by remember { mutableStateOf(false) }
    JasmineSelect(options, value, enabled = enabled, expanded = open, onExpandedChange = { open = it },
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


@Composable
private fun ReaderAppearance(value: DisplaySettings, enabled: Boolean, change: (DisplaySettings) -> Unit) {
    val fixed = value.fixedMargin
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("两侧留白", Modifier.weight(1f))
        SingleChoiceSegmentedButtonRow {
            listOf("百分比", "固定值").forEachIndexed { index, label ->
                SegmentedButton(selected = fixed == (index == 1), enabled = enabled,
                    onClick = { change(value.copy(fixedMargin = index == 1)) },
                    shape = SegmentedButtonDefaults.itemShape(index, 2), icon = {}) { Text(label) }
            }
        }
    }
    val label = if (fixed) "左右各 ${value.marginDp} dp" else "左右各 ${value.marginPercent}%"
    Row(verticalAlignment = Alignment.CenterVertically) {
        Slider(value = if (fixed) value.marginDp / 2f else value.marginPercent.toFloat(),
            onValueChange = { change(if (fixed) value.copy(marginDp = it.roundToInt() * 2)
                else value.copy(marginPercent = it.roundToInt())) },
            valueRange = 0f..(if (fixed) 20f else 10f), steps = if (fixed) 19 else 9,
            enabled = enabled, modifier = Modifier.weight(1f).semantics { contentDescription = "两侧留白"; stateDescription = label })
        Text(label, Modifier.width(96.dp), style = MaterialTheme.typography.labelMedium,
            textAlign = androidx.compose.ui.text.style.TextAlign.End)
    }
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

@Composable
internal fun DisplaySettings.readerEdges(width: Int): Pair<Int, Int> {
    val density = LocalDensity.current
    val direction = LocalLayoutDirection.current
    val cutout = WindowInsets.displayCutout
    val margin = if (fixedMargin) with(density) { marginDp.dp.roundToPx() }
        else (width * marginPercent / 100f).roundToInt()
    val limit = (width - 1).coerceAtLeast(0) / 2
    return maxOf(margin, cutout.getLeft(density, direction)).coerceAtMost(limit) to
        maxOf(margin, cutout.getRight(density, direction)).coerceAtMost(limit)
}

@Composable
private fun ReaderSwitch(label: String, checked: Boolean, enabled: Boolean, onChange: (Boolean) -> Unit) {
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
@Composable
internal fun SettingsNumberSelect(label: String, options: List<Int>, selected: Int, enabled: Boolean,
    unit: String, saving: Boolean, onSelect: (Int) -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(start = 12.dp, end = 6.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        if (saving) JasmineLoadingDots("正在保存$label")
        JasmineSelect(options.map { it to if (it == 0) "关闭" else "$it $unit" },
            selected, plain = true, enabled = enabled && !saving, spacing = JasmineSelectSpacing.Compact) {
            if (it != selected) onSelect(it)
        }
    }
}
