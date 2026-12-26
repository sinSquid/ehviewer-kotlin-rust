package app.ehviewer.nativeclient

import android.content.*
import android.graphics.BitmapFactory
import android.graphics.Bitmap
import androidx.compose.ui.unit.IntSize
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import java.util.concurrent.atomic.AtomicLong
import android.webkit.*
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.draw.blur
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.*
import org.json.*

internal fun JSONObject.str(k: String) = if (isNull(k)) "" else optString(k)
internal fun JSONObject.rows(k: String) = optJSONArray(k)?.let { a -> List(a.length()) { a.getJSONObject(it) } }.orEmpty()
internal fun JSONObject.labels(k: String) = optJSONArray(k)?.let { a -> List(a.length()) { a.getString(it) } }.orEmpty()

internal class ApiError(val code:String, message:String): Exception(message)

internal data class CoverImage(val bitmap: Bitmap, val cached: Boolean, val timing: ImageTiming? = null)

internal class Api(val site: String, val session: String, val db: String, private val resolver:ContentResolver?=null) {
    var loginState by mutableStateOf(if (session.isEmpty()) "未登录" else "已登录")
    val storageScope = "$site-"+session.substringBefore(";").substringAfter("=").ifEmpty{"guest"}
    val memory = ReaderBitmaps()
    private val coverSlots = Semaphore(4)
    private val coverLocks = Array(64) { Mutex() }
    var returningCovers: Map<String, Bitmap> = emptyMap()

    fun cachedCover(url: String, size: IntSize) = memory.cover("$url:$size")

    suspend fun cover(url: String, size: IntSize): CoverImage? {
        if (url.isBlank()) return null
        val key = "$url:$size"
        return coverLocks[key.hashCode() and 63].withLock {
            memory.cover(key)?.let { return@withLock CoverImage(it, true) }
            coverSlots.withPermit {
                withContext(Dispatchers.IO) {
                    withImageLease { lease ->
                        var source = call("image", "url" to url, lease)
                        var start = android.os.SystemClock.elapsedRealtime()
                        var bitmap = decodeCover(source, size, key)
                        if (bitmap == null && source.optBoolean("cacheHit")) {
                            source = call("image", "url" to url, "retry" to "yes", lease)
                            start = android.os.SystemClock.elapsedRealtime()
                            bitmap = decodeCover(source, size, key)
                        }
                        bitmap?.let {
                            val timing = ImageTiming.from(source, start)
                            CoverImage(it, source.optBoolean("cacheHit") || url.startsWith("local:"), timing)
                        }
                    }
                }
            }
        }
    }

    private suspend fun decodeCover(response: JSONObject, size: IntSize, key: String): Bitmap? {
        val file = PageSource(requireNotNull(resolver), response.getString("path"))
        return try {
            val bounds = response.imageBounds(file)
            val options = BitmapFactory.Options().apply {
                inSampleSize = coverSample(bounds.width, bounds.height, size.width, size.height)
            }
            val sample = options.inSampleSize.toLong()
            memory.reserve(key, ((bounds.width + sample - 1) / sample) * ((bounds.height + sample - 1) / sample) * 4, false)
            var result: Bitmap? = null
            try {
                result = file.decode(options)
                result
            } finally { memory.finish(key, result) }
        } catch (_: java.io.IOException) {
            null
        } catch (_: IllegalStateException) {
            null
        }
    }

    suspend fun <T> withImageLease(block: suspend (Pair<String, String>) -> T): T {
        val lease = "lease" to nextLease.incrementAndGet().toString()
        try {
            return block(lease)
        } finally {
            // JNI calls finish before withContext propagates cancellation.
            withContext(NonCancellable) { call("release_image", lease) }
        }
    }

