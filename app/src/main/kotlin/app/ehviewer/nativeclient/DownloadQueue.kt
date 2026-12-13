package app.ehviewer.nativeclient

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.Alignment
import androidx.compose.ui.unit.dp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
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
    var collapsed by remember { mutableStateOf(emptySet<Long>()) }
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
    val tasks = entries.filter { it.state != "ready" }
    val active = tasks.filter { it.state == "queued" || it.state == "running" }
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
                ShelfSelect("下载状态", JasmineGlyph.Download, listOf("全部", "进行中", "已暂停", "失败"),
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
            "进行中" -> it.state == "queued" || it.state == "running"
            "已暂停" -> it.state == "paused"
            "失败" -> it.state == "failed" || it.state == "account"
            else -> true
        } }
        BoxWithConstraints(Modifier.fillMaxWidth().weight(1f)) {
            val progressWidth = if (maxWidth < 280.dp) 24.dp else 36.dp
            LazyColumn(Modifier.fillMaxSize(), state = listState) {
                if (visible.isEmpty()) item { Text("暂无任务", Modifier.padding(vertical = 16.dp)) }
                for ((index, group) in visible.groupBy { it.key }.entries.withIndex()) {
                    val (book, chapters) = group
                    val expanded = book !in collapsed
                    if (index > 0) item(key = "divider:${book}") {
                        HorizontalDivider(Modifier.padding(vertical = 4.dp), color = colors.outlineVariant)
                    }
                    item(key = "book:${book}") {
                        val title = chapters.first().albumTitle
                        val running = chapters.filter { it.state == "queued" || it.state == "running" }
                        val waiting = chapters.filter { it.state == "paused" }
                        val failed = chapters.filter { it.state == "failed" || it.state == "account" }
                        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                            Row(Modifier.weight(1f).heightIn(min = 48.dp)
                                .clickable(interactionSource = null, indication = null, role = Role.Button,
                                    onClickLabel = if (expanded) "收起任务" else "展开任务") {
                                    collapsed = if (expanded) collapsed + book else collapsed - book
                                }.semantics { stateDescription = if (expanded) "已展开" else "已折叠" },
                                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                JasmineIcon(JasmineGlyph.Next, Modifier.size(16.dp).rotate(if (expanded) 90f else 0f),
                                    color = colors.onSurfaceVariant)
                                Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            if (running.isNotEmpty()) ShelfIconButton(JasmineGlyph.Pause, "暂停 $title 的可见任务", !busy, pauseColor) {
                                act { pause(running.map { it.key }) }
                            }
                            if (waiting.isNotEmpty()) ShelfIconButton(JasmineGlyph.Play, "继续 $title 的可见任务", !busy, palette.read) {
                                act { resume(waiting.map { it.key }) }
                            }
                            if (failed.isNotEmpty()) ShelfIconButton(JasmineGlyph.Refresh, "重试 $title 的可见失败任务", !busy, retryColor) {
                                act { resume(failed.map { it.key }) }
                            }
                            ShelfIconButton(JasmineGlyph.Trash, "取消 $title 的可见任务", !busy, palette.delete) { removing = chapters }
                        }
                    }
                    if (expanded) items(chapters, key = { it.key }) { entry ->
                        val (status, stateIcon) = when (entry.state) {
                            "paused" -> "已暂停" to JasmineGlyph.Pause
                            "running" -> "下载中" to JasmineGlyph.Download
                            "queued" -> "排队中" to JasmineGlyph.Clock
                            "account" -> "账号或线路不匹配" to JasmineGlyph.Lock
                            else -> "下载失败" to JasmineGlyph.Warning
                        }
                        val canPause = entry.state == "running" || entry.state == "queued"
                        val canResume = entry.state == "paused"
                        val pageStatus = if (entry.total > 0) "已下载 ${entry.downloadedPages} / ${entry.total} 页"
                            else "已下载 ${entry.downloadedPages} 页"
                        Row(Modifier.fillMaxWidth().padding(start = 12.dp).heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                            Row(Modifier.weight(1f).semantics(mergeDescendants = true) {
                                stateDescription = "$status，$pageStatus"
                            }, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(entry.albumTitle, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis,
                                    style = MaterialTheme.typography.bodyMedium)
                                JasmineIcon(stateIcon, Modifier.size(16.dp),
                                    color = if (entry.state == "failed") retryColor else colors.onSurfaceVariant)
                                Box(Modifier.width(progressWidth), contentAlignment = Alignment.Center) {
                                    if (entry.total > 0) LinearProgressIndicator(
                                        progress = { (entry.downloadedPages.toFloat() / entry.total).coerceIn(0f, 1f) },
                                        modifier = Modifier.fillMaxWidth().height(3.dp),
                                        drawStopIndicator = {},
                                    )
                                }
                            }
                            val action = if (canPause) "暂停" else if (canResume) "继续" else "重试"
                            val glyph = if (canPause) JasmineGlyph.Pause else if (canResume) JasmineGlyph.Play else JasmineGlyph.Refresh
                            val tint = if (canPause) pauseColor else if (canResume) palette.read else retryColor
                            ShelfIconButton(glyph, "$action ${entry.albumTitle}", !busy, tint) {
                                act { if (canPause) pause(listOf(entry.key)) else resume(listOf(entry.key)) }
                            }
                            ShelfIconButton(JasmineGlyph.Trash, "取消下载 ${entry.albumTitle}", !busy, palette.delete) {
                                removing = listOf(entry)
                            }
                        }
                    }
                }
            }
        }
    }
    removing?.let { selected ->
        JasmineDialog("取消未完成下载？", { if(!busy) removing=null }, dismissEnabled=!busy, toast=toast,
            actions={ dismiss ->
                TextButton(enabled=!busy,onClick=dismiss){Text("返回")}
                Button(enabled=!busy,onClick={act {cancel(selected.map{it.key});removing=null}},
                    colors=ButtonDefaults.buttonColors(containerColor=MaterialTheme.colorScheme.error)) {Text("确认取消")}
            }) {
            val target = if (selected.size == 1) "「${selected.first().albumTitle}」"
                else "「${selected.first().albumTitle}」所选的 ${selected.size} 个未完成任务"
            Text("取消${target}的下载，保留已下载的文件。")
        }
    }
}

internal data class DownloadEntry(val key:Long,val albumTitle:String,val state:String,val total:Int,val downloadedPages:Int)
