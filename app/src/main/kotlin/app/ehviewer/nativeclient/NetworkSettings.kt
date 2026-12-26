package app.ehviewer.nativeclient

import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.Proxy
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
import java.util.concurrent.atomic.AtomicLong

internal enum class ProxyMode(val label: String) {
    System("跟随系统"), Direct("直接连接"), Custom("自定义代理");

    companion object {
        fun restore(saved: String?, address: String) =
            entries.firstOrNull { it.name == saved } ?: if (address.isBlank()) System else Custom
    }
}

internal data class NetworkSettings(val mode: ProxyMode, val address: String, val timeout: String) {
    companion object {
        fun read(prefs: SharedPreferences): NetworkSettings {
            val address = prefs.getString("proxy", "").orEmpty()
            val mode = ProxyMode.restore(prefs.getString("proxyMode", null), address)
            return NetworkSettings(mode, address, prefs.getString("timeout", "18") ?: "18")
        }
    }
}

internal data class SystemProxy(val host: String, val port: Int, val exclusions: List<String>) {
    fun url(): String {
        require(host.isNotBlank() && port in 1..65535)
        return URI("http", null, host, port, null, null, null).toASCIIString()
    }
}

internal fun NetworkSettings.payload(system: SystemProxy?): JSONObject {
    val inherited = system.takeIf { mode == ProxyMode.System }
    val proxy = when (mode) {
        ProxyMode.System -> inherited?.url().orEmpty()
        ProxyMode.Direct -> ""
        ProxyMode.Custom -> address.trim().also { require(it.isNotEmpty()) }
    }
    return JSONObject().put("version", VERSION).put("op", "network")
        .put("timeout", timeout).put("proxy", proxy)
        .put("exclusions", JSONArray(inherited?.exclusions.orEmpty()))
}

// WorkManager may start the process without ever creating an Activity.
class ViewerApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        NetworkSettingsManager.start(this)
    }
}

internal object NetworkSettingsManager {
    private lateinit var connectivity: ConnectivityManager
    private lateinit var prefs: SharedPreferences
    private val revision = AtomicLong(1)
    @Volatile private var installed = 0L

    fun start(context: Context) {
        prefs = context.getSharedPreferences("ui", Context.MODE_PRIVATE)
        connectivity = requireNotNull(context.getSystemService(ConnectivityManager::class.java))
        connectivity.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) { revision.incrementAndGet() }
            override fun onLost(network: Network) { revision.incrementAndGet() }
            override fun onLinkPropertiesChanged(network: Network, properties: LinkProperties) {
                revision.incrementAndGet()
            }
        })
        ContextCompat.registerReceiver(context, object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) { revision.incrementAndGet() }
        }, IntentFilter(Proxy.PROXY_CHANGE_ACTION), ContextCompat.RECEIVER_NOT_EXPORTED)
    }

    // Only called on an IO dispatcher. A change during setup leaves a newer revision pending.
    fun ensure() {
        if (installed == revision.get()) return
        synchronized(this) {
            val target = revision.get()
            if (installed != target) install(NetworkSettings.read(prefs), target)
        }
    }

    suspend fun save(settings: NetworkSettings) = withContext(Dispatchers.IO) {
        synchronized(this@NetworkSettingsManager) {
            install(settings, revision.get())
            prefs.edit {
                putString("proxyMode", settings.mode.name)
                putString("proxy", settings.address)
                putString("timeout", settings.timeout)
            }
        }
    }

    private fun install(settings: NetworkSettings, target: Long) {
        val payload = try {
            val proxy = if (settings.mode == ProxyMode.System) connectivity.defaultProxy else null
            settings.payload(proxy?.let { SystemProxy(it.host.orEmpty(), it.port, it.exclusionList.toList()) })
        } catch (_: Exception) {
            throw ApiError("proxy_config", "代理不可用，请检查系统或应用代理设置")
        }
        val result = JSONObject(NativeCore.request(payload.toString()) ?: "{}")
        if (!result.has("data")) throw ApiError("proxy_config", "网络设置失败，请检查代理地址和端口")
        installed = target
    }
}
