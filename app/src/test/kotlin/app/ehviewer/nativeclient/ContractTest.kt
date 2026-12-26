package app.ehviewer.nativeclient

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ContractTest {
    @Test fun proxyMigrationAndRouteIsolation() {
        assertEquals(ProxyMode.System, ProxyMode.restore(null, ""))
        assertEquals(ProxyMode.Custom, ProxyMode.restore(null, "http://localhost:8080"))
        assertEquals(ProxyMode.Direct, ProxyMode.restore("Direct", "http://localhost:8080"))
        val settings = NetworkSettings(ProxyMode.System, "http://localhost:8888", "18")
        val vpn = SystemProxy("127.0.0.1", 3128, listOf("*.example.org"))
        assertEquals("http://127.0.0.1:3128", settings.payload(vpn).getString("proxy"))
        assertEquals("*.example.org", settings.payload(vpn).getJSONArray("exclusions").getString(0))
        assertEquals("", settings.payload(null).getString("proxy"))
        assertEquals("http://127.0.0.1:4567", settings.payload(vpn.copy(port = 4567)).getString("proxy"))
        assertEquals("http://[::1]:3128", settings.payload(vpn.copy(host = "::1")).getString("proxy"))
        assertEquals("", settings.copy(mode = ProxyMode.Direct).payload(vpn).getString("proxy"))
        val custom = settings.copy(mode = ProxyMode.Custom).payload(vpn)
        assertEquals(settings.address, custom.getString("proxy"))
        assertEquals(0, custom.getJSONArray("exclusions").length())
        assertTrue(runCatching { settings.payload(vpn.copy(port = -1)) }.isFailure)
    }

    @Test fun diagnosticReportDistinguishesProxyAndPartialFailure() {
        val proxy = JSONObject().put("proxied", true).put("dnsMs", 0).put("tcpMs", 2)
            .put("tunnelMs", 12).put("failure", "tls")
        val summary = formatProbe(proxy)
        assertTrue("代理隧道" in summary && "TLS 握手失败" in summary)
        assertFalse("请求到首字节" in summary)
        assertTrue("HTTP 200" in formatProbe(JSONObject().put("status", 200)))
    }

    @Test fun pageProgressUsesActualLengthAndLimitsRetry() {
        val data = JSONObject().put("stage", "transfer").put("bytes", 1024)
        val unknown = PageProgress.from(data)
        assertTrue(unknown.canRetry)
        assertFalse(unknown.label().contains("%"))
        assertTrue(unknown.label().contains("1 KiB"))
        val known = PageProgress.from(data.put("total", 4096))
        assertTrue(known.label().contains("25%"))
        assertFalse(PageProgress.from(data.put("retry", true)).canRetry)
        assertFalse(PageProgress("queue", 0, 0, false).canRetry)
    }

    @Test fun initialization() {
        assertNotNull(initialize("db", 1) { error("unexpected request") })
        assertNull(initialize("db", VERSION) {
            assertEquals(5, JSONObject(it).getInt("version"))
            """{"data":{"ready":true}}"""
        })
        assertEquals("未知核心错误", initialize("db", VERSION) { """{"error":"new"}""" })
    }

    @Test fun samplingRespectsCropAndBitmapBudget() {
        assertEquals(4, coverSample(1200, 1600, 300, 400))
        assertEquals(2, coverSample(900, 1600, 300, 400))
        assertEquals(1, coverSample(100, 120, 300, 400))
        assertEquals(2, readerSample(4096, 4096, 1440, 2800, true, false))
        assertEquals(2, readerSample(1080, 12000, 1080, 2400, true, false))
        assertEquals(4, readerSample(1080, 12000, 1080, 2400, true, true))
        assertEquals(1, readerSample(1600, 2000, 1080, 2400, true, true))
    }

    @Test fun pendingDownloadUsesRemoteCoverUntilPageZeroExists() {
        val row = JSONObject().put("cover","remote").put("id",7).put("state","queued")
        assertEquals("remote", row.shelfCover())
        assertEquals("local:7:0", row.put("done",1).shelfCover())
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
