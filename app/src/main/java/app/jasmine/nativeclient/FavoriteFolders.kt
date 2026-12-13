package app.jasmine.nativeclient

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun ShelfIconButton(icon: JasmineGlyph, description: String, enabled: Boolean = true,
    tint: androidx.compose.ui.graphics.Color = MaterialTheme.colorScheme.onSurfaceVariant, onClick: () -> Unit) {
    IconButton(onClick = onClick, enabled = enabled, modifier = Modifier.size(48.dp)
        .semantics { contentDescription = description }) {
        JasmineIcon(icon, Modifier.size(20.dp),
            color = if (enabled) tint else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f))
    }
}

@Composable
internal fun FavoriteFolderManager(
    directory: FavoriteDirectory, load: suspend () -> Unit, close: () -> Unit,
    update: suspend (String, Long?, String?) -> Long?,
) {
    var creating by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<Pair<Long, String>?>(null) }
    var removing by remember { mutableStateOf<Pair<Long, String>?>(null) }
    var name by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var createdId by remember { mutableStateOf<Long?>(null) }
    val folders = directory.folders.orEmpty()
    val listed = remember(folders) { folders.filter { it.first > 0 }.distinctBy { it.first } }
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val toast = remember { JasmineToastState() }
    val keyboard = LocalSoftwareKeyboardController.current

    fun refresh() {
        scope.launch {
            try { load() }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { toast.show("收藏夹加载失败，请重试", ToastTone.Failure) }
        }
    }
    LaunchedEffect(directory) {
        try { load() }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { toast.show("收藏夹加载失败，请重试", ToastTone.Failure) }
    }
    val canEdit = !busy && directory.folders != null && !directory.loading

    fun act(operation: String, id: Long?, text: String?) {
        if (busy) return
        busy = true
        scope.launch {
            try {
                val changed = update(operation, id, text)
                if (operation == "add") {
                    keyboard?.hide()
                    createdId = changed
                    creating = false
                    name = ""
                    if (changed == null) toast.show("已新建，收藏夹列表尚未更新", ToastTone.Success)
                }
                editing = null
                removing = null
            } catch (canceled: CancellationException) {
                throw canceled
            } catch (_: Exception) {
                toast.show("收藏夹操作失败，请重试", ToastTone.Failure)
            } finally {
                busy = false
            }
        }
    }

    LaunchedEffect(createdId, listed) {
        val index = listed.indexOfFirst { it.first == createdId }
        if (index >= 0) {
            listState.scrollToItem(index)
            createdId = null
        }
    }
    val edit = editing
    val remove = removing
    when {
        edit != null -> JasmineDialog(
            title = "重命名收藏夹", toast = toast, dismissEnabled = !busy,
            onDismissRequest = { editing = null },
            actions = { dismiss ->
                TextButton(enabled = !busy, onClick = dismiss) { Text("取消") }
                Button(enabled = !busy && name.isNotBlank(), onClick = { act("rename", edit.first, name.trim()) }) {
                    JasmineActionLabel("保存", busy, "正在重命名收藏夹")
                }
            },
        ) {
            OutlinedTextField(name, { name = it.take(120) }, label = { Text("收藏夹名称") },
                modifier = Modifier.fillMaxWidth(), singleLine = true, enabled = !busy)
        }
        remove != null -> JasmineDialog(
            title = "删除「${remove.second}」？", toast = toast, dismissEnabled = !busy,
            onDismissRequest = { removing = null },
            actions = { dismiss ->
                TextButton(enabled = !busy, onClick = dismiss) { Text("取消") }
                Button(enabled = !busy, onClick = { act("delete", remove.first, null) },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError)) {
                    JasmineActionLabel("确认删除", busy, "正在删除收藏夹")
                }
            },
        )
        else -> JasmineDialog(
            title = "管理收藏夹", toast = toast, dismissEnabled = !busy, onDismissRequest = close,
            actions = { dismiss -> TextButton(enabled = !busy, onClick = dismiss) { Text("关闭") } },
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                if (creating) {
                    val focus = remember { FocusRequester() }
                    LaunchedEffect(focus) { focus.requestFocus() }
                    val submit = { if (name.isNotBlank()) act("add", null, name.trim()) }
                    OutlinedTextField(name, { name = it.take(120) }, label = { Text("收藏夹名称") },
                        modifier = Modifier.weight(1f).focusRequester(focus), singleLine = true, enabled = !busy,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(onDone = { submit() }))
                    if (busy) Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                        JasmineLoadingDots("正在保存收藏夹", 24.dp)
                    } else ShelfIconButton(JasmineGlyph.Check, "保存收藏夹", name.isNotBlank(), onClick = submit)
                    ShelfIconButton(JasmineGlyph.Close, "取消新建收藏夹", !busy) {
                        keyboard?.hide()
                        creating = false
                        name = ""
                    }
                } else {
                    Spacer(Modifier.weight(1f))
                    ShelfIconButton(JasmineGlyph.FolderAdd, "新建收藏夹", canEdit) { creating = true; name = "" }
                }
            }
            FolderDirectoryStatus(directory, ::refresh)
            LazyColumn(state = listState, modifier = Modifier.heightIn(max = 300.dp)) {
                items(listed, key = { it.first }) { folder ->
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(folder.second, Modifier.weight(1f, fill = false), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        ShelfIconButton(JasmineGlyph.Edit, "改名 ${folder.second}", canEdit && !creating) {
                            editing = folder; name = folder.second
                        }
                        ShelfIconButton(JasmineGlyph.Trash, "删除 ${folder.second}", canEdit && !creating, LocalActionIconColors.current.delete) { removing = folder }
                    }
                }
            }
        }
    }
}

