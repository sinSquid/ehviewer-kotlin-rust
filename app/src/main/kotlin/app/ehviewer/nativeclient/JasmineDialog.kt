package app.ehviewer.nativeclient

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

@Composable
internal fun JasmineDialogTitle(title: String, modifier: Modifier = Modifier) {
    Text(
        title,
        modifier.semantics { heading() },
        style = MaterialTheme.typography.titleLarge,
        fontWeight = FontWeight.SemiBold,
    )
}

@Composable
internal fun JasmineDialog(
    title: String,
    onDismissRequest: () -> Unit,
    scrollable: Boolean = false,
    dismissEnabled: Boolean = true,
    inWindow: Boolean = false,
    toast: JasmineToastState? = null,
    settingsWidth: Boolean = false,
    maxHeight: ModalSize? = ModalLayout().maxHeight,
    footerTools: (@Composable () -> Unit)? = null,
    actions: (@Composable RowScope.(() -> Unit) -> Unit)? = null,
    content: (@Composable ColumnScope.(() -> Unit) -> Unit)? = null,
) {
    JasmineModal(
        onDismissRequest = onDismissRequest,
        layout = ModalLayout(width = if (settingsWidth) ModalSize.Fraction(0.85f) else ModalLayout().width,
            maxHeight = maxHeight, maxWidth = if (settingsWidth) null else ModalLayout().maxWidth, contentPadding = PaddingValues(20.dp),
            viewport = if (inWindow) ModalViewport.Window else ModalViewport.SafeArea),
        inWindow = inWindow,
        dismissEnabled = dismissEnabled,
        scrollBody = scrollable,
        contentSpacing = 12.dp,
        header = { JasmineDialogTitle(title) },
        overlay = if (toast == null) null else ({ JasmineToastHost(toast, abovePanel = true) }),
        footer = if (actions == null) null else ({ dismiss ->
            Column {
                footerTools?.invoke()
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                    verticalAlignment = Alignment.CenterVertically,
                ) { actions(dismiss) }
            }
        }),
        content = if (content == null) null else ({ dismiss ->
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                ProvideTextStyle(MaterialTheme.typography.bodyMedium) { content(dismiss) }
            }
        }),
    )
}

@Composable
internal fun ActionDialog(
    onDismiss:()->Unit, title:String, text:(@Composable ()->Unit)?=null,
    dismissButton:(@Composable ()->Unit)?=null, confirmButton:@Composable ()->Unit,
) {
    JasmineDialog(title,onDismiss,actions={dismissButton?.invoke();confirmButton()}) { text?.invoke() }
}
