package app.ehviewer.nativeclient

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
internal fun JasmineDialogTitle(title: String, modifier: Modifier = Modifier) {
    Text(
        title,
        modifier.semantics { heading() },
        style = MaterialTheme.typography.titleLarge.copy(fontSize = 18.sp, lineHeight = 24.sp),
        fontWeight = FontWeight.Medium,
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
    dismissButton:(@Composable ()->Unit)?=null, confirmButton:@Composable ()->Unit, dismissEnabled: Boolean = true,
    settingsWidth: Boolean = false,
) {
    JasmineDialog(title,onDismiss,dismissEnabled=dismissEnabled,settingsWidth=settingsWidth,scrollable=settingsWidth,actions={dismissButton?.invoke();confirmButton()}) { text?.invoke() }
}

@Composable
internal fun ConfirmAction(
    title: String, message: String, action: String,
    onDismiss: () -> Unit, busy: Boolean = false, destructive: Boolean = true,
    onConfirm: () -> Unit,
) {
    JasmineModal(
        onDismissRequest = onDismiss,
        dismissEnabled = !busy,
        layout = ModalLayout(width = ModalSize.Fraction(0.80f)),
        glass = ModalGlassStyle(fillOpacity = 0.85f),
        scrollBody = true,
    ) { dismiss ->
        Column(
            Modifier.fillMaxWidth().heightIn(min = 190.dp).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            JasmineDialogTitle(title)
            Text(
                message,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(onClick = dismiss, enabled = !busy) { Text("取消") }
                TextButton(onClick = onConfirm, enabled = !busy) {
                    Text(action, color = if (destructive) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary)
                }
            }
        }
    }
}
