package app.jasmine.nativeclient

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

/** Total attempts includes the first request. Writes never pass through this policy. */
internal object LoginValidation {
    suspend fun run(
        wait: suspend (Long) -> Unit = { delay(it) },
        check: suspend () -> Unit,
    ): ApiFailure? {
        var last: ApiFailure? = null
        for (backoff in listOf(0L, 3_000L, 10_000L)) {
            if (backoff != 0L) wait(backoff)
            try {
                check()
                return null
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApiFailure) {
                last = e
                if (e.loginRejected || !e.retryable) return e
            }
        }
        return last
    }

    fun description(failure: ApiFailure): String = when {
        failure.kind == "http" && failure.code != null && failure.code in 500L..599L ->
            "API 线路异常（" + failure.code + "），登录状态待验证"
        failure.kind == "timeout" -> "API 校验超时，登录状态待验证"
        failure.kind in setOf("connection", "network") -> "API 线路连接失败，登录状态待验证"
        failure.rateLimited -> "API 请求受限，稍后重试"
        else -> "暂时无法确认登录状态"
    }
}
