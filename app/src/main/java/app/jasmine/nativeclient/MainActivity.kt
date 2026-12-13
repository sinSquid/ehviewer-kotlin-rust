package app.jasmine.nativeclient

import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import android.database.sqlite.SQLiteException
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.foundation.layout.systemBarsIgnoringVisibility
import androidx.compose.foundation.layout.systemGestures
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.gestures.stopScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.VerticalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.draw.blur
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.foundation.layout.absolutePadding
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.job
import kotlinx.coroutines.Job
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.collectLatest
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.coroutineContext

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val preferences = PrivatePreferences(this)
        val readerCache = ReaderCache(cacheDir.resolve("reader"))
        val maintenance = CacheMaintenance(readerCache, preferences)
        val progress = ReadingProgress(this)
        val offlineStore = OfflineStore(this)
        val connectivity = getSystemService(android.net.ConnectivityManager::class.java)
        val fixtureApi = if (BuildConfig.DEBUG) intent.getStringExtra("jasmine_fixture_api") else null
        val fixtureImages = if (BuildConfig.DEBUG) intent.getStringExtra("jasmine_fixture_images") else null

        fun gateway(settings: NetworkSettings, session: AccountSession? = null, useFixtures: Boolean = true) = ReaderGateway(
            readerCache,
            fixtureApi.takeIf { useFixtures } ?: settings.api.ifEmpty { null },
            fixtureImages.takeIf { useFixtures } ?: settings.images.ifEmpty { null },
            settings.proxy.takeIf { it.isNotEmpty() },
            session, preferences, fixtureFallback = if (BuildConfig.DEBUG && fixtureApi != null) intent.getStringExtra("jasmine_fixture_fallback") else null, network = { connectivity?.activeNetwork },
        )
        setContent {
            var settings by remember { mutableStateOf<NetworkSettings?>(null) }
            var account by remember { mutableStateOf<AccountSession?>(null) }
            var loginStatus by remember { mutableStateOf(LoginStatus.Checking) }
            var restoreAttempt by remember { mutableIntStateOf(0) }
            var showNetwork by remember { mutableStateOf(false) }
            var showAccount by remember { mutableStateOf(false) }
            var reauthenticateFavorites by remember { mutableStateOf(false) }
            var reopenFavorites by remember { mutableStateOf(false) }
            var display by remember { mutableStateOf(DisplaySettings()) }
            var downloadLimit by remember { mutableIntStateOf(2) }
            var showDisplay by remember { mutableStateOf(false) }
            var readerVisible by remember { mutableStateOf(false) }
            var splash by remember { mutableStateOf<Bitmap?>(null) }
            val accountScope = rememberCoroutineScope()
            DisposableEffect(lifecycle) {
                val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
                    if (event == Lifecycle.Event.ON_RESUME && !readerVisible) accountScope.launch { maintenance.automatic() }
                }
                lifecycle.addObserver(observer)
                onDispose { lifecycle.removeObserver(observer) }
            }
            LaunchedEffect(readerVisible) { if (!readerVisible) maintenance.automatic() }

            val optimizer = remember { RouteOptimizer(accountScope) { network, route ->
                gateway(network, useFixtures = false).probeRoute(route)
            } }
            DisposableEffect(optimizer) {
                val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
                    if (event == Lifecycle.Event.ON_STOP) optimizer.cancelBackgroundWork()
                }
                lifecycle.addObserver(observer)
                onDispose { lifecycle.removeObserver(observer) }
            }
            var manualRouteRevision by remember { mutableIntStateOf(0) }
            var routeRecommendation by remember { mutableStateOf<String?>(null) }
            var validationJob by remember { mutableStateOf<Job?>(null) }
            var validationDetail by remember { mutableStateOf<String?>(null) }
            var validationCooldown by remember { mutableLongStateOf(0L) }
            DisposableEffect(lifecycle) {
                val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
                    if (event == Lifecycle.Event.ON_STOP) validationJob?.cancel()
                }
                lifecycle.addObserver(observer)
                onDispose { lifecycle.removeObserver(observer); validationJob?.cancel() }
            }
            val launchedAt = remember { SystemClock.elapsedRealtime() }
            LaunchedEffect(settings?.periodic, settings?.minutes) {
                val configured = settings ?: return@LaunchedEffect
                if (!configured.periodic || fixtureApi != null) return@LaunchedEffect
                val interval = configured.minutes * 60_000L
                var due = launchedAt + interval
                lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                    while (true) {
                        delay((due - SystemClock.elapsedRealtime()).coerceAtLeast(0))
                        val base = settings ?: break
                        try {
                            val directory = RouteDirectory.decode(preferences.load(RouteDirectory.key), base)
                            val choice = optimizer.choose(base, directory)
                            if (settings == base && !showNetwork && !showAccount) {
                                val blockedApi = account != null || loginStatus != LoginStatus.SignedOut || readerVisible ||
                                    withContext(Dispatchers.IO) { offlineStore.list(0L).any { it.state in setOf("queued", "running") } }
                                val next = choice.forAutomaticUse(base, !blockedApi)
                                routeRecommendation = choice.settings.origin(NetworkRoute.Api).takeIf { blockedApi && it != base.origin(NetworkRoute.Api) }
                                if (next != base && settings == base && !showNetwork && !showAccount &&
                                    (next.api == base.api || (account == null && loginStatus == LoginStatus.SignedOut && !readerVisible))) {
                                    preferences.save(NetworkSettings.key, next.encode())
                                    settings = next
                                }
                            }
                        } catch (e: CancellationException) { throw e }
                        catch (_: Exception) { Log.w("JasmineApi", "Periodic route check failed") }
                        due = SystemClock.elapsedRealtime() + interval
                    }
                }
            }

            suspend fun validateLogin(reader: ReaderGateway, checkedAccount: AccountSession) {
                if (validationJob?.isActive == true) return
                if (SystemClock.elapsedRealtime() < validationCooldown) {
                    if (account === checkedAccount) loginStatus = LoginStatus.Unverified
                    return
                }
                val owner = coroutineContext.job
                validationJob = owner
                validationDetail = null
                try {
                    lifecycle.currentStateFlow.first { it.isAtLeast(Lifecycle.State.RESUMED) }
                    val failure = LoginValidation.run { reader.validateSession() }
                    coroutineContext.ensureActive()
                    if (account !== checkedAccount) return
                    loginStatus = when {
                        failure == null -> LoginStatus.Authenticated
                        failure.loginRejected -> LoginStatus.Expired
                        else -> LoginStatus.Unverified
                    }
                    if (failure != null && !failure.loginRejected) {
                        validationDetail = LoginValidation.description(failure)
                        validationCooldown = SystemClock.elapsedRealtime() + 30_000L
                        if (fixtureApi == null && failure.retryable) {
                            routeRecommendation = null
                            val network = settings ?: return
                            val routes = RouteDirectory.decode(preferences.load(RouteDirectory.key), network)
                            val current = network.origin(NetworkRoute.Api)
                            val results = kotlinx.coroutines.coroutineScope {
                                routes.hosts(NetworkRoute.Api, current).filter { it != current }.take(3).map { host ->
                                    async { host to optimizer.measure(network, NetworkRoute.Api, host) }
                                }.awaitAll()
                            }
                            if (account === checkedAccount && settings == network) {
                                routeRecommendation = results.filter { (it.second?.milliseconds ?: -1L) >= 0 }
                                    .minByOrNull { it.second!!.milliseconds }?.first
                            }
                        }
                    } else {
                        validationCooldown = 0L
                        validationDetail = null
                    }
                } catch (e: CancellationException) {
                    if (account === checkedAccount && loginStatus == LoginStatus.Checking) {
                        loginStatus = LoginStatus.Unverified
                        validationDetail = "校验已暂停，点击重试"
                    }
                    throw e
                } catch (_: Exception) {
                    if (account === checkedAccount) {
                        loginStatus = LoginStatus.Unverified
                        validationDetail = "登录校验暂不可用，点击重试"
                        validationCooldown = SystemClock.elapsedRealtime() + 30_000L
                    }
                } finally {
                    if (validationJob === owner) validationJob = null
                }
            }

            LaunchedEffect(Unit) {
                SessionVault.verification.collect { result ->
                    if (validationJob?.isActive != true && result != null && result.owner === account && SessionVault.isCurrent(result)) loginStatus = result.status
                }
            }

            LaunchedEffect(Unit) {
                display = DisplaySettings.decode(preferences.load(DisplaySettings.key))
                downloadLimit = DownloadConcurrency.load(preferences)
                splash = display.startupImage?.let { loadStartupImage(it) }
                if (splash != null) delay(220)
                val network = NetworkSettings.decode(preferences.load(NetworkSettings.key))
                settings = network
            }

            LaunchedEffect(settings?.origin(NetworkRoute.Api), restoreAttempt) {
                val network = settings ?: return@LaunchedEffect
                loginStatus = LoginStatus.Checking
                val cachedAccount = try { SessionVault.load(preferences) } catch (_: SessionVault.ReadFailure) {
                    account = null
                    loginStatus = LoginStatus.ReadFailed
                    return@LaunchedEffect
                }
                val matchesRoute = cachedAccount?.payload?.optString("origin")?.trimEnd('/') ==
                    (fixtureApi ?: network.origin(NetworkRoute.Api)).trimEnd('/')
                account = cachedAccount.takeIf { matchesRoute }
                loginStatus = when {
                    cachedAccount == null -> LoginStatus.SignedOut
                    !matchesRoute -> LoginStatus.OtherRoute
                    else -> LoginStatus.Checking
                }
                if (matchesRoute) validateLogin(gateway(network, cachedAccount), cachedAccount)
            }
            val dark = when (display.theme) {
                AppTheme.Auto -> isSystemInDarkTheme()
                AppTheme.Light -> false
                AppTheme.Dark -> true
            }
            SideEffect {
                val bars = WindowCompat.getInsetsController(window, window.decorView)
                bars.isAppearanceLightStatusBars = !dark && !readerVisible
                bars.isAppearanceLightNavigationBars = !dark && !readerVisible
            }
            LaunchedEffect(readerVisible) {
                val bars = WindowCompat.getInsetsController(window, window.decorView)
                if (readerVisible) {
                    bars.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                    bars.hide(WindowInsetsCompat.Type.systemBars())
                } else {
                    bars.show(WindowInsetsCompat.Type.systemBars())
                }
            }
            JasmineTheme(dark) {
                Scaffold { insets ->
                    val saved = settings
                    if (saved == null) {
                        Box(Modifier.fillMaxSize().padding(insets), contentAlignment = Alignment.Center) {
                            val bitmap = splash
                            if (bitmap == null) JasmineLoadingDots("正在启动", width = 44.dp)
                            else Image(bitmap.asImageBitmap(), contentDescription = "启动图", modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
                        }
                    } else {
                        val currentAccount = account
                        val reader = remember(saved.api, saved.proxy, currentAccount) { gateway(saved, currentAccount) }
                        SideEffect { reader.updateImages(fixtureImages ?: saved.images.ifEmpty { null }) }
                        val downloads = remember(saved) { OfflineDownloads(this, offlineStore, saved, fixtureApi, fixtureImages) }
                        key(currentAccount, manualRouteRevision) {
                            DisposableEffect(reader) { onDispose { reader.releaseCovers() } }
                            ReaderScreen(reader, progress, offlineStore, downloads, display,
                                downloadLimit = downloadLimit, onDownloadLimitChanged = { downloadLimit = it },
                                onReadingChanged = { readerVisible = it },
                                account = currentAccount, loginStatus = loginStatus,
                                preferences = preferences, maintenance = maintenance, lifecycle = lifecycle,
                                onNetworkSettings = { showNetwork = true }, validationDetail = validationDetail, recommendedRoute = routeRecommendation,
                                onAccount = {
                                    if (loginStatus == LoginStatus.ReadFailed) {
                                        restoreAttempt++
                                    } else if (loginStatus == LoginStatus.Unverified && currentAccount != null) {
                                        if (validationJob?.isActive != true) {
                                            loginStatus = LoginStatus.Checking
                                            accountScope.launch { validateLogin(reader, currentAccount) }
                                        }
                                    } else {
                                        reauthenticateFavorites = false
                                        showAccount = true
                                    }
                                },
                                onSessionValidated = {
                                    if (account === currentAccount && loginStatus == LoginStatus.Unverified) {
                                        loginStatus = LoginStatus.Authenticated
                                    }
                                },
                                onLocalRelogin = { reauthenticateFavorites = false; showAccount = true },
                                onReauthenticateFavorites = { reauthenticateFavorites = true; showAccount = true },
                                reopenFavorites = reopenFavorites,
                                onFavoritesReopened = { reopenFavorites = false },
                                onDisplaySettings = { showDisplay = true })
                        }
                        if (showDisplay) DisplaySettingsDialog(display, inReader = readerVisible, close = { showDisplay = false }) {
                            preferences.save(DisplaySettings.key, it.encode())
                            display = it
                            showDisplay = false
                        }
                        if (showNetwork) NetworkDialog(
                            saved = saved,
                            onClose = { showNetwork = false },
                            loadDirectory = { RouteDirectory.decode(preferences.load(RouteDirectory.key), saved) },
                            saveDirectory = { preferences.save(RouteDirectory.key, it.encode()) },
                            refresh = { gateway(it, useFixtures = false).refreshRoutes() },
                            optimizer = optimizer, recommendation = routeRecommendation,

                        ) {
                            val changedApi = saved.origin(NetworkRoute.Api) != it.origin(NetworkRoute.Api)
                            preferences.save(NetworkSettings.key, it.encode())
                            if (changedApi) {
                                manualRouteRevision++
                                account = null
                                loginStatus = LoginStatus.Checking
                            }
                            settings = it
                            showNetwork = false
                        }
                        if (showAccount) AccountDialog(account, { showAccount = false }, login = { username, password ->
                            val session = reader.login(username, password)
                            SessionVault.replace(session)
                            validationJob?.cancel()
                            validationCooldown = 0L
                            validationDetail = null
                            reopenFavorites = reauthenticateFavorites
                            account = session
                            loginStatus = LoginStatus.Authenticated
                            showAccount = false
                        }, logout = {
                            SessionVault.replace(null)
                            validationJob?.cancel()
                            validationCooldown = 0L
                            validationDetail = null
                            account = null
                            loginStatus = LoginStatus.SignedOut
                            showAccount = false
                        }, reauthenticate = reauthenticateFavorites || loginStatus == LoginStatus.Expired)
                    }
                }
            }
        }
    }

    private suspend fun loadStartupImage(raw: String): Bitmap? = withContext(Dispatchers.IO) {
        runCatching {
            val uri = Uri.parse(raw)
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
            var sample = 1
            while (bounds.outWidth / sample > 1536 || bounds.outHeight / sample > 2048) sample *= 2
            val options = BitmapFactory.Options().apply { inSampleSize = sample }
            contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
        }.getOrNull()
    }
}

