package app.ehviewer.nativeclient

import android.graphics.Bitmap
import androidx.compose.ui.unit.IntSize
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ImagePipelineTest {
    @Test fun localPagesAndSharedCover() = runBlocking {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val root = File(ctx.cacheDir, "images-${System.nanoTime()}")
        check(root.mkdir())
        try {
            val api = Api("eh", "", File(root, "gallery.db").path, ctx.contentResolver)
            val book = JSONObject("""{"url":"https://e-hentai.org/g/101/abc/","title":"Fixture","page_count":3}""")
            val row = api.records("enqueue", book, 0, "detail" to JSONObject().put("gallery", book).toString()).single()
            val directory = File(row.getString("dir"))
            check(directory.mkdirs())
            val sizes = listOf(1200 to 1600, 1080 to 12000, 300 to 110)
            sizes.forEachIndexed { i, (w, h) ->
                val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.RGB_565)
                File(directory, i.toString()).outputStream().use {
                    check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
                }
                bitmap.recycle()
            }
            val url = "local:${row.getLong("id")}:0"
            val covers = List(8) { async { requireNotNull(api.cover(url, IntSize(300,400))).bitmap } }.awaitAll()
            assertTrue(covers.all { it === covers.first() })
            assertEquals(300, covers.first().width)
            api.call("cache", "cap" to "0")
            suspend fun read(index: Int) = api.withImageLease { lease ->
                api.call("reader", lease, "book" to book.str("url"), "count" to "3",
                    "offline" to "true", "index" to index.toString())
            }
            sizes.forEachIndexed { i, (w, h) ->
                val page = read(i)
                assertTrue(page.getBoolean("local"))
                assertEquals(w, page.getInt("width"))
                assertEquals(h, page.getInt("height"))
                val source = PageSource(ctx.contentResolver, page.getString("path"))
                val bounds = page.imageBounds(source)
                val sample = readerSample(w, h, 1080, 2400, vertical = true, paged = false)
                assertNull(decodeWithinBudget(source, bounds, sample, 1))
                val decoded = requireNotNull(decodeWithinBudget(source, bounds, sample, 16 * 1024 * 1024))
                assertEquals(w / sample, decoded.bitmap.width)
                assertEquals(h / sample, decoded.bitmap.height)
                assertEquals(h, decoded.height)
                decoded.bitmap.recycle()
            }
            assertTrue(File(directory,"1").delete())
            assertEquals("missing", (runCatching { read(1) }.exceptionOrNull() as ApiError).code)
        } finally {
            root.deleteRecursively()
        }
        Unit
    }
}
