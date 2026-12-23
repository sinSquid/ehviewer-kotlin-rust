package app.ehviewer.nativeclient

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.Image
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {
    private val ui by lazy { getSharedPreferences("ui",0) }
    private var gate by mutableStateOf(false)
    private var validating = false
    private val verify=registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult()) {
        validating=false
        if(it.resultCode==RESULT_OK) gate=false else finish()
    }
    fun setLock(on:Boolean) {
        ui.edit().putBoolean("locked",on).apply()
        val flag=android.view.WindowManager.LayoutParams.FLAG_SECURE
        if(on) window.addFlags(flag) else window.clearFlags(flag)
    }
    override fun onStop() {
        super.onStop()
        if(ui.getBoolean("locked",false)) gate=true
    }
    override fun onResume(){
        super.onResume()
        if(gate && !validating){
            val ask=getSystemService(android.app.KeyguardManager::class.java).createConfirmDeviceCredentialIntent("EHViewer","")
            if(ask!=null){validating=true;verify.launch(ask)}else finish()
        }
    }
    private var incoming by mutableStateOf<android.content.Intent?>(null)
    override fun onNewIntent(intent:android.content.Intent) {
        super.onNewIntent(intent)
        if(intent.action==android.content.Intent.ACTION_VIEW && intent.data!=null) {
            setIntent(intent)
            incoming=intent
        }
    }
    var volumeTurn: ((Int) -> Unit)? = null

    override fun onKeyDown(keyCode:Int,event:android.view.KeyEvent):Boolean {
        val turn=volumeTurn
        if(turn!=null && keyCode in listOf(android.view.KeyEvent.KEYCODE_VOLUME_UP,android.view.KeyEvent.KEYCODE_VOLUME_DOWN)) {
            turn(if(keyCode==android.view.KeyEvent.KEYCODE_VOLUME_DOWN) 1 else -1)
            return true
        }
        return super.onKeyDown(keyCode,event)
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        gate=ui.getBoolean("locked",false)
        setLock(gate)
        setContent {
            val unlockedState=key(incoming) { androidx.compose.runtime.saveable.rememberSaveableStateHolder() }
            if(gate){Surface(Modifier.fillMaxSize()){};return@setContent}
            var state by remember { mutableStateOf<String?>(null) }
            LaunchedEffect(Unit) {
                state = withContext(Dispatchers.IO) {
                    try {
                        initialize(filesDir.resolve("gallery.db").path, NativeCore.interfaceVersion(), NativeCore::request)
                    } catch (_: LinkageError) {
                        "核心加载失败"
                    } catch (_: Exception) {
                        "初始化失败"
                    } ?: "就绪"
                }
            }
            val notice=remember { JasmineToastState() }
            val display=remember {
                val prefs=getSharedPreferences("reading",0)
                val saved=DisplaySettings.decode(prefs.getString("appearance",null))
                mutableStateOf(saved.copy(direction=when(prefs.getInt("mode",saved.mode())){
                    0->ReaderDirection.LeftToRight;1->ReaderDirection.RightToLeft;else->ReaderDirection.Vertical
                }))
            }
            JasmineTheme(when(display.value.theme){AppTheme.Auto->isSystemInDarkTheme();AppTheme.Dark->true;AppTheme.Light->false}) {
                CompositionLocalProvider(LocalNotice provides notice,LocalDisplay provides display) {
                Box(Modifier.fillMaxSize()) {
                when(state) {
                    null -> JasminePageLoading()
                    "就绪" -> Surface { key(incoming){ unlockedState.SaveableStateProvider("browser") { Browser(intent.dataString) } } }
                    else -> Text(state.orEmpty(),Modifier.safeDrawingPadding())
                }
                JasmineToastHost(notice)
                }
                }
            }
        }
    }
}
internal val LocalNotice = staticCompositionLocalOf<JasmineToastState>{error("Missing toast host")}
