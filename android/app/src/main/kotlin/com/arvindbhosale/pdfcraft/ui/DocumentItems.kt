package com.arvindbhosale.pdfcraft.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.CloudDone
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.arvindbhosale.pdfcraft.R
import com.arvindbhosale.pdfcraft.data.Document
import java.text.DateFormat
import java.util.Date
import java.util.Locale

/** One line of a menu. */
class MenuItem(val label: String, val action: () -> Unit)

/** The three dots, and what they open. */
@Composable
fun MoreMenu(label: String, items: @Composable () -> List<MenuItem>) {
    var open by remember { mutableStateOf(false) }
    Box {
        IconAction(Icons.Default.MoreVert, label) { open = true }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            for (item in items()) {
                DropdownMenuItem(text = { Text(item.label) }, onClick = {
                    open = false
                    item.action()
                })
            }
        }
    }
}

@Composable
fun pages(count: Int): String = pluralStringResource(R.plurals.page_count, count, count)

fun fileSize(bytes: Long): String = when {
    bytes < 1_000_000 -> "${(bytes / 1000).coerceAtLeast(1)} KB"
    bytes < 1_000_000_000 -> String.format(Locale.getDefault(), "%.1f MB", bytes / 1e6)
    else -> String.format(Locale.getDefault(), "%.1f GB", bytes / 1e9)
}

/**
 * A document in a list or, as a card, in a grid. `chosen` is null unless documents are being
 * picked, and `number` is its place when their order matters.
 */
@Composable
fun DocumentItem(
    document: Document, card: Boolean, onClick: () -> Unit, thumbnail: suspend (Document) -> ImageBitmap?, onLongClick: (() -> Unit)? = null,
    chosen: Boolean? = null, number: Int? = null, backedUp: Boolean = false, menu: (@Composable () -> Unit)? = null,
) {
    val picture: @Composable (Modifier) -> Unit = { Thumbnail(document, thumbnail, it) }
    ItemFrame(document.name, card, onClick, onLongClick, chosen, picture, details = { Details(document, backedUp, card) }) {
        when {
            number != null -> Text("$number", color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(12.dp))
            chosen != null -> Icon(
                if (chosen) Icons.Default.CheckCircle else Icons.Default.RadioButtonUnchecked, contentDescription = null,
                tint = if (chosen) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(12.dp),
            )
            else -> menu?.invoke()
        }
    }
}

@Composable
fun FolderItem(name: String, count: Int, card: Boolean, onClick: () -> Unit, menu: @Composable () -> Unit) {
    val picture: @Composable (Modifier) -> Unit = {
        Box(it, contentAlignment = Alignment.Center) { Icon(Icons.Default.Folder, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(48.dp)) }
    }
    val details: @Composable () -> Unit = { Text(pluralStringResource(R.plurals.document_count, count, count), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
    ItemFrame(name, card, onClick, null, null, picture, details, pictureShape = 2f, menu)
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ItemFrame(
    title: String, card: Boolean, onClick: () -> Unit, onLongClick: (() -> Unit)?, chosen: Boolean?, picture: @Composable (Modifier) -> Unit, details: @Composable () -> Unit,
    pictureShape: Float = 1f, end: @Composable () -> Unit,
) {
    val shape = RoundedCornerShape(if (card) 12.dp else 0.dp)
    val colour = if (chosen == true) MaterialTheme.colorScheme.secondaryContainer else if (card) MaterialTheme.colorScheme.surfaceVariant else Color.Transparent
    val frame = Modifier.fillMaxWidth().clip(shape).background(colour)
        .combinedClickable(onClick = onClick, onLongClick = onLongClick)
        .semantics { if (chosen != null) selected = chosen }
    val name = @Composable { lines: Int ->
        Text(title, style = MaterialTheme.typography.titleMedium, maxLines = lines, minLines = if (card) lines else 1, overflow = TextOverflow.Ellipsis)
    }
    if (card) {
        Column(frame.padding(8.dp)) {
            picture(Modifier.fillMaxWidth().aspectRatio(pictureShape))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f).padding(start = 4.dp, top = 8.dp)) {
                    name(2)
                    details()
                }
                end()
            }
        }
    } else {
        Row(frame.padding(start = 16.dp, top = 8.dp, bottom = 8.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            picture(Modifier.size(56.dp, 72.dp))
            Spacer(Modifier.width(16.dp))
            Column(Modifier.weight(1f)) {
                name(2)
                details()
            }
            end()
        }
    }
}

@Composable
private fun Details(document: Document, backedUp: Boolean, card: Boolean) {
    val added = remember(document.addedAt) { DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(document.addedAt)) }
    val length = if (document.pages > 0) pages(document.pages) else stringResource(R.string.protected_document)
    val colour = MaterialTheme.colorScheme.onSurfaceVariant
    Text(if (card) "$length\n$added" else "$length · ${fileSize(document.size)} · $added", style = MaterialTheme.typography.bodySmall, color = colour)
    if (document.tags.isNotEmpty()) Text(document.tags.joinToString(", "), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary, maxLines = 1, overflow = TextOverflow.Ellipsis)
    if (document.favourite || backedUp) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 2.dp)) {
            if (document.favourite) Badge(Icons.Default.Star, stringResource(R.string.favourite))
            if (backedUp) Badge(Icons.Default.CloudDone, stringResource(R.string.backed_up))
        }
    }
}

@Composable
private fun Badge(icon: ImageVector, label: String) = Icon(icon, contentDescription = label, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(16.dp))

@Composable
private fun Thumbnail(document: Document, load: suspend (Document) -> ImageBitmap?, modifier: Modifier) {
    val picture by produceState<ImageBitmap?>(null, document.id) { value = load(document) }
    Box(modifier.clip(RoundedCornerShape(6.dp)).background(MaterialTheme.colorScheme.surfaceVariant), contentAlignment = Alignment.Center) {
        val drawn = picture
        if (drawn != null) {
            Image(drawn, contentDescription = null, contentScale = ContentScale.Crop, alignment = Alignment.TopCenter, modifier = Modifier.fillMaxSize().background(Color.White))
        } else {
            Icon(if (document.pages > 0) Icons.Default.Description else Icons.Default.Lock, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
