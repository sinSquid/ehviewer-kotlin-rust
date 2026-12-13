package app.jasmine.nativeclient

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject

internal class CacheMaintenance(private val cache: ReaderCache, private val preferences: PrivatePreferences) {
    private val lock = Mutex()
    private var initialized = false
    var days by mutableIntStateOf(7)
        private set
    var error by mutableStateOf<String?>(null)
        private set
    private var last = 0L
    private var retryAt = 0L

    suspend fun load() = lock.withLock {
        if (!initialized) {
            val json = runCatching { JSONObject(preferences.load("cache_schedule") ?: "{}") }.getOrDefault(JSONObject())
            days = json.optInt("days", 7).takeIf { it in listOf(1, 7, 30) } ?: 7
            last = json.optLong("last").takeIf { it > 0 } ?: System.currentTimeMillis()
            persist(days, last)
            initialized = true
        }
    }
    private suspend fun persist(value: Int, time: Long) {
        preferences.save("cache_schedule", JSONObject().put("days", value).put("last", time).toString())
    }
    suspend fun setDays(value: Int) = lock.withLock {
        require(value in listOf(1, 7, 30))
        persist(value, last)
        days = value
    }
    suspend fun bytes() = cache.reclaimableBytes()
    suspend fun clean(): ReaderCache.Cleanup = lock.withLock { cleanLocked() }
    private suspend fun cleanLocked(): ReaderCache.Cleanup {
        try {
            val result = cache.cleanup()
            if (result.failed == 0 && !result.skipped) {
                val now = System.currentTimeMillis()
                persist(days, now)
                last = now
                error = null
            } else error = "部分缓存仍在使用或清理失败"
            return result
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { error = "缓存清理失败"; throw e }
    }
    suspend fun automatic() {
        if (System.currentTimeMillis() < retryAt) return
        try { load() }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { error = "缓存计划读取失败"; retryAt = System.currentTimeMillis() + 3_600_000L; return }
        if (cache.hasActiveChapter()) return
        lock.withLock {
            val now = System.currentTimeMillis()
            if (now >= retryAt && now - last >= days * 86_400_000L) {
                retryAt = now + 3_600_000L
                try { cleanLocked() } catch (e: CancellationException) { throw e } catch (_: Exception) { }
            }
        }
    }
}

@Composable
internal fun CacheSettings(manager: CacheMaintenance, toast: JasmineToastState) {
    val scope = rememberCoroutineScope()
    var size by remember { mutableStateOf<Long?>(null) }
    var loading by remember { mutableStateOf(true) }
    var cleaning by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    suspend fun update() {
        loading = true
        try { manager.load(); size = manager.bytes(); failed = false }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { failed = true }
        finally { loading = false }
    }
    LaunchedEffect(manager) { update() }
    SettingsGroup("缓存") {
        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(start = 12.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Text("可清理缓存", Modifier.weight(1f))
            if (loading) JasmineLoadingDots("正在统计缓存")
            else if (failed) JasmineRetryIcon("重新统计缓存") { scope.launch { update() } }
            else Text(android.text.format.Formatter.formatFileSize(androidx.compose.ui.platform.LocalContext.current, size ?: 0))
            if (cleaning) Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) { JasmineLoadingDots("正在清理缓存") }
            else ShelfIconButton(JasmineGlyph.Trash, "手动清理缓存", !loading) {
                cleaning = true
                scope.launch {
                    try {
                        val result = manager.clean()
                        val text = "已释放 " + String.format("%.1f", result.bytes / 1048576.0) + " MB"
                        toast.show(text + if (result.failed > 0 || result.skipped) "，部分缓存暂未清理" else "",
                            if (result.failed > 0) ToastTone.Failure else ToastTone.Success)
                    } catch (e: CancellationException) { throw e }
                    catch (_: Exception) { toast.show("清理失败，请重试", ToastTone.Failure) }
                    finally { cleaning = false; update() }
                }
            }
        }
        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("自动清理周期", Modifier.weight(1f))
            if (saving) JasmineLoadingDots("正在保存周期")
            JasmineSelect(listOf(1 to "一天", 7 to "一周", 30 to "一月"), manager.days, plain = true, enabled = !saving) { value ->
                saving = true
                scope.launch {
                    try { manager.setDays(value) }
                    catch (e: CancellationException) { throw e }
                    catch (_: Exception) { toast.show("周期保存失败", ToastTone.Failure) }
                    finally { saving = false }
                    manager.automatic()
                    update()
                }
            }
        }
        manager.error?.let { Text(it, Modifier.padding(12.dp), color = MaterialTheme.colorScheme.error) }
    }
}
