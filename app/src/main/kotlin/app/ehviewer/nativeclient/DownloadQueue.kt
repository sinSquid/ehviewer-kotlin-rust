package app.ehviewer.nativeclient

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.unit.dp
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun DownloadQueue(entries: List<DownloadEntry>, close: () -> Unit,
    pause: suspend (List<Long>) -> Unit, resume: suspend (List<Long>) -> Unit,
    cancel: suspend (List<Long>) -> Unit) {
    var filter by remember { mutableStateOf("全部") }
    var removing by remember { mutableStateOf<List<DownloadEntry>?>(null) }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()
    val toast = remember { JasmineToastState() }
    fun act(action: suspend () -> Unit) {
        if (busy) return
        busy = true
        scope.launch {
            try { action() }
            catch(e: CancellationException) { throw e }
            catch(_: Exception) { toast.show("队列操作失败，请重试", ToastTone.Failure) }
            finally { busy = false }
        }
    }
    val tasks = entries.distinctBy { it.key }
    val active = tasks.filter { canDownload("pause", it.state) }
    val paused = tasks.filter { it.state == "paused" }
    val colors = MaterialTheme.colorScheme
    val palette = LocalActionIconColors.current
    val status = LocalJasmineColors.current.status
    val pauseColor = status.paused
    val retryColor = status.retry
    val pauseAll = active.isNotEmpty()
    JasmineModal(onDismissRequest = close,
        layout = ModalLayout(width = ModalSize.Fraction(.85f), height = ModalSize.Fixed(580.dp), maxHeight = null,
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)),
        dismissEnabled = !busy,
        dismissLabel = "关闭下载队列",
        header = {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                ShelfSelect("下载状态", JasmineGlyph.Download, listOf("全部", "进行中", "已暂停", "受限", "失败"),
                    filter, enabled = !busy, compact = true) { filter = it }
                Spacer(Modifier.weight(1f))
                ShelfIconButton(if (pauseAll) JasmineGlyph.Pause else JasmineGlyph.Play,
                    if (pauseAll) "全部暂停" else "全部开始", !busy && (pauseAll || paused.isNotEmpty()),
                    if (pauseAll) pauseColor else palette.read) {
                    act { if (pauseAll) pause(active.map { it.key }) else resume(paused.map { it.key }) }
                }
            }
        },
        overlay = { JasmineToastHost(toast, abovePanel = true) },
    ) {
        val visible = tasks.filter { when (filter) {
            "进行中" -> canDownload("pause", it.state)
            "已暂停" -> it.state == "paused"
            "受限" -> it.state in setOf("login", "limit", "blocked")
            "失败" -> it.state == "failed"
            else -> true
        } }
        BoxWithConstraints(Modifier.fillMaxWidth().weight(1f)) {
            val progressWidth = if (maxWidth < 280.dp) 24.dp else 36.dp
            LazyColumn(Modifier.fillMaxSize(), state = listState) {
                if (visible.isEmpty()) item { Text("暂无任务", Modifier.padding(vertical = 16.dp)) }
                items(visible, key = { it.key }) { entry ->
                    val state = entry.state
                    val stateIcon = when (state) {
                        "paused" -> JasmineGlyph.Pause
                        "running" -> JasmineGlyph.Download
                        "queued" -> JasmineGlyph.Clock
                        "login", "blocked" -> JasmineGlyph.Lock
                        else -> JasmineGlyph.Warning
                    }
                    val pageStatus = "已下载 ${entry.downloadedPages}" +
                        if (entry.total > 0) " / ${entry.total} 页" else " 页"
                    Column {
                        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f).semantics(mergeDescendants = true) {
                                stateDescription = pageStatus
                            }) {
                                Text(entry.albumTitle, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                    style = MaterialTheme.typography.bodyMedium)
                                Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                                    val tint = if (state in setOf("failed", "login", "blocked", "limit")) retryColor else colors.onSurfaceVariant
                                    JasmineIcon(stateIcon, Modifier.size(14.dp), color = tint)
                                    Text(downloadLabel(state), Modifier.weight(1f, fill = false),
                                        style = MaterialTheme.typography.labelSmall, color = tint, maxLines = 1)
                                    if (entry.total > 0) LinearProgressIndicator(
                                        progress = { (entry.downloadedPages.toFloat() / entry.total).coerceIn(0f, 1f) },
                                        modifier = Modifier.width(progressWidth).height(3.dp),
                                        drawStopIndicator = {},
                                    )
                                }
                            }
                            val canPause = canDownload("pause", state)
                            val action = if (canPause) "暂停" else if (state == "paused") "继续" else "重试"
                            val glyph = if (canPause) JasmineGlyph.Pause else if (state == "paused") JasmineGlyph.Play else JasmineGlyph.Refresh
                            val tint = if (canPause) pauseColor else if (state == "paused") palette.read else retryColor
                            if (canPause || canDownload("resume", state)) {
                                ShelfIconButton(glyph, "$action ${entry.albumTitle}", !busy, tint) {
                                    act { if (canPause) pause(listOf(entry.key)) else resume(listOf(entry.key)) }
                                }
                            }
                            if (canDownload("cancel", state)) {
                                ShelfIconButton(JasmineGlyph.Trash, "取消下载 ${entry.albumTitle}", !busy, palette.delete) {
                                    removing = listOf(entry)
                                }
                            }
                        }
                        HorizontalDivider(color = colors.outlineVariant.copy(alpha = .48f))
                    }
                }
            }
        }
    }
    removing?.let { selected ->
        ConfirmAction("取消下载？","《${selected.first().albumTitle}》\n保留已下载的文件。",
            "确认取消",{removing=null},busy=busy) {
            act {cancel(selected.map{it.key});removing=null}
        }
    }
}

internal data class DownloadEntry(val key:Long,val albumTitle:String,val state:String,val total:Int,val downloadedPages:Int)

internal fun downloadLabel(state: String): String = when (state) {
    "queued" -> "排队中"
    "running" -> "下载中"
    "paused" -> "已暂停"
    "login" -> "需要登录"
    "limit" -> "额度受限"
    "blocked" -> "站点受限"
    "complete" -> "已完成"
    "cancelled" -> "已取消"
    else -> "下载失败"
}

internal fun canDownload(action: String, state: String): Boolean = when (action) {
    "pause" -> state == "queued" || state == "running"
    "resume" -> state in setOf("paused", "cancelled", "blocked", "login", "limit", "failed")
    "cancel" -> state in setOf("queued", "running", "paused", "blocked", "login", "limit", "failed")
    "repair" -> state == "complete"
    "delete" -> state.isNotBlank()
    else -> state.isNotBlank() && state != "complete"
}
