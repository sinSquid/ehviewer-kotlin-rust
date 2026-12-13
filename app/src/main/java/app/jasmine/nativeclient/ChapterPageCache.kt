package app.jasmine.nativeclient

import android.util.LruCache
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext

/** Owns the file locations and sampled-image keys for one open chapter. */
@OptIn(ExperimentalCoroutinesApi::class)
internal class ChapterPageCache(
    private val cache: ReaderCache,
    private val locate: (Int) -> PageLocation,
    private val localPreview: (Int) -> java.io.File?,
    private val decode: (PageLocation, Int) -> ReaderPage,
    private val onRelease: () -> Unit = {},
    private val invalidate: ((PageLocation) -> Unit)? = null,
) {
    private val chapterKey = Any()
    private var released = false
    private var preferred = emptySet<ImageKey>()
    private val displayed = ConcurrentHashMap.newKeySet<Int>()
    private data class ImageKey(val chapter: Any, val index: Int, val width: Int)
    private val locations = ConcurrentHashMap<Int, PageLocation>()
    private val locating = ConcurrentHashMap<Int, CompletableDeferred<PageLocation>>()
    private val decoding = ConcurrentHashMap<ImageKey, CompletableDeferred<ReaderPage>>()
    private val foreground = MutableStateFlow(0)
    // Keys hold no bitmap references. Pixel storage is charged to the same budget as covers.
    private val keys = object : LruCache<ImageKey, Int>(minOf(24 * 1024 * 1024L, Runtime.getRuntime().maxMemory() / 12).toInt()) {
        override fun sizeOf(key: ImageKey, value: Int) = value
        override fun entryRemoved(evicted: Boolean, key: ImageKey, oldValue: Int, newValue: Int?) {
            if (newValue == null) cache.removePage(key)
        }
    }

    fun peek(index: Int, width: Int): ReaderPage? {
        val location = locations[index] ?: return null
        val key = ImageKey(chapterKey, index, width)
        val bitmap = cache.cachedPage(key) ?: return null
        keys.get(key)
        return ReaderPage(location.file, location.width, location.height, bitmap)
    }

    fun wasDisplayed(index: Int) = index in displayed
    fun displayed(index: Int) { displayed.add(index) }

    fun keepAround(visible: IntRange, width: Int, forward: Boolean, extent: Int, vertical: Boolean) {
        val retained = visible.map { ImageKey(chapterKey, it, width) }.toMutableSet()
        var index = if (forward) visible.first - 1 else visible.last + 1
        val step = if (forward) -1 else 1
        var covered = 0L
        while (index >= 0 && covered < extent) {
            val location = locations[index] ?: break
            retained.add(ImageKey(chapterKey, index, width))
            covered += if (vertical) width.toLong() * location.height / location.width.coerceAtLeast(1) else extent.toLong()
            index += step
        }
        synchronized(keys) {
            if (released) return
            preferred = retained
            preferred.forEach { keys.get(it) }
            cache.keepPages(chapterKey, retained)
        }
    }

    private suspend fun location(index: Int): PageLocation = locations[index]?.takeIf { it.file.isFile }
        ?: shared(index, locating) {
            locations[index]?.takeIf { it.file.isFile } ?: locate(index).also { locations[index] = it }
        }

    private suspend fun <K : Any, V> shared(key: K, flights: ConcurrentHashMap<K, CompletableDeferred<V>>,
        work: suspend () -> V): V {
        val context = currentCoroutineContext()
        while (true) {
            context.ensureActive()
            val pending = CompletableDeferred<V>()
            val existing = flights.putIfAbsent(key, pending)
            if (existing != null) {
                try {
                    return existing.await()
                } catch (canceled: CancellationException) {
                    // Only the caller that was canceled should stop. The owner has removed its flight.
                    context.ensureActive()
                    continue
                }
            }
            try {
                return work().also { pending.complete(it) }
            } catch (error: Throwable) {
                flights.remove(key, pending)
                pending.completeExceptionally(error)
                throw error
            } finally {
                flights.remove(key, pending)
            }
        }
    }

    private suspend fun image(index: Int, width: Int, warming: Boolean = false): ReaderPage {
        peek(index, width)?.let { return it }
        val key = ImageKey(chapterKey, index, width)
        // Resolve before claiming the decode slot so a visible page can take over a warm file.
        val file = location(index)
        return shared(key, decoding) {
            peek(index, width) ?: run {
                val page = try {
                    decode(file, width)
                } catch (error: java.io.IOException) {
                    if (file.file.isFile) {
                        if (invalidate == null) throw error
                        invalidate.invoke(file)
                    }
                    locations.remove(index, file)
                    decode(location(index), width)
                }
                synchronized(keys) {
                    val bytes = page.bitmap.allocationByteCount
                    val protectedBytes = keys.snapshot().filterKeys { it in preferred }.values.sumOf { it.toLong() }
                    if (!released && bytes <= keys.maxSize() &&
                        (!warming || key in preferred || bytes <= keys.maxSize() - protectedBytes)) {
                        preferred.forEach { keys.get(it) }
                        cache.putPage(key, page.bitmap)
                        keys.put(key, bytes)
                    }
                }
                page
            }
        }
    }

    suspend fun localFile(index: Int): java.io.File? =
        locations[index]?.file ?: withContext(thumbnailIo) { localPreview(index) }

    suspend fun thumbnail(index: Int, edge: Int) = localThumbnail(localFile(index), edge)

    suspend fun localThumbnail(file: java.io.File?, edge: Int) = withContext(thumbnailIo) {
        if (file?.isFile != true) return@withContext null
        val options = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
        android.graphics.BitmapFactory.decodeFile(file.path, options)
        if (options.outWidth <= 0 || options.outHeight <= 0) return@withContext null
        var sample = 1
        while (maxOf(options.outWidth, options.outHeight) / sample > edge * 2) sample *= 2
        android.graphics.BitmapFactory.decodeFile(file.path, android.graphics.BitmapFactory.Options().apply { inSampleSize = sample })
    }

    fun release() = synchronized(keys) {
        released = true
        keys.evictAll()
        cache.keepPages(chapterKey, emptySet())
        onRelease()
    }

    suspend fun page(index: Int, width: Int): ReaderPage {
        peek(index, width)?.let { return it }
        foreground.update { it + 1 }
        try {
            return withContext(readerIo) { image(index, width) }
        } finally { foreground.update { it - 1 } }
    }

    suspend fun warmFile(index: Int): PageLocation {
        foreground.first { it == 0 }
        return withContext(preloadIo) { location(index) }
    }

    suspend fun warmImage(index: Int, width: Int) {
        if (peek(index, width) != null) return
        foreground.first { it == 0 }
        withContext(preloadIo) {
            val file = location(index)
            val sample = file.sampleFor(width)
            val estimatedBytes = ((file.width + sample - 1) / sample).toLong() *
                ((file.height + sample - 1) / sample) * 4
            val fits = synchronized(keys) {
                val key = ImageKey(chapterKey, index, width)
                val retained = keys.snapshot().filterKeys { it in preferred }.values.sumOf { it.toLong() }
                estimatedBytes <= keys.maxSize() && (key in preferred || estimatedBytes <= keys.maxSize() - retained)
            }
            if (fits) image(index, width, warming = true)
        }
    }

    companion object {
        private val thumbnailIo = Dispatchers.IO.limitedParallelism(1)
        private val readerIo = Dispatchers.IO.limitedParallelism(2)
        private val preloadIo = Dispatchers.IO.limitedParallelism(1)
    }
}
