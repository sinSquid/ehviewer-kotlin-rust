package app.ehviewer.nativeclient

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

internal val LocalSignIn = staticCompositionLocalOf<() -> Unit> { {} }

internal data class LoadFailure(val reason: String, val code: String = "") {
    val needsLogin get() = code == "login" || code == "guest"
    val unavailable get() = code in setOf("denied", "removed", "invalid_link", "limit")
}

internal fun Exception.loadFailure(fallback: String): LoadFailure =
    if (this is ApiError) LoadFailure(message?.takeIf { it.isNotBlank() } ?: fallback, code)
    else LoadFailure(fallback)

@Composable
internal fun JasmineErrorState(
    reason: String,
    actionLabel: String = "点击重新加载",
    icon: JasmineGlyph = JasmineGlyph.Refresh,
    tint: androidx.compose.ui.graphics.Color = MaterialTheme.colorScheme.onSurfaceVariant,
    onAction: () -> Unit,
) {
    Column(
        Modifier.widthIn(max = 320.dp).clickable(role = Role.Button, onClickLabel = actionLabel, onClick = onAction)
            .padding(horizontal = 24.dp, vertical = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        JasmineIcon(icon, Modifier.size(30.dp), color = tint)
        Text(reason, color = tint, fontSize = 14.sp, textAlign = TextAlign.Center)
        Text(actionLabel, color = tint.copy(alpha = .8f), fontSize = 12.sp)
    }
}

@Composable
internal fun PageFailure(failure: LoadFailure, back: (() -> Unit)? = null, retry: () -> Unit) {
    when {
        failure.needsLogin -> JasmineErrorState(failure.reason, "前往登录", JasmineGlyph.Account, onAction = LocalSignIn.current)
        failure.unavailable && back != null -> JasmineErrorState(failure.reason, "返回", JasmineGlyph.Back, onAction = back)
        else -> JasmineErrorState(failure.reason, onAction = retry)
    }
}
