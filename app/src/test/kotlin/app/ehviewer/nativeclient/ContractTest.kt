package app.ehviewer.nativeclient

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ContractTest {
    @Test fun initialization() {
        assertNotNull(initialize("db", 1) { error("unexpected request") })
        assertNull(initialize("db", 2) {
            assertEquals(2, JSONObject(it).getInt("version"))
            """{"data":{"ready":true}}"""
        })
        assertEquals("未知核心错误", initialize("db", 2) { """{"error":"new"}""" })
    }

    @Test fun optionalFieldsAndLastPage() {
        val gallery = """{"gid":1,"site":"eh","token":"a","title":"A"}"""
        val list = JSONObject("""{"items":[$gallery]}""").listing()
        assertNull(list.items.single().cover)
        for (count in 1..2) {
            val detail = JSONObject("""{"gallery":$gallery,"tags":[],"previews":[{"index":${count-1},"page_token":"b"}]}""").detail()
            assertEquals(count-1, detail.previews.single().index)
        }
    }
}