    suspend fun call(op: String, vararg fields: Pair<String,String>): JSONObject = withContext(Dispatchers.IO) {
        if (op in networkOperations && fields.none { it.first == "offline" && it.second == "true" } &&
            !(op == "image" && fields.any { it.first == "url" && it.second.startsWith("local:") })) {
            NetworkSettingsManager.ensure()
        }
        val payload = JSONObject().put("version", VERSION).put("op", op).put("site", site)
            .put("session",session).put("database", db)
        fields.forEach { (key,value) -> payload.put(key,value) }
        val response = JSONObject(NativeCore.request(payload.toString()) ?: "{}")
        currentCoroutineContext().ensureActive()
        if (site == "eh" && session.isNotEmpty() && op in setOf("detail","list","validate")) {
            if (response.str("error") == "login") loginState = "需要重新登录"
            else if (op == "validate" && response.has("data")) loginState = "已登录"
        }
        response.optJSONObject("data") ?: throw ApiError(response.str("error"),when(response.str("error")) {
            "credentials" -> "账号或密码不正确"
            "forum_network" -> "论坛登录请求中断，请检查网络"
            "forum_redirect" -> "论坛登录跳转异常，请使用网页登录"
            "forum_session" -> "未收到完整登录会话，请使用网页登录"
            "forum_challenge" -> "论坛要求安全验证，请使用网页登录"
            "forum_post_denied" -> "论坛拒绝登录请求（403），请使用网页登录"
            "forum_redirect_denied" -> "登录跳转被拒绝（403），请使用网页登录"
            "forum_denied" -> "论坛拒绝了账密请求，请使用网页登录"
            "image_connect" -> "图片服务器连接失败"
            "image_server" -> "图片服务器暂不可用"
            "unverified" -> "暂时无法验证 EH 会话"
            "range" -> "请核对页数范围和评分（1～5）"
            "timeout" -> "网络请求超时"
            "page_deadline" -> "本页加载超过总时限"
            "stalled" -> "图片传输长时间没有进度"
            "slow" -> "图片传输速度过低"
            "cancelled" -> "本页已停止加载"
            "proxy_config" -> "代理配置无效，请检查地址和端口"
            "proxy_connect" -> "代理连接失败，请检查代理或 VPN"
            "dns" -> "域名解析失败，请检查网络或代理"
            "tcp" -> "无法连接服务器，请检查网络或代理"
            "tls" -> "安全连接失败，请检查证书和系统时间"
            "http" -> "服务器返回异常状态"
            "transfer" -> "数据传输中断，请重试"
            "original" -> "原图不可用，请切换普通图"
            "preview_missing" -> "无法获取这一页的链接"
            "expired" -> "图片链接已失效"
            "guest" -> "请先登录再访问 EX"
            "login" -> "登录无效，请重新登录"
            "denied" -> "当前账号无访问权限"
            "removed" -> "画廊已移除"
            "rate_limited" -> "请求过于频繁，请稍后重试"
            "limit" -> "站点访问额度已用尽"
            "parse" -> "无法解析站点数据"
            "invalid_link" -> "无效画廊链接"
            "missing" -> "离线文件缺失，请在离线书架的管理菜单中校验并修复"
            "storage" -> "无法读取本地记录"
            else -> "网络请求失败"
        })
    }
}

private val networkOperations = setOf(
    "list", "detail", "image", "reader", "preload", "preview_batch", "step",
    "signin", "validate", "check_ex", "dictionary", "quota", "diagnose"
)
private val nextLease = AtomicLong()

internal fun JSONObject.imageBounds(file: PageSource): android.util.Size {
    val width = optInt("width")
    val height = optInt("height")
    return if (width > 0 && height > 0) android.util.Size(width, height) else file.bounds()
}

internal fun coverSample(width: Int, height: Int, targetWidth: Int, targetHeight: Int): Int {
    var sample = 1
    while ((width / sample / 2 >= targetWidth.coerceAtLeast(1) &&
            height / sample / 2 >= targetHeight.coerceAtLeast(1)) ||
        width.toLong() * height / sample / sample > 2_097_152L) sample *= 2
    return sample
}

