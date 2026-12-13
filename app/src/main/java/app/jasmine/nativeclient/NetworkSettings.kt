package app.jasmine.nativeclient

import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.RadioButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.foundation.layout.width
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
import java.util.Locale

internal enum class NetworkRoute(val title: String, val defaultOrigin: String, val initialHosts: List<String>) {
    Api("API 线路", "https://www.cdngwc.net", listOf(
        "www.cdnutc.club", "www.cdnutc.me", "www.cdnutc.cc", "www.cdnbtd.cc", "www.cdngwc.net", "www.cdngwc.club",
    )),
    Images("图源线路", "https://cdn-msp.jmdanjonproxy.vip", listOf(
        "cdn-msp.jmdanjonproxy.vip", "cdn-msp2.jmdanjonproxy.vip", "cdn-msp3.jmdanjonproxy.vip",
        "cdn-msp12.jmdanjonproxy.xyz", "cdn-msp.jmapiproxy1.cc", "cdn-msp.jmapiproxy3.cc",
        "cdn-msp2.jmapiproxy1.cc", "cdn-msp2.jmapiproxy3.cc", "cdn-msp3.jmapiproxy3.cc",
        "tencent.jmdanjonproxy.xyz",
    ));

    val key: String get() = name.lowercase(Locale.ROOT)
}

internal data class NetworkSettings(val api: String = "", val images: String = "", val proxy: String = "",
    val periodic: Boolean = false, val minutes: Int = 15) {
    fun encode(): String = JSONObject().put("api", api).put("images", images).put("proxy", proxy).put("periodic", periodic).put("minutes", minutes).toString()

    fun origin(route: NetworkRoute): String = when (route) {
        NetworkRoute.Api -> api
        NetworkRoute.Images -> images
    }.ifEmpty { route.defaultOrigin }

    fun withOrigin(route: NetworkRoute, origin: String): NetworkSettings {
        val override = origin.takeUnless { it == route.defaultOrigin }.orEmpty()
        return when (route) {
            NetworkRoute.Api -> copy(api = override)
            NetworkRoute.Images -> copy(images = override)
        }
    }

    fun validated(): NetworkSettings? {
        val checkedApi = if (api.isBlank()) "" else httpsOrigin(api) ?: return null
        val checkedImages = if (images.isBlank()) "" else httpsOrigin(images) ?: return null
        val checkedProxy = proxy.trim()
        if (!validProxy(checkedProxy)) return null
        return copy(api = checkedApi, images = checkedImages, proxy = checkedProxy)
    }

    companion object {
        val intervals = listOf(5, 15, 30)
        const val key = "network"

        fun decode(raw: String?): NetworkSettings = runCatching {
            val json = JSONObject(raw ?: "{}")
            NetworkSettings(json.optString("api"), json.optString("images"), json.optString("proxy"), json.optBoolean("periodic"),
                json.optInt("minutes").takeIf { it in intervals } ?: 15)
                .validated() ?: NetworkSettings()
        }.getOrDefault(NetworkSettings())

        fun apiOrigin(raw: String?): String = raw?.let(::httpsOrigin) ?: NetworkRoute.Api.defaultOrigin
    }
}

private fun httpsOrigin(input: String): String? = runCatching {
    val text = input.trim()
    if (text.isEmpty() || text.length > 320) return null
    val uri = URI(if ("://" in text) text else "https://$text")
    if (!uri.scheme.equals("https", ignoreCase = true) || uri.host == null || uri.userInfo != null ||
        uri.query != null || uri.fragment != null || uri.path !in listOf("", "/") ||
        (uri.port != -1 && uri.port !in 1..65535)
    ) return null
    val port = if (uri.port == 443) -1 else uri.port
    URI("https", null, uri.host.lowercase(Locale.ROOT), port, null, null, null).toString()
}.getOrNull()

private fun validProxy(text: String): Boolean = text.isEmpty() || runCatching {
    val uri = URI(text)
    uri.scheme in setOf("http", "https", "socks5", "socks5h") && uri.host != null &&
        (uri.port == -1 || uri.port in 1..65535) && uri.query == null && uri.fragment == null &&
        (uri.path.isEmpty() || uri.path == "/")
}.getOrDefault(false)

