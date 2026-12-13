package app.ehviewer.nativeclient

import androidx.compose.material3.ColorScheme
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color

internal data class ActionIconColors(
    val delete: Color, val read: Color, val download: Color, val favorite: Color,
    val continueRead: Color, val moveFavorite: Color, val downloadBatch: Color,
)

internal data class TabColors(val icon: Color, val glow: Color)

internal data class NavigationColors(
    val discover: TabColors, val library: TabColors, val history: TabColors, val settings: TabColors,
    val inactive: Color, val divider: Color, val glassAlpha: Float,
    val highlight: Color, val shadow: Color, val shaderLight: Color, val shaderShadow: Color,
    val sheen: Float, val glowStop: Float, val glowAlpha: Float,
) {
    operator fun get(tab: MainTab) = when (tab) {
        MainTab.Discover -> discover
        MainTab.Library -> library
        MainTab.History -> history
        MainTab.Settings -> settings
    }
}

internal data class StatusColors(
    val success: Color, val failure: Color, val paused: Color, val retry: Color, val downloadFailed: Color,
    val starred: Color, val views: Color, val likes: Color, val photos: Color,
)

internal data class GlassColors(
    val panel: Color, val highlight: Color, val dialogAlpha: Float, val scrimAlpha: Float,
    val headerAlpha: Float, val field: Color, val focusAlpha: Float, val borderAlpha: Float,
    val selectionAlpha: Float, val handleStyle: Int,
)

internal data class GradientColors(
    val primary: Pair<Color, Color>, val muted: Pair<Color, Color>, val secondary: Pair<Color, Color>,
    val primaryText: Color, val secondaryText: Color, val border: Color, val press: Color,
    val searchEdge: Brush, val searchFill: Brush, val searchIcon: Color, val searchGlow: Color,
    val searchPanel: Pair<Color, Color>, val categories: List<Pair<Color, Color>>, val categoryPress: Color,
)

internal data class JasmineColors(
    val material: ColorScheme, val action: ActionIconColors, val navigation: NavigationColors,
    val status: StatusColors, val glass: GlassColors, val gradient: GradientColors,
)
