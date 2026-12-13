package app.ehviewer.nativeclient

import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color

private val daylight = lightColorScheme(
    primary = Color(0xFF31577C), onPrimary = Color.White,
    primaryContainer = Color(0xFFE7EEF6), onPrimaryContainer = Color(0xFF172C42),
    secondary = Color(0xFF4D5F75), secondaryContainer = Color(0xFFE7EDF4),
    onSecondaryContainer = Color(0xFF26364D),
    background = Color(0xFFF8FAFD), onBackground = Color(0xFF172439),
    surface = Color(0xFFFCFDFF), onSurface = Color(0xFF172439),
    surfaceVariant = Color(0xFFE9EDF5), onSurfaceVariant = Color(0xFF465973),
    surfaceContainerLowest = Color.White, surfaceContainerLow = Color(0xFFF5F7FB),
    surfaceContainer = Color(0xFFEEF2F8), surfaceContainerHigh = Color(0xFFE9EDF5),
    surfaceContainerHighest = Color(0xFFE3E9F3), outline = Color(0xFF697B94),
    outlineVariant = Color(0xFFD9E2EE),
)

private val lightActionIcons = ActionIconColors(
    delete = Color(0xFFA45E60), read = Color(0xFF4E7464),
    download = Color(0xFF567298), favorite = Color(0xFFE5484D),
    continueRead = Color(0xFF397C70), moveFavorite = Color(0xFF78679E), downloadBatch = Color(0xFF437F8C),
)

private val lightCategoryGradients = listOf(
    Color(0xFFEDF4FF) to Color(0xFFDCE9F8),
    Color(0xFFF3EEFC) to Color(0xFFE7DFF5),
    Color(0xFFEAF6F3) to Color(0xFFD8EDE7),
    Color(0xFFF7F2EB) to Color(0xFFEEE3D6),
)

internal val lightColors = JasmineColors(
    material = daylight,
    action = lightActionIcons,
    navigation = NavigationColors(
        discover = TabColors(Color(0xFF3458B5), Color(0xFF3458B5)),
        library = TabColors(Color(0xFF2F6655), Color(0xFF2F6655)),
        history = TabColors(Color(0xFFA25345), Color(0xFFA25345)),
        settings = TabColors(Color(0xFF694D80), Color(0xFF694D80)),
        inactive = Color(0xFF646464), divider = Color.White.copy(alpha = 0.85f),
        glassAlpha = 0.70f, highlight = Color.White, shadow = Color(0xFF526784),
        shaderLight = Color(0.94f, 0.98f, 1f), shaderShadow = Color(0.055f, 0.11f, 0.19f),
        sheen = 0.62f, glowStop = 0.48f, glowAlpha = 0.56f,
    ),
    status = StatusColors(
        success = Color(0xFF007668), failure = Color(0xFFAD4235),
        paused = Color(0xFF536B85), retry = Color(0xFFA04D19), downloadFailed = Color(0xFFBE672D),
        starred = Color(0xFFE7A125), views = Color(0xFF52799F),
        likes = Color(0xFFC65B59), photos = Color(0xFF318479),
    ),
    glass = GlassColors(
        panel = daylight.surfaceContainerLowest, highlight = Color.White,
        dialogAlpha = 0.90f, scrimAlpha = 0.14f, headerAlpha = 0.76f,
        field = Color.White.copy(alpha = 0.35f), focusAlpha = 0.65f, borderAlpha = 0.12f,
        selectionAlpha = 0.22f, handleStyle = R.style.SearchHandlesLight,
    ),
    gradient = GradientColors(
        primary = Color(0xFF6875E8) to Color(0xFF329DCA),
        muted = Color(0xFFDADCE3) to Color(0xFFD9DEDD),
        secondary = Color(0xFFF0EDFF) to Color(0xFFDDF3ED),
        primaryText = Color.White, secondaryText = Color(0xFF293957),
        border = Color(0xFFB9C9D5).copy(alpha = 0.60f), press = Color(0xFF64748B),
        searchEdge = Brush.linearGradient(listOf(Color(0xFFC9C5EC), Color(0xFFB1D9D2))),
        searchFill = Brush.linearGradient(listOf(Color(0xFFF0EDFF), Color(0xFFDDF3ED))),
        searchIcon = Color(0xFF34476B), searchGlow = Color(0xFF62AAA0),
        searchPanel = Color(0xFFE4EEF8) to Color(0xFFEDE5F7),
        categories = lightCategoryGradients, categoryPress = Color.Black,
    ),
)