@Composable
internal fun Browser(link: String?) {
    val context = LocalContext.current
    val notice=LocalNotice.current
    val vault = remember { PrivatePreferences(context) }
    val prefs = remember { context.getSharedPreferences("ui",0) }
    var site by remember { mutableStateOf(prefs.getString("site","eh") ?: "eh") }
    var session by remember { mutableStateOf<String?>(null) }
    var status by remember { mutableStateOf("未登录") }
    val db = context.filesDir.resolve("gallery.db").path
    var external by rememberSaveable { mutableStateOf(link) }
    var login by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    fun message(text: String) = notice.show(text)
    fun switch(target: String) {
        site = target
        prefs.edit().putString("site",site).apply()
    }
    suspend fun allowEx(value:String):Boolean {
        try {
            Api("ex",value,db).call("check_ex")
            return true
        } catch(e:ApiError) {
            if (e.code == "guest" || e.code == "login") notice.failure(e.message.orEmpty(), "登录") { login = true }
            else {
                val reason = if (e.code == "denied") "未能确认 EX 访问权限" else e.message
                notice.show("EX 暂不可用，已保留 EH · $reason", ToastTone.Failure)
            }
            return false
        }
    }
    LaunchedEffect(Unit) {
        val setup=Api("eh","",db)
        runCatching {
            setup.call("cache","cap" to prefs.getString("cap","512").orEmpty())
        }
        var stored = try {
            withContext(Dispatchers.IO) { vault.readStored("session").orEmpty() }
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) {
            notice.failure("本地登录记录读取失败", "登录") { login = true }
            ""
        }
        if (stored.isNotEmpty()) {
            try {
                Api("eh",stored,db).call("validate")
                status = "已登录"
            } catch (e: ApiError) {
                if (e.code == "login") {
                    val expired = stored
                    stored = ""
                    try {
                        val recovered = restoreLogin(vault, setup, expired)
                        if (recovered != null) {
                            stored = recovered
                            status = "已登录"
                        } else {
                            status = "需要重新登录"
                            notice.failure("EH 登录已过期", "登录") { login = true }
                        }
                    } catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) { notice.failure("登录恢复失败", "登录") { login = true } }
                } else {
                    status = "待验证"
                    message("暂时无法校验 EH，已保留本地会话")
                }
            }
        }
        if (external != null) {
            try {
                val target = Api("eh","",db).call("link","url" to external!!)
                external = target.getString("url")
                switch(target.getString("site"))
            }
            catch (e: Exception) { message("无效画廊链接"); external = null }
        }
        if(site=="ex" && !allowEx(stored)) { external=null; switch("eh") }
        session = stored
    }
    if (session == null) { JasminePageLoading(); return }
    var sessionVersion by rememberSaveable { mutableIntStateOf(0) }
    val api = remember(session, site, sessionVersion) {
        Api(site, session!!, db, context.contentResolver).also { it.loginState = status }
    }
    LaunchedEffect(sessionVersion, session) {
        for (source in listOf("eh","ex")) {
            if (source == "ex" && session.isNullOrEmpty()) continue
            try {
                if (Api(source, session!!, db).call("queue_pending").optBoolean("pending")) {
                    schedule(context, source, recover = true)
                }
            } catch (_: ApiError) { notice.show("下载队列恢复检查失败", ToastTone.Failure) }
        }
    }
    var confirmLogout by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    fun replace(value: String, saved: SavedLogin? = null) {
        if (saving) return
        saving=true
        scope.launch {
            try {
                withContext(Dispatchers.IO) { vault.replaceAccount(value.ifEmpty { null }, saved, forget = value.isNotEmpty() && saved == null) }
                CookieManager.getInstance().removeAllCookies(null)
                status = if (value.isEmpty()) "未登录" else "已登录"
                sessionVersion++
                session = value
                external = null
                login = false
                confirmLogout=false
                if (value.isEmpty()) switch("eh") else message("登录成功")
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { notice.show("会话保存失败",ToastTone.Failure) }
            finally { saving=false }
        }
    }
    val signIn = remember { { login = true } }
    CompositionLocalProvider(LocalSignIn provides signIn) {
    key(api.storageScope, sessionVersion) {
        var checking by remember { mutableStateOf(false) }
        val blur = if (canBlurBackdrop) LocalJasmineModalBackdrop.current?.radius else null
        Box(if (blur != null && blur > 0.dp) Modifier.blur(blur) else Modifier) {
            Feed(api,external,{external=null},{
                if(site=="ex") switch("eh")
                else if(!checking) scope.launch {
                    checking=true
                    try {
                        if(allowEx(api.session) && session==api.session && !login) switch("ex")
                    } finally { checking=false }
                }
            },
                { if (session.isNullOrEmpty()) login = true else confirmLogout=true })
        }
    }
    }
    if (confirmLogout) {
        ConfirmAction("确认退出登录？", "退出后需要重新登录。\n本地阅读记录和下载将保留。",
            "确认退出", { confirmLogout=false }, busy=saving) { replace("") }
    }
    if(login) {
        Login(api,vault,saving,{login=false},::replace)
    }
}

