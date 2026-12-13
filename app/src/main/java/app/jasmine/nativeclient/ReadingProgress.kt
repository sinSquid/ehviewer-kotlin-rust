package app.jasmine.nativeclient

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal data class ReadingPosition(
    val albumId: Long,
    val albumTitle: String,
    val chapterId: Long,
    val page: Int,
)

internal data class SeenAlbum(val id: Long, val title: String)
internal data class SearchEntry(val query: String, val field: Int, val order: String)
internal data class HistorySnapshot(val albums: List<SeenAlbum>, val searches: List<SearchEntry>, val positions: List<ReadingPosition>)

internal class ReadingProgress(context: Context) : SQLiteOpenHelper(context.applicationContext, "jasmine_reading.db", null, 3) {
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """CREATE TABLE reading_progress (
                account_id INTEGER NOT NULL,
                album_id INTEGER NOT NULL,
                album_title TEXT NOT NULL,
                chapter_id INTEGER NOT NULL,
                page INTEGER NOT NULL,
                updated_at INTEGER NOT NULL,
                PRIMARY KEY (account_id, album_id)
            )""".trimIndent(),
        )
        createHistory(db)
        createChapterRecords(db)
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) createHistory(db)
        if (oldVersion < 3) createChapterRecords(db)
    }

    companion object { val changes = kotlinx.coroutines.flow.MutableStateFlow(0L) }

    private fun createChapterRecords(db: SQLiteDatabase) {
        db.execSQL("""CREATE TABLE chapter_progress(account INTEGER NOT NULL, album INTEGER NOT NULL,
            chapter INTEGER NOT NULL, page INTEGER NOT NULL DEFAULT 0, is_read INTEGER NOT NULL DEFAULT 0,
            updated INTEGER NOT NULL, PRIMARY KEY(account,album,chapter))""")
        db.execSQL("""CREATE TABLE chapter_catalog(account INTEGER NOT NULL, album INTEGER NOT NULL,
            chapter INTEGER NOT NULL, PRIMARY KEY(account,album,chapter))""")
        db.execSQL("""CREATE TABLE bookmarks(account INTEGER NOT NULL, album INTEGER NOT NULL,
            chapter INTEGER NOT NULL, page INTEGER NOT NULL, title TEXT NOT NULL, updated INTEGER NOT NULL, preview_path TEXT,
            PRIMARY KEY(account,album,chapter,page))""")
    }

    suspend fun catalog(account: Long?, album: Album) = withContext(Dispatchers.IO) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            db.delete("chapter_catalog", "account=? AND album=?", arrayOf((account ?: 0L).toString(), album.id.toString()))
            for (chapter in album.chapters) db.execSQL("INSERT INTO chapter_catalog VALUES(?,?,?)",
                arrayOf(account ?: 0L, album.id, chapter.id))
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
        changes.update { it + 1 }
    }

    suspend fun catalogs(account: Long?): Map<Long, List<Long>> = withContext(Dispatchers.IO) {
        readableDatabase.rawQuery("SELECT album,chapter FROM chapter_catalog WHERE account=? ORDER BY rowid",
            arrayOf((account ?: 0L).toString())).use { c ->
            val result = mutableMapOf<Long, MutableList<Long>>()
            while (c.moveToNext()) result.getOrPut(c.getLong(0)) { mutableListOf() }.add(c.getLong(1))
            result
        }
    }

    suspend fun recentReadTimes(account: Long?): Map<Long, Long> = withContext(Dispatchers.IO) {
        readableDatabase.query("reading_progress", arrayOf("album_id", "updated_at"), "account_id=?",
            arrayOf((account ?: 0L).toString()), null, null, null).use { cursor ->
            buildMap { while (cursor.moveToNext()) put(cursor.getLong(0), cursor.getLong(1)) }
        }
    }

    suspend fun chapters(account: Long?, album: Long? = null): List<ChapterRecord> = withContext(Dispatchers.IO) {
        readableDatabase.rawQuery("SELECT album,chapter,page,is_read,updated FROM chapter_progress WHERE account=?" +
            (if (album == null) "" else " AND album=?"),
            listOfNotNull((account ?: 0L).toString(), album?.toString()).toTypedArray()).use { c ->
            buildList { while(c.moveToNext()) add(ChapterRecord(c.getLong(0),c.getLong(1),c.getInt(2),c.getInt(3)!=0,c.getLong(4))) }
        }
    }

    suspend fun mark(account: Long?, album: Long, chapters: List<Long>, read: Boolean) = withContext(Dispatchers.IO) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            for (chapter in chapters) {
                db.execSQL("INSERT OR IGNORE INTO chapter_progress(account,album,chapter,updated) VALUES(?,?,?,?)",
                    arrayOf(account ?: 0L,album,chapter,System.currentTimeMillis()))
                db.execSQL("UPDATE chapter_progress SET is_read=? WHERE account=? AND album=? AND chapter=?",
                    arrayOf(if(read) 1 else 0,account ?: 0L,album,chapter))
            }
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
        changes.update { it + 1 }
    }

    suspend fun bookmarks(account: Long?, album: Long): List<PageBookmark> = withContext(Dispatchers.IO) {
        readableDatabase.rawQuery("SELECT chapter,page,title,updated,preview_path FROM bookmarks WHERE account=? AND album=? ORDER BY updated DESC",
            arrayOf((account ?: 0L).toString(),album.toString())).use { c ->
            buildList { while(c.moveToNext()) add(PageBookmark(c.getLong(0),c.getInt(1),c.getString(2),c.getLong(3),c.getString(4))) }
        }
    }

    suspend fun bookmark(account: Long?, album: Long, entry: PageBookmark, add: Boolean) = withContext(Dispatchers.IO) {
        if (add) writableDatabase.execSQL("INSERT OR REPLACE INTO bookmarks VALUES(?,?,?,?,?,?,?)",
            arrayOf(account ?: 0L,album,entry.chapter,entry.page,entry.title,entry.updated,entry.previewPath))
        else writableDatabase.delete("bookmarks","account=? AND album=? AND chapter=? AND page=?",
            arrayOf((account ?: 0L).toString(),album.toString(),entry.chapter.toString(),entry.page.toString()))
    }

    private fun createHistory(db: SQLiteDatabase) {
        db.execSQL("""CREATE TABLE viewed_albums (account_id INTEGER NOT NULL, album_id INTEGER NOT NULL,
            title TEXT NOT NULL, updated_at INTEGER NOT NULL, PRIMARY KEY(account_id, album_id))""".trimIndent())
        db.execSQL("""CREATE TABLE searches (account_id INTEGER NOT NULL, query TEXT NOT NULL, field INTEGER NOT NULL,
            ordering TEXT NOT NULL, updated_at INTEGER NOT NULL, PRIMARY KEY(account_id, query, field, ordering))""".trimIndent())
    }

    suspend fun viewed(account: Long?, album: Album) = withContext(Dispatchers.IO) {
        insert("viewed_albums", account) { put("album_id", album.id); put("title", album.title) }
    }

    suspend fun searched(account: Long?, search: CatalogQuery.Search) = withContext(Dispatchers.IO) {
        insert("searches", account) { put("query", search.query.trim()); put("field", search.field); put("ordering", search.order) }
    }

    private fun insert(table: String, account: Long?, fields: ContentValues.() -> Unit) {
        val values = ContentValues().apply {
            put("account_id", account ?: 0L)
            put("updated_at", System.currentTimeMillis())
            fields()
        }
        check(writableDatabase.insertWithOnConflict(table, null, values, SQLiteDatabase.CONFLICT_REPLACE) != -1L)
    }

    suspend fun history(account: Long?): HistorySnapshot = withContext(Dispatchers.IO) {
        val args = arrayOf((account ?: 0L).toString())
        val albums = readableDatabase.query("viewed_albums", arrayOf("album_id", "title"), "account_id=?", args,
            null, null, "updated_at DESC", null).use { cursor -> buildList {
                while (cursor.moveToNext()) add(SeenAlbum(cursor.getLong(0), cursor.getString(1)))
            } }
        HistorySnapshot(albums, readSearches(account), positions(account))
    }

    suspend fun recentSearches(account: Long?): List<SearchEntry> = withContext(Dispatchers.IO) {
        readSearches(account, "20").distinctBy(SearchEntry::query)
    }

    suspend fun clearSearches(account: Long?) = withContext(Dispatchers.IO) {
        writableDatabase.delete("searches", "account_id=?", arrayOf((account ?: 0L).toString()))
    }

    private fun readSearches(account: Long?, limit: String? = null): List<SearchEntry> =
        readableDatabase.query(
            "searches", arrayOf("query", "field", "ordering"), "account_id=?",
            arrayOf((account ?: 0L).toString()), null, null, "updated_at DESC", limit,
        ).use { cursor ->
            buildList {
                while (cursor.moveToNext()) add(SearchEntry(cursor.getString(0), cursor.getInt(1), cursor.getString(2)))
            }
        }

    suspend fun deleteAlbum(account: Long?, id: Long) = withContext(Dispatchers.IO) {
        writableDatabase.delete("viewed_albums", "account_id=? AND album_id=?", arrayOf((account ?: 0L).toString(), id.toString()))
    }

    suspend fun deleteSearch(account: Long?, entry: SearchEntry) = withContext(Dispatchers.IO) {
        writableDatabase.delete("searches", "account_id=? AND query=? AND field=? AND ordering=?",
            arrayOf((account ?: 0L).toString(), entry.query, entry.field.toString(), entry.order))
    }

    internal class ClearedGroup(val group: HistoryGroup, val rows: List<ContentValues>)

    suspend fun clearGroup(account: Long?, group: HistoryGroup): ClearedGroup = withContext(Dispatchers.IO) {
        val db = writableDatabase
        val args = arrayOf((account ?: 0L).toString())
        db.beginTransaction()
        try {
            val rows = db.query(group.table, null, "account_id=?", args, null, null, null).use { cursor ->
                buildList {
                    while (cursor.moveToNext()) add(ContentValues().also {
                        android.database.DatabaseUtils.cursorRowToContentValues(cursor, it)
                    })
                }
            }
            db.delete(group.table, "account_id=?", args)
            db.setTransactionSuccessful()
            ClearedGroup(group, rows)
        } finally { db.endTransaction() }
    }

    suspend fun restoreGroup(batch: ClearedGroup) = withContext(Dispatchers.IO) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            for (row in batch.rows) db.insertWithOnConflict(batch.group.table, null, row, SQLiteDatabase.CONFLICT_IGNORE)
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
    }

    suspend fun save(account: Long?, position: ReadingPosition) = withContext(Dispatchers.IO) {
        val values = ContentValues().apply {
            put("account_id", account ?: 0)
            put("album_id", position.albumId)
            put("album_title", position.albumTitle)
            put("chapter_id", position.chapterId)
            put("page", position.page)
            put("updated_at", System.currentTimeMillis())
        }
        val db = writableDatabase
        db.beginTransaction()
        try {
            check(db.insertWithOnConflict("reading_progress", null, values, SQLiteDatabase.CONFLICT_REPLACE) != -1L)
            db.execSQL("INSERT OR IGNORE INTO chapter_progress(account,album,chapter,updated) VALUES(?,?,?,?)",
                arrayOf(account ?: 0L,position.albumId,position.chapterId,System.currentTimeMillis()))
            db.execSQL("UPDATE chapter_progress SET page=?,updated=? WHERE account=? AND album=? AND chapter=?",
                arrayOf(position.page,System.currentTimeMillis(),account ?: 0L,position.albumId,position.chapterId))
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
        changes.update { it + 1 }
    }

    suspend fun deletePosition(account: Long?, album: Long) = withContext(Dispatchers.IO) {
        writableDatabase.delete("reading_progress", "account_id=? AND album_id=?", arrayOf((account ?: 0L).toString(), album.toString()))
    }

    suspend fun recent(account: Long?): ReadingPosition? = withContext(Dispatchers.IO) { positions(account, "1").firstOrNull() }

    suspend fun forAlbum(account: Long?, albumId: Long): ReadingPosition? = withContext(Dispatchers.IO) {
        positions(account, albumId = albumId).firstOrNull()
    }

    suspend fun forChapter(account: Long, album: Long, chapter: Long): Int? = withContext(Dispatchers.IO) {
        val args = arrayOf(account.toString(), album.toString(), chapter.toString())
        readableDatabase.rawQuery(
            """SELECT page FROM chapter_progress WHERE account=? AND album=? AND chapter=?
                UNION ALL
                SELECT page FROM reading_progress WHERE account_id=? AND album_id=? AND chapter_id=?
                LIMIT 1""", args + args,
        ).use { if (it.moveToFirst()) it.getInt(0) else null }
    }

    private fun positions(account: Long?, limit: String? = null, albumId: Long? = null): List<ReadingPosition> =
        readableDatabase.query(
            "reading_progress", arrayOf("album_id", "album_title", "chapter_id", "page"),
            if (albumId == null) "account_id = ?" else "account_id = ? AND album_id = ?",
            listOfNotNull((account ?: 0L).toString(), albumId?.toString()).toTypedArray(),
            null, null, "updated_at DESC, album_id DESC", limit,
        ).use { cursor ->
            buildList {
                while (cursor.moveToNext()) add(ReadingPosition(cursor.getLong(0), cursor.getString(1), cursor.getLong(2), cursor.getInt(3)))
            }
        }
}

internal data class ChapterRecord(val album: Long, val chapter: Long, val page: Int, val read: Boolean, val updated: Long)
internal data class PageBookmark(val chapter: Long, val page: Int, val title: String, val updated: Long = System.currentTimeMillis(), val previewPath: String? = null)
