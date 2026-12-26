package app.ehviewer.nativeclient

import android.app.ActivityManager
import android.graphics.Bitmap
import androidx.compose.runtime.*
import android.os.SystemClock
import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first

internal const val MiB = 1024 * 1024

internal enum class ReaderBudget(val total: Int, val pages: Int, val decoders: Int) {
    Critical(32,24,1), Tight(64,48,1), Normal(128,112,2), High(192,168,2),
    Spacious(256,224,3), Flagship(384,352,3);

    companion object {
        fun select(low: Boolean, heap: Long, headroom: Long, available: Long, total: Long,
                   native: Long, pending: Long): ReaderBudget {
            val free = available - pending
            return when {
                low || headroom < heap / 6 || free < 384L * MiB -> Critical
                headroom < heap / 4 || free < 768L * MiB || native > total / 8 -> Tight
                heap < 256L * MiB || free < 1536L * MiB || native > total / 12 -> Normal
                total >= 12L * 1024 * MiB && free >= 4096L * MiB && headroom >= 256L * MiB -> Flagship
                total >= 8L * 1024 * MiB && free >= 2560L * MiB && headroom >= 160L * MiB -> Spacious
                else -> High
            }
        }

        fun sample(manager: ActivityManager, pending: Long): ReaderBudget {
            val info = ActivityManager.MemoryInfo()
            manager.getMemoryInfo(info)
            val rt = Runtime.getRuntime()
            val heap = rt.maxMemory()
            return select(info.lowMemory || manager.isLowRamDevice, heap, heap - rt.totalMemory() + rt.freeMemory(),
                info.availMem - info.threshold, info.totalMem, android.os.Debug.getNativeHeapAllocatedSize(), pending)
        }
    }
}

internal data class PageKey(val owner: Any, val index: Int)

// Only cache references and in-flight allocations are counted. Composed pages
// can retain their bitmap after eviction, so the budget is not a process cap.
internal class ReaderBitmaps {
    private data class Entry(val bitmap: Bitmap, val page: ReaderPage? = null)
    private val cache = LinkedHashMap<Any, Entry>(16, .75f, true)
    private val reserved = mutableMapOf<Any, Long>()
    private val changed = MutableStateFlow(0L)
    private var owner: Any? = null
    private var visible = IntRange.EMPTY
    private var recent = IntRange.EMPTY
    private var near = emptyList<Int>()
    private var exclusive: Any? = null
    private var lastUpgrade = 0L
    var budget by mutableStateOf(ReaderBudget.Normal)
        private set
    var foreground by mutableStateOf(true)

    @Synchronized fun pendingBytes() = reserved.values.sum()
    @Synchronized fun cover(key: String) = cache[key]?.bitmap
    @Synchronized fun page(key: PageKey) = cache[key]?.page
    @Synchronized fun resize(next: ReaderBudget, initial: Boolean = false) {
        val now = SystemClock.elapsedRealtime()
        if (budget == next || next > budget && !initial && now - lastUpgrade < 15_000) return
        budget = if (next > budget && !initial) ReaderBudget.entries[budget.ordinal + 1] else next
        lastUpgrade = now
        trim()
        changed.value++
    }

    @Synchronized fun keep(id: Any, current: IntRange, previous: IntRange, next: List<Int>) {
        owner = id
        visible = current
        recent = previous
        near = next
    }

    @Synchronized fun release(id: Any) {
        if (owner === id) owner = null
        cache.keys.removeAll { it is PageKey && it.owner === id }
        changed.value++
    }

    private fun rank(key: Any): Int {
        if (key !is PageKey) return 0
        if (key.owner !== owner) return 1
        if (key.index in visible) return 100
        val distance = near.indexOf(key.index)
        return when {
            distance in 0..2 -> 99 - distance
            key.index in recent -> 50
            distance >= 0 -> 49 - distance
            else -> 1
        }
    }

    // Check both limits before evicting. An unsuccessful warmup leaves the cache intact.
    private fun trim(below: Int = Int.MAX_VALUE): Boolean {
        var total = reserved.values.sum()
        var pages = reserved.filterKeys { it is PageKey }.values.sum()
        cache.forEach { (key, entry) ->
            val bytes = entry.bitmap.allocationByteCount
            total += bytes
            if (key is PageKey) pages += bytes
        }
        val pageLimit = budget.pages.toLong() * MiB
        val limit = budget.total.toLong() * MiB
        if (total <= limit && pages <= pageLimit) return true
        val victims = mutableListOf<Any>()
        for ((key, entry) in cache.entries.sortedBy { rank(it.key) }) {
            if (rank(key) >= below) break
            if (key !is PageKey && total <= limit) continue
            val bytes = entry.bitmap.allocationByteCount
            total -= bytes
            if (key is PageKey) pages -= bytes
            victims.add(key)
            if (total <= limit && pages <= pageLimit) break
        }
        if (total > limit || pages > pageLimit) return false
        victims.forEach(cache::remove)
        return true
    }

    suspend fun reserve(key: Any, estimate: Long, warming: Boolean): Boolean {
        while (true) {
            val version = synchronized(this) {
                if (warming && (!foreground || budget == ReaderBudget.Critical || key !is PageKey || key.owner !== owner || key.index !in near)) return false
                val large = estimate >= 12L * MiB
                if (exclusive == null && (!large || reserved.isEmpty()) && key !in reserved) {
                    reserved[key] = estimate.coerceAtMost(budget.pages.toLong() * MiB)
                    if (trim(if (warming) rank(key) else Int.MAX_VALUE)) {
                        if (large) exclusive = key
                        return true
                    }
                    reserved.remove(key)
                }
                if (warming) return false
                changed.value
            }
            changed.first { it != version }
        }
    }

    @Synchronized fun finish(key: Any, bitmap: Bitmap?, page: ReaderPage? = null) {
        reserved.remove(key)
        if (exclusive == key) exclusive = null
        if (bitmap != null && (key !is PageKey || key.owner === owner)) cache[key] = Entry(bitmap, page)
        trim()
        changed.value++
    }
}

@Composable
internal fun ObserveReaderMemory(cache: ReaderBitmaps) {
    val activity = androidx.activity.compose.LocalActivity.current as MainActivity
    DisposableEffect(cache) {
        activity.readerMemory = cache
        onDispose {
            activity.readerMemory = null
            cache.resize(ReaderBudget.Normal, initial = true)
        }
    }
    LaunchedEffect(cache) {
        val manager = activity.getSystemService(ActivityManager::class.java) ?: return@LaunchedEffect
        activity.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            cache.foreground = true
            try {
                var first = true
                while (true) {
                    val target = withContext(Dispatchers.IO) { ReaderBudget.sample(manager, cache.pendingBytes()) }
                    cache.resize(target, first)
                    first = false
                    delay(5_000)
                }
            } finally {
                cache.foreground = false
                cache.resize(ReaderBudget.Critical)
            }
        }
    }
}
