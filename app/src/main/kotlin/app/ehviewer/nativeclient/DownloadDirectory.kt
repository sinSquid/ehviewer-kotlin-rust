package app.ehviewer.nativeclient

import android.content.Context
import android.net.Uri
import android.util.Base64
import androidx.documentfile.provider.DocumentFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.security.MessageDigest

private val transfer = Mutex()

private fun InputStream.digest():ByteArray = use {
    val hash=MessageDigest.getInstance("SHA-256")
    val buffer=ByteArray(65536)
    while(true) {
        val n=it.read(buffer)
        if(n<0) break
        hash.update(buffer,0,n)
    }
    hash.digest()
}


internal class PageSource(private val resolver: android.content.ContentResolver, val path:String) {
    fun inputStream():InputStream {
        if(!path.startsWith("content://")) return File(path).inputStream()
        try { return requireNotNull(resolver.openInputStream(Uri.parse(path))) }
        catch(e:Exception){throw java.io.IOException("离线文件无法读取，请重新授权或修复下载",e)}
    }
    fun decode(options:android.graphics.BitmapFactory.Options)=inputStream().use {
        android.graphics.BitmapFactory.decodeStream(it,null,options)
    }
    fun bounds(): android.util.Size {
        val options=android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds=true }
        decode(options)
        check(options.outWidth > 0 && options.outHeight > 0) { "无效图片尺寸" }
        return android.util.Size(options.outWidth, options.outHeight)
    }
    fun copyTo(target:File):File {
        inputStream().use {input->target.outputStream().use{input.copyTo(it)}}
        return target
    }
}
private fun InputStream.checksum()=Base64.encodeToString(digest(),Base64.NO_WRAP)

internal suspend fun auditOffline(ctx: Context, api: Api, data: JSONObject, first: Int, count: Int) =
    withContext(Dispatchers.IO) {
        val tree = data.str("tree")
        val docs = if (tree.isBlank()) emptyMap() else {
            val root = DocumentFile.fromTreeUri(ctx, Uri.parse(tree))
            if (root?.canRead() != true) throw java.io.IOException("目录授权不可用")
            api.records("documents", data.getJSONObject("gallery")).associateBy { it.getInt("index") }
        }
        for (offset in 0 until count) {
            kotlinx.coroutines.delay(if (offset == 0) 1L else 150L)
            val index = (first + offset) % count
            val uri = docs[index]?.str("uri").orEmpty()
            val digest = if (uri.isBlank()) "" else try {
                PageSource(ctx.contentResolver, uri).inputStream().use { it.checksum() }
            } catch (_: java.io.IOException) { "" }
            val result = api.call("audit_page", "id" to data.str("downloadId"), "index" to index.toString(),
                "uri" to uri, "digest" to digest)
            if (result.optBoolean("changed")) break
        }
    }

private fun storePage(ctx:Context,tree:Uri,name:String,index:Int,source:PageSource):JSONObject {
    val root=requireNotNull(DocumentFile.fromTreeUri(ctx,tree))
    check(root.canWrite() && root.canRead())
    val folder=root.findFile(name) ?: requireNotNull(root.createDirectory(name))
    val digest=source.inputStream().checksum()
    val filename="$index.img"
    val resolver=ctx.contentResolver
    val existing=folder.findFile(filename)
    val target=if(existing!=null && runCatching{PageSource(resolver,existing.uri.toString()).inputStream().checksum()==digest}.getOrDefault(false)) existing
    else {
        val file=requireNotNull(folder.createFile("application/octet-stream",if(existing==null)filename else "$index-${java.util.UUID.randomUUID()}.img"))
        try {
            requireNotNull(resolver.openOutputStream(file.uri)).use{output->source.inputStream().use{it.copyTo(output)}}
            check(PageSource(resolver,file.uri.toString()).inputStream().checksum()==digest)
            file
        } catch(e:Exception){file.delete();throw e}
    }
    return JSONObject().put("uri",target.uri.toString()).put("digest",digest)
}

private fun folder(api:Api,row:JSONObject)="EHViewer-${api.site}-${row.getLong("gid")}-${row.getLong("id")}"

internal suspend fun externalStep(ctx:Context,api:Api,step:JSONObject,lease: Pair<String,String>)=withContext(Dispatchers.IO){
    transfer.withLock {
        val tree=Uri.parse(step.getString("tree"))
        val index=step.getInt("index")
        try {
            var source=step.str("source")
            if(source.isEmpty()){
                val uri=step.getString("uri")
                val ok=runCatching { PageSource(ctx.contentResolver,uri).inputStream().checksum()==step.getString("digest") }.getOrDefault(false)
                if(!ok){
                    check(DocumentFile.fromTreeUri(ctx,tree)?.canWrite()==true)
                    val retry=api.call("step",lease,"repair" to "${step.getLong("id")}/$index")
                    if(retry.str("id")!=step.str("id")||retry.str("index")!=index.toString()||retry.str("source").isEmpty())return@withLock
                    source=retry.getString("source")
                }
            }
            if(source.isNotEmpty()){
                val saved=storePage(ctx,tree,folder(api,step),index,PageSource(ctx.contentResolver,source))
                step.put("uri",saved.getString("uri")).put("digest",saved.getString("digest"))
            }
        }catch(e:kotlinx.coroutines.CancellationException){throw e}
        catch(_:Exception){step.put("failed",true)}
        api.call("ack","result" to step.toString())
    }
}

internal suspend fun syncDirectory(ctx:Context,api:Api,tree:Uri,entries:List<JSONObject>) =
    withContext(Dispatchers.IO) {
        transfer.withLock {
            for(entry in entries.filter{it.str("state")=="complete"}) {
                val docs=api.records("documents",entry).associateBy{it.getInt("index")}
                val pages=org.json.JSONArray()
                repeat(entry.getInt("total")) {i->
                    val source=docs[i]?.getString("uri") ?: File(entry.getString("dir"),i.toString()).path
                    val stored=storePage(ctx,tree,folder(api,entry),i,PageSource(ctx.contentResolver,source))
                    if(docs[i]!=null)check(stored.str("digest")==docs[i]?.str("digest"))
                    pages.put(stored)
                }
                api.records("migrate",entry,0,"tree" to tree.toString(),"pages" to pages.toString())
            }
        }
    }

internal suspend fun removeDownload(ctx:Context,api:Api,entry:JSONObject)=withContext(Dispatchers.IO){
    transfer.withLock {
        if(entry.str("tree").isNotBlank()){
            api.records("pause",entry)
            val root=requireNotNull(DocumentFile.fromTreeUri(ctx,Uri.parse(entry.str("tree"))))
            check(root.canRead() && root.canWrite())
            val docs=api.records("documents",entry)
            val indexed=root.findFile(folder(api,entry))?.listFiles()?.associateBy{it.uri.toString()}.orEmpty()
            val files=docs.mapNotNull { page->
                val file=indexed[page.str("uri")] ?: return@mapNotNull null
                check(PageSource(ctx.contentResolver,file.uri.toString()).inputStream().checksum()==page.str("digest"))
                file
            }
            files.forEach{check(it.delete())}
        }
        api.records("delete",entry)
    }
}
