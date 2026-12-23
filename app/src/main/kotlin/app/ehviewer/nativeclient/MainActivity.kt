package app.ehviewer.nativeclient

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.ui.draw.blur
import android.os.Build
import android.view.WindowManager
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal val LocalBackgroundShield = compositionLocalOf { false }

class MainActivity : ComponentActivity() {
    private val ui by lazy { getSharedPreferences("ui",0) }
    private var obscured by mutableStateOf(false)
    var backgroundShield by mutableStateOf(false)
        private set

    fun updateBackgroundShield(enabled: Boolean) {
        backgroundShield = enabled
        ui.edit().putBoolean("backgroundShield", enabled).remove("locked").apply()
        if (Build.VERSION.SDK_INT >= 33) {
            // Recents can take its snapshot before Compose has drawn the blur.
            setRecentsScreenshotEnabled(!enabled)
        } else {
            val secure = WindowManager.LayoutParams.FLAG_SECURE
            if (enabled) window.addFlags(secure) else window.clearFlags(secure)
        }
        if (!enabled) obscured = false
    }

    override fun onPause() {
        obscured = backgroundShield
        super.onPause()
    }

    override fun onResume() {
        super.onResume()
        obscured = false
    }

    private var incoming by mutableStateOf<android.content.Intent?>(null)
    override fun onNewIntent(intent:android.content.Intent) {
        super.onNewIntent(intent)
        if(intent.action==android.content.Intent.ACTION_VIEW && intent.data!=null) {
            setIntent(intent)
            incoming=intent
        }
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        updateBackgroundShield(ui.getBoolean("backgroundShield", ui.getBoolean("locked", false)))
        setContent {
            var state by remember { mutableStateOf<String?>(null) }
            var attempt by remember { mutableIntStateOf(0) }
            LaunchedEffect(attempt) {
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
                mutableStateOf(saved.withReadingFields(org.json.JSONObject(prefs.all)))
            }
            JasmineTheme(when(display.value.theme){AppTheme.Auto->isSystemInDarkTheme();AppTheme.Dark->true;AppTheme.Light->false}) {
                CompositionLocalProvider(LocalNotice provides notice,LocalDisplay provides display, LocalBackgroundShield provides obscured) {
                    val shield = obscured
                    val blur = shield && Build.VERSION.SDK_INT >= 31
                    Box(Modifier.fillMaxSize()) {
                        Box(if (blur) Modifier.fillMaxSize().blur(24.dp) else Modifier.fillMaxSize()) {
                            when(state) {
                                null -> JasminePageLoading()
                                "就绪" -> Surface { key(incoming) { Browser(intent.dataString) } }
                                else -> Box(Modifier.fillMaxSize().safeDrawingPadding(), contentAlignment=androidx.compose.ui.Alignment.Center) {
                                    JasmineErrorState(state.orEmpty()) { state=null; attempt++ }
                                }
                            }
                            JasmineToastHost(notice)
                        }
                        if (shield) Box(Modifier.matchParentSize().background(
                            MaterialTheme.colorScheme.background.copy(alpha = if (blur) .15f else 1f)
                        ))
                    }
                }
            }
        }
    }
}
internal val LocalNotice = staticCompositionLocalOf<JasmineToastState>{error("Missing toast host")}
