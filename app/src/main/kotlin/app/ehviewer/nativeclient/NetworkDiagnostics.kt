package app.ehviewer.nativeclient

import android.os.SystemClock
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import kotlinx.coroutines.CancellationException
import org.json.JSONObject

// Only the displayed page number, outcome and durations survive the draw.
internal class ImageTiming(private val source: String, private val decode: Long) {
    private var drawn = false

    fun firstDraw(start: Long, cover: Boolean) {
        if (drawn) return
        drawn = true
        val elapsed = SystemClock.elapsedRealtime() - start
        val text = "$source · 解码 $decode ms · 等待首绘 $elapsed ms"
        if (cover) lastCover = text else record(text)
    }

    companion object {
        var resources: String? = null
        private var lastCover: String? = null
        private val pages = ArrayDeque<String>()

        private fun record(text: String) {
            if (pages.size >= 10) pages.removeLast()
            pages.addFirst(text)
        }

        fun failed(page: Int, start: Long, code: String) {
            record("第 $page 页 · 失败 ($code) · 等待 ${SystemClock.elapsedRealtime() - start} ms")
        }

        fun from(source: JSONObject, start: Long, page: Int? = null): ImageTiming? {
            val decode = SystemClock.elapsedRealtime() - start
            if (page == null && !source.has("transferMs")) return null
            val data = source.optJSONObject("timing")
            val text = buildList {
                if (page != null) add("第 $page 页")
                if (source.optBoolean("local")) add("离线文件")
                else if (source.optBoolean("cacheHit")) add("磁盘缓存")
                if (data != null) {
                    if (data.optBoolean("retry")) add("重试一次 (${data.str("reason")})")
                    val times = data.getJSONObject("times")
                    add("排队 ${times.optLong("queue")} ms")
                    add("定位 ${times.optLong("locate")} ms")
                    add("解析 ${times.optLong("resolve")} ms")
                    add("等响应 ${times.optLong("headers")} ms")
                    add("传输及写盘 ${times.optLong("transfer")} ms")
                } else if (source.has("transferMs")) add("传输及写盘 ${source.optLong("transferMs")} ms")
            }.joinToString(" · ")
            return ImageTiming(text, decode)
        }

        fun summary(): String = listOfNotNull(resources, lastCover?.let { "封面\n$it" },
            pages.takeIf { it.isNotEmpty() }?.joinToString("\n\n", prefix = "正文\n"))
            .joinToString("\n\n")
    }
}

internal fun formatProbe(data: JSONObject): String = buildList {
    val proxy = data.optBoolean("proxied")
    add(if (proxy) "通过代理连接" else "直接连接")
    fun phase(key: String, title: String) {
        if (data.has(key)) add("$title  ${data.getLong(key)} ms")
    }
    phase("dnsMs", if (proxy) "代理地址解析" else "DNS 解析")
    phase("tcpMs", "TCP 连接")
    phase("tunnelMs", "代理隧道")
    phase("tlsMs", "TLS 握手")
    phase("firstByteMs", "请求到首字节")
    phase("headersMs", "连接到收到响应头")
    if (data.has("status")) add("HTTP ${data.getInt("status")}")
    if (data.has("failure")) add(when (data.str("failure")) {
        "dns" -> "域名解析失败或地址无效"
        "tcp" -> "TCP 连接失败"
        "proxy_connect", "proxy_config" -> "代理连接失败"
        "tls" -> "TLS 握手失败"
        "timeout" -> "连接超时"
        else -> "未收到有效的 HTTP 响应"
    })
}.joinToString("\n")

@Composable
internal fun NetworkDiagnostics(api: Api, close: () -> Unit) {
    var report by remember { mutableStateOf<String?>(null) }
    val images = remember { ImageTiming.summary() }
    LaunchedEffect(api) {
        report = try {
            formatProbe(api.call("diagnose"))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            e.loadFailure("诊断失败").reason
        }
    }
    JasmineDialog("连接诊断 · ${api.site.uppercase()}", close, scrollable = true, settingsWidth = true,
        actions = { dismiss -> TextButton(onClick = dismiss) { Text("关闭") } }) {
        Text("使用当前设置匿名检测站点首页")
        val status = report
        if (status == null) JasmineLoadingDots("正在检测") else Text(status)
        if (images.isNotEmpty()) {
            Text("最近的图片加载记录")
            Text(images)
            Text("首绘从界面请求显示开始计时，可能与传输和解码重叠。")
        }
    }
}
