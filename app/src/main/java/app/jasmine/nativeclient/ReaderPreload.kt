package app.jasmine.nativeclient

import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

internal enum class NumberSetting { Downloads }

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
