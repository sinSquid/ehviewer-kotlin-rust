package app.ehviewer.nativeclient

import org.json.JSONObject

internal object NativeCore {
    init { System.loadLibrary("ehviewer_core") }

    external fun interfaceVersion(): Int
    external fun request(payload: String): String?
}

internal const val VERSION = 5

internal data class Gallery(val site: String, val gid: Long, val token: String, val title: String,
                            val cover: String?, val pageCount: Int?)
internal data class Listing(val items: List<Gallery>, val next: String?, val previous: String?)
internal data class Preview(val index: Int, val pageToken: String, val thumbnail: String?)
internal data class Detail(val gallery: Gallery, val tags: List<String>, val previews: List<Preview>)
internal data class ImageResult(val index: Int, val url: String)

private fun JSONObject.text(key: String) = if (isNull(key)) null else getString(key)
private fun JSONObject.gallery() = Gallery(
    getString("site"), getLong("gid"), getString("token"), getString("title"),
    text("cover"), if (isNull("page_count")) null else getInt("page_count")
)

internal fun JSONObject.listing(): Listing {
    val items = getJSONArray("items")
    return Listing(List(items.length()) { items.getJSONObject(it).gallery() }, text("next"), text("previous"))
}

internal fun JSONObject.preview() = Preview(getInt("index"), getString("page_token"), text("thumbnail"))

internal fun JSONObject.detail(): Detail {
    val tags = getJSONArray("tags")
    val previews = getJSONArray("previews")
    return Detail(getJSONObject("gallery").gallery(), List(tags.length()) { tags.getString(it) },
        List(previews.length()) { previews.getJSONObject(it).preview() })
}

internal fun JSONObject.image() = ImageResult(getInt("index"), getString("url"))

internal fun initialize(path: String, version: Int, send: (String) -> String?): String? {
    if (version != VERSION) return "核心版本不匹配"
    val payload = JSONObject().put("version", VERSION).put("op", "initialize").put("database", path)
    val response = JSONObject(send(payload.toString()) ?: return "核心无响应")
    return when (response.text("error")) {
        "version_mismatch" -> "核心版本不匹配"
        "storage" -> "无法打开本地数据库"
        null -> if (response.optJSONObject("data")?.optBoolean("ready") == true) null else "核心未就绪"
        else -> "未知核心错误"
    }
}