internal data class RouteDirectory(
    val api: List<String> = emptyList(),
    val images: List<String> = emptyList(),
    val customApi: List<String> = emptyList(),
    val customImages: List<String> = emptyList(),
) {
    fun official(route: NetworkRoute): List<String> {
        val discovered = if (route == NetworkRoute.Api) api else images
        return discovered.ifEmpty { route.initialHosts.map { "https://$it" } }
    }

    fun custom(route: NetworkRoute): List<String> = if (route == NetworkRoute.Api) customApi else customImages

    fun hosts(route: NetworkRoute, selected: String): List<String> =
        (listOf(route.defaultOrigin) + official(route) + custom(route) + selected).distinct()

    fun encode(): String = JSONObject()
        .put("api", JSONArray(api))
        .put("images", JSONArray(images))
        .put("customApi", JSONArray(customApi))
        .put("customImages", JSONArray(customImages))
        .toString()

    companion object {
        const val key = "network_routes"

        fun decode(raw: String?, saved: NetworkSettings): RouteDirectory {
            if (raw == null) {
                val initial = RouteDirectory()
                val api = saved.origin(NetworkRoute.Api)
                val images = saved.origin(NetworkRoute.Images)
                return initial.copy(
                    customApi = listOf(api).filterNot(initial.official(NetworkRoute.Api)::contains),
                    customImages = listOf(images).filterNot(initial.official(NetworkRoute.Images)::contains),
                )
            }
            return runCatching {
                val value = JSONObject(raw)
                RouteDirectory(value.origins("api"), value.origins("images"),
                    value.origins("customApi"), value.origins("customImages"))
            }.getOrDefault(RouteDirectory())
        }
    }
}

internal data class RouteRefresh(val api: List<String>, val images: List<String>) {
    companion object {
        fun decode(value: JSONObject) = RouteRefresh(value.origins("api"), value.origins("images"))
    }
}

private fun JSONObject.origins(key: String): List<String> {
    val values = optJSONArray(key) ?: return emptyList()
    return (0 until values.length()).mapNotNull { httpsOrigin(values.optString(it, "")) }.distinct()
}

internal data class RouteMeasurement(val milliseconds: Long, val firstByte: Long, val transfer: Long) {
    val label get() = if (milliseconds < 0) "限流冷却中" else "${milliseconds} ms · 首字节 ${firstByte} / 传输 ${transfer} ms"
}
internal data class RouteChoice(val settings: NetworkSettings, val samples: Map<Pair<NetworkRoute, String>, RouteMeasurement?>) {
    fun forAutomaticUse(current: NetworkSettings, allowApi: Boolean): NetworkSettings =
        if (allowApi) settings else settings.copy(api = current.api)
}

// Called on the main dispatcher; probes themselves run on IO.
internal class RouteOptimizer(private val scope: kotlinx.coroutines.CoroutineScope,
    private val probe: suspend (NetworkSettings, NetworkRoute) -> JSONObject) {
    private val flights = mutableMapOf<Pair<NetworkSettings, RouteDirectory>, kotlinx.coroutines.Deferred<RouteChoice>>()
    fun cancelBackgroundWork() {
        flights.values.toList().forEach { it.cancel() }
        flights.clear()
    }

    private val permits = Semaphore(2)

    suspend fun measure(base: NetworkSettings, route: NetworkRoute, host: String): RouteMeasurement? = permits.withPermit {
        try {
            val data = probe(base.withOrigin(route, host), route)
            if (route == NetworkRoute.Api) ApiRoutes.record(host, "probe", true, data.getLong("milliseconds"), data.getLong("first_byte_ms"))
            RouteMeasurement(data.getLong("milliseconds"), data.getLong("first_byte_ms"), data.getLong("transfer_ms"))
        } catch (e: CancellationException) { throw e }
        catch (e: ApiFailure) { if (e.rateLimited) RouteMeasurement(-1, 0, 0) else null }
        catch (_: Exception) { null }
    }

    suspend fun choose(base: NetworkSettings, routes: RouteDirectory): RouteChoice {
        val key = base to routes
        flights[key]?.let { return it.await() }
        val flight = scope.async(start = kotlinx.coroutines.CoroutineStart.LAZY) { evaluate(base, routes) }
        flights[key] = flight
        flight.invokeOnCompletion { flights.remove(key, flight) }
        flight.start()
        return flight.await()
    }

    private suspend fun evaluate(base: NetworkSettings, routes: RouteDirectory): RouteChoice = coroutineScope {
        val results = NetworkRoute.entries.flatMap { route ->
            val selected = base.origin(route)
            (listOf(selected) + routes.hosts(route, selected)).distinct().map { host ->
                async { (route to host) to measure(base, route, host) }
            }
        }.awaitAll().toMap().toMutableMap()
        var best = base
        for (route in NetworkRoute.entries) {
            val current = base.origin(route)
            if (results[route to current]?.milliseconds == -1L) continue
            val winner = results.filter { it.key.first == route && (it.value?.milliseconds ?: -1) >= 0 }
                .minByOrNull { it.value!!.milliseconds } ?: continue
            val host = winner.key.second
            fun improves(sample: RouteMeasurement, baseline: RouteMeasurement?) =
                baseline == null || sample.milliseconds < baseline.milliseconds &&
                    sample.milliseconds <= baseline.milliseconds * 0.8
            if (host == current || !improves(winner.value!!, results[route to current])) continue
            val baseline = measure(base, route, current)
            val confirmed = measure(base, route, host)
            results[route to current] = baseline
            results[route to host] = confirmed
            if (confirmed != null && confirmed.milliseconds >= 0 && baseline?.milliseconds != -1L && improves(confirmed, baseline)) best = best.withOrigin(route, host)
        }
        RouteChoice(best, results)
    }
}

