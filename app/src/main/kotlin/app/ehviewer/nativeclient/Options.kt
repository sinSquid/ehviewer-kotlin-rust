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
    var proxy by remember{mutableStateOf(prefs.getString("proxy","").orEmpty())}
    var timeout by remember{mutableStateOf(prefs.getString("timeout","18").orEmpty())}
    var locked by remember{mutableStateOf(prefs.getBoolean("locked",false))}
    var size by remember{mutableStateOf("…")}
    val scope=rememberCoroutineScope()
    fun notify(msg:String)=notice.show(msg)
    fun work(block:suspend ()->Unit) {
        scope.launch {try{ block() }catch(_:Exception){notify("操作失败，请检查配置或文件")}}
    }
    fun cache(limit:String){work { size=api.call("cache","cap" to limit).str("mb")+" MB" }}
    LaunchedEffect(Unit){cache(cap)}
    val reading=ctx.getSharedPreferences("reading",0)
    var tree by remember {mutableStateOf(prefs.getString("tree-"+api.storageScope,null))}
    var copying by remember {mutableStateOf(false)}
    val folderPicker=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()){uri->
        if(uri!=null)work {
            copying=true
            try{
                ctx.contentResolver.takePersistableUriPermission(uri,Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                syncDirectory(ctx,api,uri,api.records())
                tree=uri.toString()
                prefs.edit().putString("tree-"+api.storageScope,tree).apply()
                notify("下载目录已切换")
            }finally{copying=false}
        }
    }
    val display=LocalDisplay.current
    var appearance by remember {mutableStateOf(false)}
    if(appearance) DisplaySettingsDialog(display.value,false,{appearance=false}){ saveDisplay(reading,display,it) }
    val export=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) {uri->
        if(uri!=null)work {
            val data=api.call("library","action" to "export").put("folder",folder).put("cap",cap).put("timeout",timeout).put("site",api.site).put("reading",JSONObject(reading.all))
            withContext(Dispatchers.IO){ctx.contentResolver.openOutputStream(uri)!!.bufferedWriter().use{it.write(data.toString())}}
            notify("已导出")
        }
    }
    val restore=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){uri->
        if(uri!=null)work {
            val data=withContext(Dispatchers.IO){ctx.contentResolver.openInputStream(uri)!!.bufferedReader().use{JSONObject(it.readText())}}
            require(data.str("site")==api.site)
            require(!data.has("reading") || data.optJSONObject("reading")!=null)
            require(data.optInt("cap",512) in 32..8192 && data.optInt("timeout",18) in 5..90)
            val reader=data.optJSONObject("reading")
            val editor=reading.edit()
            if(reader!=null){
                listOf("original","awake","volume","immersive").filter{reader.has(it)}.forEach{editor.putBoolean(it,reader.getBoolean(it))}
                require(reader.optInt("mode",0) in 0..2 && reader.optInt("orientation",-1) in -1..1 && reader.optDouble("brightness",-1.0) in -1.0..1.0)
                editor.putInt("mode",reader.optInt("mode",0).coerceIn(0,2))
                editor.putInt("orientation",reader.optInt("orientation",-1).coerceIn(-1,1))
                editor.putFloat("brightness",reader.optDouble("brightness",-1.0).toFloat().coerceIn(-1f,1f))
            }
            api.call("library","action" to "import","entry" to data.toString())
            editor.apply()
            if(reader?.has("appearance")==true)saveDisplay(reading,display,DisplaySettings.decode(reader.getString("appearance")))
            cap=data.optInt("cap",512).coerceIn(32,8192).toString()
            folder=data.str("folder").filter{it.isLetterOrDigit()}.take(48)
            timeout=data.optInt("timeout",18).coerceIn(5,90).toString()
            prefs.edit().putString("cap",cap).putString("folder",folder).putString("timeout",timeout).apply()
            api.call("network","proxy" to proxy,"timeout" to timeout)
            notify("已合并本地记录")
        }
    }
    var edit by remember{mutableStateOf("")}
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal=jasmineGutter)){
        SettingsGroup("账号"){
            SettingsRow("当前站点",api.site.uppercase(),JasmineGlyph.Network,true,onClick=switch)
            SettingsRow(if(api.session.isBlank())"登录" else "退出登录","",JasmineGlyph.Account,true,onClick=login)
            SettingsRow("应用锁与后台遮挡",if(locked)"已开启" else "已关闭",JasmineGlyph.Lock,true){
                if(!ctx.getSystemService(android.app.KeyguardManager::class.java).isDeviceSecure) notify("请先设置系统锁屏")
                else {locked=!locked;ctx.setLock(locked)}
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
            SettingsRow("代理与超时","$timeout 秒",JasmineGlyph.Network,true){edit="代理与超时"}
        }
        SettingsGroup("本地数据"){
            var updating by remember{mutableStateOf(false)}
            SettingsRow("更新中文标签","EhTagTranslation · CC BY-NC-SA 3.0",JasmineGlyph.Refresh,!updating,if(updating)"更新中" else null){
                updating=true
                work {try{
                    val r=api.call("dictionary")
                    notify("已更新 "+r.str("count")+" 条标签")
                }finally{updating=false}}
            }
            SettingsRow("导出备份","历史、书签、本地收藏和偏好",JasmineGlyph.Download,true){export.launch("EHViewer-${api.site}.json")}
            SettingsRow("导入备份","合并当前站点记录",JasmineGlyph.FolderAdd,true){restore.launch(arrayOf("application/json"))}
        }
    }
    if(edit.isNotEmpty()){
        var first by remember {mutableStateOf(when(edit){"下载子目录"->folder;"缓存上限"->cap;else->proxy})}
        var seconds by remember{mutableStateOf(timeout)}
        ActionDialog({edit=""},title=edit,text={Column{
            OutlinedTextField(first,{first=it},singleLine=true,label={Text(when(edit){"下载子目录"->"目录名称";"缓存上限"->"MB";else->"代理地址"})})
            if(edit=="代理与超时") OutlinedTextField(seconds,{seconds=it},label={Text("超时秒数")})
        }},confirmButton={TextButton({work{
            when(edit){
                "下载子目录"->{require(first.all{it.isLetterOrDigit()} && first.length<=48);folder=first}
                "缓存上限"->{require(first.toInt() in 32..8192);cap=first;cache(cap)}
                else->{require(seconds.toInt() in 5..90);api.call("network","proxy" to first,"timeout" to seconds);proxy=first;timeout=seconds}
            }
            prefs.edit().putString("folder",folder).putString("cap",cap).putString("proxy",proxy).putString("timeout",timeout).apply()
            edit=""
        }}){Text("保存")}},dismissButton={TextButton({first=if(edit=="缓存上限")"512" else "";seconds="18"}){Text("默认")}})
    }
}