@Composable
internal fun FavoriteMoveDialog(
    directory: FavoriteDirectory,
    load: suspend () -> Unit,
    close: () -> Unit,
    move: suspend (Long) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val toast = remember { JasmineToastState() }
    var moving by remember { mutableStateOf<Long?>(null) }

    fun refresh() {
        scope.launch {
            try { load() }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { toast.show("收藏夹加载失败，请重试", ToastTone.Failure) }
        }
    }
    LaunchedEffect(directory) {
        try { load() }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { toast.show("收藏夹加载失败，请重试", ToastTone.Failure) }
    }
    JasmineModal(
        onDismissRequest = close,
        dismissEnabled = moving == null,
        layout = ModalLayout(width = ModalSize.Fraction(0.85f), height = ModalSize.Fixed(350.dp),
            maxWidth = null, maxHeight = null, contentPadding = androidx.compose.foundation.layout.PaddingValues(12.dp)),
        dismissLabel = "关闭收藏夹选择",
        overlay = { JasmineToastHost(toast, abovePanel = true) },
    ) { dismiss ->
        FolderDirectoryStatus(directory, ::refresh)
        val folders = directory.folders
        if (folders != null) {
            LazyColumn(Modifier.fillMaxWidth()) {
                items((listOf(0L to "默认收藏夹") + folders).distinctBy { it.first }, key = { it.first }) { (folder, name) ->
                    TextButton(
                        enabled = moving == null,
                        onClick = {
                            if (moving != null) return@TextButton
                            moving = folder
                            scope.launch {
                                try { move(folder); dismiss() }
                                catch (e: CancellationException) { throw e }
                                catch (_: Exception) { toast.show("移动失败，请重试", ToastTone.Failure) }
                                finally { moving = null }
                            }
                        },
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                    ) {
                        JasmineActionLabel(name, moving == folder, "正在移动到$name")
                    }
                }
            }
        }
    }
}

@Composable
private fun FolderDirectoryStatus(directory: FavoriteDirectory, retry: () -> Unit) {
    if (directory.folders != null) {
        if (directory.failed && !directory.loading) {
            Box(Modifier.fillMaxWidth().heightIn(min = 48.dp), contentAlignment = Alignment.Center) {
                JasmineRetryIcon("刷新收藏夹目录", onRetry = retry)
            }
        }
        return
    }
    Box(Modifier.fillMaxWidth().heightIn(min = 72.dp), contentAlignment = Alignment.Center) {
        if (directory.failed && !directory.loading) {
            JasmineRetryIcon("重新加载收藏夹", onRetry = retry)
        } else {
            JasmineLoadingDots("正在加载收藏夹")
        }
    }
}
