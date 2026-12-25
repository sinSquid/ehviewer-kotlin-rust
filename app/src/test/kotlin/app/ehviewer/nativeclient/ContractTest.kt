package app.ehviewer.nativeclient

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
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

    @Test fun siteFavoriteReadsCoalesceAndKeepGalleryAndSessionSeparate() = runBlocking {
        val release = CompletableDeferred<Unit>()
        val calls = mutableListOf<Pair<String, String>>()
        val cache = SiteFavorites { book, category ->
            calls += book to category
            release.await()
            JSONObject().put("current", category)
        }

        val first = async(start = CoroutineStart.UNDISPATCHED) { cache.get("a") }
        val second = async(start = CoroutineStart.UNDISPATCHED) { cache.get("a") }
        assertEquals(listOf("a" to ""), calls)
        release.complete(Unit)
        assertSame(first.await(), second.await())
        cache.get("a")
        assertEquals(1, calls.size)

        cache.get("a", "3")
        assertEquals("3", cache.get("a").getString("current"))
        assertEquals("", cache.get("b").getString("current"))
        assertFalse(SiteFavorites { _, _ -> JSONObject() }.get("a").has("current"))
        assertEquals(listOf("a" to "", "a" to "3", "b" to ""), calls)
    }

    @Test fun failedSiteFavoriteMutationKeepsConfirmedCategory() = runBlocking {
        val cache = SiteFavorites { _, category ->
            check(category.isEmpty())
            JSONObject().put("current", "3")
        }
        cache.get("a")
        assertTrue(runCatching { cache.get("a", "4") }.isFailure)
        assertEquals("3", cache.get("a").getString("current"))
    }

    @Test fun finishedDownloadOnlyAllowsFileRemovalAndRepair() {
        for (action in listOf("pause", "resume", "cancel", "forget", "group", "pin")) {
            assertFalse(action, canDownload(action, "complete"))
        }
        assertTrue(canDownload("delete", "complete"))
        assertTrue(canDownload("repair", "complete"))
        assertTrue(canDownload("pause", "running"))
        assertTrue(canDownload("resume", "login"))
        assertTrue(canDownload("resume", "limit"))
    }

}
