package app.ehviewer.nativeclient

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject

// One instance belongs to one site and authenticated session.
internal class SiteFavorites(
    private val request: suspend (book: String, category: String) -> JSONObject,
) {
    private class Gallery {
        val gate = Mutex()
        var cached: JSONObject? = null
        var read: CompletableDeferred<JSONObject>? = null
    }

    private val galleries = mutableMapOf<String, Gallery>()
    private val lock = Mutex()

    suspend fun get(book: String, category: String = ""): JSONObject {
        val gallery = lock.withLock { galleries.getOrPut(book) { Gallery() } }
        if (category.isNotEmpty()) return gallery.gate.withLock {
            withContext(NonCancellable) {
                request(book, category).also { gallery.cached = it }
            }
        }

        val pending = CompletableDeferred<JSONObject>()
        val read = lock.withLock { gallery.read ?: pending.also { gallery.read = it } }
        if (read !== pending) return read.await()
        try {
            return gallery.gate.withLock {
                val result = gallery.cached ?: request(book, "").also { gallery.cached = it }
                lock.withLock { gallery.read = null }
                pending.complete(result)
                result
            }
        } catch (e: Throwable) {
            withContext(NonCancellable) {
                lock.withLock { gallery.read = null }
                pending.completeExceptionally(e)
            }
            throw e
        }
    }
}
