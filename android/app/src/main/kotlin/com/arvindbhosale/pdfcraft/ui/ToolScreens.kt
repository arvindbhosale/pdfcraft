package com.arvindbhosale.pdfcraft.ui

import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoStories
import androidx.compose.material.icons.filled.CallMerge
import androidx.compose.material.icons.filled.CallSplit
import androidx.compose.material.icons.filled.Compress
import androidx.compose.material.icons.filled.Draw
import androidx.compose.material.icons.filled.EditNote
import androidx.compose.material.icons.filled.ImageSearch
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.QrCode2
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.arvindbhosale.pdfcraft.R
import com.arvindbhosale.pdfcraft.Tool
import com.arvindbhosale.pdfcraft.core.CompressQuality
import com.arvindbhosale.pdfcraft.core.PdfInfo
import com.arvindbhosale.pdfcraft.data.Document
import com.arvindbhosale.pdfcraft.data.PageOrder
import com.arvindbhosale.pdfcraft.data.PlacedPage
import com.arvindbhosale.pdfcraft.data.Shelf
import com.arvindbhosale.pdfcraft.data.SortOrder

@get:StringRes
val Tool.title: Int
    get() = when (this) {
        Tool.Sign -> R.string.tool_sign
        Tool.Edit -> R.string.tool_edit
        Tool.Merge -> R.string.tool_merge
        Tool.Split -> R.string.tool_split
        Tool.Pages -> R.string.tool_pages
        Tool.Compress -> R.string.tool_compress
        Tool.Protect -> R.string.tool_protect
        Tool.Unprotect -> R.string.tool_unprotect
    }

private val Tool.text: Int
    get() = when (this) {
        Tool.Sign -> R.string.tool_sign_text
        Tool.Edit -> R.string.tool_edit_text
        Tool.Merge -> R.string.tool_merge_text
        Tool.Split -> R.string.tool_split_text
        Tool.Pages -> R.string.tool_pages_text
        Tool.Compress -> R.string.tool_compress_text
        Tool.Protect -> R.string.tool_protect_text
        Tool.Unprotect -> R.string.tool_unprotect_text
    }

private val Tool.icon: ImageVector
    get() = when (this) {
        Tool.Sign -> Icons.Default.Draw
        Tool.Edit -> Icons.Default.EditNote
        Tool.Merge -> Icons.Default.CallMerge
        Tool.Split -> Icons.Default.CallSplit
        Tool.Pages -> Icons.Default.AutoStories
        Tool.Compress -> Icons.Default.Compress
        Tool.Protect -> Icons.Default.Lock
        Tool.Unprotect -> Icons.Default.LockOpen
    }

@Composable
fun ToolList(modifier: Modifier, actions: HomeActions) {
    Column(modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        for (tool in Tool.entries) ToolRow(tool.icon, stringResource(tool.title), stringResource(tool.text)) { actions.tool(tool) }
        ToolRow(Icons.Default.QrCodeScanner, stringResource(R.string.qr_scan), stringResource(R.string.qr_scan_text), actions.scanQr)
        ToolRow(Icons.Default.ImageSearch, stringResource(R.string.qr_picture), stringResource(R.string.qr_picture_text), actions.readQr)
        ToolRow(Icons.Default.QrCode2, stringResource(R.string.qr_create), stringResource(R.string.qr_create_text), actions.createQr)
    }
}

