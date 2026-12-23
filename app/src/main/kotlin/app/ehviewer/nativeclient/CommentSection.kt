package app.ehviewer.nativeclient

import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException
import org.json.JSONObject

internal data class GalleryComment(val author: String, val time: String, val score: Int?, val content: String)

private fun JSONObject.readComments(): List<GalleryComment> {
    val rows = optJSONArray("comments") ?: return emptyList()
    return (0 until rows.length()).mapNotNull { index ->
        when (val row = rows.opt(index)) {
            is JSONObject -> GalleryComment(
                row.str("author"), row.str("time"), row.str("score").toIntOrNull(), row.str("content")
            )
            // Offline galleries saved before structured comments contain plain strings.
            is String -> GalleryComment("", "", null, row)
            else -> null
        }
    }
}

internal class CommentSection(detail: JSONObject) {
    var rows by mutableStateOf(detail.readComments())
        private set
    var more by mutableStateOf(!detail.optBoolean("offline") && detail.optBoolean("has_more_comments"))
        private set
    var busy by mutableStateOf(false)
        private set

    suspend fun expand(api: Api, url: String, notice: JasmineToastState) {
        if (busy || !more) return
        busy = true
        try {
            val detail = api.call("detail", "url" to (url + "?hc=1"))
            val all = detail.readComments()
            check(all.isNotEmpty() || rows.isEmpty())
            check(!detail.optBoolean("has_more_comments") || all.size > rows.size)
            rows = all
            more = false
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            notice.show("评论加载失败，请重试", ToastTone.Failure)
        } finally {
            busy = false
        }
    }
}

internal fun LazyListScope.commentItems(state: CommentSection, gallery: String, expand: () -> Unit) {
    if (state.rows.isEmpty()) item { Text("暂无评论", color = MaterialTheme.colorScheme.onSurfaceVariant) }
    itemsIndexed(state.rows, key = { index, _ -> "$gallery/comment/$index" }) { _, comment ->
        CommentRow(comment)
    }
    if (state.more) item {
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            TextButton(onClick = expand, enabled = !state.busy) {
                Text(if (state.busy) "正在加载…" else "展开全部评论")
            }
        }
    }
}

@Composable
private fun CommentRow(comment: GalleryComment) {
    val colors = MaterialTheme.colorScheme
    val context = LocalContext.current
    val notice = LocalNotice.current
    var expanded by rememberSaveable(comment) { mutableStateOf(false) }
    var overflow by remember(comment) { mutableStateOf(false) }
    fun copyBody() {
        context.getSystemService(ClipboardManager::class.java)
            .setPrimaryClip(ClipData.newPlainText("评论", comment.content))
        if (android.os.Build.VERSION.SDK_INT < 33) notice.show("已复制评论")
    }

    Column(Modifier.fillMaxWidth().padding(top = 4.dp)) {
        if (comment.author.isNotBlank() || comment.time.isNotBlank() || comment.score != null) {
            Row(Modifier.fillMaxWidth().padding(bottom = 6.dp)) {
                Column(Modifier.weight(1f)) {
                    if (comment.author.isNotBlank()) Text(comment.author, fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold, color = colors.primary)
                    if (comment.time.isNotBlank()) Text(comment.time, fontSize = 12.sp,
                        color = colors.onSurfaceVariant)
                }
                comment.score?.let { score ->
                    Text(if (score > 0) "+$score" else score.toString(),
                        fontSize = 12.sp, color = colors.onSurfaceVariant)
                }
            }
        }
        Text(comment.content, Modifier.fillMaxWidth()
            .pointerInput(comment.content) { detectTapGestures(onLongPress = { copyBody() }) }
            .semantics { onLongClick("复制评论") { copyBody(); true } },
            fontSize = 14.sp, lineHeight = 22.sp,
            maxLines = if (expanded) Int.MAX_VALUE else 6,
            overflow = TextOverflow.Ellipsis,
            onTextLayout = { if (!expanded) overflow = it.hasVisualOverflow })
        if (overflow || expanded) TextButton(onClick = { expanded = !expanded }) {
            Text(if (expanded) "收起" else "展开全文")
        }
        HorizontalDivider(Modifier.padding(top = 12.dp), color = colors.outlineVariant.copy(alpha = .5f))
    }
}