private enum class ReaderTransition { Entering, Reading, Exiting }

private sealed interface ReadingSource {
    val pageCount: Int

    data class Online(val album: Album, val chapterId: Long, val chapter: Chapter) : ReadingSource {
        override val pageCount get() = chapter.pageCount
    }

    data class Offline(val entry: DownloadEntry, val chapter: OfflineChapter) : ReadingSource {
        override val pageCount get() = chapter.files.size
    }
}

private data class ReaderAnchor(val fraction: Float = 0f, val stripScale: Float = 1f, val pan: Float = 0f, val zoom: ReaderZoom? = null)
private class ReadingEntry(val source: ReadingSource, val page: Int, val openedAt: Long, val pages: ChapterPageCache, image: ReaderPage) {
    var firstImage by mutableStateOf<ReaderPage?>(image)
    var anchor: ReaderAnchor? = null
    val firstFrame = CompletableDeferred<Unit>()
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ReaderScreen(gateway: ReaderGateway, progress: ReadingProgress, offlineStore: OfflineStore, downloads: OfflineDownloads,
    display: DisplaySettings,
    downloadLimit: Int, onDownloadLimitChanged: (Int) -> Unit,
    onReadingChanged: (Boolean) -> Unit, account: AccountSession?, loginStatus: LoginStatus,
    preferences: PrivatePreferences, maintenance: CacheMaintenance,
    lifecycle: Lifecycle, onNetworkSettings: () -> Unit, validationDetail: String?, recommendedRoute: String?,
    onAccount: () -> Unit, onSessionValidated: () -> Unit,
    onLocalRelogin: () -> Unit, onReauthenticateFavorites: () -> Unit, reopenFavorites: Boolean,
    onFavoritesReopened: () -> Unit, onDisplaySettings: () -> Unit) {
    var album by remember { mutableStateOf<Album?>(null) }
    val detailStack = remember { mutableListOf<Album>() }
    var readerEntry by remember { mutableStateOf<ReadingEntry?>(null) }
    LaunchedEffect(readerEntry == null) { if (readerEntry == null) maintenance.automatic() }
    var transition by remember { mutableStateOf<ReaderTransition?>(null) }
    var readerJob by remember { mutableStateOf<Job?>(null) }
    var entryLoadingFrame by remember { mutableStateOf<CompletableDeferred<Long>?>(null) }
    var awaitingReaderDraw by remember { mutableStateOf<ReadingEntry?>(null) }
    var browserFrame by remember { mutableStateOf<CompletableDeferred<Unit>?>(null) }
    var viewportWidth by remember { mutableIntStateOf(0) }
    val entryEdges = display.readerEdges(viewportWidth)
    var openingOffline by remember { mutableStateOf<DownloadKey?>(null) }
    var openingPosition by remember { mutableStateOf<ReadingPosition?>(null) }
    var historyRefresh by remember { mutableIntStateOf(0) }
    val outgoingOpacity = remember { Animatable(1f) }
    val entryLoadingOpacity = remember { Animatable(1f) }
    var recent by remember { mutableStateOf<ReadingPosition?>(null) }
    var albumPosition by remember { mutableStateOf<ReadingPosition?>(null) }
    var job by remember { mutableStateOf<Job?>(null) }
    var busy by remember { mutableStateOf(false) }
    var showBusy by remember { mutableStateOf(false) }
    var tab by remember { mutableStateOf(if (reopenFavorites) MainTab.Library else MainTab.Discover) }
    val checkIn = rememberDailyCheckIn(gateway, account.takeIf { loginStatus == LoginStatus.Authenticated },
        preferences, lifecycle, tab == MainTab.Settings)
    var showFavorites by remember { mutableStateOf(reopenFavorites) }
    var manageFolders by remember { mutableStateOf(false) }
    var openingFavorite by remember { mutableStateOf<Long?>(null) }
    var moveFolders by remember { mutableStateOf<Long?>(null) }
    var searchOpen by remember { mutableStateOf(false) }
    var postingComment by remember { mutableStateOf(false) }
    val albumUiState = rememberSaveableStateHolder()
    val historyUiState = rememberSaveableStateHolder()
    val historySnapshot = remember(account?.uid) { mutableStateOf<HistorySnapshot?>(null) }
    val offlineShelfUiState = rememberSaveableStateHolder()
    val scope = rememberCoroutineScope()
    val toast = remember { JasmineToastState() }
    val savingSettings = remember { mutableStateMapOf<NumberSetting, Boolean>() }
    fun saveNumber(setting: NumberSetting, value: Int) {
        if (savingSettings.put(setting, true) == true) return
        scope.launch {
            try {
                when (setting) {
                    NumberSetting.Downloads -> {
                        DownloadConcurrency.save(preferences, value)
                        onDownloadLimitChanged(value)
                    }
                }
            } catch (canceled: CancellationException) {
                throw canceled
            } catch (_: Exception) {
                toast.show("设置保存失败，请重试", ToastTone.Failure)
            } finally { savingSettings.remove(setting) }
        }
    }

    val favoriteRequests = remember(gateway) { mutableStateMapOf<Long, Boolean>() }
    val recentFavoriteTaps = remember(gateway) { mutableMapOf<Long, Long>() }
    var favoritesNeedRefresh by remember(gateway) { mutableStateOf(false) }
    val catalogScope = key(gateway) { rememberCoroutineScope() }
    val catalog = remember(gateway, catalogScope) {
        CatalogState(gateway, catalogScope, onError = { toast.show(it, ToastTone.Failure) }) { search ->
            progress.searched(account?.uid, search)
        }
    }
    val favorites = remember(gateway, catalogScope) {
        CatalogState(gateway, catalogScope, CatalogQuery.Favorites(), onError = { toast.show(it, ToastTone.Failure) }) {}
    }
    LaunchedEffect(favorites) {
        if (showFavorites) {
            favorites.fetch()
            onFavoritesReopened()
        }
    }
    LaunchedEffect(tab, showFavorites, album?.id, transition, favoritesNeedRefresh) {
        if (tab == MainTab.Library && showFavorites && album == null && transition == null && favoritesNeedRefresh) {
            favoritesNeedRefresh = false
            favorites.submit(favorites.query)
        }
    }
    LaunchedEffect(catalog) { catalog.fetch() }
    LaunchedEffect(catalog, tab) {
        if (tab == MainTab.Discover) catalog.refreshDirectory()
    }
    LaunchedEffect(transition == null, tab, account?.uid) {
        if (transition == null && tab == MainTab.Library) recent = try {
            progress.recent(account?.uid)
        } catch (_: SQLiteException) { null }
    }
    LaunchedEffect(album?.id, transition == null, account?.uid) {
        val currentAlbum = album
        if (currentAlbum != null && transition == null) {
            albumPosition = try {
                progress.forAlbum(account?.uid, currentAlbum.id)
            } catch (_: SQLiteException) { null }
        }
    }
    DisposableEffect(Unit) { onDispose { onReadingChanged(false) } }
    LaunchedEffect(busy) {
        showBusy = false
        if (busy) {
            delay(150)
            showBusy = true
        }
    }

    fun load(onFailure: (() -> Unit)? = null, action: suspend () -> Unit) {
        val previous = job
        if (previous?.isActive == true) return
        busy = true
        job = scope.launch {
            try {
                action()
            } catch (canceled: CancellationException) {
                throw canceled
            } catch (_: Exception) {
                if (onFailure == null) toast.show("加载失败，请重试", ToastTone.Failure) else onFailure()
            } finally {
                busy = false
                openingFavorite = null
            }
        }
    }

    fun toggleFavorite(albumId: Long) {
        if (loginStatus == LoginStatus.Expired || loginStatus == LoginStatus.Checking) {
            if (loginStatus == LoginStatus.Expired) toast.show("登录已失效，请重新登录")
            return
        }
        val now = SystemClock.elapsedRealtime()
        recentFavoriteTaps.entries.removeAll { now - it.value >= 400L }
        if (albumId in recentFavoriteTaps || favoriteRequests.put(albumId, true) == true) return
        recentFavoriteTaps[albumId] = now
        scope.launch {
            try {
                val favorite = gateway.toggleFavorite(albumId)
                album?.takeIf { it.id == albumId }?.let { album = it.copy(favorite = favorite) }
                favoritesNeedRefresh = true
                onSessionValidated()
            } catch (canceled: CancellationException) {
                throw canceled
            } catch (failure: ApiFailure) {
                val message = when {
                    failure.loginRejected -> "登录已失效，请重新登录"
                    failure.kind == "session_updated" -> "登录状态已确认，请重新点击收藏"
                    failure.rateLimited -> "收藏操作过于频繁，请稍后再试"
                    failure.kind == "timeout" -> "收藏请求超时，请核对收藏状态"
                    failure.kind == "connection" || failure.kind == "network" -> "收藏失败，API 线路连接异常"
                    failure.kind == "response" -> "收藏接口返回异常"
                    failure.kind == "http" && failure.code != null && failure.code in 500L..599L -> "收藏服务暂不可用"
                    else -> failure.code?.let { "收藏失败（错误码 $it）" } ?: "收藏失败，请重试"
                }
                toast.show(message, ToastTone.Failure)
            } catch (_: Exception) {
                toast.show("收藏失败，请重试", ToastTone.Failure)
            } finally {
                favoriteRequests.remove(albumId)
            }
        }
    }

    fun submitDownload(action: suspend () -> Unit) {
        load(
            onFailure = { toast.show("加入下载队列失败，请重试", ToastTone.Failure) },
        ) {
            action()
            toast.show("已加入下载队列", ToastTone.Success)
        }
    }

    fun returnFromReader() {
        transition = ReaderTransition.Exiting
        scope.launch {
            val drawn = CompletableDeferred<Unit>()
            browserFrame = drawn
            // The browser is still composed, with its original scroll state and cover bitmaps.
            if (withTimeoutOrNull(2500) { drawn.await() } == null) {
                browserFrame = null
                outgoingOpacity.snapTo(0f)
                transition = ReaderTransition.Reading
                return@launch
            }
            withFrameNanos { }
            onReadingChanged(false)
            outgoingOpacity.animateTo(1f, tween(readerTransitionMillis))
            readerEntry = null
            browserFrame = null
            transition = null
            historyRefresh++
        }
    }

    fun back() {
        if (postingComment) return
        val opening = readerJob
        if (opening?.isActive == true) {
            if (transition == ReaderTransition.Entering && outgoingOpacity.value < 1f) returnFromReader()
            opening.cancel()
            return
        }
        if (transition == ReaderTransition.Reading) {
            returnFromReader()
            return
        }
        if (transition != null) return
        job?.cancel()
        if (!busy) {
            if (album != null) {
                album?.let { albumUiState.removeState(it.id) }
                album = detailStack.removeLastOrNull()
            } else {
                tab = MainTab.Discover
            }
        }
    }

    suspend fun prepareEntry(source: ReadingSource, page: Int, width: Int, openedAt: Long, refresh: Boolean = false): ReadingEntry {
        val index = page.coerceIn(0, source.pageCount - 1)
        var openedPages: ChapterPageCache? = null
        try {
            val pages = withContext(Dispatchers.IO) {
                when (source) {
                    is ReadingSource.Online -> gateway.onlinePages(source.chapter, index.takeIf { refresh })
                    is ReadingSource.Offline -> gateway.offlinePages(source.chapter)
                }.also { openedPages = it }
            }
            val image = try { pages.page(index, width) }
            catch (canceled: CancellationException) { throw canceled }
            catch (error: Exception) { throw EntryImageFailure(error) }
            coroutineContext.ensureActive()
            return ReadingEntry(source, index, openedAt, pages, image)
        } catch (error: Throwable) {
            openedPages?.release()
            throw error
        }
    }

    suspend fun withReaderWait(action: suspend () -> Unit) {
        if (readerJob?.isActive == true) return
        val owner = coroutineContext.job
        readerJob = owner
        val before = readerEntry
        try {
            action()
            if (readerEntry !== before) awaitingReaderDraw = readerEntry
        } finally { if (readerJob === owner) readerJob = null }
    }

    suspend fun refreshReader(entry: ReadingEntry, index: Int, width: Int, anchor: ReaderAnchor) {
        val source = when (val old = entry.source) {
            is ReadingSource.Online -> old.copy(chapter = gateway.chapter(old.album.id, old.chapterId))
            is ReadingSource.Offline -> old.copy(chapter = withContext(Dispatchers.IO) { offlineStore.open(old.entry) })
        }
        val target = when {
            entry.source is ReadingSource.Online && source is ReadingSource.Online -> {
                val name = (entry.source as ReadingSource.Online).chapter.payload.getJSONArray("pages").optString(index)
                val names = source.chapter.payload.getJSONArray("pages")
                (0 until names.length()).firstOrNull { names.optString(it) == name } ?: index
            }
            else -> index
        }.coerceIn(0, source.pageCount - 1)
        val next = prepareEntry(source, target, width, SystemClock.elapsedRealtime(), refresh = true)
        next.anchor = anchor.copy(zoom = anchor.zoom?.refreshed(next.firstImage!!, target))
        try {
            coroutineContext.ensureActive()
            if (readerEntry !== entry) { next.pages.release(); return }
            readerEntry = next
        } catch (error: Throwable) { next.pages.release(); throw error }
    }

    suspend fun enterReader(resolve: suspend () -> Pair<ReadingSource, Int>) {
        if (readerJob?.isActive == true || transition != null || viewportWidth <= 0) return
        val owner = coroutineContext.job
        readerJob = owner
        try {
            coroutineScope {
                val loadingFrame = CompletableDeferred<Long>()
                val showLoading = launch {
                    delay(readerEntryLoadingDelayMillis)
                    entryLoadingFrame = loadingFrame
                }
                val openedAt = SystemClock.elapsedRealtime()
                outgoingOpacity.snapTo(1f)
                entryLoadingOpacity.snapTo(1f)
                val (source, page) = resolve()
                val entry = prepareEntry(source, page, (viewportWidth - entryEdges.first - entryEdges.second).coerceAtLeast(1), openedAt)
                transition = ReaderTransition.Entering
                readerEntry = entry
                if (withTimeoutOrNull(2500) { entry.firstFrame.await() } == null) error("Reader did not draw its first page")
                showLoading.cancel()
                if (loadingFrame.isCompleted) {
                    val elapsed = SystemClock.elapsedRealtime() - loadingFrame.await()
                    delay((readerEntryLoadingMinimumMillis - elapsed).coerceAtLeast(0L))
                } else {
                    entryLoadingFrame = null
                }
                withFrameNanos { }
                onReadingChanged(true)
                if (entryLoadingFrame != null) launch {
                    entryLoadingOpacity.animateTo(0f, tween(readerEntryLoadingFadeMillis))
                    entryLoadingFrame = null
                }
                outgoingOpacity.animateTo(0f, tween(readerTransitionMillis))
                transition = ReaderTransition.Reading
            }
        } finally {
            entryLoadingFrame = null
            if (transition == ReaderTransition.Entering) {
                readerEntry = null
                transition = null
                onReadingChanged(false)
            }
            if (readerJob === owner) readerJob = null
        }
    }

    suspend fun fetchEntryChapter(work: Long, chapter: Long): Chapter = try {
        gateway.chapter(work, chapter)
    } catch (canceled: CancellationException) {
        throw canceled
    } catch (error: ApiFailure) {
        if (error.stage == "chapter_data") throw EntryChapterFailure(error)
        throw error
    }

    suspend fun openReadingPosition(saved: ReadingPosition, openedAlbum: Album? = null) {
        enterReader {
            val downloaded = withContext(Dispatchers.IO) {
                offlineStore.list(account?.uid ?: 0L)
                    .firstOrNull { it.key.album == saved.albumId && it.key.chapter == saved.chapterId && it.state == "ready" }
                    ?.let { ReadingSource.Offline(it, offlineStore.open(it)) }
            }
            val source = downloaded ?: ReadingSource.Online(openedAlbum ?: gateway.album(saved.albumId), saved.chapterId,
                fetchEntryChapter(saved.albumId, saved.chapterId))
            source to saved.page
        }
    }

    fun resume(saved: ReadingPosition) {
        if (readerJob?.isActive == true || openingPosition != null || transition != null || busy) return
        openingPosition = saved
        scope.launch {
            try {
                openReadingPosition(saved)
            } catch (canceled: CancellationException) {
                throw canceled
            } catch (_: Exception) {
                toast.show("打开阅读失败，点击原入口重试", ToastTone.Failure)
            } finally {
                openingPosition = null
            }
        }
    }

    fun openOffline(entry: DownloadEntry) {
        if (readerJob?.isActive == true || openingOffline != null || transition != null || busy) return
        openingOffline = entry.key
        scope.launch {
            try {
                enterReader {
                    val key = entry.key
                    val page = progress.forChapter(key.account, key.album, key.chapter) ?: 0
                    ReadingSource.Offline(entry, withContext(Dispatchers.IO) { offlineStore.open(entry) }) to page
                }
            } catch (canceled: CancellationException) {
                throw canceled
            } catch (_: Exception) {
                toast.show("打开离线阅读失败，点击原入口重试", ToastTone.Failure)
            } finally {
                openingOffline = null
            }
        }
    }

    fun openWork(id: Long, beforeOpen: () -> Unit = {}) = load {
        val item = gateway.album(id).let { loaded ->
            val listed = catalog.items.firstOrNull { it.id == id }
            val saved = favorites.items.firstOrNull { it.id == id }
            loaded.copy(published = loaded.published ?: listed?.published ?: saved?.published,
                updated = loaded.updated ?: listed?.updated ?: saved?.updated)
        }
        progress.viewed(account?.uid, item)
        beforeOpen()
        album = item
    }

    suspend fun openChapter(work: Album, target: ChapterLink) {
        enterReader { ReadingSource.Online(work, target.id, fetchEntryChapter(work.id, target.id)) to 0 }
    }

    moveFolders?.let { albumId ->
        FavoriteMoveDialog(gateway.favoriteDirectory, gateway::loadFavoriteDirectory, { moveFolders = null }) { folder ->
            gateway.manageFolder("move", folder = folder, album = albumId)
            favoritesNeedRefresh = true
            toast.show("已移动收藏", ToastTone.Success)
        }
    }
    if (manageFolders) {
        FavoriteFolderManager(gateway.favoriteDirectory, gateway::loadFavoriteDirectory,
            { manageFolders = false }, favorites::manageFolder)
    }

    BackHandler(readerJob != null || transition != null || album != null || tab != MainTab.Discover || busy, onBack = ::back)
    val selectedAlbum = album
    LaunchedEffect(gateway, selectedAlbum?.id) {
        val shown = selectedAlbum ?: return@LaunchedEffect
        val latest = gateway.refreshedAlbum(shown.id) ?: return@LaunchedEffect
        if (album === shown && shown.id !in favoriteRequests) {
            album = latest.copy(published = latest.published ?: shown.published, updated = latest.updated ?: shown.updated)
        }
    }
    val overview = selectedAlbum == null
    val loadingVisible = busy && showBusy && openingFavorite == null
    val discoverUnderStatusBar = overview && tab == MainTab.Discover
    // The covered browser keeps its normal safe area when the reader hides the system bars.
    val insets = WindowInsets.systemBarsIgnoringVisibility.union(WindowInsets.displayCutout)
        .union(WindowInsets.ime).asPaddingValues()
    val topInset = insets.calculateTopPadding()
    val bottomInset = insets.calculateBottomPadding()
    val direction = LocalLayoutDirection.current
    val density = LocalDensity.current
    var navigationHeight by remember(bottomInset, density) { mutableStateOf(mainNavigationRowHeight + 1.dp + bottomInset) }
    val navigationGlass = rememberNavigationGlassBackdrop()
    val modalBlur = LocalJasmineModalBackdrop.current?.radius ?: 0.dp
    val screen: @Composable () -> Unit = {
        val blurRadius = maxOf(modalBlur, if (loadingVisible) 18.dp else 0.dp)
        val blur = if (canBlurBackdrop && blurRadius > 0.dp) Modifier.blur(blurRadius) else Modifier
        val pageInsets = Modifier.padding(
            start = insets.calculateStartPadding(direction), top = if (discoverUnderStatusBar) 0.dp else topInset,
            end = insets.calculateEndPadding(direction),
        )
        Box(Modifier.fillMaxSize().then(pageInsets).then(blur)) {
            val contentBottom = if (overview) navigationBackdrop(navigationHeight, navigationGlass)
                else Modifier.padding(bottom = WindowInsets.systemBarsIgnoringVisibility.union(WindowInsets.displayCutout).asPaddingValues().calculateBottomPadding())
            Column(Modifier.fillMaxSize().then(contentBottom)) {
                if (selectedAlbum != null) {
                    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterStart) {
                        Text(selectedAlbum.title, Modifier.align(Alignment.Center).fillMaxWidth(0.70f),
                            style = detailChapterTextStyle(), textAlign = TextAlign.Center,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                        BackIcon(::back)
                    }
                }
                when {
                    overview && tab == MainTab.Library -> {
                        recent?.let { saved ->
                            val colors = MaterialTheme.colorScheme
                            Surface(
                                modifier = Modifier.fillMaxWidth().padding(horizontal = jasmineGutter, vertical = 6.dp),
                                shape = RoundedCornerShape(12.dp), color = colors.surfaceContainerLow,
                                contentColor = colors.onSurface) {
                                Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Box(Modifier.width(48.dp).height(CoverFormat.Small.height)
                                        .clickable(enabled = !busy, role = Role.Button) { openWork(saved.albumId) }
                                        .semantics { contentDescription = "查看 ${saved.albumTitle} 详情" },
                                        contentAlignment = Alignment.Center) {
                                        BookCover(saved.albumId, gateway, Modifier, format = CoverFormat.Small, size = IntSize(160, 204))
                                    }
                                    Box(
                                        Modifier.weight(1f).heightIn(min = CoverFormat.Small.height)
                                            .clickable(enabled = !busy, role = Role.Button) { resume(saved) }.padding(horizontal = 8.dp)) {
                                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp),
                                            verticalAlignment = Alignment.CenterVertically) {
                                            Text(saved.albumTitle, Modifier.weight(1f), maxLines = 1,
                                                overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleSmall)
                                            Text("第 ${saved.page + 1} 页", style = MaterialTheme.typography.labelMedium)
                                        }
                                    }
                                }
                            }
                        }
                        Row(Modifier.fillMaxWidth().selectableGroup().padding(horizontal = jasmineGutter - 10.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                            JasmineTab("离线书架", !showFavorites, onClick = { showFavorites = false })
                            JasmineTab("收藏", showFavorites, onClick = {
                                if (account == null) onAccount()
                                else if (loginStatus == LoginStatus.Expired) onReauthenticateFavorites()
                                else if (loginStatus != LoginStatus.Checking) {
                                    showFavorites = true
                                    if (favorites.items.isEmpty() && !favoritesNeedRefresh) favorites.fetch()
                                }
                            })
                            if (showFavorites) {
                                Spacer(Modifier.weight(1f))
                                ShelfIconButton(JasmineGlyph.FolderManage, "管理收藏夹", !busy && !favorites.loginRequired) {
                                    manageFolders = true
                                }
                            }
                        }
                        HorizontalDivider(Modifier.padding(horizontal = jasmineGutter), color = MaterialTheme.colorScheme.outlineVariant)
                        if (showFavorites) {
                            CatalogScreen(favorites, gateway, canOpen = !busy, bottomPadding = navigationHeight,
                                openingAlbum = openingFavorite, onOpen = { id, beforeOpen ->
                                    if (!busy) {
                                        openingFavorite = id
                                        openWork(id, beforeOpen)
                                    }
                                },
                                onReauthenticate = onReauthenticateFavorites)
                        } else {
                            val shelfAccount = account?.uid ?: 0L
                            offlineShelfUiState.SaveableStateProvider(shelfAccount) {
                                OfflineShelf(offlineStore, gateway, shelfAccount, busy, open = ::openOffline,
                                    openDetails = { openWork(it) },
                                    retry = { key ->
                                        if (key.account != 0L && (account?.uid != key.account || loginStatus != LoginStatus.Authenticated)) {
                                            toast.show("请切回任务所属账号和 API 线路后再恢复下载", ToastTone.Failure)
                                        } else submitDownload { downloads.retry(key) }
                                    }, delete = downloads::delete,
                                    bottomPadding = navigationHeight, progress = progress, preferences = preferences, pause = downloads::pause, resume = downloads::resume, cancel = downloads::cancelIncomplete)
                            }
                        }
                    }
                    overview && tab == MainTab.History -> {
                        historyUiState.SaveableStateProvider(account?.uid ?: 0L) {
                            HistoryScreen(gateway, progress, account?.uid, historySnapshot, onAlbum = { openWork(it) }, onSearch = { entry ->
                                catalog.submit(CatalogQuery.Search(entry.query, entry.field, entry.order))
                                tab = MainTab.Discover
                            }, onResume = ::resume, bottomPadding = navigationHeight,
                                toast = toast, onCleared = { batch ->
                                    toast.show("已清空 ${batch.rows.size} 条${batch.group.records}", ToastTone.Success) {
                                        scope.launch {
                                            try {
                                                progress.restoreGroup(batch)
                                                historyRefresh++
                                            } catch (_: SQLiteException) { toast.show("恢复失败，请重试", ToastTone.Failure) }
                                        }
                                    }
                                }, refreshKey = historyRefresh)
                        }
                    }
                    selectedAlbum != null -> albumUiState.SaveableStateProvider(selectedAlbum.id) {
                        val saved = albumPosition?.takeIf { position ->
                            position.albumId == selectedAlbum.id && selectedAlbum.chapters.any { it.id == position.chapterId }
                        }
                        AlbumScreen(selectedAlbum, onRelated = { item -> load {
                            val target = gateway.album(item.id)
                            progress.viewed(account?.uid, target)
                            detailStack.add(selectedAlbum)
                            album = target.copy(published = target.published ?: item.published, updated = target.updated ?: item.updated)
                        } }, progress = progress, gateway = gateway, toast = toast, enabled = !busy, account = account,
                        onResume = saved?.let { position -> { openReadingPosition(position, selectedAlbum) } },
                        onPostingChanged = { postingComment = it },
                        onChapter = { openChapter(selectedAlbum, it) }, onDownload = { chapters ->
                            submitDownload { downloads.enqueue(account?.uid, selectedAlbum, chapters) }
                        }, onConfirmedDownload = { chapters ->
                            downloads.enqueue(account?.uid, selectedAlbum, chapters)
                        }, favoriteBusy = favoriteRequests[selectedAlbum.id] == true, onFavorite = { toggleFavorite(selectedAlbum.id) }, onMove = {
                            moveFolders = selectedAlbum.id
                        }, onSearchTerm = { term, field ->
                            albumUiState.removeState(selectedAlbum.id)
                            album = null
                            detailStack.clear()
                            tab = MainTab.Discover
                            catalog.submit(CatalogQuery.Search(term.trim().take(200), field, catalog.query.order))
                        })
                    }
                    tab == MainTab.Settings -> {
                        LazyColumn(contentPadding = PaddingValues(start = jasmineGutter, end = jasmineGutter,
                            top = 6.dp, bottom = 6.dp + navigationHeight),
                            verticalArrangement = Arrangement.spacedBy(18.dp)) {
                            item {
                                SettingsGroup("账号") {
                                    val signedIn = loginStatus == LoginStatus.Authenticated
                                    val title = if (signedIn) account?.username.orEmpty().ifBlank { loginStatus.label } else loginStatus.label
                                    val detail = when (loginStatus) {
                                        LoginStatus.Authenticated -> "已登录"
                                        LoginStatus.Unverified -> account?.username.orEmpty()
                                        LoginStatus.Expired -> account?.username.orEmpty()
                                        else -> ""
                                    }
                                    SettingsRow(title, detail, JasmineGlyph.Account, !busy && loginStatus != LoginStatus.Checking,
                                        waiting = "正在验证登录".takeIf { loginStatus == LoginStatus.Checking },
                                        trailing = if (loginStatus == LoginStatus.Unverified || loginStatus == LoginStatus.ReadFailed) JasmineGlyph.Refresh else JasmineGlyph.Next,
                                        onClick = onAccount)
                                    if (loginStatus == LoginStatus.Unverified && validationDetail != null) {
                                        Text(validationDetail, Modifier.padding(horizontal = 12.dp),
                                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        TextButton(onClick = onNetworkSettings) {
                                            Text(if (recommendedRoute == null) "查看网络线路" else "可用线路：" + recommendedRoute.removePrefix("https://"))
                                        }
                                    }
                                    if (loginStatus == LoginStatus.ReadFailed) {
                                        TextButton(onClick = onLocalRelogin) { Text("重新登录") }
                                    }
                                    HorizontalDivider(Modifier.padding(horizontal = 12.dp), color = MaterialTheme.colorScheme.outlineVariant)
                                    DailyCheckInCard(checkIn)
                                }
                            }
                            item {
                                SettingsGroup("阅读与外观") {
                                    SettingsRow("外观与阅读偏好", "${display.theme.label} · ${display.layout.label}",
                                        JasmineGlyph.Settings, !busy, onClick = onDisplaySettings)

                                }
                            }
                            item { CacheSettings(maintenance, toast) }
                            item {
                                SettingsGroup("下载与网络") {
                                    SettingsNumberSelect("同时下载章节数", DownloadConcurrency.options, downloadLimit,
                                        !busy, "章", NumberSetting.Downloads in savingSettings) { saveNumber(NumberSetting.Downloads, it) }
                                    HorizontalDivider(Modifier.padding(horizontal = 12.dp), color = MaterialTheme.colorScheme.outlineVariant)
                                    SettingsRow("网络线路", "", JasmineGlyph.Network, !busy, onClick = onNetworkSettings)
                                }
                            }
                        }
                    }
                    else -> {
                        CatalogScreen(catalog, gateway, canOpen = !busy, bottomPadding = navigationHeight,
                            statusBarInset = topInset, onSearch = { searchOpen = true }, onOpen = ::openWork)
                    }
                }
            }
            if (overview) MainNavigation(
                tab, enabled = !busy, bottomInset = bottomInset, backdrop = navigationGlass,
                modifier = Modifier.align(Alignment.BottomCenter),
                onSizeChanged = { navigationHeight = with(density) { it.height.toDp() } },
            ) { selected ->
                tab = selected
            }
        }
    }
    val background = MaterialTheme.colorScheme.background
    Box(Modifier.fillMaxSize().onSizeChanged { viewportWidth = it.width }) {
        val coverBrowser = transition == ReaderTransition.Reading || transition == ReaderTransition.Exiting
        Box(Modifier.fillMaxSize().zIndex(if (transition == ReaderTransition.Entering) 1f else 0f)
            .graphicsLayer {
                alpha = when (transition) {
                    ReaderTransition.Entering -> outgoingOpacity.value
                    ReaderTransition.Reading -> 0f
                    else -> 1f
                }
            }
            .background(background)
            .then(if (coverBrowser) Modifier.semantics { hideFromAccessibility() } else Modifier)
            .drawWithContent {
                drawContent()
                browserFrame?.complete(Unit)
            }) {
            screen()
            if (loadingVisible) JasmineLoadingOverlay()
            JasmineToastHost(toast)
        }
        readerEntry?.let { entry ->
            DisposableEffect(entry) { onDispose { entry.pages.release() } }
            LaunchedEffect(entry) {
                val drawn = withTimeoutOrNull(2500) { entry.firstFrame.await() } != null
                withFrameNanos { }
                if (awaitingReaderDraw === entry) {
                    awaitingReaderDraw = null
                    if (!drawn) toast.show("阅读画面准备超时", ToastTone.Failure)
                }
                entry.firstImage = null
            }
            val interactive = transition == ReaderTransition.Reading
            JasmineTheme(true) {
                Surface(
                    modifier = Modifier.fillMaxSize().graphicsLayer {
                        alpha = if (transition == ReaderTransition.Exiting) 1f - outgoingOpacity.value else 1f
                    }.then(if (!interactive) Modifier.semantics { hideFromAccessibility() } else Modifier),
                    color = MaterialTheme.colorScheme.background,
                ) {
                    val onFirstFrame = { entry.firstFrame.complete(Unit); Unit }
                    when (val source = entry.source) {
                        is ReadingSource.Offline -> {
                            val (download, local) = source
                            val siblings by produceState(emptyList<DownloadEntry>(), download.key.account, download.key.album) {
                                value = try {
                                    withContext(Dispatchers.IO) {
                                        offlineStore.list(download.key.account)
                                            .filter { it.key.album == download.key.album && it.state == "ready" }
                                    }
                                } catch (_: SQLiteException) {
                                    emptyList()
                                }
                            }
                            val chapters = remember(siblings) { siblings.map { ChapterLink(it.key.chapter, it.chapterTitle) } }
                            ChapterPages(entry, local.title,
                                progress = progress, accountId = account?.uid, albumId = download.key.album,
                                onBookmark = { mark, width ->
                                    withReaderWait {
                                        val next = siblings.first { it.key.chapter == mark.chapter }
                                        val loaded = withContext(Dispatchers.IO) { offlineStore.open(next) }
                                        readerEntry = prepareEntry(ReadingSource.Offline(next,loaded),mark.page,width,SystemClock.elapsedRealtime())

                                    }
                                }, local.files.size, entry.openedAt, entry.page, display,
                                onBack = ::back, onSettings = onDisplaySettings, interactive = interactive,
                                firstImage = entry.firstImage, onFirstFrame = onFirstFrame,
                                restoreAnchor = entry.anchor, onRefresh = { index, width, anchor -> refreshReader(entry, index, width, anchor) },
                                fullCatalog = album?.id == download.key.album,
                                endCatalog = album?.takeIf { it.id == download.key.album }?.chapters ?: listOfNotNull(ChapterLink(download.key.chapter, local.title), local.next),
                                onEndReturn = ::back, returnLabel = if (album?.id == download.key.album) "返回详情" else "返回书架",
                                chapters = chapters, currentChapterId = download.key.chapter, canSwitch = interactive,
                                onChapter = { target, width ->
                                    withReaderWait {
                                        val next = siblings.first { it.key.chapter == target.id }
                                        val openedAt = SystemClock.elapsedRealtime()
                                        val loaded = withContext(Dispatchers.IO) { offlineStore.open(next) }
                                        readerEntry = prepareEntry(ReadingSource.Offline(next, loaded), 0, width, openedAt)

                                    }
                                },
                                pagesCache = entry.pages,
                                pageSize = { index -> local.files[index].let { IntSize(it.width, it.height) } },
                            ) { page ->
                                progress.save(account?.uid, ReadingPosition(download.key.album, download.albumTitle, download.key.chapter, page))
                            }
                        }
                        is ReadingSource.Online -> {
                            val (work, currentChapterId, chapter) = source
                            ChapterPages(entry, chapter.title,
                                progress = progress, accountId = account?.uid, albumId = work.id,
                                onBookmark = { mark, width ->
                                    withReaderWait {
                                        val target = gateway.chapter(work.id,mark.chapter)
                                        require(mark.page in 0 until target.pageCount)
                                        readerEntry = prepareEntry(ReadingSource.Online(work,mark.chapter,target),mark.page,width,SystemClock.elapsedRealtime())

                                    }
                                }, chapter.pageCount, entry.openedAt, entry.page, display,
                                onBack = ::back, onSettings = onDisplaySettings, interactive = interactive,
                                firstImage = entry.firstImage, onFirstFrame = onFirstFrame,
                                restoreAnchor = entry.anchor, onRefresh = { index, width, anchor -> refreshReader(entry, index, width, anchor) },
                                endCatalog = work.chapters, onEndReturn = { album = work; back() }, returnLabel = "返回详情", chapters = work.chapters, currentChapterId = currentChapterId, canSwitch = interactive,
                                onChapter = { target, width ->
                                    withReaderWait {
                                        val openedAt = SystemClock.elapsedRealtime()
                                        val next = ReadingSource.Online(work, target.id, gateway.chapter(work.id, target.id))
                                        readerEntry = prepareEntry(next, 0, width, openedAt)

                                    }
                                },
                                pagesCache = entry.pages,
                            ) { page ->
                                try {
                                    progress.save(account?.uid, ReadingPosition(work.id, work.title, currentChapterId, page))
                                } catch (error: SQLiteException) {
                                    Log.w("JasmineReader", "Unable to save reading progress", error)
                                }
                            }
                        }
                    }
                }
            }
        }
        val loadingFrame = entryLoadingFrame
        val waitingInReader = transition == ReaderTransition.Reading &&
            (readerJob != null || awaitingReaderDraw != null)
        if (loadingFrame != null) {
            JasminePageLoading(
                Modifier.graphicsLayer { alpha = entryLoadingOpacity.value }.drawWithContent {
                    drawContent()
                    loadingFrame.complete(SystemClock.elapsedRealtime())
                },
            )
        } else if (waitingInReader && loadingHasWaited(150)) {
            JasminePageLoading()
        }
        if (readerJob != null || awaitingReaderDraw != null || transition == ReaderTransition.Exiting) {
            Box(Modifier.fillMaxSize().zIndex(2f).pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) awaitPointerEvent().changes.forEach { it.consume() }
                }
            })
        }
    }

    DiscoverSearch(searchOpen, progress, account?.uid, catalog.query as? CatalogQuery.Search,
        directory = catalog.directory, directoryFailed = catalog.directoryFailed, directoryLoading = catalog.directoryLoading,
        onRetryDirectory = catalog::refreshDirectory,
        onDismiss = { searchOpen = false }, onSearch = {
            catalog.submit(it)
            searchOpen = false
        })
}

