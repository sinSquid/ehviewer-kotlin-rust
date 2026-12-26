package app.ehviewer.nativeclient

import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import org.json.JSONObject
import java.util.Locale

internal data class PageProgress(val stage: String, val received: Long, val total: Long, val retried: Boolean) {
    val canRetry get() = !retried && stage in setOf("resolve", "headers", "transfer")

    fun label(): String {
        val phase = when (stage) {
            "queue" -> "等待取图"
            "locate" -> "查找页码"
            "resolve" -> "解析图片地址"
            "headers" -> "等待图片响应"
            "transfer" -> if (total > 0) {
                val percent = (100 * received / total).coerceIn(0, 100)
                "$percent% · ${amount(received)} / ${amount(total)}"
            } else "已接收 ${amount(received)}"
            else -> "正在加载"
        }
        return if (retried) "重试中 · $phase" else phase
    }

    companion object {
        private fun amount(bytes: Long) = when {
            bytes >= 1_048_576 -> String.format(Locale.ROOT, "%.1f MiB", bytes / 1048576.0)
            bytes >= 1024 -> "${bytes / 1024} KiB"
            else -> "$bytes B"
        }
        fun from(data: JSONObject) = PageProgress(data.str("stage"), data.optLong("bytes"),
            data.optLong("total"), data.optBoolean("retry"))
    }
}

@Composable
internal fun PageWaiting(number: Int, progress: PageProgress, current: Boolean, online: Boolean, restart: () -> Unit) {
    if (current) JasmineImageLoading("正在加载第 $number 页")
    // Keep the retry target stationary as the label grows from a stage to a byte count.
    Surface(modifier = Modifier.width(244.dp), shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surface.copy(alpha = .9f)) {
        Row(Modifier.padding(horizontal = 12.dp, vertical = 4.dp).heightIn(min = 40.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).semantics(mergeDescendants = true) {}) {
                Text("第 $number 页", style = MaterialTheme.typography.labelMedium)
                Text(progress.label(), style = MaterialTheme.typography.bodySmall)
            }
            if (online && progress.canRetry) {
                Spacer(Modifier.width(8.dp))
                JasmineRetryIcon("重新请求第 $number 页", onRetry = restart)
            }
        }
    }
}
