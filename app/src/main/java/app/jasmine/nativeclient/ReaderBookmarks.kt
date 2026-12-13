package app.jasmine.nativeclient

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

@Composable
internal fun ReaderBookmarks(
    bookmarks: List<PageBookmark>,
    chapterNumbers: Map<Long, Int>,
    busy: Boolean,
    close: () -> Unit,
    toast: JasmineToastState,
    open: (PageBookmark) -> Unit,
    remove: (PageBookmark) -> Unit,
) {
    JasmineModal(
        onDismissRequest = close,
        inWindow = true,
        dismissEnabled = !busy,
        layout = ModalLayout(
            width = ModalSize.Fraction(0.85f),
            height = ModalSize.Fixed(560.dp),
            maxHeight = ModalSize.Fraction(1f),
            contentPadding = PaddingValues(horizontal = 18.dp, vertical = 12.dp),
        ),
        glass = ModalGlassStyle(fillOpacity = 0.65f),
        overlay = { JasmineToastHost(toast, abovePanel = true) },
    ) {
        if (bookmarks.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text("暂无书签", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        } else {
            LazyColumn(Modifier.fillMaxSize()) {
                items(bookmarks, key = { "${it.chapter}:${it.page}" }) { entry ->
                    val chapter = chapterNumbers[entry.chapter]?.let { "第 $it 章" } ?: entry.title
                    val label = "$chapter · 第 ${entry.page + 1} 页"
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            Modifier.weight(1f).heightIn(min = 48.dp)
                                .clickable(enabled = !busy, onClickLabel = "打开书签 $label") { open(entry) },
                            contentAlignment = Alignment.CenterStart,
                        ) {
                            Box(Modifier.fillMaxWidth()) {
                                Text(label, Modifier.fillMaxWidth(), maxLines = 1, overflow = TextOverflow.Ellipsis,
                                    style = MaterialTheme.typography.bodyMedium)
                            }
                        }
                        IconButton(
                            enabled = !busy,
                            onClick = { remove(entry) },
                            modifier = Modifier.size(48.dp).semantics {
                                contentDescription = "删除书签 $label"
                            },
                        ) {
                            JasmineIcon(JasmineGlyph.Trash, color = LocalActionIconColors.current.delete)
                        }
                    }
                }
            }
        }
    }
}
