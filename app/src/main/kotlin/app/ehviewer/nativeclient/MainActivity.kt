package app.ehviewer.nativeclient

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.RenderEffect
import android.graphics.Shader
import android.view.View
import android.view.inspector.WindowInspector
import androidx.compose.ui.graphics.toArgb
import androidx.core.view.doOnPreDraw
import androidx.core.view.isVisible
import androidx.core.content.edit
import android.os.Build
import android.view.WindowManager
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal val LocalBackgroundShield = compositionLocalOf { false }

class MainActivity : ComponentActivity() {
    internal var readerMemory: ReaderBitmaps? = null
    @Suppress("DEPRECATION")
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) {
            readerMemory?.resize(ReaderBudget.Critical)
        }
    }

    private val ui by lazy { getSharedPreferences("ui",0) }
    private var obscured by mutableStateOf(false)
    private var paused = true
    private var frameGeneration = 0
    private var blurCommitted = false
    private var glassTint = 0
    private val contentRoot: View get() = findViewById(android.R.id.content)
    var backgroundShield by mutableStateOf(false)
        private set

    fun updateBackgroundShield(enabled: Boolean) {
        backgroundShield = enabled
        ui.edit { putBoolean("backgroundShield", enabled).remove("locked") }
        if (Build.VERSION.SDK_INT >= 33) {
            updateRecentsPolicy()
        } else {
            val secure = WindowManager.LayoutParams.FLAG_SECURE
            if (enabled) window.addFlags(secure) else window.clearFlags(secure)
        }
        if (!enabled) clearShield()
    }

    private fun hasExtraWindow(): Boolean = Build.VERSION.SDK_INT >= 29 &&
        WindowInspector.getGlobalWindowViews().any {
            it !== window.decorView && it.isAttachedToWindow && it.isVisible
        }

    private fun updateRecentsPolicy() {
        if (Build.VERSION.SDK_INT < 33) return
        // Focus loss can be just a notification shade. Never unlock snapshots while resumed.
        val safeFrame = paused && obscured && blurCommitted && !isDestroyed && !isFinishing &&
            contentRoot.isAttachedToWindow && contentRoot.isHardwareAccelerated && !hasExtraWindow()
        setRecentsScreenshotEnabled(!backgroundShield || safeFrame)
    }

    private fun showShield() {
        if (!backgroundShield || obscured) return
        obscured = true
        val root = contentRoot
        if (Build.VERSION.SDK_INT < 31 || !root.isHardwareAccelerated) return

        // Apply the effect to the actual window content before Compose can be paused.
        val radius = 24f * resources.displayMetrics.density
        val blur = RenderEffect.createBlurEffect(radius, radius, Shader.TileMode.CLAMP)
        val tint = PorterDuffColorFilter(glassTint, PorterDuff.Mode.SRC_OVER)
        root.setRenderEffect(RenderEffect.createColorFilterEffect(tint, blur))

        // A separate dialog or popup has its own render surface and commit time.
        if (Build.VERSION.SDK_INT < 33 || hasExtraWindow()) return
        val generation = ++frameGeneration
        root.doOnPreDraw {
            if (generation != frameGeneration || !obscured) return@doOnPreDraw
            root.viewTreeObserver.registerFrameCommitCallback {
                if (generation == frameGeneration && backgroundShield && obscured && !isDestroyed) {
                    blurCommitted = true
                    updateRecentsPolicy()
                }
            }
        }
        root.invalidate()
    }

    private fun clearShield() {
        if (!obscured) return
        frameGeneration++
        // Block snapshots before the first clear frame, even during a rapid switch back.
        blurCommitted = false
        updateRecentsPolicy()
        if (Build.VERSION.SDK_INT >= 31) contentRoot.setRenderEffect(null)
        obscured = false
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (paused || !backgroundShield || Build.VERSION.SDK_INT < 33) return
        if (hasFocus) clearShield() else if (!hasExtraWindow()) showShield()
    }

    override fun onUserLeaveHint() {
        showShield()
        super.onUserLeaveHint()
    }

    override fun onPause() {
        paused = true
        showShield()
        if (backgroundShield) updateRecentsPolicy()
        super.onPause()
    }

    override fun onStop() {
        if (backgroundShield) updateRecentsPolicy()
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        paused = false
        clearShield()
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
                    val background = MaterialTheme.colorScheme.background
                    SideEffect { glassTint = background.copy(alpha = .15f).toArgb() }
                    Box(Modifier.fillMaxSize()) {
                        when(state) {
                            null -> JasminePageLoading()
                            "就绪" -> Surface { key(incoming) { Browser(intent.dataString) } }
                            else -> Box(Modifier.fillMaxSize().safeDrawingPadding(), contentAlignment=androidx.compose.ui.Alignment.Center) {
                                JasmineErrorState(state.orEmpty()) { state=null; attempt++ }
                            }
                        }
                        JasmineToastHost(notice)
                        if (obscured && (Build.VERSION.SDK_INT < 31 || !contentRoot.isHardwareAccelerated)) {
                            Box(Modifier.matchParentSize().background(background))
                        }
                    }
                }
            }
        }
    }
}
internal val LocalNotice = staticCompositionLocalOf<JasmineToastState>{error("Missing toast host")}
