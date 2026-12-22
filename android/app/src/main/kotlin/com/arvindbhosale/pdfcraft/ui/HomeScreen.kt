package com.arvindbhosale.pdfcraft.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.DocumentScanner
import androidx.compose.material.icons.filled.FileOpen
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.arvindbhosale.pdfcraft.R
import com.arvindbhosale.pdfcraft.data.Document
import java.text.DateFormat
import java.util.Date

class HomeActions(
    val scan: () -> Unit,
    val openPdf: () -> Unit,
    val backup: () -> Unit,
    val open: (Document) -> Unit,
    val share: (Document, ShareChoice) -> Unit,
    val saveCopy: (Document) -> Unit,
    val rename: (Document, String) -> Unit,
    val delete: (Document) -> Unit,
    val thumbnail: suspend (Document) -> ImageBitmap?,
)

@Composable
fun pages(count: Int): String = pluralStringResource(R.plurals.page_count, count, count)

private enum class Asking { Share, Rename, Delete }

/** `documents` is null until they are read. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(documents: List<Document>?, actions: HomeActions) {
    var asked by remember { mutableStateOf<Pair<Asking, Document>?>(null) }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.app_name)) },
                actions = {
                    IconAction(Icons.Default.FileOpen, stringResource(R.string.open_pdf), onClick = actions.openPdf)
                    IconAction(Icons.Default.CloudUpload, stringResource(R.string.google_backup), onClick = actions.backup)
                },
            )
        },
        floatingActionButton = {
            ExtendedFloatingActionButton(
                text = { Text(stringResource(R.string.scan)) },
                // The button hides its text from screen readers and leaves its name to the icon.
                icon = { Icon(Icons.Default.DocumentScanner, contentDescription = stringResource(R.string.scan)) },
                onClick = actions.scan,
            )
        },
    ) { inset ->
        if (documents == null) return@Scaffold
        if (documents.isEmpty()) {
            Empty(Modifier.padding(inset))
        } else {
            // The last row must scroll clear of the Scan button.
            LazyColumn(Modifier.padding(inset).fillMaxSize(), contentPadding = PaddingValues(bottom = 96.dp)) {
                items(documents, key = { it.id }) { DocumentRow(it, actions) { what -> asked = what to it } }
            }
        }
    }
    asked?.let { (what, document) ->
        val close = { asked = null }
        when (what) {
            Asking.Share -> ShareDialog(document.name, document.pages, currentPage = null, picturesAllowed = document.pages > 0, onDismiss = close, onShare = {
                close()
                actions.share(document, it)
            })
            Asking.Rename -> NameDialog(stringResource(R.string.rename), document.name, onDismiss = close, onConfirm = {
                close()
                actions.rename(document, it)
            })
            Asking.Delete -> ConfirmDialog(
                stringResource(R.string.delete_title, document.name), stringResource(R.string.delete_text), stringResource(R.string.delete), onDismiss = close,
                onConfirm = {
                    close()
                    actions.delete(document)
                },
            )
        }
    }
}

@Composable
private fun Empty(modifier: Modifier) {
    Column(modifier.fillMaxSize().padding(32.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
        Icon(Icons.Default.Description, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(64.dp))
        Spacer(Modifier.height(16.dp))
        Text(stringResource(R.string.library_empty_title), style = MaterialTheme.typography.titleLarge)
        Spacer(Modifier.height(8.dp))
        Text(stringResource(R.string.library_empty_text), color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
    }
}

@Composable
private fun DocumentRow(document: Document, actions: HomeActions, ask: (Asking) -> Unit) {
    var menu by remember { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth().clickable { actions.open(document) }.padding(start = 16.dp, top = 8.dp, bottom = 8.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Thumbnail(document, actions)
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Text(document.name, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            val added = remember(document.addedAt) { DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(document.addedAt)) }
            val length = if (document.pages > 0) pages(document.pages) else stringResource(R.string.protected_document)
            Text(
                "$length · ${fileSize(document.size)} · $added",
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Box {
            IconAction(Icons.Default.MoreVert, stringResource(R.string.more_for, document.name)) { menu = true }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                @Composable
                fun item(label: String, action: () -> Unit) = DropdownMenuItem(text = { Text(label) }, onClick = {
                    menu = false
                    action()
                })
                item(stringResource(R.string.share)) { ask(Asking.Share) }
                item(stringResource(R.string.save_copy)) { actions.saveCopy(document) }
                item(stringResource(R.string.rename)) { ask(Asking.Rename) }
                item(stringResource(R.string.delete)) { ask(Asking.Delete) }
            }
        }
    }
}

@Composable
private fun Thumbnail(document: Document, actions: HomeActions) {
    val picture by produceState<ImageBitmap?>(null, document.id) { value = actions.thumbnail(document) }
    Box(
        Modifier.size(56.dp, 72.dp).clip(RoundedCornerShape(6.dp)).background(MaterialTheme.colorScheme.surfaceVariant),
        contentAlignment = Alignment.Center,
    ) {
        val drawn = picture
        if (drawn != null) {
            Image(drawn, contentDescription = null, contentScale = ContentScale.Crop, alignment = Alignment.TopCenter, modifier = Modifier.fillMaxSize().background(Color.White))
        } else {
            Icon(if (document.pages > 0) Icons.Default.Description else Icons.Default.Lock, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

fun fileSize(bytes: Long): String = when {
    bytes < 1_000_000 -> "${(bytes / 1000).coerceAtLeast(1)} KB"
    else -> "%.1f MB".format(bytes / 1_000_000.0)
}
