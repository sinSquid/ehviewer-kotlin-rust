package app.jasmine.nativeclient

import android.os.SystemClock
import android.util.AtomicFile
import kotlinx.coroutines.*
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.PriorityBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.CoroutineContext

internal object ApiRoutes {
    private class State {
        var failures = 0
        var until = 0L
        var success = .8
        var duration = 1000L
        var firstByte = 500L
        fun score() = .5 * success + .3 / (1 + duration / 1000.0) + .2 / (1 + firstByte / 500.0)
    }
    private val records = mutableMapOf<Pair<String, String>, State>()
    private var network: Any? = null
    @Synchronized fun networkChanged(value: Any?) {
        if (network != value) { network = value; records.clear() }
    }

    @Synchronized fun record(host: String, endpoint: String, ok: Boolean, ms: Long, first: Long? = null) {
        val state = records.getOrPut(host to endpoint) { State() }
        state.success = state.success * .7 + if (ok) .3 else 0.0
        if (ok) {
            state.duration = ms
            if (first != null) state.firstByte = first
            state.failures = 0
            state.until = 0
        } else if (++state.failures >= 2) {
            state.until = SystemClock.elapsedRealtime() + (60000L shl (state.failures - 2).coerceAtMost(3)).coerceAtMost(300000L)
        }
    }

    @Synchronized fun choose(hosts: List<String>, endpoint: String): String? {
        val now = SystemClock.elapsedRealtime()
        val host = hosts.filter { (records[it to endpoint]?.until ?: 0) <= now }
            .maxByOrNull { host ->
                val state = records[host to endpoint]
                val probe = records[host to "probe"]
                (state?.score() ?: probe?.score() ?: State().score()) + if (host == hosts.first()) .02 else 0.0
            } ?: return null
        records[host to endpoint]?.let { if (it.failures >= 2) it.until = now + 6500 }
        return host
    }
}

internal object ReadQueue {
    private val sequence = AtomicLong()
    private class Task(val rank: Int, val work: Runnable) : Runnable, Comparable<Task> {
        val order = sequence.incrementAndGet()
        override fun compareTo(other: Task) = compareValuesBy(this, other, Task::rank, Task::order)
        override fun run() = work.run()
    }
    private val pool = ThreadPoolExecutor(2, 2, 0, TimeUnit.SECONDS, PriorityBlockingQueue())
    fun dispatcher(rank: Int) = object : CoroutineDispatcher() {
        override fun dispatch(context: CoroutineContext, block: Runnable) = pool.execute(Task(rank, block))
    }
}

internal class PublicCache(private val root: File) {
    fun file(key: String): File {
        val digest = MessageDigest.getInstance("SHA-256").digest(key.toByteArray())
        return root.resolve(android.util.Base64.encodeToString(digest, 11))
    }

    @Synchronized fun read(file: File): JSONObject? = runCatching {
        if (!file.exists()) null else JSONObject(String(AtomicFile(file).readFully(), Charsets.UTF_8))
    }.getOrNull()

    @Synchronized fun write(file: File, value: JSONObject) {
        val copy = JSONObject(value.toString())
        copy.remove("favorite")
        copy.remove("liked")
        val target = AtomicFile(file)
        val stream = target.startWrite()
        try {
            stream.write(copy.toString().toByteArray())
            target.finishWrite(stream)
        } catch (e: Exception) {
            target.failWrite(stream)
            throw e
        }
        val files = root.listFiles() ?: return
        if (files.size > 256) files.sortedBy { it.lastModified() }.take(files.size - 224).forEach { it.delete() }
    }
}