private const val readerTransitionMillis = 140
private const val readerEntryLoadingDelayMillis = 120L
private const val readerEntryLoadingMinimumMillis = 240L
private const val readerEntryLoadingFadeMillis = 120

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ChapterPages(source: ReadingEntry, title: String,
    progress: ReadingProgress, accountId: Long?, albumId: Long,
    onBookmark: suspend (PageBookmark,Int)->Unit, pageCount: Int, openedAt: Long, startPage: Int,
    display: DisplaySettings, onBack: () -> Unit, onSettings: () -> Unit,
    interactive: Boolean, firstImage: ReaderPage?, onFirstFrame: () -> Unit,
    restoreAnchor: ReaderAnchor?, onRefresh: suspend (Int, Int, ReaderAnchor) -> Unit,
    fullCatalog: Boolean = true, endCatalog: List<ChapterLink>?, onEndReturn: () -> Unit, returnLabel: String, chapters: List<ChapterLink>, currentChapterId: Long, canSwitch: Boolean, onChapter: suspend (ChapterLink, Int) -> Unit,
    pagesCache: ChapterPageCache, pageSize: ((Int) -> IntSize?)? = null,
    onPosition: suspend (Int) -> Unit) {
    var showBookmarks by remember(source) { mutableStateOf(false) }
    var bookmarks by remember(source,accountId) { mutableStateOf(emptyList<PageBookmark>()) }
    var bookmarkBusy by remember(source) { mutableStateOf(false) }
    val bookmarkScope = key(source) { rememberCoroutineScope() }
    val bookmarkToast = remember { JasmineToastState() }
    var lastDrawn by remember(source) { mutableStateOf(false) }
    LaunchedEffect(source,accountId,showBookmarks) { bookmarks=progress.bookmarks(accountId,albumId) }
    fun bookmarkAction(action:suspend ()->Unit) {
        if(bookmarkBusy)return
        bookmarkBusy=true
        bookmarkScope.launch {
            try {action();bookmarks=progress.bookmarks(accountId,albumId)}
            catch(e:CancellationException){throw e}
            catch(_:Exception){bookmarkToast.show("书签操作失败，请重试",ToastTone.Failure)}
            finally{bookmarkBusy=false}
        }
    }
    var refreshing by remember(source) { mutableStateOf(false) }
    var pageFraction by remember(source) { mutableFloatStateOf(restoreAnchor?.fraction ?: 0f) }
    val firstFrame = remember(source) { AtomicBoolean(false) }
    val initialPage = remember(source) { startPage.coerceIn(0, pageCount - 1) }
    var visiblePage by remember(source) { mutableIntStateOf(initialPage) }
    var zoom by remember(source, display.layout, display.direction) { mutableStateOf<ReaderZoom?>(restoreAnchor?.zoom) }
    var showControls by remember { mutableStateOf(restoreAnchor != null) }
    var showChapters by remember(source) { mutableStateOf(false) }
    suspend fun readEnd(stopped:Boolean) {
        if(stopped && interactive && lastDrawn && !showBookmarks && !showChapters) {
            delay(1000)
            try {progress.mark(accountId,albumId,listOf(currentChapterId),true)}
            catch(e:CancellationException){throw e}
            catch(_:Exception){bookmarkToast.show("已读状态保存失败",ToastTone.Failure)}
        }
    }
    var viewportOrigin by remember { mutableStateOf(Offset.Zero) }
    var stripZoom by remember(source, display.layout, display.direction) { mutableFloatStateOf(restoreAnchor?.stripScale ?: 1f) }
    var panX by remember(source, display.layout, display.direction) { mutableFloatStateOf(restoreAnchor?.pan ?: 0f) }
    val knownSizes = remember(source) { mutableStateMapOf<Int, IntSize>() }
    val preloadActive = interactive
    var hasDrawnPage by remember(source) { mutableStateOf(false) }
    var edgeIndex by remember(source, display.layout, display.direction) { mutableIntStateOf(-1) }
    var beyondEdge by remember(source, display.layout, display.direction) { mutableIntStateOf(0) }
    val controlInsets = WindowInsets.systemBarsIgnoringVisibility
        .union(WindowInsets.displayCutout).union(WindowInsets.systemGestures)
    val density = LocalDensity.current
    val edgeTop = controlInsets.getTop(density)
    val edgeBottom = controlInsets.getBottom(density)

    fun readerBack() {
        when {
            zoom != null -> zoom = null
            stripZoom > 1f -> { stripZoom = 1f; panX = 0f }
            showControls -> showControls = false
            else -> onBack()
        }
    }
    BackHandler(enabled = interactive, onBack = ::readerBack)
    suspend fun reportPosition(index: Int) {
        if (!interactive) return
        visiblePage = index
        onPosition(index)
    }
    var forward by remember(source) { mutableStateOf(true) }
    val toggleControls: (Offset, IntSize) -> Unit = { anchor, viewport ->
        if (anchor.x in viewport.width * 0.2f..viewport.width * 0.8f &&
            anchor.y >= edgeTop && anchor.y < viewport.height - edgeBottom) showControls = !showControls
    }
    BoxWithConstraints(
        Modifier.fillMaxSize().background(display.backdrop.color)
            .onGloballyPositioned { viewportOrigin = it.positionInRoot() }
    ) {
        val (left, right) = display.readerEdges(constraints.maxWidth)
        val widthPx = (constraints.maxWidth - left - right).coerceAtLeast(1)
        val inset = with(density) { Modifier.absolutePadding(left = left.toDp(), right = right.toDp()).clipToBounds() }
        val imageOrigin = viewportOrigin + Offset(left.toFloat(), 0f)
        val vertical = display.direction == ReaderDirection.Vertical
        val reverse = display.direction == ReaderDirection.RightToLeft
        val pagerMode = display.layout == ReaderLayout.Gallery
        val sampleWidth = widthPx
        val extent = with(density) { (if (vertical) maxHeight else maxWidth).roundToPx().coerceAtLeast(1) }
        val screens = if (pageSize == null) display.onlineScreens else display.offlineScreens
        LaunchedEffect(source, pagesCache, screens, extent, sampleWidth, showChapters, preloadActive, stripZoom) {
            if (!preloadActive || showChapters) return@LaunchedEffect
            snapshotFlow { if (hasDrawnPage) Triple(edgeIndex, forward, beyondEdge) else null }.conflate().collect { window ->
                if (window == null || window.first < 0) return@collect
                val step = if (window.second) 1 else -1
                var index = window.first + step
                var covered = window.third.toLong()
                while (index in 0 until pageCount && covered < screens.toLong() * extent &&
                    edgeIndex == window.first && forward == window.second) {
                    try {
                        val loc = pagesCache.warmFile(index)
                        knownSizes[index] = IntSize(loc.width, loc.height)
                        pagesCache.warmImage(index, sampleWidth)
                        covered += if (vertical && !pagerMode)
                            (sampleWidth.toDouble() * stripZoom * loc.height / loc.width.coerceAtLeast(1)).toLong().coerceAtLeast(1)
                        else extent.toLong()
                    } catch (e: CancellationException) { throw e }
                    catch (_: Exception) { break }
                    index += step
                }
            }
        }
        val viewport = IntSize(widthPx, constraints.maxHeight)
        LaunchedEffect(viewport) {
            zoom = zoom?.resized(viewport, pagerMode || !vertical)
            val limit = widthPx * (stripZoom - 1f) / 2f
            panX = panX.coerceIn(-limit, limit)
        }

        fun zoomPage(page: ReaderPage, index: Int, origin: Offset, scale: Float,
            anchor: Offset, pan: Offset, factor: Float) {
            if (viewport.width <= 0 || viewport.height <= 0) return
            val active = zoom?.takeIf { it.index == index }
                ?: ReaderZoom(page, index, viewport, scale, origin - imageOrigin)
            zoom = active.takeIf { it.apply(anchor - imageOrigin, pan, factor) }
        }
        val zoomable = display.layout == ReaderLayout.ZoomScroll
        val transformation = rememberTransformableState { zoomChange, pan, _ ->
            stripZoom = (stripZoom * zoomChange).coerceIn(1f, 3f)
            val limit = widthPx * (stripZoom - 1f) / 2f
            panX = (panX + pan.x).coerceIn(-limit, limit)
        }
        val strip = if (zoomable) Modifier.transformable(transformation, canPan = { delta ->
            stripZoom > 1f && kotlin.math.abs(delta.x) > kotlin.math.abs(delta.y)
        }) else Modifier

        val scope = rememberCoroutineScope()
        var pendingEnd by remember(source) { mutableStateOf(false) }
        var endFailed by remember(source) { mutableStateOf(false) }
        val chapterIndex = endCatalog?.indexOfFirst { it.id == currentChapterId } ?: -1
        val next = if (chapterIndex >= 0) endCatalog?.getOrNull(chapterIndex + 1) else null
        val available = next == null || chapters.any { it.id == next.id }
        val endAction: @Composable () -> Unit = {
            val label = when {
                next == null -> returnLabel
                !available -> "下一话未下载"
                endFailed -> "重试 · ${next.title}"
                else -> "下一话 · ${next.title}"
            }
            TextButton(enabled = interactive && available && !pendingEnd, onClick = {
                if (next == null) onEndReturn() else {
                    pendingEnd = true
                    scope.launch {
                        try { onChapter(next, sampleWidth) }
                        catch (e: CancellationException) { throw e }
                        catch (_: Exception) { endFailed = true }
                        finally { pendingEnd = false }
                    }
                }
            }) { Text(label) }
        }
        var jump by remember(source) { mutableStateOf<Int?>(null) }
        val cell: @Composable (Int, Modifier, Boolean, Boolean, Boolean) -> Unit = { index, modifier, fitWindow, visible, primary ->
            PageCell(source, index, sampleWidth, pagesCache::page, modifier.then(inset),
                fitWindow, stripZoom, panX, wasDisplayed = pagesCache.wasDisplayed(index), allowPinch = !zoomable, doubleTap = display.doubleTap, primaryFeedback = primary,
                preparedPage = firstImage.takeIf { index == initialPage } ?: pagesCache.peek(index, sampleWidth),
                knownSize = knownSizes[index] ?: pageSize?.invoke(index),
                onSizeKnown = { knownSizes[index] = it },
                onTap = { toggleControls(it - imageOrigin, viewport) },
                onShowControls = { showControls = !showControls },
                onZoom = { page, origin, scale, anchor, pan, factor ->
                    zoomPage(page, index, origin, scale, anchor, pan, factor)
                },
                onDraw = {
                    if (visible) pagesCache.displayed(index)
                    if (visible && index == pageCount - 1 && !lastDrawn) lastDrawn=true
                    if (visible && !hasDrawnPage) hasDrawnPage = true
                    if (visible && index == initialPage && firstFrame.compareAndSet(false, true)) {
                        onFirstFrame()
                        if (BuildConfig.DEBUG) Log.d("JasmineReader", "First page drawn in ${SystemClock.elapsedRealtime() - openedAt} ms")
                    }
                })
        }
        var headerHeight by remember { mutableStateOf(48.dp) }
        val modalRadius = LocalJasmineModalBackdrop.current?.radius ?: 0.dp
        val canvasEffect = when {
            canBlurBackdrop && modalRadius > 0.dp -> Modifier.blur(modalRadius)
            showControls -> topBarBackdrop(headerHeight, bottomCorner = 16.dp)
            else -> Modifier
        }
        Box(Modifier.fillMaxSize().then(canvasEffect).pointerInput(source, edgeTop, edgeBottom, left, right) {
            detectTapGestures {
                if (it.x < left || it.x >= size.width - right) showControls = !showControls
                else toggleControls(it, size)
            }
        }) {
            key(source, display.layout, display.direction) {
                val pageAtEntry = remember { visiblePage.coerceIn(0, pageCount - 1) }
                if (pagerMode) {
                    val pages = rememberPagerState(initialPage = pageAtEntry) { pageCount }
                    LaunchedEffect(jump) { jump?.let { pages.scrollToPage(it); jump = null } }
                    LaunchedEffect(showChapters, showBookmarks, zoom) { if (showChapters || showBookmarks || zoom != null) pages.stopScroll() }
                    LaunchedEffect(pages, sampleWidth, extent) {
                        snapshotFlow { pages.currentPage to pages.currentPageOffsetFraction }.collect { (index, offset) ->
                            if (pages.isScrollInProgress) forward = pages.lastScrolledForward
                            edgeIndex = (index + if (forward && offset > 0) 1 else if (!forward && offset < 0) -1 else 0).coerceIn(0, pageCount - 1)
                            beyondEdge = 0
                            pagesCache.keepAround(index..index, sampleWidth, forward, extent, false)
                        }
                    }
                    LaunchedEffect(pages, interactive, lastDrawn, showBookmarks, showChapters) {
                        snapshotFlow { !pages.isScrollInProgress && pages.settledPage==pageCount-1 }.collectLatest {
                            readEnd(it)
                        }
                    }
                    LaunchedEffect(pages, interactive) {
                        snapshotFlow { pages.settledPage }.collect { reportPosition(it) }
                    }
                    val item: @Composable (Int) -> Unit = { index ->
                        cell(index, Modifier.fillMaxSize(), true, pages.currentPage == index, pages.currentPage == index)
                    }
                    if (vertical) VerticalPager(pages, Modifier.fillMaxSize(), userScrollEnabled = zoom == null) { item(it) }
                    else HorizontalPager(pages, Modifier.fillMaxSize(), reverseLayout = reverse, userScrollEnabled = zoom == null) { item(it) }
                } else {
                    val initialOffset = if (display.direction == ReaderDirection.Vertical && firstImage != null)
                        ((restoreAnchor?.fraction ?: 0f) * widthPx * firstImage.height / firstImage.width * stripZoom).toInt() else 0
                    val position = rememberLazyListState(initialFirstVisibleItemIndex = pageAtEntry, initialFirstVisibleItemScrollOffset = initialOffset)
                    val previousWidth = remember { java.util.concurrent.atomic.AtomicInteger(widthPx) }
                    androidx.compose.runtime.SideEffect {
                        val old = previousWidth.getAndSet(widthPx)
                        if (vertical && old != widthPx) {
                            position.requestScrollToItem(position.firstVisibleItemIndex,
                                (position.firstVisibleItemScrollOffset.toLong() * widthPx / old).toInt())
                        }
                    }
                    LaunchedEffect(position) {
                        snapshotFlow {
                            val first = position.layoutInfo.visibleItemsInfo.firstOrNull { it.index == position.firstVisibleItemIndex }
                            position.firstVisibleItemScrollOffset.toFloat() / (first?.size ?: 1).coerceAtLeast(1)
                        }.collect { pageFraction = it.coerceIn(0f, 1f) }
                    }
                    val visiblePages by remember(position) {
                        derivedStateOf {
                            val items = position.layoutInfo.visibleItemsInfo
                            (items.firstOrNull()?.index ?: pageAtEntry)..(items.lastOrNull()?.index ?: pageAtEntry)
                        }
                    }
                    if (preloadActive) {
                        LaunchedEffect(position, sampleWidth, extent) {
                            snapshotFlow {
                                val layout = position.layoutInfo
                                val ahead = !position.lastScrolledBackward
                                val item = if (ahead) layout.visibleItemsInfo.lastOrNull { it.index < pageCount }
                                    else layout.visibleItemsInfo.firstOrNull { it.index < pageCount }
                                item?.let { Triple(it.index, ahead, (if (ahead) it.offset + it.size - layout.viewportEndOffset
                                    else layout.viewportStartOffset - it.offset).coerceAtLeast(0)) }
                            }.collect { value ->
                                if (value != null) {
                                    edgeIndex = value.first; forward = value.second; beyondEdge = value.third
                                    val items = position.layoutInfo.visibleItemsInfo.filter { it.index < pageCount }
                                    val first = items.firstOrNull()?.index ?: value.first
                                    val last = items.lastOrNull()?.index ?: value.first
                                    pagesCache.keepAround(first..last, sampleWidth, forward, extent, vertical)
                                }
                            }
                        }
                    }
                    LaunchedEffect(jump) { jump?.let { position.scrollToItem(it); jump = null } }
                    LaunchedEffect(showChapters, showBookmarks, zoom) { if (showChapters || showBookmarks || zoom != null) position.stopScroll() }
                    LaunchedEffect(position, interactive, lastDrawn, showBookmarks, showChapters) {
                        snapshotFlow {
                            !position.isScrollInProgress && position.layoutInfo.visibleItemsInfo.any {
                                it.index==pageCount-1 && it.offset+it.size <= position.layoutInfo.viewportEndOffset
                            }
                        }.collectLatest { readEnd(it) }
                    }
                    LaunchedEffect(position, interactive) {
                        snapshotFlow { position.firstVisibleItemIndex.coerceAtMost(pageCount - 1) }.collect {
                            reportPosition(it)
                        }
                    }
                    if (vertical) {
                        var lastPageHeight by remember(source, widthPx) { mutableIntStateOf(0) }
                        val bottomPadding = with(LocalDensity.current) { (viewport.height - lastPageHeight).coerceAtLeast(0).toDp() }
                        LazyColumn(state = position, contentPadding = PaddingValues(bottom = bottomPadding),
                            modifier = strip, userScrollEnabled = zoom == null) {
                            items(pageCount) { index ->
                                val sizeModifier = if (index == pageCount - 1) Modifier.onSizeChanged { lastPageHeight = it.height } else Modifier
                                cell(index, sizeModifier, false, index in visiblePages, index == visiblePages.first)
                            }
                            item { Box(Modifier.fillMaxWidth().windowInsetsPadding(controlInsets.only(WindowInsetsSides.Bottom)), contentAlignment = Alignment.Center) { endAction() } }
                        }
                    } else {
                        val pageWidth = this@BoxWithConstraints.maxWidth
                        LazyRow(state = position, reverseLayout = reverse, modifier = strip.fillMaxSize(), userScrollEnabled = zoom == null) {
                            items(pageCount) { index ->
                                cell(index, Modifier.width(pageWidth).fillMaxHeight(), true,
                                    index in visiblePages, index == visiblePages.first)
                            }
                        }
                    }
                }
            }
            zoom?.let { active ->
                ZoomedReaderPage(active, Modifier.matchParentSize().background(display.backdrop.color).then(inset).semantics {
                    contentDescription = "第 ${active.index + 1} 页，已放大"
                    onClick("切换阅读工具栏") { showControls = !showControls; true }
                }, doubleTap = display.doubleTap, onTap = { toggleControls(it, viewport) }, onReset = { zoom = null })
            }
        }
        val progressLabel = "${visiblePage + 1}/$pageCount"
        val progressStyle = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum")
        val progressMeasurer = rememberTextMeasurer()
        val progressDigits = pageCount.toString().length.coerceAtLeast(3)
        val progressSize = remember(progressMeasurer, progressStyle, density.density, density.fontScale, progressDigits) {
            val digits = "9".repeat(progressDigits)
            progressMeasurer.measure(AnnotatedString("$digits/$digits"), style = progressStyle, maxLines = 1).size
        }
        val progressWidth = with(density) { progressSize.width.toDp() + 12.dp }
        val progressHeight = with(density) { progressSize.height.toDp() + 4.dp }
        if (showControls) {
            JasmineGlass(Modifier.align(Alignment.TopCenter).fillMaxWidth()
                .onSizeChanged { headerHeight = with(density) { it.height.toDp() } },
                fillOpacity = 0.65f,
                shape = RoundedCornerShape(bottomStart = 16.dp, bottomEnd = 16.dp)) {
                Row(Modifier.fillMaxWidth()
                    .windowInsetsPadding(controlInsets.only(WindowInsetsSides.Horizontal))
                    .heightIn(min = 48.dp).padding(end = 16.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = { if (zoom != null || stripZoom > 1f) readerBack() else onBack() },
                        modifier = Modifier.size(48.dp).semantics { contentDescription = "返回" }) {
                        Box(Modifier.padding(top = 8.dp).height(40.dp), contentAlignment = Alignment.Center) {
                            JasmineIcon(JasmineGlyph.Back, color = MaterialTheme.colorScheme.onSurface)
                        }
                    }
                    Box(Modifier.weight(1f).padding(top = 8.dp).heightIn(min = 40.dp),
                        contentAlignment = Alignment.CenterStart) {
                        Text(title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
            JasmineGlass(Modifier.align(Alignment.BottomCenter).fillMaxWidth(),
                shape = RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp)) {
                Column {
                    if ((pagerMode || !vertical) && visiblePage == pageCount - 1) endAction()
                    if (display.thumbnails) {
                    val thumbnails = rememberLazyListState(initialFirstVisibleItemIndex = visiblePage)
                    LaunchedEffect(visiblePage) {
                        if (thumbnails.layoutInfo.visibleItemsInfo.none { it.index == visiblePage }) thumbnails.scrollToItem(visiblePage)
                    }
                    LazyRow(state = thumbnails, horizontalArrangement = Arrangement.spacedBy(4.dp),
                        contentPadding = PaddingValues(horizontal = 8.dp)) {
                        items(pageCount) { index ->
                            val image by produceState<Bitmap?>(null, pagesCache, index, knownSizes[index]) {
                                value = pagesCache.thumbnail(index, with(density) { 64.dp.roundToPx() })
                            }
                            Box(Modifier.size(48.dp).then(if (index == visiblePage) Modifier.border(2.dp,
                                MaterialTheme.colorScheme.primary, RoundedCornerShape(5.dp)) else Modifier)
                                .clickable { zoom = null; jump = index }
                                .semantics { contentDescription = "跳到第 ${index + 1} 页" }.padding(3.dp),
                                contentAlignment = Alignment.Center) {
                                image?.let { Image(it.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit) }
                                    ?: Text("${index + 1}", style = MaterialTheme.typography.labelSmall)
                            }
                        }
                    }
                    }
                Row(Modifier.fillMaxWidth()
                    .windowInsetsPadding(controlInsets.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal))
                    .padding(horizontal = 6.dp)
                    .padding(bottom = if (display.showPageNumber) (progressHeight + 10.dp - 20.dp).coerceAtLeast(0.dp) else 0.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    IconButton(enabled = interactive && !refreshing, onClick = {
                        if (!refreshing) {
                            refreshing = true
                            bookmarkScope.launch {
                                try { onRefresh(visiblePage, sampleWidth, ReaderAnchor(pageFraction, stripZoom, panX, zoom)) }
                                catch (e: CancellationException) { throw e }
                                catch (_: Exception) { bookmarkToast.show("刷新失败，已保留原画面", ToastTone.Failure) }
                                finally { refreshing = false }
                            }
                        }
                    }) {
                        if (refreshing) JasmineLoadingDots("正在刷新当前章节")
                        else JasmineIcon(JasmineGlyph.Refresh, Modifier.semantics { contentDescription = "刷新当前章节" })
                    }
                    IconButton(
                        enabled = canSwitch && chapters.isNotEmpty(),
                        onClick = { showChapters = true },
                    ) {
                        JasmineIcon(JasmineGlyph.ChapterList, Modifier.semantics { contentDescription = "章节列表" })
                    }
                    Spacer(Modifier.weight(1f))
                    val marked = bookmarks.any { it.chapter==currentChapterId && it.page==visiblePage }
                    IconButton(enabled=!bookmarkBusy,onClick={
                        val page = visiblePage
                        bookmarkAction {
                            val mark = PageBookmark(currentChapterId, page, title,
                                previewPath = pagesCache.localFile(page)?.absolutePath)
                            progress.bookmark(accountId, albumId, mark, !marked)
                        }
                    },modifier=Modifier.semantics{contentDescription=if(marked) "移除当前页书签" else "添加当前页书签"}) {
                        JasmineIcon(if (marked) JasmineGlyph.BookmarkFilled else JasmineGlyph.Bookmark,
                            color = if (marked) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface)
                    }
                    IconButton(onClick={showBookmarks=true},modifier=Modifier.semantics{contentDescription="本书书签"}) {
                        JasmineIcon(JasmineGlyph.Book)
                    }
                    IconButton(onClick = onSettings) {
                        JasmineIcon(JasmineGlyph.Settings, Modifier.semantics { contentDescription = "阅读设置" })
                    }
                }
            }
        }
        }
        if (!showControls && display.showPageNumber) {
            Text(
                progressLabel,
                Modifier.align(Alignment.BottomEnd)
                    .windowInsetsPadding(controlInsets.only(WindowInsetsSides.Bottom + WindowInsetsSides.End))
                    .padding(bottom = 10.dp)
                    .width(progressWidth)
                    .background(FixedColors.black.copy(alpha = 0.45f), RoundedCornerShape(6.dp))
                    .padding(horizontal = 6.dp, vertical = 2.dp),
                color = FixedColors.white, style = progressStyle, textAlign = TextAlign.End,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
        JasmineToastHost(bookmarkToast)
        if(showBookmarks) {
            ReaderBookmarks(bookmarks,
                chapterNumbers = if (fullCatalog) endCatalog.orEmpty().mapIndexed { index, chapter -> chapter.id to index + 1 }.toMap() else emptyMap(),
                busy = bookmarkBusy,
                close={showBookmarks=false},toast=bookmarkToast,
                open={mark->
                    bookmarkAction {
                        if(mark.chapter==currentChapterId) {
                            require(mark.page in 0 until pageCount)
                            pagesCache.page(mark.page,sampleWidth)
                            zoom=null
                            jump=mark.page
                        } else onBookmark(mark,sampleWidth)
                        showBookmarks=false
                    }
                },remove={mark->
                    bookmarkAction {
                        progress.bookmark(accountId,albumId,mark,false)
                        bookmarkToast.show("已删除书签",ToastTone.Success) {
                            bookmarkAction {progress.bookmark(accountId,albumId,mark,true)}
                        }
                    }
                })
        }
        if (showChapters) {
            ReaderChapterSheet(chapters, currentChapterId, maxHeight * 0.60f, onDismiss = { showChapters = false }) { target ->
                onChapter(target, widthPx)
            }
        }
    }
}

@Composable
@OptIn(ExperimentalMaterial3Api::class)
private fun ReaderChapterSheet(
    chapters: List<ChapterLink>, currentChapterId: Long, sheetHeight: Dp,
    onDismiss: () -> Unit, onChapter: suspend (ChapterLink) -> Unit,
) {
    val currentIndex = remember(chapters, currentChapterId) {
        chapters.indexOfFirst { it.id == currentChapterId }.coerceAtLeast(0)
    }
    val listState = rememberLazyListState(currentIndex)
    var query by remember { mutableStateOf("") }
    var loadingId by remember { mutableStateOf<Long?>(null) }
    var failedId by remember { mutableStateOf<Long?>(null) }
    var switchJob by remember { mutableStateOf<Job?>(null) }
    val toast = remember { JasmineToastState() }
    val found = remember(chapters, query) { filterReaderChapters(chapters, query) }
    val scope = rememberCoroutineScope()
    val keyboard = LocalSoftwareKeyboardController.current
    val colors = MaterialTheme.colorScheme
    val chapterShape = RoundedCornerShape(8.dp)
    val chapterFill = remember(colors) {
        Brush.verticalGradient(
            0f to colors.onSurface.copy(alpha = 0.13f),
            0.15f to colors.surfaceContainerHighest.copy(alpha = 0.49f),
            1f to colors.surfaceContainerHigh.copy(alpha = 0.26f),
        )
    }
    val currentFill = remember(colors) {
        Brush.verticalGradient(
            0f to colors.primary.copy(alpha = 0.24f),
            0.15f to colors.primaryContainer.copy(alpha = 0.72f),
            1f to colors.primaryContainer.copy(alpha = 0.45f),
        )
    }
    LaunchedEffect(query, currentIndex) {
        if (found.isNotEmpty()) listState.scrollToItem(if (query.isBlank()) currentIndex else 0)
    }

    fun select(item: ChapterLink, dismiss: () -> Unit) {
        if (loadingId != null) return
        if (item.id == currentChapterId) {
            dismiss()
            return
        }
        keyboard?.hide()
        failedId = null
        loadingId = item.id
        switchJob = scope.launch {
            try {
                onChapter(item)
                onDismiss()
            } catch (canceled: CancellationException) {
                throw canceled
            } catch (_: Exception) {
                failedId = item.id
                toast.show("切章失败，已保留原页", ToastTone.Failure)
            } finally {
                loadingId = null
            }
        }
    }

    JasmineModal(
        onDismissRequest = {
            switchJob?.cancel()
            onDismiss()
        },
        layout = ModalLayout(
            width = ModalSize.Fraction(1f), height = ModalSize.Fixed(sheetHeight),
            maxWidth = null, maxHeight = null, position = ModalPosition.Bottom,
        ),
        glass = ModalGlassStyle(scrimOpacity = 0.32f),
        draggable = true,
        onStartHide = { switchJob?.cancel() },
        overlay = { JasmineToastHost(toast, abovePanel = true) },
    ) { dismiss ->
    Column(Modifier.fillMaxSize().padding(horizontal = jasmineGutter)) {
        BottomSheetDefaults.DragHandle(Modifier.align(Alignment.CenterHorizontally))
        if (chapters.size > 30) {
            ChapterSearchField(
                value = query,
                onValueChange = { query = it },
                enabled = loadingId == null,
            )
        }
        if (found.isEmpty()) {
            Text("未找到章节", Modifier.padding(vertical = 16.dp), color = colors.onSurfaceVariant)
        } else {
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxWidth().weight(1f).selectableGroup(),
                contentPadding = PaddingValues(bottom = 12.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                items(found) { item ->
                    val current = item.id == currentChapterId
                    Box(Modifier.fillMaxWidth()) {
                        Row(
                            Modifier.fillMaxWidth().heightIn(min = 48.dp)
                                .clip(chapterShape)
                                .background(if (current) currentFill else chapterFill)
                                .border(
                                    1.dp,
                                    if (current) colors.primary.copy(alpha = 0.75f) else colors.outlineVariant,
                                    chapterShape,
                                )
                                .selectable(selected = current, enabled = loadingId == null,
                                    role = Role.Button, onClick = { select(item, dismiss) })
                                .padding(start = 12.dp, end = 4.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(item.title, Modifier.weight(1f).padding(vertical = 8.dp), maxLines = 2, overflow = TextOverflow.Ellipsis)
                            Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                                when (item.id) {
                                    failedId -> JasmineRetryIcon("重试切章：${item.title}") { select(item, dismiss) }
                                    currentChapterId -> Surface(shape = RoundedCornerShape(50), color = colors.primaryContainer) {
                                        Text("当前", Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                            color = colors.onPrimaryContainer, style = MaterialTheme.typography.labelMedium)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
    }
}

@Composable
private fun ChapterSearchField(value: String, onValueChange: (String) -> Unit, enabled: Boolean) {
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(12.dp)
    val textStyle = MaterialTheme.typography.bodyMedium
    var focused by remember { mutableStateOf(false) }
    val outline = if (focused && enabled) Modifier.border(1.dp, colors.primary, shape) else Modifier
    BasicTextField(
        value = value,
        onValueChange = onValueChange,
        enabled = enabled,
        singleLine = true,
        textStyle = textStyle.copy(color = colors.onSurface),
        cursorBrush = SolidColor(colors.primary),
        modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp).height(48.dp)
            .clip(shape)
            .background(colors.surfaceContainerHigh.copy(alpha = 0.88f))
            .then(outline)
            .onFocusChanged { focused = it.isFocused }
            .semantics { contentDescription = "搜索章节" },
        decorationBox = { input ->
            Row(
                Modifier.fillMaxSize().padding(start = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                JasmineIcon(JasmineGlyph.Search, Modifier.size(18.dp), color = colors.onSurfaceVariant)
                Box(Modifier.weight(1f).padding(end = if (value.isEmpty()) 12.dp else 0.dp)) {
                    if (value.isEmpty()) {
                        Text("输入话数或标题", color = colors.onSurfaceVariant, style = textStyle, maxLines = 1)
                    }
                    input()
                }
                if (value.isNotEmpty()) {
                    IconButton(enabled = enabled, onClick = { onValueChange("") },
                        modifier = Modifier.semantics { contentDescription = "清空章节搜索" }) {
                        JasmineIcon(JasmineGlyph.Close, Modifier.size(18.dp), color = colors.onSurfaceVariant)
                    }
                }
            }
        },
    )
}

private val chapterNumberQuery = Regex("""(?:第\s*)?(\d+(?:\.\d+)?)\s*[话話章回]?""")
private val chapterNumberInTitle = Regex("""(?:第\s*)?(\d+(?:\.\d+)?)\s*[话話章回]""")

private fun filterReaderChapters(chapters: List<ChapterLink>, query: String): List<ChapterLink> {
    val text = query.trim()
    if (text.isEmpty()) return chapters
    val number = chapterNumberQuery.matchEntire(text)?.groupValues?.get(1)?.toBigDecimalOrNull()
    if (number == null) return chapters.filter { it.title.contains(text, ignoreCase = true) }
    return chapters.filter { chapter ->
        val title = chapter.title.trim()
        val labelledNumber = chapterNumberInTitle.find(title)?.groupValues?.get(1) ?: title
        labelledNumber.toBigDecimalOrNull()?.compareTo(number) == 0
    }
}

private const val readerLoadingDelayMillis = 300L

private sealed interface PageDisplay {
    data object Loading : PageDisplay
    data object Failed : PageDisplay
    data class Ready(val page: ReaderPage, val animateIn: Boolean) : PageDisplay
}

@Composable
private fun PageCell(
    source: Any,
    index: Int,
    widthPx: Int,
    loadPage: suspend (Int, Int) -> ReaderPage,
    modifier: Modifier,
    fitWindow: Boolean,
    zoom: Float,
    panX: Float,
    allowPinch: Boolean, doubleTap: Boolean,
    primaryFeedback: Boolean,
    wasDisplayed: Boolean,
    preparedPage: ReaderPage?,
    knownSize: IntSize?,
    onSizeKnown: (IntSize) -> Unit,
    onTap: (Offset) -> Unit,
    onShowControls: () -> Unit,
    onZoom: (ReaderPage, Offset, Float, Offset, Offset, Float) -> Unit,
    onDraw: () -> Unit,
) {
    var attempt by remember(source, index) { mutableIntStateOf(0) }
    val latestPrimaryFeedback by rememberUpdatedState(primaryFeedback)
    val latestSizeKnown by rememberUpdatedState(onSizeKnown)
    val prepared = preparedPage.takeIf { attempt == 0 }
    val state by key(source, index, attempt) {
        produceState<PageDisplay>(prepared?.let { PageDisplay.Ready(it, false) } ?: PageDisplay.Loading, widthPx) {
            if (prepared != null) {
                value = PageDisplay.Ready(prepared, false)
                latestSizeKnown(IntSize(prepared.width, prepared.height))
                return@produceState
            }
            value = try {
                val started = SystemClock.elapsedRealtime()
                val page = loadPage(index, widthPx)
                latestSizeKnown(IntSize(page.width, page.height))
                PageDisplay.Ready(page, !wasDisplayed && latestPrimaryFeedback && SystemClock.elapsedRealtime() - started >= readerLoadingDelayMillis)
            } catch (canceled: CancellationException) {
                throw canceled
            } catch (_: Exception) {
                value as? PageDisplay.Ready ?: PageDisplay.Failed
            }
        }
    }
    val aspectPlaceholder = knownSize?.takeIf { it.width > 0 && it.height > 0 }
    val slot = if (fitWindow) Modifier.fillMaxSize() else Modifier.fillMaxWidth().then(
        if (aspectPlaceholder == null) Modifier.height(260.dp)
        else Modifier.aspectRatio(aspectPlaceholder.width.toFloat() / aspectPlaceholder.height / zoom),
    )
    val showLoading = if (primaryFeedback && state == PageDisplay.Loading) loadingHasWaited(readerLoadingDelayMillis) else false
    Box(modifier) {
        when (val item = state) {
            PageDisplay.Loading -> Box(slot)
            PageDisplay.Failed -> Box(slot, contentAlignment = Alignment.Center) {
                JasmineRetryIcon("重试第 ${index + 1} 页") { attempt++ }
            }
            is PageDisplay.Ready -> {
                val page = item.page
                val aspect = page.width.toFloat() / page.height
                val base = if (fitWindow) Modifier.fillMaxSize() else Modifier.fillMaxWidth().aspectRatio(aspect / zoom)
                val opacity = remember(page, item.animateIn) { Animatable(if (item.animateIn) 0f else 1f) }
                LaunchedEffect(opacity) {
                    if (item.animateIn) opacity.animateTo(1f, tween(150))
                }
                var coordinates by remember(page) { mutableStateOf<androidx.compose.ui.layout.LayoutCoordinates?>(null) }
                val latestTap by rememberUpdatedState(onTap)
                val latestZoom by rememberUpdatedState(onZoom)
                val latestScale by rememberUpdatedState(zoom)
                val latestPan by rememberUpdatedState(panX)

                fun changeZoom(anchor: Offset, pan: Offset, factor: Float) {
                    val layout = coordinates?.takeIf { it.isAttached } ?: return
                    val size = layout.size
                    if (size.width == 0 || size.height == 0) return
                    val fitWidth = size.width.toFloat() / page.width
                    val scale = (if (fitWindow) minOf(fitWidth, size.height.toFloat() / page.height) else fitWidth) * latestScale
                    val position = layout.positionInRoot()
                    val origin = position + Offset(
                        (size.width - page.width * scale) / 2f + latestPan,
                        (size.height - page.height * scale) / 2f,
                    )
                    latestZoom(page, origin, scale, position + anchor, pan, factor)
                }

                val pinch = if (allowPinch) Modifier.readerPinch(page, ::changeZoom) else Modifier
                BoxWithConstraints(
                    base.clipToBounds().onGloballyPositioned { coordinates = it }
                        .then(pinch).pointerInput(page, fitWindow, doubleTap) {
                            detectTapGestures(
                                onTap = { anchor -> coordinates?.takeIf { it.isAttached }?.let { latestTap(it.positionInRoot() + anchor) } },
                                onDoubleTap = if (doubleTap) ({ anchor -> changeZoom(anchor, Offset.Zero, 2f) }) else null,
                            )
                        }.semantics { onClick("切换阅读工具栏") { onShowControls(); true } },
                    contentAlignment = Alignment.Center,
                ) {
                    val imageModifier = if (fitWindow) Modifier.fillMaxSize() else Modifier.requiredWidth(maxWidth * zoom).fillMaxHeight()
                    Image(
                        bitmap = page.bitmap.asImageBitmap(),
                        contentDescription = "第 ${index + 1} 页，漫画图片",
                        contentScale = if (fitWindow) ContentScale.Fit else ContentScale.FillBounds,
                        modifier = imageModifier.graphicsLayer {
                            alpha = opacity.value
                            if (fitWindow) { scaleX = zoom; scaleY = zoom }
                            translationX = panX
                        }.drawWithContent {
                            drawContent()
                            if (opacity.value > 0f) onDraw()
                        },
                    )
                }
            }
        }
        AnimatedVisibility(showLoading, Modifier.matchParentSize(),
            enter = fadeIn(tween(100)), exit = fadeOut(tween(120))) {
            JasmineImageLoading("正在加载第 ${index + 1} 页")
        }
    }
}
