package app.jasmine.nativeclient

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.sample
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import kotlin.coroutines.coroutineContext

internal data class DownloadKey(val account: Long, val album: Long, val chapter: Long) {
    fun arguments() = arrayOf(account.toString(), album.toString(), chapter.toString())
    val workName get() = "chapter-download-$account-$album-$chapter"
}

// Share the lock with Workers so deletion waits for any in-flight file write.
private val chapterLocks = Array(32) { Mutex() }
private fun chapterLock(key: DownloadKey) = chapterLocks[(key.hashCode() and Int.MAX_VALUE) % chapterLocks.size]

internal data class DownloadEntry(
    val key: DownloadKey,
    val albumTitle: String,
    val chapterTitle: String,
    val total: Int,
    val state: String,
    val downloadedPages: Int,
    val created: Long = 0,
)

internal data class OfflineChapter(val title: String, val files: List<PageLocation>, val next: ChapterLink? = null)

internal class OfflineStore(context: Context) : SQLiteOpenHelper(context.applicationContext, "jasmine_downloads.db", null, 3) {
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("""CREATE TABLE downloads (
            account INTEGER NOT NULL, album INTEGER NOT NULL, chapter INTEGER NOT NULL,
            album_title TEXT NOT NULL, chapter_title TEXT NOT NULL, total INTEGER NOT NULL DEFAULT 0,
            created INTEGER NOT NULL DEFAULT 0, next_id INTEGER, next_title TEXT, manifest TEXT, state TEXT NOT NULL DEFAULT 'queued', PRIMARY KEY(account, album, chapter)
        )""".trimIndent())
        db.execSQL("""CREATE TABLE download_pages (
            account INTEGER NOT NULL, album INTEGER NOT NULL, chapter INTEGER NOT NULL, page INTEGER NOT NULL,
            path TEXT NOT NULL, width INTEGER NOT NULL, height INTEGER NOT NULL,
            PRIMARY KEY(account, album, chapter, page)
        )""".trimIndent())
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 3) db.execSQL("ALTER TABLE downloads ADD COLUMN created INTEGER NOT NULL DEFAULT 0")
        if (oldVersion < 2) {
            db.execSQL("ALTER TABLE downloads ADD COLUMN next_id INTEGER")
            db.execSQL("ALTER TABLE downloads ADD COLUMN next_title TEXT")
        }
    }

    fun enqueue(key: DownloadKey, albumTitle: String, chapterTitle: String, next: ChapterLink?) {
        writableDatabase.insertWithOnConflict("downloads", null, values(key).apply {
            put("album_title", albumTitle)
            put("chapter_title", chapterTitle)
            put("created", System.currentTimeMillis())
        }, SQLiteDatabase.CONFLICT_IGNORE)
        writableDatabase.execSQL("UPDATE downloads SET next_id=?, next_title=? WHERE account=? AND album=? AND chapter=?",
            arrayOf(next?.id, next?.title, key.account, key.album, key.chapter))
        changed()
    }

    @OptIn(FlowPreview::class)
    fun observe(account: Long) = merge(changes, pageChanges.drop(1).sample(250L))
        .conflate().map { withContext(Dispatchers.IO) { list(account) } }

    fun list(account: Long): List<DownloadEntry> = readableDatabase.rawQuery(
        """SELECT d.album, d.chapter, d.album_title, d.chapter_title, d.total, d.state,
            CASE WHEN d.total > 0 THEN (
                SELECT COUNT(*) FROM download_pages p
                WHERE p.account=d.account AND p.album=d.album AND p.chapter=d.chapter AND p.page>=0 AND p.page<d.total
            ) ELSE 0 END, d.created
            FROM downloads d WHERE d.account=? ORDER BY d.album_title, d.album, d.chapter""",
        arrayOf(account.toString()),
    ).use { cursor ->
        buildList {
            while (cursor.moveToNext()) {
                add(DownloadEntry(DownloadKey(account, cursor.getLong(0), cursor.getLong(1)), cursor.getString(2),
                    cursor.getString(3).ifBlank { "章节 ID ${cursor.getLong(1)}" }, cursor.getInt(4), cursor.getString(5), cursor.getInt(6), cursor.getLong(7)))
            }
        }
    }

    fun pending(account: Long, album: Long): List<DownloadKey> = readableDatabase.query(
        "downloads", arrayOf("chapter"), "account=? AND album=? AND state IN ('queued','running')",
        arrayOf(account.toString(), album.toString()), null, null, "chapter",
    ).use { cursor ->
        buildList { while (cursor.moveToNext()) add(DownloadKey(account, album, cursor.getLong(0))) }
    }

    fun currentState(key: DownloadKey): String? = readableDatabase.query(
        "downloads", arrayOf("state"), match, key.arguments(), null, null, null,
    ).use { if (it.moveToFirst()) it.getString(0) else null }

    fun isPending(key: DownloadKey): Boolean = readableDatabase.query(
        "downloads", arrayOf("state"), "$match AND state IN ('queued','running')",
        key.arguments(), null, null, null,
    ).use { it.moveToFirst() }

    fun requeue(key: DownloadKey): Boolean {
        val updated = writableDatabase.update("downloads", ContentValues().apply { put("state", "queued") },
            "$match AND state IN ('failed','account','paused')", key.arguments()) > 0
        if (updated) changed()
        return updated
    }

    fun schedulingFailed(key: DownloadKey) {
        val updated = writableDatabase.update("downloads", ContentValues().apply { put("state", "failed") },
            "$match AND state='queued'", key.arguments()) > 0
        if (updated) changed()
    }

    fun manifest(key: DownloadKey): Chapter? = readableDatabase.query(
        "downloads", arrayOf("manifest"), match, key.arguments(), null, null, null,
    ).use { cursor ->
        if (!cursor.moveToFirst() || cursor.isNull(0)) null else {
            val payload = JSONObject(cursor.getString(0))
            Chapter(payload.getString("title"), payload.getJSONArray("pages").length(), payload)
        }
    }

    fun saveManifest(key: DownloadKey, chapter: Chapter) {
        update(key, ContentValues().apply {
            put("manifest", chapter.payload.toString())
            put("total", chapter.pageCount)
        })
    }

    fun savePage(key: DownloadKey, index: Int, location: PageLocation) {
        check(writableDatabase.insertWithOnConflict("download_pages", null, values(key).apply {
            put("page", index)
            put("path", location.file.absolutePath)
            put("width", location.width)
            put("height", location.height)
        }, SQLiteDatabase.CONFLICT_REPLACE) != -1L)
        pageChanges.update { it + 1 }
    }

    fun pages(key: DownloadKey): Map<Int, PageLocation> = readableDatabase.query(
        "download_pages", arrayOf("page", "path", "width", "height"), match, key.arguments(), null, null, "page",
    ).use { cursor ->
        buildMap {
            while (cursor.moveToNext()) put(cursor.getInt(0), PageLocation(File(cursor.getString(1)), cursor.getInt(2), cursor.getInt(3)))
        }
    }

    fun open(entry: DownloadEntry): OfflineChapter {
        check(entry.state == "ready" && entry.total > 0)
        val downloaded = pages(entry.key)
        val files = List(entry.total) { index -> downloaded.getValue(index).also { check(it.file.isFile) } }
        val key = entry.key
        val next = readableDatabase.rawQuery("SELECT next_id,next_title FROM downloads WHERE account=? AND album=? AND chapter=?",
            arrayOf(key.account.toString(), key.album.toString(), key.chapter.toString())).use {
            if (it.moveToFirst() && !it.isNull(0)) ChapterLink(it.getLong(0), it.getString(1)) else null
        }
        return OfflineChapter(entry.chapterTitle, files, next)
    }

    fun delete(key: DownloadKey, root: File) {
        val album = root.resolve(key.account.toString()).resolve(key.album.toString()).canonicalFile
        check(album.isWithin(root))
        val chapter = album.resolve(key.chapter.toString())
        if (chapter.exists()) check(chapter.deleteRecursively())
        for (location in pages(key).values) {
            val file = location.file.canonicalFile
            if (file.isWithin(album) && file.isFile) check(file.delete())
        }
        if (album.list()?.isEmpty() == true) album.delete()

        val db = writableDatabase
        db.beginTransaction()
        try {
            db.delete("download_pages", match, key.arguments())
            db.delete("downloads", match, key.arguments())
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        changed()
    }

    fun state(key: DownloadKey, state: String) = update(key, ContentValues().apply { put("state", state) })

    private fun update(key: DownloadKey, values: ContentValues) {
        check(writableDatabase.update("downloads", values, match, key.arguments()) == 1)
        changed()
    }

    private fun values(key: DownloadKey) = ContentValues().apply {
        put("account", key.account)
        put("album", key.album)
        put("chapter", key.chapter)
    }

    companion object {
        private const val match = "account=? AND album=? AND chapter=?"
        val changes = MutableStateFlow(0L)
        private val pageChanges = MutableStateFlow(0L)
        private fun changed() { changes.update { it + 1 } }
    }
}