@Composable
private fun Login(api: Api, vault: PrivatePreferences, saving:Boolean, close: ()->Unit, done: (String, SavedLogin?)->Unit) {
    var web by remember { mutableStateOf(false) }
    var challenge by remember { mutableStateOf(false) }
    var webFailed by remember { mutableStateOf(false) }
    var activeView by remember { mutableStateOf<WebView?>(null) }
    var user by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var rememberPassword by remember { mutableStateOf(false) }
    var automatic by remember { mutableStateOf(false) }
    LaunchedEffect(vault) {
        val saved = vault.load("remembered")?.let(SavedLogin::decode)
        if (saved != null && user.isEmpty() && password.isEmpty()) {
            user = saved.user
            password = saved.password
            rememberPassword = true
            automatic = saved.automatic
        }
    }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    fun submit(cookie: String?) {
        if (busy || saving) return
        busy = true
        scope.launch {
            try {
                val auth = if (cookie == null) api.call("signin","user" to user,"password" to password)
                    else api.call("web","session" to cookie)
                val value = auth.getString("session")
                val saved = if (cookie == null && rememberPassword)
                    SavedLogin(user, password, value.substringBefore(';'), automatic) else null
                done(value, saved)
            } catch (e: CancellationException) { throw e }
            catch (e: ApiError) {
                error=e.message.orEmpty()
                if(cookie==null && e.code.startsWith("forum_")) password=""
                if(cookie==null && e.code=="forum_challenge"){
                    webFailed=false
                    challenge=true
                    error=""
                    web=true
                }
            } catch (_: Exception) { error="登录未完成，请重试" }
            finally { busy = false }
        }
    }
    val blocked=busy || saving
    if (!web) {
        JasmineModal(layout=ModalLayout(width=ModalSize.Fraction(.85f),maxWidth=null,contentPadding=PaddingValues(20.dp)),
            onDismissRequest=close, dismissEnabled=!blocked,scrollBody=true,contentSpacing=16.dp,
            header={Text("账号登录",style=MaterialTheme.typography.titleLarge)},
            footer={
                Column(Modifier.fillMaxWidth(),horizontalAlignment=Alignment.CenterHorizontally){
                    SettingsGlassButton("登录",blocked,"正在登录",!blocked && user.isNotBlank() && password.isNotEmpty(),Modifier.fillMaxWidth(),accented=true){submit(null)}
                    TextButton({error="";webFailed=false;challenge=false;web=true},enabled=!blocked){ Text("网页登录") }
                }
            }) {
                Column(verticalArrangement=Arrangement.spacedBy(12.dp)){
                    LoginField("用户名",user,{
                        if (user != it && rememberPassword) { password=""; automatic=false; rememberPassword=false }
                        user=it
                    },!blocked,false){}
                    LoginField("密码",password,{password=it},!busy,true){if(user.isNotBlank()&&password.isNotEmpty())submit(null)}
                    ReaderSwitch("记住密码", rememberPassword, !blocked) {
                        rememberPassword = it
                        if (!it) automatic = false
                    }
                    if (rememberPassword) ReaderSwitch("会话失效后自动登录一次", automatic, !blocked) { automatic = it }
                    if(error.isNotBlank()) Text(error,color=MaterialTheme.colorScheme.error)
                }
            }
        return
    }
    JasmineModal(
        layout=ModalLayout(width=ModalSize.Fraction(.94f),height=ModalSize.Fraction(.86f),
            maxWidth=null,maxHeight=null,contentPadding=PaddingValues(12.dp)),
        dismissEnabled=!blocked,
        onStartHide={activeView=null},
        onDismissRequest={activeView=null;error="";web=false},
        header={
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                Text(if(challenge)"安全验证与登录" else "网页登录",Modifier.weight(1f),style=MaterialTheme.typography.titleMedium)
                TextButton({activeView=null;error="";web=false},enabled=!blocked){Text("取消")}
            }
        }
    ) {
            if(challenge) Text("请在论坛页面完成验证并登录，成功后将自动返回。",style=MaterialTheme.typography.bodySmall)
            if(blocked) LinearProgressIndicator()
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            AndroidView(factory = { ctx -> WebView(ctx).apply {
                settings.javaScriptEnabled = true
                settings.allowFileAccess = false
                webViewClient = object: WebViewClient() {
                    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) =
                        request.url.scheme != "https" || request.url.host !in setOf("forums.e-hentai.org","e-hentai.org")
                    override fun onReceivedError(view:WebView,request:WebResourceRequest,failure:WebResourceError) {
                        if(request.isForMainFrame && activeView === view) {
                            webFailed = true
                            error = "网页连接失败，请检查网络"
                        }
                    }
                    override fun onReceivedHttpError(view: WebView,request: WebResourceRequest,response: WebResourceResponse) {
                        if (request.isForMainFrame && activeView === view && response.statusCode >= 500) {
                            webFailed = true
                            error = "登录服务暂不可用"
                        }
                    }
                    override fun onPageFinished(view: WebView, url: String) {
                        if (webFailed || activeView!==view || !url.startsWith("https://forums.e-hentai.org/")) return
                        val cookie = CookieManager.getInstance().getCookie("https://forums.e-hentai.org/").orEmpty()
                        if (cookie.contains("ipb_pass_hash=") && cookie.contains("ipb_member_id=")) {
                            view.evaluateJavascript("""!!document.querySelector('a[href*="CODE=03"]')""") { logged ->
                                if (logged=="true" && activeView===view && view.url==url && !busy) submit(cookie)
                            }
                        }
                    }
                }
                val loginView=this
                activeView=loginView
                CookieManager.getInstance().removeAllCookies {
                    if(activeView===loginView) loginView.loadUrl("https://forums.e-hentai.org/index.php?act=Login&CODE=00")
                }
            } }, modifier=Modifier.fillMaxSize(), onRelease={
                activeView=null
                it.destroy()
                CookieManager.getInstance().removeAllCookies(null)
            })
            if (webFailed) Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface),contentAlignment=Alignment.Center) {
                JasmineErrorState(error) {
                    error = ""
                    webFailed = false
                    activeView?.reload()
                }
            } else if (error.isNotEmpty()) {
                Surface(Modifier.align(Alignment.BottomCenter).fillMaxWidth(),color=MaterialTheme.colorScheme.surface) {
                    Text(error,Modifier.padding(12.dp),color=MaterialTheme.colorScheme.error)
                }
            }
            }
    }
}