@Composable
private fun ToolRow(icon: ImageVector, title: String, text: String, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onClick).padding(16.dp, 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(end = 16.dp))
        Column {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** Pick the document for `tool`, or several in order to merge. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChooseScreen(
    tool: Tool, documents: List<Document>, thumbnail: suspend (Document) -> ImageBitmap?, onChoose: (Document) -> Unit, onMerge: (List<Document>, String) -> Unit, back: () -> Unit,
) {
    var search by rememberSaveable { mutableStateOf("") }
    var chosen by rememberSaveable { mutableStateOf(emptyList<String>()) }
    var naming by rememberSaveable { mutableStateOf(false) }
    val several = tool == Tool.Merge
    // Unlocking only makes sense for the locked ones.
    val shown = remember(documents, search) {
        Shelf(search = search, everywhere = true).pick(documents.filter { tool != Tool.Unprotect || it.pages == 0 }, SortOrder.Newest)
    }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(if (several) R.string.choose_documents else R.string.choose_document), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigationIcon = { BackAction(back) },
                actions = { if (several) TextButton(onClick = { naming = true }, enabled = chosen.size > 1) { Text(stringResource(R.string.merge)) } },
            )
        },
    ) { inset ->
        Column(Modifier.padding(inset).fillMaxSize()) {
            Text(stringResource(tool.text), Modifier.padding(16.dp, 0.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
            OutlinedTextField(
                search, { search = it }, Modifier.fillMaxWidth().padding(16.dp, 8.dp), placeholder = { Text(stringResource(R.string.search_hint)) },
                leadingIcon = { Icon(Icons.Default.Search, null) }, singleLine = true,
            )
            if (shown.isEmpty()) {
                val text = if (search.isNotBlank()) R.string.nothing_found else if (tool == Tool.Unprotect) R.string.none_protected else R.string.library_empty_title
                Text(stringResource(text), Modifier.padding(16.dp))
            }
            LazyColumn(contentPadding = PaddingValues(bottom = 24.dp)) {
                items(shown, key = { it.id }) { document ->
                    val at = chosen.indexOf(document.id)
                    DocumentItem(
                        document, card = false, onClick = { if (!several) onChoose(document) else chosen = if (at >= 0) chosen - document.id else chosen + document.id }, thumbnail,
                        chosen = if (several) at >= 0 else null, number = if (at >= 0) at + 1 else null,
                    )
                }
            }
        }
    }
    if (naming) {
        val byId = documents.associateBy { it.id }
        MergeDialog(chosen.mapNotNull { byId[it] }, { order, name ->
            naming = false
            onMerge(order, name)
        }, { naming = false })
    }
}

class ToolActions(
    val back: () -> Unit,
    val submitPassword: (String) -> Unit,
    val split: (List<IntRange>) -> Unit,
    val arrange: (List<PlacedPage>) -> Unit,
    val compress: (CompressQuality) -> Unit,
    val protect: (String) -> Unit,
    val unprotect: () -> Unit,
    /** A page drawn this many pixels wide, or null when it can't be. */
    val page: suspend (Int, Int) -> ImageBitmap?,
)

/** The choices for one document. `info` is null while it is read or locked. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ToolScreen(tool: Tool, name: String, size: Long, info: PdfInfo?, asksPassword: Boolean, passwordWrong: Boolean, busy: Boolean, actions: ToolActions) {
    if (tool == Tool.Pages && info != null) {
        PagesScreen(name, info.pages.size, busy, actions)
    } else {
        Scaffold(topBar = { TopAppBar(title = { Text(stringResource(tool.title)) }, navigationIcon = { BackAction(actions.back) }) }) { inset ->
            Column(Modifier.padding(inset).fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)) {
                Text(name, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (info == null) {
                    if (!asksPassword) CircularProgressIndicator(Modifier.padding(24.dp).align(Alignment.CenterHorizontally))
                } else {
                    Note("${pages(info.pages.size)} · ${fileSize(size)}")
                    when (tool) {
                        Tool.Split -> SplitChoices(info, busy, actions.split)
                        Tool.Compress -> CompressChoices(busy, actions.compress)
                        Tool.Protect -> ProtectChoices(busy, actions.protect)
                        Tool.Unprotect -> Finish(R.string.tool_unprotect, !busy && info.encrypted, if (info.encrypted) R.string.unprotect_note else R.string.not_protected, actions.unprotect)
                        Tool.Merge, Tool.Pages, Tool.Edit, Tool.Sign -> Unit
                    }
                }
            }
        }
    }
    if (asksPassword) PasswordDialog(passwordWrong, onConfirm = actions.submitPassword, onDismiss = actions.back)
}

@Composable
private fun Note(text: String) = Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp))

@Composable
private fun Finish(@StringRes label: Int, enabled: Boolean, @StringRes note: Int = R.string.original_stays, onClick: () -> Unit) {
    Button(onClick, Modifier.padding(top = 16.dp), enabled = enabled) { Text(stringResource(label)) }
    Note(stringResource(note))
}

@Composable
private fun SplitChoices(info: PdfInfo, busy: Boolean, split: (List<IntRange>) -> Unit) {
    val count = info.pages.size
    var everyFew by rememberSaveable { mutableStateOf(true) }
    var size by rememberSaveable { mutableStateOf("1") }
    var ranges by rememberSaveable { mutableStateOf("") }
    val parts = if (everyFew) PageOrder.every(size.toIntOrNull() ?: 0, count).takeIf { it.size > 1 } else PageOrder.parse(ranges, count)
    Column(Modifier.padding(top = 16.dp)) {
        ChoiceRow(stringResource(R.string.split_every), everyFew) { everyFew = true }
        ChoiceRow(stringResource(R.string.split_ranges), !everyFew) { everyFew = false }
        if (everyFew) {
            OutlinedTextField(
                size, { size = it.filter(Char::isDigit).take(5) }, label = { Text(stringResource(R.string.pages_each)) }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            )
        } else {
            OutlinedTextField(
                ranges, { ranges = it }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.pages_label)) }, singleLine = true, isError = ranges.isNotBlank() && parts == null,
                supportingText = { Text(stringResource(R.string.split_ranges_hint, count)) },
            )
        }
        if (parts != null) Note(pluralStringResource(R.plurals.split_makes, parts.size, parts.size))
        if (info.encrypted) Note(stringResource(R.string.split_unprotected))
        Finish(R.string.tool_split, parts != null && !busy) { parts?.let(split) }
    }
}

@Composable
private fun CompressChoices(busy: Boolean, compress: (CompressQuality) -> Unit) {
    var quality by rememberSaveable { mutableStateOf(CompressQuality.Smallest) }
    Column(Modifier.padding(top = 16.dp)) {
        ChoiceRow(stringResource(R.string.compress_smallest), quality == CompressQuality.Smallest, stringResource(R.string.compress_smallest_text)) { quality = CompressQuality.Smallest }
        ChoiceRow(stringResource(R.string.compress_sharp), quality == CompressQuality.Sharp, stringResource(R.string.compress_sharp_text)) { quality = CompressQuality.Sharp }
        Finish(R.string.tool_compress, !busy) { compress(quality) }
    }
}

@Composable
private fun ProtectChoices(busy: Boolean, protect: (String) -> Unit) {
    // Not saveable: a password has no place in the state Android stores for a stopped app.
    var password by remember { mutableStateOf("") }
    var again by remember { mutableStateOf("") }
    val differs = again.isNotEmpty() && again != password
    val ready = password.isNotBlank() && password == again && !busy
    Column(Modifier.padding(top = 16.dp)) {
        PasswordField(password, { password = it }, stringResource(R.string.new_password))
        PasswordField(again, { again = it }, stringResource(R.string.password_again), if (differs) stringResource(R.string.password_differs) else null, differs) { if (ready) protect(password) }
        Finish(R.string.tool_protect, ready, R.string.protect_note) { protect(password) }
    }
}