internal class OfflineDownloads(
    context: Context,
    private val store: OfflineStore,
    private val settings: NetworkSettings,
    private val fixtureApi: String?,
    private val fixtureImages: String?,
) {
    private val workManager = WorkManager.getInstance(context)
    private val offlineRoot = context.filesDir.resolve("offline-images")

    suspend fun enqueue(account: Long?, album: Album, chapters: List<ChapterLink>) = withContext(Dispatchers.IO) {
        val successors = album.chapters.zipWithNext().associate { (current, next) -> current.id to next }
        for (chapter in chapters) {
            val key = DownloadKey(account ?: 0L, album.id, chapter.id)
            chapterLock(key).withLock {
                store.enqueue(key, album.title, chapter.title, successors[chapter.id])
                schedule(key)
            }
        }
    }

    suspend fun retry(key: DownloadKey) = withContext(Dispatchers.IO) {
        chapterLock(key).withLock { schedule(key) }
    }

    suspend fun pause(keys: List<DownloadKey>) = withContext(Dispatchers.IO) {
        for (key in keys) {
            // Cancel first, then wait for the in-flight page writer before persisting pause.
            workManager.cancelUniqueWork(key.workName).result.get()
            chapterLock(key).withLock {
                val state = store.currentState(key)
                if (state != null && state != "ready") store.state(key, "paused")
            }
        }
    }

    suspend fun resume(keys: List<DownloadKey>) {
        for (key in keys) retry(key)
    }

    suspend fun cancelIncomplete(keys: List<DownloadKey>) = withContext(Dispatchers.IO) {
        for (key in keys) {
            workManager.cancelUniqueWork(key.workName).result.get()
            chapterLock(key).withLock {
                val state = store.currentState(key)
                if (state != null && state != "ready") store.delete(key, offlineRoot)
            }
        }
    }

    suspend fun delete(keys: List<DownloadKey>) = withContext(Dispatchers.IO) {
        for (key in keys) {
            workManager.cancelUniqueWork(key.workName).result.get()
            chapterLock(key).withLock {
                store.delete(key, offlineRoot)
            }
        }
    }

    private fun schedule(key: DownloadKey) {
        val requeued = store.requeue(key)
        if (!requeued && !store.isPending(key)) return
        val routes = workDataOf("api" to settings.api, "fixtureApi" to fixtureApi, "fixtureImages" to fixtureImages)
        // A failed chapter can be retried before its previous Worker returns.
        val policy = if (requeued) ExistingWorkPolicy.APPEND_OR_REPLACE else ExistingWorkPolicy.KEEP
        try {
            enqueueChapter(workManager, key, routes, policy)
        } catch (error: Exception) {
            store.schedulingFailed(key)
            throw error
        }
    }
}

