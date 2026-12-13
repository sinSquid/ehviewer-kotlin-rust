package app.jasmine.nativeclient

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.withContext

/** Process-local directory, isolated from other accounts and API origins. */
internal class FavoriteDirectory {
    var folders by mutableStateOf<List<Pair<Long, String>>?>(null)
        private set
    var loading by mutableStateOf(false)
        private set
    var failed by mutableStateOf(false)
        private set
    var revision = 0L
        private set
    private var fresh = false
    private var pending: Pair<Long, Deferred<Unit>>? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    // Main dispatcher owns the state and rejects results superseded by a mutation.
    fun accept(rows: List<Pair<Long, String>>, expected: Long) {
        if (expected != revision) return
        folders = rows.distinctBy { it.first }.toList()
        fresh = true
        failed = false
        revision++
    }

    fun mutate(operation: String, id: Long?, name: String?) {
        revision++
        when (operation) {
            "rename" -> folders = folders?.map { if (it.first == id) it.first to requireNotNull(name) else it }
            "delete" -> folders = folders?.filterNot { it.first == id }
            "add" -> fresh = false
        }
        failed = false
    }

    suspend fun load(fetch: suspend () -> List<Pair<Long, String>>) = withContext(Dispatchers.Main.immediate) {
        while (!fresh) {
            val expected = revision
            val running = pending?.takeIf { it.first == expected }?.second
            val flight = running ?: scope.async(start = CoroutineStart.LAZY) {
                try {
                    accept(fetch(), expected)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (revision == expected) failed = true
                    throw e
                }
            }.also { request ->
                loading = true
                failed = false
                pending = expected to request
                request.invokeOnCompletion {
                    if (pending?.second === request) {
                        pending = null
                        loading = false
                    }
                }
                request.start()
            }
            try {
                flight.await()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (revision == expected) throw e
            }
        }
    }
}

internal object FavoriteDirectories {
    private val entries = mutableMapOf<Pair<String, Long>, FavoriteDirectory>()

    @Synchronized
    fun get(origin: String, account: Long?): FavoriteDirectory =
        entries.getOrPut(origin.trimEnd('/') to (account ?: 0L)) { FavoriteDirectory() }
}
