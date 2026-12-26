package app.ehviewer.nativeclient

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Test
import org.junit.Assert.*
import org.junit.Assume.assumeTrue

class DirectoryTest {
    @Test fun verifiedPages() = runBlocking {
        val ctx=InstrumentationRegistry.getInstrumentation().targetContext
        val prefs=ctx.getSharedPreferences("ui",0)
        val tree=prefs.getString("tree-eh-guest",null)
        assumeTrue(tree!=null)
        val root=requireNotNull(DocumentFile.fromTreeUri(ctx,Uri.parse(tree)))
        val folder=requireNotNull(root.createDirectory("test-${System.nanoTime()}"))
        val db=File(ctx.cacheDir,"test-${System.nanoTime()}.db")
        val api=Api("eh","",db.path,ctx.contentResolver)
        val book=JSONObject("""{"url":"https://e-hentai.org/g/101/abc/","title":"Offline test","page_count":3}""")
        val sample=File(ctx.cacheDir,"image-${System.nanoTime()}")
        // Synthetic images replace the network step. Reproduce its queued -> running claim
        // in this isolated fixture before submitting the document acknowledgement.
        fun claim() {
            android.database.sqlite.SQLiteDatabase.openDatabase(db.path, null, 0).use { fixture ->
                fixture.execSQL("UPDATE download SET state='running' WHERE state='queued'")
            }
        }
        try {
            check(initialize(db.path,NativeCore.interfaceVersion(),NativeCore::request)==null)
            val entry=api.records("enqueue",book,0,"detail" to JSONObject().put("gallery",book).toString(),"tree" to folder.uri.toString()).single()
            claim()
            for(i in 0..2) {
                val bitmap=Bitmap.createBitmap(90,120,Bitmap.Config.ARGB_8888)
                bitmap.eraseColor(android.graphics.Color.rgb(40,60,80+i))
                sample.outputStream().use{ check(bitmap.compress(Bitmap.CompressFormat.PNG,100,it)) }
                val staged=JSONObject(entry.toString()).put("index",i).put("source",sample.path)
                if(i==1) {
                    api.records("pause",book)
                    assertTrue(api.call("step").getBoolean("idle"))
                    api.records("resume",book)
                    assertFalse(api.call("ack","result" to staged.toString()).getBoolean("accepted"))
                    claim()
                }
                api.withImageLease { lease -> externalStep(ctx,api,staged,lease) }
                assertEquals(i+1,api.records().single().getInt("done"))
                sample.delete()
            }
            assertEquals("complete",api.records().single().str("state"))
            val d=api.call("library","action" to "offline","entry" to book.toString())
            assertEquals(3,d.rows("previews").size)
            assertNotNull(api.cover(d.getJSONObject("gallery").str("cover"), androidx.compose.ui.unit.IntSize(45,60)))
            for(i in 0..2){
                val path=api.call("reader","book" to book.str("url"),"index" to "$i","count" to "3","offline" to "true").getString("path")
                assertTrue(path.startsWith("content://"))
                val bitmap=PageSource(ctx.contentResolver,path).decode(BitmapFactory.Options())!!
                assertEquals(80+i,android.graphics.Color.blue(bitmap.getPixel(0,0)))
            }
            val kept=api.records("documents",entry)
            api.records("forget",entry)
            assertTrue(api.records("documents",entry).isEmpty())
            assertTrue(PageSource(ctx.contentResolver,kept.first().str("uri")).inputStream().use{it.read()>=0})
            val again=api.records("enqueue",book,0,"detail" to JSONObject().put("gallery",book).toString(),"tree" to folder.uri.toString()).single()
            claim()
            kept.forEachIndexed { index,doc->
                val page=JSONObject(again.toString()).put("index",index).put("uri",doc.str("uri")).put("digest",doc.str("digest"))
                assertTrue(api.call("ack","result" to page.toString()).getBoolean("accepted"))
            }
            removeDownload(ctx,api,again)
            val child=folder.listFiles().single()
            assertTrue(child.listFiles().isEmpty())
        } finally {
            folder.delete()
            sample.delete()
            db.delete()
        }
        Unit
    }
}