private fun enqueueChapter(
    workManager: WorkManager,
    key: DownloadKey,
    routes: Data,
    policy: ExistingWorkPolicy = ExistingWorkPolicy.KEEP,
) {
    val input = Data.Builder().putAll(routes)
        .putLong("account", key.account)
        .putLong("album", key.album)
        .putLong("chapter", key.chapter)
        .build()
    val work = OneTimeWorkRequestBuilder<ChapterDownloadWorker>()
        .setInputData(input)
        .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
        .build()
    workManager.enqueueUniqueWork(key.workName, policy, work).result.get()
}

// WorkManager persists the original class name across APK upgrades.
class BookDownloadWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val account = inputData.getLong("account", -1)
        val album = inputData.getLong("album", 0)
        if (account < 0 || album <= 0) return@withContext Result.failure()
        try {
            OfflineStore(applicationContext).use { store ->
                val manager = WorkManager.getInstance(applicationContext)
                for (key in store.pending(account, album)) {
                    coroutineContext.ensureActive()
                    enqueueChapter(manager, key, inputData)
                }
            }
            Result.success()
        } catch (canceled: CancellationException) {
            throw canceled
        } catch (_: Exception) {
            Result.retry()
        }
    }
}

internal object DownloadConcurrency {
    val options = listOf(2, 4, 6, 8)
    private const val key = "download_concurrency"
    private val settingsLock = Mutex()
    private data class Slots(val limit: Int = 0, val active: Int = 0)
    private val slots = MutableStateFlow(Slots())