@Composable
internal fun NetworkDialog(
    saved: NetworkSettings,
    onClose: () -> Unit,
    loadDirectory: suspend () -> RouteDirectory,
    saveDirectory: suspend (RouteDirectory) -> Unit,
    refresh: suspend (NetworkSettings) -> RouteRefresh,
    optimizer: RouteOptimizer,
    recommendation: String?,
    onSave: suspend (NetworkSettings) -> Unit,
) {
    var settings by remember { mutableStateOf(saved) }
    var directory by remember { mutableStateOf<RouteDirectory?>(null) }
    var expanded by remember { mutableStateOf<NetworkRoute?>(null) }
    var operation by remember { mutableStateOf<String?>(null) }
    val busy = operation != null
    var measuring by remember { mutableStateOf<Pair<NetworkRoute, String>?>(null) }
    var measurements by remember { mutableStateOf(emptyMap<Pair<NetworkRoute, String>, RouteMeasurement?>()) }
    val scope = rememberCoroutineScope()
    val colors = MaterialTheme.colorScheme
    val toast = remember { JasmineToastState() }

    LaunchedEffect(Unit) { directory = loadDirectory() }

    fun runOperation(label: String, action: suspend () -> Unit) {
        if (operation != null) return
        operation = label
        scope.launch {
            try {
                action()
            } catch (canceled: CancellationException) {
                throw canceled
            } catch (_: Exception) {
                toast.show("操作失败，请重试", ToastTone.Failure)
            } finally {
                operation = null
            }
        }
    }

    fun measure(route: NetworkRoute, origin: String) {
        if (operation != null || measuring != null) return
        val key = route to origin
        measuring = key
        scope.launch {
            try {
                measurements = measurements + (key to optimizer.measure(settings, route, origin))
            } finally {
                measuring = null
            }
        }
    }

    suspend fun selectBest(routes: RouteDirectory) {
        val starting = settings
        val choice = optimizer.choose(starting, routes)
        measurements = choice.samples
        settings = choice.settings
        val unavailable = NetworkRoute.entries.filter { route -> choice.samples.none { it.key.first == route && (it.value?.milliseconds ?: -1) >= 0 } }.map { it.title }
        toast.show(
            when (unavailable.size) {
                0 -> if (choice.settings == starting) "已检测，保留当前线路" else "已选优，保存后生效"
                1 -> "${unavailable.single()}无可用线路，另一组已选优"
                else -> "两组均无可用线路"
            },
            if (unavailable.isEmpty()) ToastTone.Success else ToastTone.Failure,
        )
    }

    JasmineDialog(
        title = "网络设置",
        onDismissRequest = onClose,
        dismissEnabled = !busy,
        scrollable = true,
        toast = toast,
        settingsWidth = true,
        footerTools = {
            FlowRow(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.End),
            ) {
                val previous = directory
                val actionColors = ButtonDefaults.textButtonColors(contentColor = colors.onSurfaceVariant)
                TextButton(
                    enabled = !busy && measuring == null && previous != null,
                    colors = actionColors,
                    onClick = {
                        if (previous == null) return@TextButton
                        runOperation("一键选优") { selectBest(previous) }
                    },
                ) { JasmineActionLabel("一键选优", operation == "一键选优", "正在测试所有线路") }
                TextButton(enabled = !busy && previous != null, colors = actionColors, onClick = {
                    if (previous == null) return@TextButton
                    runOperation("更新分流") {
                        val result = refresh(settings)
                        val next = previous.copy(
                            api = result.api.ifEmpty { previous.api },
                            images = result.images.ifEmpty { previous.images },
                        )
                        if (next != previous) saveDirectory(next)
                        directory = next
                        val summary = listOf("API" to result.api, "图源" to result.images).joinToString(" · ") { (name, hosts) ->
                            if (hosts.isEmpty()) "${name}更新失败" else "${name}已更新 ${hosts.size} 条"
                        }
                        toast.show(summary, if (result.api.isEmpty() || result.images.isEmpty()) ToastTone.Failure else ToastTone.Success)
                    }
                }) { JasmineActionLabel("更新分流", operation == "更新分流", "正在更新分流") }

            }
        },
        actions = { dismiss ->
            TextButton(enabled = !busy, onClick = dismiss) { Text("关闭") }
            SettingsGlassButton("保存", operation == "保存", "正在保存网络设置", !busy, Modifier.width(80.dp)) {
                runOperation("保存") { onSave(settings) }
            }
        },
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("定时寻优", Modifier.weight(1f))
            androidx.compose.material3.Switch(settings.periodic, { settings = settings.copy(periodic = it) }, enabled = !busy)
        }
        if (settings.periodic) SettingsNumberSelect("检查间隔", NetworkSettings.intervals, settings.minutes,
            !busy, "分钟", false) { settings = settings.copy(minutes = it) }
        if (recommendation != null && recommendation != saved.origin(NetworkRoute.Api)) {
            Text("推荐 API 线路 ${recommendation.removePrefix("https://")}", style = MaterialTheme.typography.bodySmall)
        }
        val routeRowHeight = 52.dp
        val maxVisibleRoutes = 5
        for (route in NetworkRoute.entries) {
            val selected = settings.origin(route)
            val open = expanded == route
            Surface(
                onClick = { expanded = if (open) null else route },
                enabled = !busy && directory != null,
                modifier = Modifier.fillMaxWidth().semantics {
                    stateDescription = if (open) "已展开" else "已收起"
                },
                shape = RoundedCornerShape(14.dp),
                color = if (open) colors.surfaceContainerHigh else colors.surfaceContainerLow,
            ) {
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 60.dp).padding(horizontal = 14.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(route.title, style = MaterialTheme.typography.titleMedium)
                        Text(selected.removePrefix("https://"), color = colors.onSurfaceVariant,
                            style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    SettingsExpandArrow(open)
                }
            }
            val routes = directory
            if (open && routes != null) {
                val hosts = routes.hosts(route, selected)
                LazyColumn(Modifier.fillMaxWidth().heightIn(max = routeRowHeight * maxVisibleRoutes)) {
                    items(hosts, key = { it }) { origin ->
                        val key = route to origin
                        val note = when {
                            key in measurements -> measurements[key]?.label ?: "连接失败"
                            else -> null
                        }
                        Row(
                            Modifier.fillMaxWidth().padding(start = 10.dp, end = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Row(
                                Modifier.weight(1f).heightIn(min = routeRowHeight)
                                    .selectable(
                                        selected = origin == selected, enabled = !busy, role = Role.RadioButton,
                                        onClick = { settings = settings.withOrigin(route, origin) },
                                    )
                                    .padding(horizontal = 6.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                RadioButton(selected = origin == selected, onClick = null, enabled = !busy)
                                Column(Modifier.weight(1f)) {
                                    Text(origin.removePrefix("https://"), maxLines = 2, overflow = TextOverflow.Ellipsis)
                                    if (note != null) Text(note, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                                }
                            }
                            TextButton(enabled = !busy && measuring == null, onClick = { measure(route, origin) }) {
                                JasmineActionLabel("测速", measuring == key, "正在测速")
                            }
                        }
                    }
                }
            }
        }

    }
}
