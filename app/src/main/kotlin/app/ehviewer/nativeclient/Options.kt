package app.ehviewer.nativeclient

import android.content.*
import android.graphics.BitmapFactory
import android.util.Base64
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
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.*
import org.json.*

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts

@Composable
internal fun Options(api:Api,switch:()->Unit,login:()->Unit) {
    val ctx=androidx.activity.compose.LocalActivity.current as MainActivity
    val notice=LocalNotice.current
    val prefs=ctx.getSharedPreferences("ui",0)
    var cap by remember{mutableStateOf(prefs.getString("cap","512").orEmpty())}
    var folder by remember{mutableStateOf(prefs.getString("folder","").orEmpty())}
    var network by remember { mutableStateOf(NetworkSettings.read(prefs)) }
    val timeout = network.timeout
    var size by remember{mutableStateOf("…")}
    val scope=rememberCoroutineScope()
    fun notify(msg:String)=notice.show(msg)
    fun work(failure:String, block:suspend ()->Unit) {
        scope.launch {
            try { block() }
            catch(e:CancellationException) { throw e }
            catch(_:Exception) { notice.show(failure,ToastTone.Failure) }
        }
    }
    fun cache(limit:String) { work("缓存操作失败，请重试") { size=api.call("cache","cap" to limit).str("mb")+" MB" } }
    LaunchedEffect(Unit) {
        try { size=api.call("cache","cap" to cap).str("mb")+" MB" }
        catch(e:CancellationException) { throw e }
        catch(_:Exception) { size="暂不可用" }
    }
    val reading=ctx.getSharedPreferences("reading",0)
    var tree by remember {mutableStateOf(prefs.getString("tree-"+api.storageScope,null))}
    var copying by remember {mutableStateOf(false)}
    var directoryFailure by remember { mutableStateOf(false) }
    val folderPicker=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()){uri->
        if(uri!=null)work("切换下载目录失败，请检查可用空间和目录权限") {
            copying=true
            try{
                ctx.contentResolver.takePersistableUriPermission(uri,Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                syncDirectory(ctx,api,uri,api.records())
                tree=uri.toString()
                prefs.edit().putString("tree-"+api.storageScope,tree).apply()
                notify("下载目录已切换")
            }catch(_:SecurityException) { directoryFailure = true }
            finally{copying=false}
        }
    }
    LaunchedEffect(tree) {
        val uri = tree ?: return@LaunchedEffect
        directoryFailure = ctx.contentResolver.persistedUriPermissions.none {
            it.uri.toString() == uri && it.isReadPermission && it.isWritePermission
        }
    }
    if (directoryFailure) ConfirmAction("下载目录授权失效", "请重新选择原下载目录并授予读写权限。",
        "重新授权", { directoryFailure = false }, destructive = false) {
        directoryFailure = false
        folderPicker.launch(tree?.let(android.net.Uri::parse))
    }
    val display=LocalDisplay.current
    var appearance by remember {mutableStateOf(false)}
    if(appearance) DisplaySettingsDialog(reading) { appearance = false }
    val export=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) {uri->
        if(uri!=null)work("导出失败，请检查文件权限和可用空间") {
            val data=api.call("library","action" to "export").put("folder",folder).put("cap",cap).put("timeout",timeout).put("site",api.site).put("reading",display.value.readingBackup())
            withContext(Dispatchers.IO){ctx.contentResolver.openOutputStream(uri)!!.bufferedWriter().use{it.write(data.toString())}}
            notify("已导出")
        }
    }
    val restore=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){uri->
        if(uri!=null)work("导入失败，请检查备份文件和当前站点") {
            val data=withContext(Dispatchers.IO){ctx.contentResolver.openInputStream(uri)!!.bufferedReader().use{JSONObject(it.readText())}}
            require(data.str("site")==api.site)
            require(!data.has("reading") || data.optJSONObject("reading")!=null)
            require(data.optInt("cap",512) in 32..8192 && data.optInt("timeout",18) in 5..90)
            val reader=data.optJSONObject("reading")
            val restored = reader?.let {
                // Validate active preferences before importing any library data.
                if (it.has("mode")) require(it.getInt("mode") in 0..2)
                if (it.has("original")) it.getBoolean("original")
                if (it.has("immersive")) it.getBoolean("immersive")
                val current = display.value
                val appearance = if (it.has("appearance")) {
                    DisplaySettings.fromJson(JSONObject(it.getString("appearance")))
                } else current
                appearance.copy(original = current.original, immersive = current.immersive).withReadingFields(it)
            }
            api.call("library","action" to "import","entry" to data.toString())
            if (restored != null) {
                display.value = restored
                restored.persist(reading)
            }
            cap=data.optInt("cap",512).coerceIn(32,8192).toString()
            folder=data.str("folder").filter{it.isLetterOrDigit()}.take(48)
            val imported = network.copy(timeout = data.optInt("timeout",18).coerceIn(5,90).toString())
            NetworkSettingsManager.save(imported)
            network = imported
            prefs.edit().putString("cap",cap).putString("folder",folder).apply()
            notify("已合并本地记录")
        }
    }
    var diagnosing by remember { mutableStateOf(false) }
    if (diagnosing) NetworkDiagnostics(api) { diagnosing = false }
    var edit by remember{mutableStateOf("")}
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal=jasmineGutter)){
        SettingsGroup("账号"){
            SettingsRow("当前站点",api.site.uppercase(),JasmineGlyph.Network,true,onClick=switch)
            SettingsRow(if(api.session.isBlank())"登录" else "退出登录",api.loginState,JasmineGlyph.Account,true,onClick=login)
            val vault = remember { PrivatePreferences(ctx) }
            var remembered by remember { mutableStateOf(false) }
            LaunchedEffect(api) { remembered = vault.load("remembered") != null }
            if (remembered) SettingsRow("忘记已保存的密码", "同时停用自动登录", JasmineGlyph.Lock, true) {
                work("清除失败，请重试") {
                    vault.save("remembered", null)
                    remembered = false
                }
            }
            SettingsRow("后台遮挡",if(ctx.backgroundShield)"已开启" else "已关闭",JasmineGlyph.Lock,true){
                ctx.updateBackgroundShield(!ctx.backgroundShield)
            }
        }
        SettingsGroup("阅读与外观"){
            SettingsRow("外观与阅读偏好",display.value.direction.label,JasmineGlyph.Book,true){appearance=true}
        }
        SettingsGroup("下载与网络") {
            SettingsRow("外部下载目录",if(tree==null)"新下载直接写入，已完成的画廊校验后切换" else "重新授权或迁移目录",JasmineGlyph.FolderMove,!copying,if(copying)"校验中" else null){folderPicker.launch(null)}
            if(tree!=null) SettingsRow("新下载使用私有目录","已有下载继续从原目录读取",JasmineGlyph.Close,!copying){tree=null;prefs.edit().remove("tree-"+api.storageScope).apply()}
            SettingsRow("下载子目录",folder.ifBlank{"应用私有目录"},JasmineGlyph.FolderManage,true){edit="下载子目录"}
            SettingsRow("缓存上限","$cap MB",JasmineGlyph.Settings,true){edit="缓存上限"}
            SettingsRow("清理图片缓存",size,JasmineGlyph.Trash,true){cache("0")}
            SettingsRow("代理与超时","${network.mode.label} · $timeout 秒",JasmineGlyph.Network,true){edit="代理与超时"}
            SettingsRow("连接诊断", "检测当前站点并查看图片耗时", JasmineGlyph.Network, true) { diagnosing = true }
        }
        SettingsGroup("本地数据"){
            var updating by remember{mutableStateOf(false)}
            SettingsRow("更新中文标签","EhTagTranslation · CC BY-NC-SA 3.0",JasmineGlyph.Refresh,!updating,if(updating)"更新中" else null){
                updating=true
                work("标签更新失败，请稍后重试") {try{
                    val r=api.call("dictionary")
                    notify("已更新 "+r.str("count")+" 条标签")
                }finally{updating=false}}
            }
            SettingsRow("导出备份","历史、书签、本地收藏和偏好",JasmineGlyph.Download,true){export.launch("EHViewer-${api.site}.json")}
            SettingsRow("导入备份","合并当前站点记录",JasmineGlyph.FolderAdd,true){restore.launch(arrayOf("application/json"))}
        }
    }
    if (edit == "代理与超时") {
        NetworkSettingsDialog(network, close = { edit = "" }) { updated ->
            network = updated
            edit = ""
        }
    } else if (edit.isNotEmpty()) {
        var first by remember { mutableStateOf(if (edit == "下载子目录") folder else cap) }
        var saving by remember { mutableStateOf(false) }
        var saveError by remember { mutableStateOf<String?>(null) }
        val fieldError = when(edit) {
            "下载子目录" -> if (first.length > 48 || !first.all { it.isLetterOrDigit() }) "目录名称只能包含字母和数字，最多 48 个字符" else null
            "缓存上限" -> if (first.toIntOrNull() !in 32..8192) "缓存上限应为 32 到 8192 MB" else null
            else -> null
        }
        ActionDialog({edit=""},title=edit,dismissEnabled=!saving,text={Column{
            OutlinedTextField(first,{first=it;saveError=null},enabled=!saving,isError=fieldError!=null,singleLine=true,
                label={Text(if(edit=="下载子目录") "目录名称" else "MB")})
            fieldError?.let { Text(it,color=MaterialTheme.colorScheme.error) }
            saveError?.let { Text(it,color=MaterialTheme.colorScheme.error) }
        }},confirmButton={TextButton(enabled=!saving && fieldError==null,onClick={
            saving = true
            scope.launch {
                try {
                    when(edit){
                        "下载子目录" -> folder=first
                        "缓存上限" -> { size=api.call("cache","cap" to first).str("mb")+" MB";cap=first }
                    }
                    prefs.edit().putString("folder",folder).putString("cap",cap).apply()
                    edit=""
                } catch(e:CancellationException) { throw e }
                catch(_:Exception) { saveError = if(edit=="代理与超时") "网络设置保存失败，请检查代理地址" else "设置保存失败，请重试" }
                finally { saving=false }
            }
        }){Text("保存")}},dismissButton={TextButton(enabled=!saving,onClick={first=if(edit=="缓存上限")"512" else "";saveError=null}){Text("默认")}})
    }
}
