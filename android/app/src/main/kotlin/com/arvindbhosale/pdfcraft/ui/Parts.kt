package com.arvindbhosale.pdfcraft.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.arvindbhosale.pdfcraft.R
import com.arvindbhosale.pdfcraft.core.ImageFormat

@Composable
fun IconAction(icon: ImageVector, label: String, enabled: Boolean = true, onClick: () -> Unit) {
    IconButton(onClick = onClick, enabled = enabled) { Icon(icon, contentDescription = label) }
}

@Composable
fun BackAction(onClick: () -> Unit) = IconAction(Icons.Default.ArrowBack, stringResource(R.string.back), onClick = onClick)

@Composable
fun ConfirmDialog(title: String, text: String, confirm: String, onConfirm: () -> Unit, onDismiss: () -> Unit, dismiss: String = stringResource(R.string.cancel)) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { Text(text) },
        confirmButton = { TextButton(onClick = onConfirm) { Text(confirm) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(dismiss) } },
    )
}

@Composable
fun NameDialog(title: String, name: String, onConfirm: (String) -> Unit, onDismiss: () -> Unit) {
    var text by rememberSaveable { mutableStateOf(name) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { NameField(text, { text = it }, onDone = { if (text.isNotBlank()) onConfirm(text) }) },
        confirmButton = { TextButton(onClick = { onConfirm(text) }, enabled = text.isNotBlank()) { Text(stringResource(R.string.save)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
fun NameField(text: String, onChange: (String) -> Unit, onDone: () -> Unit) {
    OutlinedTextField(
        value = text,
        onValueChange = onChange,
        label = { Text(stringResource(R.string.name)) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { onDone() }),
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
fun PasswordDialog(
    wrong: Boolean, onConfirm: (String) -> Unit, onDismiss: () -> Unit, title: String = stringResource(R.string.password_title), confirm: String = stringResource(R.string.open),
) {
    // Not saveable: a password has no place in the state Android stores for a stopped app.
    var text by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            PasswordField(text, { text = it }, stringResource(R.string.password), if (wrong) stringResource(R.string.password_wrong) else null, wrong) {
                if (text.isNotEmpty()) onConfirm(text)
            }
        },
        confirmButton = { TextButton(onClick = { onConfirm(text) }, enabled = text.isNotEmpty()) { Text(confirm) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
fun PasswordField(text: String, onChange: (String) -> Unit, label: String, note: String? = null, isError: Boolean = false, onDone: (() -> Unit)? = null) {
    OutlinedTextField(
        value = text,
        onValueChange = onChange,
        label = { Text(label) },
        singleLine = true,
        isError = isError,
        supportingText = note?.let { { Text(it) } },
        visualTransformation = if (text.isEmpty()) VisualTransformation.None else PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = if (onDone == null) ImeAction.Next else ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { onDone?.invoke() }),
        modifier = Modifier.fillMaxWidth(),
    )
}

/** One choice of several, the whole row being the target. */
@Composable
fun ChoiceRow(label: String, chosen: Boolean, detail: String? = null, enabled: Boolean = true, onChoose: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth().selectable(chosen, enabled = enabled, role = Role.RadioButton, onClick = onChoose).padding(vertical = 8.dp),
    ) {
        RadioButton(selected = chosen, onClick = null, enabled = enabled, modifier = Modifier.padding(end = 12.dp).size(24.dp))
        Column {
            Text(label)
            if (detail != null) Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** What to share: `format` is null for the PDF itself, `page` null for all pages. */
data class ShareChoice(val format: ImageFormat?, val page: Int?)

/**
 * `currentPage` offers sharing just that page. `picturesAllowed` is false for a document whose
 * author forbids copying, or one that is still locked.
 */
@Composable
fun ShareDialog(name: String, pageCount: Int, currentPage: Int?, picturesAllowed: Boolean, onShare: (ShareChoice) -> Unit, onDismiss: () -> Unit) {
    var format by rememberSaveable { mutableStateOf<ImageFormat?>(null) }
    var onlyThisPage by rememberSaveable { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.share_as, name)) },
        text = {
            Column {
                ChoiceRow(stringResource(R.string.share_pdf), format == null, stringResource(R.string.share_pdf_text)) { format = null }
                ChoiceRow(stringResource(R.string.share_jpeg), format == ImageFormat.Jpeg, stringResource(R.string.share_jpeg_text), picturesAllowed) {
                    format = ImageFormat.Jpeg
                }
                ChoiceRow(stringResource(R.string.share_png), format == ImageFormat.Png, stringResource(R.string.share_png_text), picturesAllowed) {
                    format = ImageFormat.Png
                }
                if (!picturesAllowed) {
                    Text(stringResource(R.string.copying_not_allowed), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (format != null && currentPage != null && pageCount > 1) {
                    Text(pages(pageCount), style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 12.dp))
                    ChoiceRow(stringResource(R.string.all_pages), !onlyThisPage) { onlyThisPage = false }
                    ChoiceRow(stringResource(R.string.this_page, currentPage + 1), onlyThisPage) { onlyThisPage = true }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onShare(ShareChoice(format, currentPage.takeIf { format != null && onlyThisPage })) }) { Text(stringResource(R.string.share)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}