    suspend fun load(preferences: PrivatePreferences): Int = settingsLock.withLock {
        if (slots.value.limit == 0) {
            val saved = preferences.load(key)?.toIntOrNull()?.takeIf { it in options } ?: 2
            slots.update { it.copy(limit = saved) }
        }
        slots.value.limit
    }

    suspend fun save(preferences: PrivatePreferences, limit: Int) = settingsLock.withLock {
        require(limit in options)
        preferences.save(key, limit.toString())
        slots.update { it.copy(limit = limit) }
    }

    suspend fun <T> withSlot(preferences: PrivatePreferences, action: suspend () -> T): T {
        load(preferences)
        while (true) {
            val available = slots.first { it.active < it.limit }
            if (slots.compareAndSet(available, available.copy(active = available.active + 1))) break
        }
        return try {
            action()
        } finally {
            slots.update { it.copy(active = it.active - 1) }
        }
    }
}

class ChapterDownloadWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result = DownloadConcurrency.withSlot(PrivatePreferences(applicationContext)) {
        withContext(Dispatchers.IO) {
            val account = inputData.getLong("account", -1)
            val album = inputData.getLong("album", 0)
            val chapterId = inputData.getLong("chapter", 0)
            if (account < 0 || album <= 0 || chapterId <= 0) return@withContext Result.failure()
            val key = DownloadKey(account, album, chapterId)
            chapterLock(key).withLock {
                OfflineStore(applicationContext).use { store ->
                    if (!store.isPending(key)) return@withLock Result.success()
                    try {
                        val preferences = PrivatePreferences(applicationContext)
                        val settings = NetworkSettings.decode(preferences.load(NetworkSettings.key))
                        val session = if (account == 0L) null else try { SessionVault.load(preferences) }
                        catch (_: SessionVault.ReadFailure) { return@withLock Result.retry() }
                        if ((session?.uid ?: 0L) != account ||
                            (session != null && session.payload.optString("origin").trimEnd('/') !=
                                (inputData.getString("fixtureApi") ?: settings.origin(NetworkRoute.Api)).trimEnd('/')) ||
                            settings.origin(NetworkRoute.Api) != NetworkSettings.apiOrigin(inputData.getString("api"))
                        ) {
                            store.state(key, "account")
                            return@withLock Result.success()
                        }
                        val gateway = ReaderGateway(
                            ReaderCache(applicationContext.cacheDir.resolve("reader")),
                            (if (BuildConfig.DEBUG) inputData.getString("fixtureApi") else null) ?: settings.api.ifEmpty { null },
                            (if (BuildConfig.DEBUG) inputData.getString("fixtureImages") else null) ?: settings.images.ifEmpty { null },
                            settings.proxy.ifEmpty { null }, session,
                        )
                        val root = applicationContext.filesDir.resolve("offline-images").resolve(account.toString())
                        store.state(key, "running")
                        val chapter = store.manifest(key) ?: gateway.chapter(key.album, key.chapter)
                            .also { store.saveManifest(key, it) }
                        val existing = store.pages(key)
                        for (index in 0 until chapter.pageCount) {
                            coroutineContext.ensureActive()
                            if (existing[index]?.file?.isFile == true) continue
                            val page = gateway.downloadPage(chapter, index, root)
                            coroutineContext.ensureActive()
                            store.savePage(key, index, page)
                        }
                        store.state(key, "ready")
                    } catch (canceled: CancellationException) {
                        throw canceled
                    } catch (_: Exception) {
                        store.state(key, "failed")
                    }
                    Result.success()
                }
            }
        }
    }

}
