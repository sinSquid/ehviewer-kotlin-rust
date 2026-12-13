package app.ehviewer.nativeclient

import androidx.compose.material3.darkColorScheme
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color

private val night = darkColorScheme(
    primary = Color(0xFFAAC8E8), onPrimary = Color(0xFF142D46),
    primaryContainer = Color(0xFF20364C), onPrimaryContainer = Color(0xFFEAF0FF),
    secondary = Color(0xFFAAB9D2), secondaryContainer = Color(0xFF243449),
    onSecondaryContainer = Color(0xFFDCE7FA),
    background = Color(0xFF0B1220), onBackground = Color(0xFFEAF0FF),
    surface = Color(0xFF142035), onSurface = Color(0xFFEAF0FF),
    surfaceVariant = Color(0xFF25354D), onSurfaceVariant = Color(0xFFAAB9D2),
    surfaceContainerLowest = Color(0xFF0E1728), surfaceContainerLow = Color(0xFF111B2C),
    surfaceContainer = Color(0xFF172338), surfaceContainerHigh = Color(0xFF1C2A40),
    surfaceContainerHighest = Color(0xFF25354D), outline = Color(0xFF8799B6),
    outlineVariant = Color(0xFF344761),
)

private val darkActionIcons = ActionIconColors(
    delete = Color(0xFFFFADB2), read = Color(0xFF8AD7B4),
    download = Color(0xFFAAC7FF), favorite = Color(0xFFF6A8CA),
    continueRead = Color(0xFF81D7C0), moveFavorite = Color(0xFFC9B7EF), downloadBatch = Color(0xFF8BCFDD),
)

private val darkCategoryGradients = listOf(
    Color(0xFF22354B) to Color(0xFF1B2A3E),
    Color(0xFF332C47) to Color(0xFF272138),
    Color(0xFF203B38) to Color(0xFF192E2D),
    Color(0xFF3D342C) to Color(0xFF302821),
)

internal val darkColors = JasmineColors(
    material = night,
    action = darkActionIcons,
    navigation = NavigationColors(
        discover = TabColors(Color(0xFF9DBDFF), Color(0xFF3978F6)),
        library = TabColors(Color(0xFF83DDBB), Color(0xFF16A878)),
        history = TabColors(Color(0xFFFFAB96), Color(0xFFE56549)),
        settings = TabColors(Color(0xFFCEACFF), Color(0xFF9458E8)),
        inactive = Color(0xFF909098), divider = Color(0xFFD9EAFF).copy(alpha = 0.12f),
        glassAlpha = 0.80f, highlight = Color.White, shadow = Color(0xFF030C1B),
        shaderLight = Color(0.94f, 0.98f, 1f), shaderShadow = Color(0.055f, 0.11f, 0.19f),
        sheen = 0.46f, glowStop = 0.42f, glowAlpha = 0.46f,
    ),
    status = StatusColors(
        success = Color(0xFF69DDC0), failure = Color(0xFFFFAB97),
        paused = Color(0xFFA3B6CC), retry = Color(0xFFFFBA75), downloadFailed = Color(0xFFFFBA75),
        starred = Color(0xFFFFD277), views = Color(0xFF97B9DD),
        likes = Color(0xFFFFA29B), photos = Color(0xFF80CFC0),
    ),
    glass = GlassColors(
        panel = night.surfaceContainerHigh, highlight = night.outlineVariant,
        dialogAlpha = 0.88f, scrimAlpha = 0.24f, headerAlpha = 0.80f,
        field = Color.White.copy(alpha = 0.06f), focusAlpha = 0.70f, borderAlpha = 0.16f,
        selectionAlpha = 0.26f, handleStyle = R.style.SearchHandlesDark,
    ),
    gradient = GradientColors(
        primary = Color(0xFF4855AC) to Color(0xFF146887),
        muted = Color(0xFF2D3444) to Color(0xFF27383C),
        secondary = Color(0xFF34304F) to Color(0xFF1B4044),
        primaryText = Color.White, secondaryText = Color(0xFFE2ECFF),
        border = Color(0xFF61758D).copy(alpha = 0.60f), press = Color(0xFF91A6C1),
        searchEdge = Brush.linearGradient(listOf(Color(0xFF696090), Color(0xFF407673))),
        searchFill = Brush.linearGradient(listOf(Color(0xFF373453), Color(0xFF214548))),
        searchIcon = Color(0xFFDCEAFF), searchGlow = Color(0xFF8DDCD0),
        searchPanel = Color(0xFF293D54) to Color(0xFF3C3453),
        categories = darkCategoryGradients, categoryPress = Color(0xFFABC8ED),
    ),
)
