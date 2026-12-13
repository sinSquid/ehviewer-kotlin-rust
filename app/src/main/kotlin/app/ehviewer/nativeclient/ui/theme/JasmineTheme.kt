package app.ehviewer.nativeclient

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.imageResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

internal val LocalJasmineColors = staticCompositionLocalOf { lightColors }
internal val LocalActionIconColors = staticCompositionLocalOf { lightColors.action }

private val jasmineTypography = Typography().let { type ->
    type.copy(
        headlineLarge = type.headlineLarge.copy(fontSize = 30.sp, lineHeight = 38.sp, fontWeight = FontWeight.SemiBold),
        headlineSmall = type.headlineSmall.copy(fontSize = 24.sp, lineHeight = 31.sp, fontWeight = FontWeight.SemiBold),
        titleLarge = type.titleLarge.copy(fontSize = 21.sp, lineHeight = 28.sp, fontWeight = FontWeight.SemiBold),
        titleMedium = type.titleMedium.copy(fontWeight = FontWeight.Medium),
    )
}

internal val LocalBookCoverPlaceholder = staticCompositionLocalOf<Lazy<ImageBitmap>> {
    error("BookCover requires JasmineTheme")
}

@Composable
internal fun JasmineTheme(dark: Boolean, content: @Composable () -> Unit) {
    val palette = if (dark) darkColors else lightColors
    val modalBackdrop = LocalJasmineModalBackdrop.current ?: remember { JasmineModalBackdrop() }
    val resources = LocalContext.current.resources
    val lightCover = remember(resources) {
        lazy(LazyThreadSafetyMode.NONE) { ImageBitmap.imageResource(resources, R.drawable.cover_placeholder_light) }
    }
    val darkCover = remember(resources) {
        lazy(LazyThreadSafetyMode.NONE) { ImageBitmap.imageResource(resources, R.drawable.cover_placeholder_dark) }
    }
    CompositionLocalProvider(
        LocalJasmineColors provides palette,
        LocalActionIconColors provides palette.action,
        LocalBookCoverPlaceholder provides if (dark) darkCover else lightCover,
        LocalJasmineModalBackdrop provides modalBackdrop,
    ) {
        MaterialTheme(colorScheme = palette.material, typography = jasmineTypography, content = content)
    }
}
